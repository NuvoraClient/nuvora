package dev.nuvora.player

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock

internal fun Film.card() = Card(if (series) VideoKind.SHOW else VideoKind.MOVIE,id,title,year)

internal fun Film.matches(episode: Installment?) = buildSet {
    require(series == (episode != null))
    if (episode == null) add(id) else add("$id:${episode.season}:${episode.number}")
    episode?.tvdb?.let { add("tvdb:$it") }
    tmdb?.let { add(if (episode == null) "tmdb:$it" else "tmdb:$it:${episode.season}:${episode.number}") }
    if (year != null) MediaMatch.identify("$title ($year)",series,season=episode?.season,number=episode?.number)?.let(::add)
}


private fun normalizedSeries(value:String) = java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC)
    .lowercase().replace(Regex("""[^\p{L}\p{N}]+""")," ").trim()

// Prefer an exact series ID. A bare title is usable only within a single unambiguous series.
internal fun LibrarySource.matchingShows(playlist:Int,film:Film,check:()->Unit):List<ProviderShow> {
    val provider=film.tmdb?.let { "tmdb:$it" }
    val rows=mutableListOf<ProviderShow>()
    val query=normalizedSeries(film.title).split(' ').maxByOrNull { it.length }.orEmpty().take(100)
    val exact = this is Connect && catalogMatches
    if(!exact && query.isEmpty())return emptyList()
    val seen = hashSetOf<String>()
    do {
        check()
        val batch = if (this is Connect && exact) matchShows(playlist,film,rows.lastOrNull()?.ref.orEmpty())
            else shows(playlist,query,rows.size,provider)
        require(batch.all { seen.add(it.ref) })
        rows+=batch
        require(rows.size<=10000)
    } while(batch.size == (if (exact) 200 else 50))
    val ids=if(provider==null) emptyList() else rows.filter { it.provider==provider }
    val candidates=rows.filter { it.provider?.startsWith("tmdb:")!=true || provider==null }
    val name=normalizedSeries(film.title)
    val dated=candidates.filter { film.year!=null &&
        MediaMatch.identify(it.title,false)=="name:$name:${film.year}" }
    if(ids.isNotEmpty() || dated.isNotEmpty()) return (ids+dated).distinctBy { it.ref }
    val bare=candidates.filter { normalizedSeries(it.title)==name }
    return if(bare.size==1 && rows.none { MediaMatch.identify(it.title,false)?.startsWith("name:$name:")==true }) bare else emptyList()
}

internal fun Version.inSeries(shows:List<ProviderShow>,episode:Installment?):Boolean {
    if(episode==null || !this.episode || !match.startsWith("single:") ||
        extra.optInt("season",-1)!=episode.season || extra.optInt("number",-1)!=episode.number) return false
    return shows.any { title.startsWith(it.title+" S",true) }
}

internal class VersionFilter(film:Film, matches:Set<String>,val playlist:Int?=null) {
    val kind=if(film.series)"episode" else "vod"
    // A broad candidate query. MediaMatch still verifies the year, IDs and episode coordinates.
    val word=Regex("""[\p{L}\p{N}]+""").findAll(film.title).map { it.value }.maxByOrNull { it.length }
        ?.take(120).orEmpty()
    val ids=matches.filterNot { it.startsWith("name:") }.flatMap { if(it.startsWith("tt")) listOf(it,"imdb:$it") else listOf(it) }
}

internal data class WatchTab(val origin:Origin, val addon:String="", val name:String=origin.display) {
    // Managed labels can change while a lookup is running.
    val key get() = origin.name + ":" + addon
}
internal class WatchStep(var label:String, val tab:WatchTab?=null, val sharedIndex:Boolean=false)
internal class WatchOption(
    val label: String, val source: Origin, val tab: WatchTab = WatchTab(source),
    val details: String = "", val bytes: Long = 0, val tracks: SourceTracks? = null,
    val playable: Boolean = true, val continuation: EpisodeSource? = null,
    val height: Int = 0, val release: String = label, val play: () -> Unit
) {
    fun facts(rules: SourceRules, lines: TrackLines? = tracks?.known): SourceFacts {
        if (!rules.needsTags) return SourceFacts(bytes = bytes, releaseType = SourceFacts.releaseType(release))
        return SourceFacts.read(release, height, bytes, lines?.video.orEmpty(), lines?.audio.orEmpty(), rules.audio.isNotEmpty())
    }
}

