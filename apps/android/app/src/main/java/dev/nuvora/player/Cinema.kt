package dev.nuvora.player

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun Film.card() = Card(if (series) VideoKind.SHOW else VideoKind.MOVIE,id,title,year)

internal fun Film.matches(episode: Installment?) = buildSet {
    require(series == (episode != null))
    if (episode == null) add(id)
    episode?.tvdb?.let { add("tvdb:$it") }
    tmdb?.let { add(if (episode == null) "tmdb:$it" else "tmdb:$it:${episode.season}:${episode.number}") }
    if (year != null) MediaMatch.identify("$title ($year)",series,season=episode?.season,number=episode?.number)?.let(::add)
}

internal class VersionFilter(film:Film, matches:Set<String>) {
    // A broad candidate query. MediaMatch still verifies the year, IDs and episode coordinates.
    val word=Regex("""[A-Za-z0-9]+""").findAll(film.title).map { it.value }.maxByOrNull { it.length }
        ?.take(120).orEmpty()
    val ids=matches.filterNot { it.startsWith("name:") }.flatMap { if(it.startsWith("tt")) listOf(it,"imdb:$it") else listOf(it) }
}

internal class WatchStep(var label:String)
internal class WatchOption(val label:String, val play:()->Unit)
internal data class WatchResult(val choices:List<WatchOption>,val partial:Boolean)

