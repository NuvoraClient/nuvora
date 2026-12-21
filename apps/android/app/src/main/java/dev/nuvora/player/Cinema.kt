package dev.nuvora.player

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun Film.card() = Card(if (series) VideoKind.SHOW else VideoKind.MOVIE,id,title,year)

internal fun Film.matches(episode: Installment?) = buildSet {
    require(series == (episode != null))
    if (episode == null) add(id) else add("$id:${episode.season}:${episode.number}")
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

internal data class WatchTab(val origin:Origin, val addon:String="", val name:String=origin.display)
internal class WatchStep(var label:String, val tab:WatchTab?=null)
internal class WatchOption(
    val label: String, val source: Origin, val tab: WatchTab = WatchTab(source),
    val details: String = "", val bytes: Long = 0, val tracks: SourceTracks? = null, val play: () -> Unit
)

internal fun sourceDetails(
    kind: String, name: String, mode: String, category: String, seconds: Long,
    height: Int = 0, formats: String = ""
): String = buildList {
    val provider = managedProviders.firstOrNull { it.kind == kind }?.label
    if (provider != null && !name.equals(provider, true)) add(provider)
    when (mode) {
        "api" -> add("Server-managed")
        "direct" -> add("Direct")
        "full" -> add("Full proxy")
    }
    if (height > 0) add("${height}p")
    if (formats.isNotBlank()) add(formats)
    // Provider imports use one second as a placeholder when runtime is unknown.
    if (seconds > 1) {
        val hours = seconds / 3600
        val minutes = seconds / 60 % 60
        add(when {
            hours > 0 && minutes > 0 -> "${hours}h ${minutes}m"
            hours > 0 -> "${hours}h"
            minutes > 0 -> "${minutes}m"
            else -> "${seconds}s"
        })
    }
    if (category.isNotBlank() && !category.equals(name, true)) add(category)
}.joinToString(" · ")

private fun Version.details(kind: String, name: String, mode: String) = sourceDetails(
    kind, name, mode, extra.optString("category"), extra.optLong("duration"),
    if (source == Origin.PLAYLIST) quality else 0
)

internal val Origin.display get()=when(this) {
    Origin.PLAYLIST -> "Playlist"
    Origin.ADDON -> "Addon"
    Origin.SERVER -> "Media server"
    Origin.CLOUD -> "Debrid"
    Origin.FOLDER -> "Media folder"
}
internal data class WatchResult(val choices:List<WatchOption>,val partial:Boolean)

internal class Cinema(
    private val model:LibraryModel, val member:Member, val api:LibrarySource,
    private val links:PlaylistLinks, val index:UnifiedStore.Index, private val sources:UnifiedSources,
    private val online:Boolean, val addons:AddonStore, private val clouds:DebridStore,
    private val transport:DebridTransport
) {
    val net=CinemaNetwork(index,online,api as? Connect)
    private val scope=index.scope
    private val lock=Mutex()
    private fun playlists() = links.list(api.playlists(),emptySet())
        .filter { it.enabled && (it.xtream || it.connectionKind=="xtream") && it.parts.includes("episode") }

    fun shows(query:String, offset:Int,limit:Int)=playlists().flatMap { row ->
        api.shows(row.id,query,offset).take(limit+1)
    }

    private suspend fun expand(row:Playlist,show:ProviderShow) {
        val key=positionDigest("episodes",row.handle,show.ref)
        if (index.expanded(key)) return
        val context=currentCoroutineContext()
        val check={ context.ensureActive() }
        if(row.connectionKind=="xtream" && api is Connect){
            if(api.expandManaged(row.id,show.ref)>0)index.rememberShow(key)
            return
        }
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

    // Older playlist checkpoints predate the catalog. Only use unambiguous title/year matches.
    suspend fun recover(item:Title):ContinueItem? {
        val series=item.kind=="episode"
        val key=MediaMatch.identify(item.title,series) ?: return null
        if(!key.startsWith("name:")) return null
        val tokens=key.split(':')
        val seed=net.page(series,query=tokens[1].take(100)).films.singleOrNull {
            it.year?.toString()==tokens[2] && MediaMatch.identify("${it.title} (${it.year})",false)==tokens.take(3).joinToString(":")
        } ?: return null
        val film=if(series) net.details(seed) else seed
        val ep=if(series) film.episodes.singleOrNull { it.season==tokens[3].toInt() && it.number==tokens[4].toInt() }
            ?: return null else null
        val point=ContinueItem(CatalogPlay(film,ep),item.seconds.toLong(),item.id,item.duration?.toLong() ?: 0)
        withContext(Dispatchers.IO) { index.progress(point) }
        return point
    }

    private fun playlistTracks(row: Version, library: LibrarySource, kind: String): SourceTracks? {
        val id = row.ref.toInt()
        val lookup: (() -> TrackLines)? = when {
            library is Connect && kind in setOf("xtream", "jellyfin", "emby", "plex") ->
                ({ library.sourceTracks(id) })
            library is DirectLibrary && library.xtream != null ->
                ({ library.xtream.tracks(library.local, row) })
            library is LocalLibrary -> ({
                val playlist = library.playlists().firstOrNull { it.id == row.extra.optInt("playlist") }
                playlist?.let { links.xtream(it.handle)?.tracks(library, row) } ?: TrackLines()
            })
            else -> null
        }
        return lookup?.let { SourceTracks(lookup = it) }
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
            val kind=row.extra.optString("connectionKind")
            val origin=when(kind) {
                "plex","jellyfin","emby"->Origin.SERVER
                "debrid","alldebrid","premiumize","torbox"->Origin.CLOUD
                "smb","webdav"->Origin.FOLDER
                else->row.source
            }
            val tab=if(row.source==Origin.ADDON) WatchTab(row.source,row.owner,row.label)
                else if(kind.isNotBlank())WatchTab(origin,"connection-"+row.extra.optInt("connection"),row.label)
                else if(origin == Origin.PLAYLIST) WatchTab(origin, row.owner, row.label)
                else WatchTab(origin)
            val localServer = row.source == Origin.SERVER && row.extra.has("serverLabel")
            val details = when {
                localServer -> listOf(row.details(kind, row.label, ""), row.extra.optString("other"))
                    .filter(String::isNotBlank).joinToString(" · ")
                origin == Origin.SERVER || origin == Origin.PLAYLIST -> row.details(kind, row.label, row.extra.optString("mode"))
                else -> ""
            }
            val label = when {
                localServer -> row.extra.getString("serverLabel") + "\n" + row.title
                origin in setOf(Origin.SERVER, Origin.PLAYLIST) && tab.name == row.label -> row.title
                else -> "${origin.display} · ${row.label}\n${row.title}"
            }
            val tracks = when {
                localServer -> SourceTracks(TrackLines(row.extra.optString("videoLine"), row.extra.optString("audioLine")))
                row.source == Origin.PLAYLIST && origin in setOf(Origin.PLAYLIST, Origin.SERVER) ->
                    playlistTracks(row, api, kind)
                else -> null
            }
            offer(row.id, WatchOption(label, origin, tab, details, row.extra.optLong("size"), tracks) {
                model.watchVersion(row,CatalogPlay(film,episode))
            })
        }
        suspend fun checkSource(label:String, tab:WatchTab?=null, action:suspend (WatchStep)->Boolean) {
            val step=WatchStep(label,tab)
            status(step,"Checking…")
            tasks+=launch(Dispatchers.IO) {
                val complete=try { action(step) } catch(e:Exception) { ensureActive(); false }
                if(!complete) serial.withLock { partial=true }
                status(step,if(complete) "Done" else "Incomplete")
            }
        }

        val installed=runCatching { addons.read(scope) }.getOrElse { partial=true; emptyList() }
        val browser=AddonBrowser(member,scope,if (online) installed else emptyList())
        val profiles=runCatching { clouds.profiles(scope) }.getOrElse { partial=true; emptyList() }
        val context=currentCoroutineContext()
        val scans=runCatching { sources.scans(scope) { context.ensureActive() }.toList() }
            .getOrElse { partial=true; emptyList() }
        checkSource("Saved matches") {
            sources.reconcile(index)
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
                            row.extra.put("category", item.group).put("duration", item.duration)
                        }
                        version(row)
                    }
                    offset+=UNIFIED_PAGE
                } while(rows.size>UNIFIED_PAGE)
            }
            true
        }
        // A single index covers playlists, media servers, downloads and shares.
        // Only a matching version can identify the tab it belongs to.
        checkSource("Indexed sources") {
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
        for(scan in scans) checkSource("${scan.kind.display} · ${scan.label}",WatchTab(scan.kind)) {
            val found=mutableListOf<Version>()
            scan.read { row ->
                context.ensureActive()
                if(row.episode==film.series && row.match in matches && index.corrected(row) in matches) found.add(row)
            }
            for(row in found.sortedByDescending { it.quality }) { index.save(row); version(row) }
            true
        }
        if(api is Connect) {
            val assigned=runCatching { api.services() }.getOrElse { partial=true; emptyList() }
            for(service in assigned.filter {it.optBoolean("enabled") && it.optString("mode")=="direct" && it.optString("kind") in setOf("plex","jellyfin","emby")}){
                val tab=WatchTab(Origin.SERVER,"direct-"+service.getInt("id"),service.getString("label"))
                checkSource("Media server · "+tab.name,tab){
                    val account=api.directAccount(service)
                    val libraries=account.api.libraries()
                    var pages=0
                    for(library in libraries){
                        var page=0
                        do {
                            currentCoroutineContext().ensureActive()
                            if(++pages>100)return@checkSource false
                            val batch=account.api.page(library,page++,true)
                            for(item in batch.videos)if(item.episode==film.series && item.match in matches){
                                val selection=ServerBrowser(member,scope,account=account,libraries=libraries,library=library,page=page-1,rows=batch)
                                for (cut in item.cuts.ifEmpty { listOf(null) }) {
                                    val details = sourceDetails(service.getString("kind"), tab.name, "direct",
                                        library.name, item.duration / 1000, formats = cut?.other.orEmpty())
                                    val tracks = SourceTracks(cut?.tracks ?: TrackLines(), lookup = {
                                        val current = account.api.current(library, item.id)
                                        current.cuts.firstOrNull { cut == null || it.id == cut.id }?.tracks ?: TrackLines()
                                    })
                                    val key = tab.addon + "/" + item.id + "/" + cut?.id.orEmpty()
                                    offer(key, WatchOption(item.name, Origin.SERVER,
                                        tab, details, cut?.size ?: 0, tracks) {
                                        model.watchDirectServer(selection, item.copy(selectedCut = cut?.id), CatalogPlay(film, episode))
                                    })
                                }
                            }
                        }while(batch.more)
                    }
                    true
                }
            }
            for(service in assigned.filter { it.optBoolean("enabled") && it.optString("mode")=="direct" && it.optString("kind") in directCatalogKinds }){
                val origin=if(service.optString("kind") in setOf("m3u","xtream"))Origin.PLAYLIST else Origin.CLOUD
                if(origin==Origin.PLAYLIST && !service.optInt("parts",15).includes(if(film.series)"episode" else "vod"))continue
                val tab=WatchTab(origin,"direct-"+service.getInt("id"),service.getString("label"))
                checkSource(origin.display+" · "+tab.name,tab.takeUnless { origin == Origin.PLAYLIST }){
                    model.directVersions(api,member,service,film,VersionFilter(film,matches)){shelf,row->
                        if(row.episode==film.series && row.match in matches) {
                            val details = if (origin == Origin.PLAYLIST) row.details(service.getString("kind"), tab.name, "direct") else "Direct"
                            val label = if (origin == Origin.PLAYLIST) row.title else "${origin.display} · ${tab.name}\n${row.title}"
                            val tracks = if (origin == Origin.PLAYLIST) playlistTracks(row, shelf, service.getString("kind")) else null
                            offer(tab.addon+"/"+row.id, WatchOption(label, origin, tab, details, tracks = tracks) {
                                model.watchDirect(shelf,row,CatalogPlay(film,episode),scope)
                            })
                        }
                    }
                    true
                }
            }
            for(service in assigned.filter { it.optBoolean("enabled") && it.optString("kind")=="addon" }){
                val id=service.getInt("id")
                val tab=WatchTab(Origin.ADDON,"server-$id",service.getString("label"))
                checkSource("Addon · "+tab.name,tab){ step ->
                    if(service.optString("mode")=="direct"){
                        val route=api.directService(id)
                        val manifest=route.getString("url")
                        val addon=AddonTransport().manifest(manifest)
                        val rows=AddonTransport().links(addon,film.type,video,"stream")
                        val view=browser.copy(rows=listOf(Installation(addon)),source=addon,
                            service=id to route.getInt("revision"),item=AddonItem(film.id,film.type,film.title,null,null,emptyList()),
                            video=AddonVideo(video,episode?.title ?: film.title),streams=rows)
                        for(link in rows)offer(positionDigest(tab.addon,link.url),
                            WatchOption(listOfNotNull(link.name,link.detail).joinToString("\n"),Origin.ADDON,tab){
                                model.watchAddon(link,view,CatalogPlay(film,episode))
                            })
                        return@checkSource true
                    }
                    val response=api.managedStreams(id,film.type,video)
                    if(response.optString("unavailable")=="ip_blocked"){
                        step.label="Addon · "+tab.name+" · Provider blocked this IP address"
                        return@checkSource false
                    }
                    for(row in response.getJSONArray("items").objectsList()){
                        val selection=row.getString("selection")
                        offer(selection,WatchOption(row.getString("label"),Origin.ADDON,tab){
                            model.watchManaged(selection,CatalogPlay(film,episode),scope)
                        })
                    }
                    true
                }
            }
        }
        for(addon in browser.active.filter { it.supports("stream",film.type,video) }) {
            val tab=WatchTab(Origin.ADDON,positionDigest(addon.origin,addon.id),addon.name)
            checkSource("Addon · ${addon.name}",tab) {
                val rows=AddonTransport().links(addon,film.type,video,"stream")
                for(link in rows) {
                    val view=browser.copy(source=link.source,item=AddonItem(film.id,film.type,film.title,null,null,emptyList()),
                        video=AddonVideo(video,episode?.title ?: film.title),streams=rows)
                    val label=listOfNotNull(link.name,link.detail).joinToString("\n")
                    offer(positionDigest(tab.addon,link.url),WatchOption(label,Origin.ADDON,tab) {
                        model.watchAddon(link,view,CatalogPlay(film,episode))
                    })
                }
                true
            }
        }
        for(profile in profiles.filter { it.enabled }) checkSource("Debrid cloud · ${profile.label}",WatchTab(Origin.CLOUD)) {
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