internal fun sourceDetails(
    kind: String?, name: String, category: String, seconds: Long,
    height: Int = 0, formats: String = ""
): String = buildList {
    if(kind!=null && kind !in setOf("plex","jellyfin","emby")) {
        if(category.isNotBlank() && !category.equals(name,true)) add(category)
        return@buildList
    }
    val provider = managedProviders.firstOrNull { it.kind == kind }?.label
    if (provider != null && !name.equals(provider, true)) add(provider)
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

private fun Version.details(kind: String, name: String) = sourceDetails(
    kind, name, extra.optString("category"), extra.optLong("duration"),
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
    val preferences=model.sourcePreferences(index.scope)
    val videoIds=java.util.concurrent.ConcurrentHashMap<String,AddonVideoRef>()
    val directory=AddonDirectory(addons,index.scope,api as? Connect)
    val net=CinemaNetwork(index,online,api as? Connect)
    private val scope=index.scope
    private val lock=Mutex()
    private fun playlists() = links.list(api.pickerPlaylists(),emptySet())
        .filter { it.enabled && (it.xtream || it.connectionKind=="xtream") && it.parts.includes("episode") }

    fun shows(query:String, offset:Int,limit:Int)=playlists().flatMap { row ->
        api.shows(row.id,query,offset).take(limit+1)
    }

    private suspend fun expand(row:Playlist,show:ProviderShow): Boolean {
        // The server checks its current episode index before contacting Xtream.
        // A device marker can outlive that index after a managed refresh.
        if(row.connectionKind=="xtream" && api is Connect){
            return runInterruptible { api.expandManaged(row.id,show.ref) } > 0
        }
        val key=positionDigest("episodes",row.handle,show.ref)
        if (index.expanded(key)) return false
        val context=currentCoroutineContext()
        val check={ context.ensureActive() }
        val account=links.account(row).first as Xtream
        account.test()
        check()
        val published=account.episodes(show,check) { input ->
            api.publish(PlaylistTarget(row.name,row,append=true),input,{},check)
        }
        if (published) index.rememberShow(key)
        return published
    }

    suspend fun open(show:ProviderShow)=lock.withLock {
        expand(playlists().single { it.id==show.playlist },show)
    }

    // Older playlist checkpoints predate the catalog. Only use unambiguous title/year matches.
    suspend fun recover(item:Title):ContinueItem? {
        val series=item.kind=="episode"
        item.movieId?.takeIf { !series && it.matches(Regex("tt[0-9]{7,10}")) }?.let {
            val seed=Film(it,item.title,false)
            return recoverPoint(item,CatalogPlay(runCatching { details(seed) }.getOrDefault(seed),null))
        }
        val key=MediaMatch.identify(item.title,series) ?: return null
        if(!key.startsWith("name:")) return null
        val tokens=key.split(':')
        val seed=net.page(series,query=tokens[1].take(100)).films.singleOrNull {
            it.year?.toString()==tokens[2] && MediaMatch.identify("${it.title} (${it.year})",false)==tokens.take(3).joinToString(":")
        } ?: return null
        val film=if(series) details(seed) else seed
        val ep=if(series) film.episodes.singleOrNull { it.season==tokens[3].toInt() && it.number==tokens[4].toInt() }
            ?: return null else null
        return recoverPoint(item,CatalogPlay(film,ep))
    }

    private suspend fun recoverPoint(item:Title,play:CatalogPlay):ContinueItem {
        val point=ContinueItem(play,item.seconds.toLong(),item.id,item.duration?.toLong() ?: 0)
        return withContext(Dispatchers.IO) {
            val existing=index.position(point.play)
            if(existing==null)point.also { index.progress(it) }
            else point.copy(seconds=if(existing.watched)0 else existing.seconds.toLong())
        }
    }

    private fun playlistTracks(row: Version, library: LibrarySource, kind: String, localXtream: Boolean = false): SourceTracks? {
        val id = row.ref.toInt()
        val lookup: (() -> TrackLines)? = when {
            library is Connect && kind in setOf("xtream", "jellyfin", "emby", "plex") ->
                ({ library.sourceTracks(id) })
            library is DirectLibrary && library.xtream != null ->
                ({ library.xtream.tracks(library.local, row) })
            library is LocalLibrary && localXtream -> ({
                val playlist = library.pickerPlaylists().firstOrNull { it.id == row.extra.optInt("playlist") }
                playlist?.let { links.xtream(it.handle)?.tracks(library, row) } ?: TrackLines()
            })
            else -> null
        }
        val known = titleTracks(row.title)
        return if (lookup == null && known.empty) null else SourceTracks(known, lookup)
    }

    private fun Playlist.tab() = WatchTab(Origin.PLAYLIST,
        connection?.let { "connection-$it" } ?: "playlist-$id", name)

    private fun serviceTab(service: org.json.JSONObject, type: String): WatchTab? {
        val kind = service.optString("kind")
        val origin = when (kind) {
            "addon" -> Origin.ADDON
            "xtream", "m3u" -> Origin.PLAYLIST
            "jellyfin", "plex", "emby" -> Origin.SERVER
            "debrid", "alldebrid", "premiumize", "torbox" -> Origin.CLOUD
            "smb", "webdav" -> Origin.FOLDER
            else -> return null
        }
        if (origin == Origin.ADDON && (type in service.strings("addonDisabled") ||
            type in service.strings("addonHidden"))) return null
        if (origin == Origin.PLAYLIST && !service.optInt("parts",15).includes(if (type == "series") "episode" else "vod")) return null
        val prefix = when {
            kind == "addon" -> "server-"
            service.optString("mode") == "direct" -> "direct-"
            else -> "connection-"
        }
        return WatchTab(origin, prefix + service.getInt("id"), service.getString("label"))
    }

    // List enabled assignments without requesting media or opening every provider.
    suspend fun preferenceTabs(): List<WatchTab> = withContext(Dispatchers.IO) {
        val types = listOf("movie", "series")
        val result = mutableListOf<WatchTab>()
        runCatching { links.list(api.pickerPlaylists(),emptySet()) }.getOrDefault(emptyList())
            .filter { it.enabled && it.isPlaylist && (it.parts.includes("vod") || it.parts.includes("episode")) }
            .mapTo(result) { it.tab() }
        if (online) for (entry in addons.read(scope).filter { it.enabled }) {
            val addon = entry.addon
            if (addon.resources.any { r -> r.name == "stream" && types.any { it in r.types && addon.enabled("stream", it) } })
                result.add(WatchTab(Origin.ADDON, addon.identity, addon.name))
        }
        if (api is Connect) for (service in runCatching { api.services() }.getOrDefault(emptyList())) {
            if (service.optBoolean("enabled")) types.firstNotNullOfOrNull { serviceTab(service,it) }?.let(result::add)
        }
        sources.scans(scope) { ensureActive() }.mapTo(result) { WatchTab(it.kind) }
        if (clouds.profiles(scope).any { it.enabled }) result.add(WatchTab(Origin.CLOUD))
        preferences.ordered(result.distinctBy { it.key })
    }

    // Each check publishes independently. A slow cloud account must never hold up a playable link.
    suspend fun watch(film:Film,episode:Installment?,
        order:suspend (List<WatchTab>)->Unit={},
        status:suspend (WatchStep,String)->Unit={_,_->},
        preferred: EpisodeSource? = null,
        matched: suspend (WatchOption) -> Unit = {},
        unmatched: suspend () -> Unit = {},
        automatic: (suspend (WatchOption, Boolean) -> Unit)? = null,
        rules: SourceRules = preferences.rules(model.trackDefaults().audio),
        checks: EpisodeChecks = EpisodeChecks(),
        refresh: Boolean = false,
        ready:suspend (List<WatchOption>)->Unit={}):WatchResult=supervisorScope {
        val matches=film.matches(episode)
        val assignedRequest=async(Dispatchers.IO) {
            if(api is Connect) runCatching { api.services().filter { it.optBoolean("enabled") } } else null
        }
        val playlists=runCatching {
            links.list(api.pickerPlaylists(),emptySet())
        }
        val libraryRows=playlists.getOrDefault(emptyList())
            .filter { it.enabled && it.parts.includes(if(film.series)"episode" else "vod") }
        val byId=libraryRows.associateBy { it.id }
        val xtream=libraryRows.filter { film.series && (it.xtream || it.connectionKind=="xtream") }
        val assigned=assignedRequest.await()
        val key=episode?.id ?: film.id
        if(online && film.id.startsWith("addon:") && key !in videoIds.keys) {
            runCatching { details(film) }
            currentCoroutineContext().ensureActive()
        }
        val ref=videoIds[key]
        val video=ref?.id ?: episode?.id?.removePrefix(film.id)?.let { film.resourceId+it } ?: film.resourceId
        val exclusive=ref?.inline
        val options=linkedMapOf<String,WatchOption>()
        val serial=Mutex()
        var partial=assigned?.isFailure==true || playlists.isFailure
        val tasks=mutableListOf<Job>()
        // Publish one batch per addon. Never hold the option lock during UI work.
        val changed=kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        // The source picker also includes saved matches. Automatic playback must
        // use a fresh result, even if a cached entry won the race to the list.
        val ranking = SourceRanking<WatchOption>(rules)
        var providerOrder = emptyMap<String, Int>()
        val probes = mutableListOf<Job>()
        val metadata = Dispatchers.IO.limitedParallelism(3)
        // Called under serial. Only fetch authorized metadata, never a stream.
        fun consider(option: WatchOption) {
            val provider = providerOrder[option.tab.key] ?: Int.MAX_VALUE
            val facts = option.facts(rules)
            if (!rules.includeRemux && facts.releaseType == "Remux") return
            val lookup = option.tracks?.lookup?.takeIf { rules.waitSeconds > 0 && rules.needsTracks(facts) }
            if (lookup != null && probes.size >= 12 && rules.maxHeight > 0) return
            val check = lookup != null && probes.size < 12
            ranking.update(option,provider,facts,pending=check)
            changed.trySend(Unit)
            if (lookup == null || !check) return
            probes += launch(metadata) {
                val found = try { checks.providers.withPermit { runInterruptible { lookup() } } }
                    catch (_: Exception) { ensureActive(); null }
                val resolved = if (found == null) facts else option.facts(rules,found)
                serial.withLock {
                    ranking.update(option,provider,resolved)
                    changed.trySend(Unit)
                }
            }
        }
        val publisher=launch {
            for(signal in changed) {
                val (rows, candidate) = serial.withLock { options.values.toList() to ranking.best() }
                if (automatic != null && candidate != null) automatic(candidate.first, candidate.second.immediate)
                ready(rows)
            }
        }
        // Continue only after this provider has returned all its pages. Other providers
        // can still be loading. Saved rows alone cannot confirm a fresh playable match.
        class Results(val fresh: Boolean = true) {
            private val candidates = linkedMapOf<String, WatchOption>()
            suspend fun offerBatch(batch:List<Pair<String,WatchOption>>) = serial.withLock {
                currentCoroutineContext().ensureActive()
                val before=options.size
                for ((key, option) in batch) {
                    val existing = options.putIfAbsent(key, option)
                    if (existing != null && existing.source == Origin.PLAYLIST) continue
                    if (fresh && automatic != null && option.playable) consider(option)
                    if (fresh && preferred != null && option.playable && option.continuation == preferred &&
                        rules.mode != SourceRules.ASK && rules.allowed(option.facts(rules)))
                        candidates.putIfAbsent(key, option)
                }
                if(before!=options.size) changed.trySend(Unit)
                Unit
            }
            suspend fun offer(key:String, option:WatchOption) = offerBatch(listOf(key to option))
            suspend fun complete(success: Boolean) {
                val choice = if (success) candidates.values.singleOrNull() else null
                if (choice == null) unmatched() else matched(choice)
            }
        }
        suspend fun Results.version(row:Version) {
            val kind=row.extra.optString("connectionKind")
            val origin=when(kind) {
                "plex","jellyfin","emby"->Origin.SERVER
                "debrid","alldebrid","premiumize","torbox"->Origin.CLOUD
                "smb","webdav"->Origin.FOLDER
                else->row.source
            }
            val tab=if(row.source==Origin.ADDON) WatchTab(row.source,row.owner,row.label)
                else if(kind.isNotBlank())WatchTab(origin,"connection-"+row.extra.optInt("connection"),row.label)
                else if(origin == Origin.PLAYLIST) byId[row.extra.optInt("playlist")]?.tab() ?: WatchTab(origin, row.owner, row.label)
                else WatchTab(origin)
            val localServer = row.source == Origin.SERVER && row.extra.has("serverLabel")
            val details = when {
                localServer -> listOf(sourceDetails(null, "", "", row.extra.optLong("duration")), row.extra.optString("other"))
                    .filter(String::isNotBlank).joinToString(" · ")
                origin == Origin.SERVER || origin == Origin.PLAYLIST -> row.details(kind, row.label)
                else -> ""
            }
            val label = when {
                localServer -> row.extra.getString("serverLabel") + "\n" + row.title
                origin in setOf(Origin.SERVER, Origin.PLAYLIST) && tab.name == row.label -> row.title
                else -> "${origin.display} · ${row.label}\n${row.title}"
            }
            val tracks = when {
                localServer -> {
                    val known=TrackLines(row.extra.optString("videoLine"), row.extra.optString("audioLine"))
                    if(known.complete) SourceTracks(known) else SourceTracks(known) {
                        val account=model.serverAccounts.read(scope).firstOrNull { it.identity()==row.owner }
                        val cut=row.extra.optString("cut")
                        account?.api?.tracks(ServerLibrary(row.extra.getString("library"),""),row.extra.getString("video"),cut)
                            ?: TrackLines()
                    }
                }
                row.source == Origin.PLAYLIST && origin in setOf(Origin.PLAYLIST, Origin.SERVER) ->
                    playlistTracks(row, api, kind, byId[row.extra.optInt("playlist")]?.xtream == true)
                else -> null
            }
            val source=tab.versionSource(episode,row)
            offer(tab.addon+"/"+row.id, WatchOption(label, origin, tab, details, row.extra.optLong("size"), tracks,
                continuation=source, height=row.quality, release=row.title) {
                model.watchVersion(row,CatalogPlay(film,episode,source,video))
            })
        }
        // The indexed lookup covers managed connections and ordinary playlists.
        // Xtream has its own check that also expands the selected series.
        val indexedPreferred = preferred != null &&
            (preferred.provider.startsWith("playlist-") || preferred.provider.startsWith("connection-")) &&
            xtream.none { it.tab().addon == preferred.provider }
        var checkingPreferred = false
        // Reserve capacity for resume even when many other sources are slow.
        val catalogReads = Semaphore(6)
        val ordinary = Semaphore(3)
        val priority = Semaphore(1)
        // Only announce a provider once it can handle this type and publisher video ID.
        fun <T : Any> checkCandidate(label: String, tab: WatchTab?, resolve: suspend () -> T?, fresh: Boolean = true,
                                     owner: String? = tab?.addon, catalog: Boolean = tab == null,
                                     action: suspend Results.(T) -> Boolean) {
            val selected = preferred != null && fresh && if (tab == null) indexedPreferred
                else preferred.origin == tab.origin && preferred.provider == owner
            if (selected) checkingPreferred = true
            val step = WatchStep(label, tab, sharedIndex = fresh && tab == null)
            val queued = System.nanoTime()
            tasks += launch(Dispatchers.IO) {
                val results = Results(fresh)
                var announced = false
                val result = try {
                    val first = automatic != null && fresh && tab != null && providerOrder[tab.key] == 0
                    val workers = when {
                        selected || first -> priority
                        catalog -> catalogReads
                        else -> ordinary
                    }
                    workers.withPermit {
                        ensureActive()
                        if (BuildConfig.DEBUG) {
                            val waitMs = (System.nanoTime() - queued) / 1_000_000
                            android.util.Log.d("Nuvora", "Picker worker wait ${waitMs}ms")
                        }
                        suspend fun runCheck(): String {
                            val source = resolve() ?: return "Done"
                            ensureActive()
                            announced = true
                            status(step, "Checking…")
                            return if (results.action(source)) "Done" else "Incomplete"
                        }
                        // Catalog reads never queue behind a slow provider. Split
                        // checks acquire a permit only for their remote stages.
                        if (catalog) runCheck() else checks.providers.withPermit { runCheck() }
                    }
                } catch (_: java.net.SocketTimeoutException) { "Timed out" }
                catch (e: ServerError) { ensureActive(); if(e.status==504) "Timed out" else "Unavailable" }
                catch (_: Exception) { ensureActive(); "Unavailable" }
                if (result != "Done") serial.withLock { partial = true }
                if (selected) results.complete(result == "Done")
                if (announced || result!="Done" && tab!=null && refresh) status(step, result)
            }
        }

        fun checkSource(label: String, tab: WatchTab? = null, owner: String? = tab?.addon,
                        catalog: Boolean = tab == null, action: suspend Results.() -> Boolean) =
            checkCandidate(label, tab, { Unit }, owner=owner, catalog=catalog) { action() }

        suspend fun Results.offerLinks(addon:Addon,tab:WatchTab,rows:List<AddonLink>) {
            offerBatch(rows.map { link ->
                link.videoId=video
                val source=tab.addonSource(episode,link.name,link)
                val play=CatalogPlay(film,episode,source,video)
                val label=listOfNotNull(link.unsupported?.let { "Unavailable · $it" },link.name,link.detail)
                    .distinct().joinToString("\n")
                positionDigest(tab.addon,link.url) to WatchOption(label,Origin.ADDON,tab,
                    bytes=link.hints.optLong("videoSize"), playable=link.unsupported==null, continuation=source,
                    release=label + link.lang?.let { " " + it.uppercase() }.orEmpty()) {
                    if(link.selection!=null)model.watchManaged(link.selection,play,scope,link=link)
                    else {
                        val view=AddonBrowser(member,scope,listOf(Installation(addon)),source=addon,
                            service=addon.service,item=AddonItem(film.resourceId,film.type,film.title,null,null,emptyList()),
                            video=AddonVideo(video,episode?.title ?: film.title),streams=rows)
                        model.watchAddon(link,view,play)
                    }
                }
            })
        }

        val installed=runCatching { addons.read(scope) }.getOrElse { partial=true; emptyList() }
        val browser=AddonBrowser(member,scope,if (online) installed else emptyList())
        val streaming = browser.active.filter {
            if (exclusive != null) it.identity == ref.owner.identity else it.supports("stream", film.type, video)
        }
        val personal = streaming.map { it.identity }.toSet()
        val profiles=runCatching { clouds.profiles(scope) }.getOrElse { partial=true; emptyList() }
        val context=currentCoroutineContext()
        val scans=runCatching { sources.scans(scope) { context.ensureActive() }.toList() }
            .getOrElse { partial=true; emptyList() }
        val tabs=buildList {
            addAll(libraryRows.filter { it.isPlaylist }.map { it.tab() })
            for (addon in streaming) add(WatchTab(Origin.ADDON, addon.identity, addon.name))
            for (service in assigned?.getOrNull().orEmpty()) {
                val tab = serviceTab(service,film.type) ?: continue
                if (tab.origin == Origin.ADDON && exclusive != null && ref.owner.service?.first != service.getInt("id")) continue
                add(tab)
            }
        }.distinctBy { it.addon }
        val possible = buildList {
            addAll(tabs)
            addAll(scans.map { WatchTab(it.kind) })
            if (profiles.any { it.enabled }) add(WatchTab(Origin.CLOUD))
            if (exclusive != null) add(WatchTab(Origin.ADDON,ref.owner.identity,ref.owner.name))
        }.distinctBy { it.key }
        if (automatic != null) {
            providerOrder = preferences.ordered(possible).withIndex().associate { it.value.key to it.index }
        }
        order(possible)
        // A refresh starts with an empty set. Cached rows can belong to a
        // removed edition or an unavailable source and cannot confirm a match.
        if(!refresh)checkCandidate("Saved matches",null,{ Unit },fresh=false) {
            sources.reconcile(index)
            for(match in matches) {
                var offset=0
                do {
                    currentCoroutineContext().ensureActive()
                    val rows=index.versions(positionDigest(film.series.toString(),match),offset,false)
                    for(row in rows.take(UNIFIED_PAGE)) {
                        // Re-read playlist rows from the authorized index, including current membership.
                        if(row.source==Origin.PLAYLIST) continue
                        // A saved catalog match alone does not make its publisher a stream provider.
                        if (row.source == Origin.ADDON && (exclusive != null || row.owner !in personal)) continue
                        version(row)
                    }
                    offset+=UNIFIED_PAGE
                } while(rows.size>UNIFIED_PAGE)
            }
            true
        }
        val exact = api is Connect && api.catalogMatches
        val corrections by lazy { index.correctedPlaylists(film.series, matches) }
        val excluded = xtream.map { it.id }.take(256)
        suspend fun Results.indexed(playlist:Playlist?=null,shows:List<ProviderShow> = emptyList()) {
            val filter=VersionFilter(film,matches,playlist?.id)
            var last=0
            while (true) {
                currentCoroutineContext().ensureActive()
                val ids = if (exact) corrections.asSequence().filter { it>last }.take(201).toList() else emptyList()
                val rows=when(api) {
                    is Connect -> if (exact) api.matchVersions(film,episode,playlist?.id,last,
                        if (playlist == null) excluded else emptyList(), ids.take(200))
                        else api.versions(last,filter)
                    is LocalLibrary -> api.versions(last,filter)
                    else -> error("Unknown library")
                }
                // Never advance past a correction we have not yet reauthorized.
                val end = if (ids.size > 200) ids[199] else Int.MAX_VALUE
                for(row in rows) {
                    currentCoroutineContext().ensureActive()
                    if (row.ref.toInt() > end) break
                    last=row.ref.toInt()
                    val owner=byId[row.extra.optInt("playlist")] ?: libraryRows.firstOrNull {
                        it.connection!=null && it.connection==row.extra.optInt("connection")
                    }
                    if(playlist!=null && owner!=playlist || playlist==null && owner in xtream)continue
                    val match=index.corrected(row)
                    if(row.episode==film.series && (match in matches || match==row.match && row.inSeries(shows,episode))) {
                        // An expansion re-reads the entire authorized match set.
                        // Do not rewrite already displayed rows in SQLite.
                        if (playlist!=null && serial.withLock { playlist.tab().addon+"/"+row.id in options }) continue
                        index.save(row)
                        version(row)
                    }
                }
                if (rows.size < 200 || rows.last().ref.toInt() >= end) {
                    if (end == Int.MAX_VALUE) break
                    last = end
                }
            }
        }
        // A profile without import rights can still have personal library
        // memberships which are absent from profile-playlists.
        if (!exact || xtream.isEmpty() || libraryRows.size != xtream.size ||
            (api as? Connect)?.profile?.optBoolean("canImport") != true)
            checkSource("Indexed sources") { indexed(); true }
        // Background batches run after autoplay has finished. They can only
        // add choices to the visible picker.
        val manualUpdates=Mutex()
        var published = -1
        suspend fun publishManual() = manualUpdates.withLock {
            val rows = serial.withLock { if (options.size > published) options.values.toList() else null }
            if (rows != null) {
                ready(rows)
                published = rows.size
            }
        }
        for(row in xtream)checkSource(row.name,row.tab(),catalog=true) {
            val context=currentCoroutineContext()
            val lookup=runCatching { api.matchingShows(row.id,film) { context.ensureActive() } }
            context.ensureActive()
            indexed(row,lookup.getOrDefault(emptyList()))
            val shows=lookup.getOrThrow()
            val managed=row.connectionKind=="xtream" && api is Connect
            val candidates=if(managed) shows else shows.filterNot {
                index.expanded(positionDigest("episodes",row.handle,it.ref))
            }
            val localWriter=Mutex()
            val updates=MatchReloads()
            checks.initial(row.tab(),candidates,film,preferred,rules) { show,background ->
                val added = if(managed) expand(row,show) else localWriter.withLock { expand(row,show) }
                currentCoroutineContext().ensureActive()
                updates.after(added) {
                    if(background) {
                        Results(false).indexed(row,shows)
                        publishManual()
                    } else indexed(row,shows)
                }
            }
        }
        for(scan in scans) checkSource("${scan.kind.display} · ${scan.label}",WatchTab(scan.kind),scan.owner) {
            val found=mutableListOf<Version>()
            scan.read { row ->
                context.ensureActive()
                if(row.episode==film.series && row.match in matches && index.corrected(row) in matches) found.add(row)
            }
            for(row in found) { index.save(row); version(row) }
            true
        }
        if(api is Connect) {
            val assigned=assigned?.getOrNull().orEmpty()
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
                                    val details = sourceDetails(service.getString("kind"), tab.name,
                                        library.name, item.duration / 1000, formats = cut?.other.orEmpty())
                                    val tracks = if(cut?.tracks?.complete==true) SourceTracks(cut.tracks)
                                        else SourceTracks(cut?.tracks ?: TrackLines(), lookup = {
                                            account.api.tracks(library,item.id,cut?.id)
                                        })
                                    val key = positionDigest(tab.addon, library.id, item.id, cut?.id.orEmpty())
                                    val source=tab.serverSource(tab.addon,library.id,item.series.orEmpty(),
                                        cut?.height ?: 0,tracks.known)
                                    offer(key, WatchOption(item.name, Origin.SERVER,
                                        tab, details, cut?.size ?: 0, tracks, continuation=source, height=cut?.height ?: 0, release=item.name+" "+details) {
                                        model.watchDirectServer(selection, item.copy(selectedCut = cut?.id), CatalogPlay(film, episode,source,video))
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
                checkSource(origin.display+" · "+tab.name,tab,catalog=true){
                    val shelf=checks.providers.withPermit { model.directShelf(api,member,service,film) }
                    suspend fun Results.readShelf() = model.directVersions(shelf,VersionFilter(film,matches)){row->
                        if(row.episode==film.series && (row.match in matches || row.inSeries(shelf.matchedShows,episode))) {
                            val details = if (origin == Origin.PLAYLIST) row.details(service.getString("kind"), tab.name) else "Direct"
                            val label = if (origin == Origin.PLAYLIST) row.title else "${origin.display} · ${tab.name}\n${row.title}"
                            val tracks = if (origin == Origin.PLAYLIST) playlistTracks(row, shelf, service.getString("kind")) else null
                            val source=tab.versionSource(episode,row)
                            offer(tab.addon+"/"+row.id, WatchOption(label, origin, tab, details, row.extra.optLong("size"), tracks,
                                continuation=source, height=row.quality, release=row.title) {
                                model.watchDirect(shelf,row,CatalogPlay(film,episode,source,video),scope)
                            })
                        }
                    }
                    readShelf()
                    val updates = MatchReloads()
                    checks.initial(tab,shelf.matchedShows,film,preferred,rules) { show,background ->
                        val added = model.expandDirect(shelf,show)
                        currentCoroutineContext().ensureActive()
                        updates.after(added) {
                            if(background) {
                                Results(false).readShelf()
                                publishManual()
                            } else readShelf()
                        }
                    }
                }
            }
            if(exclusive==null)for(service in assigned.filter { it.optBoolean("enabled") && it.optString("kind")=="addon" }){
                val id=service.getInt("id")
                val tab = tabs.find { it.origin == Origin.ADDON && it.addon == "server-$id" } ?: continue
                if (!service.has("addonDisabled") && service.optString("mode") != "direct" && film.id.imdb) {
                    // Older servers only expose the combined stream lookup.
                    checkCandidate("Addon · " + tab.name, tab, {
                        val response = api.managedStreams(id, film.type, video)
                        if (response.has("unavailable")) serial.withLock { partial = true }
                        response.takeIf { it.getJSONArray("items").length() > 0 }
                    }) { response ->
                        for(row in response.getJSONArray("items").objectsList()){
                            val selection=row.getString("selection")
                            val label=row.getString("label")
                            val source=tab.addonSource(episode,label)
                            offer(selection,WatchOption(label,Origin.ADDON,tab,continuation=source){
                                model.watchManaged(selection,CatalogPlay(film,episode,source,video),scope)
                            })
                        }
                        !response.has("unavailable")
                    }
                    continue
                }
                checkCandidate("Addon · " + tab.name, tab, {
                    api.assignedAddon(service, directory.known(id)).takeIf { it.supports("stream", film.type, video) }
                }) { addon ->
                    offerLinks(addon, tab, AddonTransport(20_000).links(addon, film.type, video, "stream"))
                    true
                }
            }
        }
        if(exclusive!=null) {
            val addon=ref.owner
            val inline = Results()
            inline.offerLinks(addon,tabs.firstOrNull { it.addon==addon.identity } ?: WatchTab(Origin.ADDON,addon.identity,addon.name),exclusive)
            if (preferred?.origin == Origin.ADDON && preferred.provider == addon.identity) {
                checkingPreferred = true
                inline.complete(true)
            }
        } else for(addon in streaming) {
            val tab=WatchTab(Origin.ADDON,addon.identity,addon.name)
            checkSource("Addon · "+addon.name,tab) {
                offerLinks(addon,tab,AddonTransport(20_000).links(addon,film.type,video,"stream"))
                true
            }
        }
        for(profile in profiles.filter { it.enabled }) checkSource("Debrid cloud · ${profile.label}",WatchTab(Origin.CLOUD),profile.prefix(scope)) {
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
        if (preferred != null && !checkingPreferred) unmatched()
        tasks.joinAll()
        probes.joinAll()
        changed.close()
        publisher.join()
        published = options.size
        WatchResult(options.values.sortedBy { tabs.indexOf(it.tab).takeIf { n -> n>=0 } ?: Int.MAX_VALUE },partial)
    }
}

// Group simultaneous publications before reading the authorized playlist.
// An expansion committed during a read still needs a subsequent snapshot.
internal class MatchReloads {
    private val revision = java.util.concurrent.atomic.AtomicLong()
    private val lock = Mutex()
    private var loaded = 0L
    suspend fun after(added: Boolean, read: suspend () -> Unit) {
        if (!added) return
        val wanted = revision.incrementAndGet()
        lock.withLock {
            if (wanted <= loaded) return
            delay(25)
            val through = revision.get()
            read()
            loaded = through
        }
    }
}