internal class Cinema(
    private val model:LibraryModel, private val member:Member, private val api:LibrarySource,
    private val links:PlaylistLinks, val index:UnifiedStore.Index, private val sources:UnifiedSources,
    private val policy:AddonPolicy, private val addons:AddonStore, private val clouds:DebridStore,
    private val transport:DebridTransport
) {
    val net=CinemaNetwork(index,policy)
    private val scope=index.scope
    private val lock=Mutex()
    private fun playlists() = if (!member.canImport) emptyList() else links.list(api.playlists(),emptySet())
        .filter { it.enabled && it.xtream && it.parts.includes("episode") }

    fun shows(query:String, offset:Int,limit:Int)=playlists().flatMap { row ->
        api.shows(row.id,query,offset).take(limit+1)
    }

    private suspend fun expand(row:Playlist,show:ProviderShow) {
        val key=positionDigest("episodes",row.handle,show.ref)
        if (index.expanded(key)) return
        val context=currentCoroutineContext()
        val check={ context.ensureActive() }
        val account=links.account(row).first as Xtream
        account.test()
        account.episodes(show,check) { input ->
            api.publish(PlaylistTarget(row.name,row,append=true),input,{},check)
        }
        index.rememberShow(key)
    }

    suspend fun open(show:ProviderShow)=lock.withLock {
        expand(playlists().single { it.id==show.playlist },show)
    }

    suspend fun expand(film:Film)=lock.withLock {
        var complete=true
        for(row in playlists()) {
            try {
                val candidates=api.shows(row.id,film.title.take(100),0)
                val show=candidates.singleOrNull { it.title.equals(film.title,true) ||
                    film.year!=null && MediaMatch.identify(it.title,false)==MediaMatch.identify("${film.title} (${film.year})",false) }
                if (show!=null) expand(row,show)
                else if (candidates.size==50) complete=false
            } catch (e:CancellationException) { throw e }
            catch (_:Exception) { complete=false }
        }
        complete
    }

    // Each check publishes independently. A slow cloud account must never hold up a playable link.
    suspend fun watch(film:Film,episode:Installment?,
        status:suspend (WatchStep,String)->Unit={_,_->},
        ready:suspend (List<WatchOption>)->Unit={}):WatchResult=supervisorScope {
        val matches=film.matches(episode)
        val video=episode?.id ?: film.id
        val options=linkedMapOf<String,WatchOption>()
        val serial=Mutex()
        var partial=false
        val tasks=mutableListOf<Job>()
        suspend fun offer(key:String, option:WatchOption) = serial.withLock {
            if(options.putIfAbsent(key,option)==null) ready(options.values.toList())
        }
        suspend fun version(row:Version) {
            offer(row.id,WatchOption("${row.label}\n${row.title}") { model.watchVersion(row) })
        }
        suspend fun checkSource(label:String, action:suspend (WatchStep)->Boolean) {
            val step=WatchStep(label)
            status(step,"Checking…")
            tasks+=launch(Dispatchers.IO) {
                val complete=try { action(step) } catch(e:Exception) { ensureActive(); false }
                if(!complete) serial.withLock { partial=true }
                status(step,if(complete) "Done" else "Incomplete")
            }
        }

        val installed=runCatching { addons.read(scope) }.getOrElse { partial=true; emptyList() }
        val browser=AddonBrowser(member,scope,policy,installed)
        val profiles=runCatching { clouds.profiles(scope) }.getOrElse { partial=true; emptyList() }
        val context=currentCoroutineContext()
        val scans=runCatching { sources.scans(scope) { context.ensureActive() }.toList() }
            .getOrElse { partial=true; emptyList() }
        checkSource("Saved matches") {
            sources.reconcile(index,policy)
            for(match in matches) {
                var offset=0
                do {
                    currentCoroutineContext().ensureActive()
                    val rows=index.versions(positionDigest(film.series.toString(),match),offset,false)
                    for(row in rows.take(UNIFIED_PAGE)) {
                        if(row.source==Origin.PLAYLIST) {
                            val ref=row.ref.toInt()
                            val kind=if(row.episode) "episode" else "vod"
                            val item=api.library(Filter(kind,after=ref-1)).items.firstOrNull()
                            if(item?.id!=ref || item.title!=row.title) continue
                        }
                        version(row)
                    }
                    offset+=UNIFIED_PAGE
                } while(rows.size>UNIFIED_PAGE)
            }
            true
        }
        checkSource("Playlists") { step ->
            val names=if(member.canImport) runCatching {
                api.playlists().filter { it.enabled && it.parts.includes(if(film.series) "episode" else "vod") }
                    .map { it.name }.distinct()
            }.getOrDefault(emptyList()) else emptyList()
            currentCoroutineContext().ensureActive()
            if(names.isNotEmpty()) {
                step.label=names.joinToString(", ",limit=6)+if(film.series) " · episodes" else " · movies"
                status(step,"Checking…")
            }
            val complete=!film.series || expand(film)
            val filter=VersionFilter(film,matches)
            var last=0
            do {
                currentCoroutineContext().ensureActive()
                val rows=when(api) {
                    is Connect -> api.versions(last,filter)
                    is LocalLibrary -> api.versions(last,filter)
                    else -> error("Unknown library")
                }
                for(row in rows) {
                    last=row.ref.toInt()
                    if(row.episode==film.series && row.match in matches && index.corrected(row) in matches) {
                        index.save(row)
                        version(row)
                    }
                }
            } while(rows.size==200)
            complete
        }
        for(scan in scans) checkSource(scan.label) {
            val found=mutableListOf<Version>()
            scan.read { row ->
                context.ensureActive()
                if(row.episode==film.series && row.match in matches && index.corrected(row) in matches) found.add(row)
            }
            for(row in found.sortedByDescending { it.quality }) { index.save(row); version(row) }
            true
        }
        for(addon in browser.active.filter { it.supports("stream",film.type,video) }) checkSource(addon.name) {
            val rows=AddonTransport().links(addon,film.type,video,"stream")
            for(link in rows) {
                val view=browser.copy(source=link.source,item=AddonItem(film.id,film.type,film.title,null,null,emptyList()),
                    video=AddonVideo(video,episode?.title ?: film.title),streams=rows)
                offer(link.url,WatchOption("${link.source.name} · ${link.name}") { model.watchAddon(link,view) })
            }
            true
        }
        for(profile in profiles.filter { it.enabled }) checkSource(profile.label) {
            val cloud=clouds.api(scope,profile,transport)
            val queue=ArrayDeque<String?>()
            queue.add(null)
            val visited=mutableSetOf<String>()
            var pages=0
            while(queue.isNotEmpty()) {
                val folder=queue.removeFirst()
                var offset=0
                do {
                    currentCoroutineContext().ensureActive()
                    if(++pages>100) return@checkSource false
                    val page=cloud.page(folder,offset)
                    for(item in page.items) {
                        if(item.folder) {
                            if(visited.add(item.id)) queue.add(item.id)
                        } else {
                            val row=CloudSelection(profile,item).version(scope)
                            if(row.episode==film.series && row.match in matches && index.corrected(row) in matches)
                                version(row)
                        }
                    }
                    offset+=CLOUD_PAGE
                } while(page.more)
            }
            true
        }
        tasks.joinAll()
        WatchResult(options.values.toList(),partial)
    }
}
