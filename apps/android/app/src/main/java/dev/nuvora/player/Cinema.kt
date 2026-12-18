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
    private var fresh=false
    suspend fun update()=lock.withLock {
        if (!fresh) {
            sources.reconcile(index,policy)
            fresh=sources.refresh(index,api) {}
        }
        fresh
    }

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
        fresh=false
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

    // Keep source failures independent. Only resolve a cloud file or reserve a playback slot after selection.
    suspend fun watch(film:Film,episode:Installment?,
        ready:suspend (List<WatchOption>)->Unit={}):WatchResult=supervisorScope {
        val matches=film.matches(episode)
        val video=episode?.id ?: film.id
        val versions=linkedMapOf<String,Version>()
        val options=mutableListOf<WatchOption>()
        var partial=false
        val installed=runCatching { addons.read(scope) }.getOrElse { partial=true; emptyList() }
        val browser=AddonBrowser(member,scope,policy,installed)
        val streams=browser.active.filter { it.supports("stream",film.type,video) }.map { addon ->
            async { AddonTransport().links(addon,film.type,video,"stream") }
        }
        val profiles=runCatching { clouds.profiles(scope) }.getOrElse { partial=true; emptyList() }
        val files=profiles.filter { it.enabled }.map { profile ->
            async {
                val found=mutableListOf<Version>()
                val cloud=clouds.api(scope,profile,transport)
                val queue=ArrayDeque<String?>()
                queue.add(null)
                val visited=mutableSetOf<String>()
                var pages=0
                val complete=runCatching {
                    while(queue.isNotEmpty()) {
                        val folder=queue.removeFirst()
                        var offset=0
                        do {
                            ensureActive()
                            check(++pages<=100)
                            val page=cloud.page(folder,offset)
                            for (item in page.items) {
                                if (item.folder) {
                                    if(visited.add(item.id)) queue.add(item.id)
                                } else {
                                    val version=CloudSelection(profile,item).version(scope)
                                    if (version.episode==film.series && version.match in matches) found.add(version)
                                }
                            }
                            offset+=CLOUD_PAGE
                        } while(page.more)
                    }
                }.isSuccess
                ensureActive()
                found to complete
            }
        }
        try {
            if(film.series && !expand(film)) partial=true
            if(!update()) partial=true
            for(match in matches) {
                val group=positionDigest(film.series.toString(),match)
                var offset=0
                do {
                    val page=index.versions(group,offset,false)
                    for(row in page) versions[row.id]=row
                    offset+=UNIFIED_PAGE
                } while(page.size>UNIFIED_PAGE)
            }
        } catch (_:Exception) { ensureActive(); partial=true }
        val offered=mutableSetOf<String>()
        suspend fun offerVersions() {
            for(row in versions.values.sortedByDescending { it.quality }) if(offered.add(row.id)) {
                options.add(WatchOption("${row.label}\n${row.title}") { model.watchVersion(row) })
            }
            if(options.isNotEmpty()) ready(options.toList())
        }
        offerVersions()
        val seen=mutableSetOf<String>()
        for (request in streams) try {
            val rows=request.await()
            for(link in rows) if(seen.add(link.url)) {
                val view=browser.copy(source=link.source,item=AddonItem(film.id,film.type,film.title,null,null,emptyList()),
                    video=AddonVideo(video,episode?.title ?: film.title),streams=rows)
                options.add(WatchOption("${link.source.name} · ${link.name}") { model.watchAddon(link,view) })
            }
            ready(options.toList())
        } catch (_:Exception) { ensureActive(); partial=true }
        for (file in files) try {
            val (items,complete)=file.await()
            if(!complete) partial=true
            for (item in items) if(index.corrected(item) in matches) versions[item.id]=item
        } catch (_:Exception) { ensureActive(); partial=true }
        offerVersions()
        WatchResult(options,partial)
    }
}
