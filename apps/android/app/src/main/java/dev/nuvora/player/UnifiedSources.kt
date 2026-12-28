package dev.nuvora.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal fun playlistVersion(id: Int, title: String, playlist: String, kind: String, provider: String,
                            season: Int?, number: Int?, series: String? = null): Version {
    val episode = kind == "episode"
    return Version(Origin.PLAYLIST, "playlist", id.toString(), title, playlist, episode,
        MediaMatch.identify(title, episode, provider, season, number),
        JSONObject().put("series", series).put("season", season).put("number", number))
}

// Resolve the current row by its immutable playlist reference. Recheck both
// kind and name before using progress or offering any action on the media ID.
internal fun LibrarySource.resolvePlaylist(version: Version): Title {
    require(version.source == Origin.PLAYLIST)
    val id = version.ref.toInt()
    val kind = if (version.episode) "episode" else "vod"
    val item = library(Filter(kind,after=id-1)).items.first()
    require(item.id == id && item.kind == kind && item.title == version.title)
    return item
}

internal fun CloudSelection.version(scope: String): Version {
    val episode = MediaMatch.episode(file.name)
    return Version(Origin.CLOUD, profile.prefix(scope), profile.positionKey(scope, file), file.name,
        profile.label, episode, MediaMatch.identify(file.name, episode), JSONObject().put("id", file.id)
            .put("parent", file.parent).put("size", file.size))
}

internal fun ServerAccount.identity() = positionDigest(system.name, origin, user, device)
private fun Addon.identity() = positionDigest(origin, id)

internal fun AddonBrowser.version(): Version {
    val item = requireNotNull(item)
    val video = requireNotNull(video)
    val addon = requireNotNull(source)
    val episode = item.type == "series"
    require(episode || item.type == "movie")
    val name = listOfNotNull(item.name, item.year, video.name.takeIf { episode }).joinToString(" ")
    return Version(Origin.ADDON, addon.identity(), positionDigest(item.type, video.id), name, addon.name,
        episode, MediaMatch.identify(name, episode, if (episode) video.id else item.id),
        JSONObject().put("id", item.id).put("type", item.type).put("name", item.name)
            .put("video", video.id).put("label", video.name))
}

internal sealed interface ChoiceOfVersion {
    class Playlist(val item: Title) : ChoiceOfVersion
    class Folder(val view: FolderBrowser) : ChoiceOfVersion
    class Cloud(val view: DebridBrowser) : ChoiceOfVersion
    class Server(val view: ServerBrowser, val video: ServerVideo) : ChoiceOfVersion
    class Addon(val view: AddonBrowser) : ChoiceOfVersion
}

internal class UnifiedSources(private val folders: FolderStore, private val servers: ServerAccounts,
    private val clouds: DebridStore, private val addons: AddonStore) {

    fun reconcile(index: UnifiedStore.Index) {
        val scope = index.scope
        index.retain(Origin.FOLDER, folders.roots(scope).map { it.id }.toSet())
        index.retain(Origin.SERVER, servers.read(scope).map { it.identity() }.toSet())
        index.retain(Origin.CLOUD, clouds.profiles(scope).filter { it.enabled }.map { it.prefix(scope) }.toSet())
        index.retain(Origin.ADDON, addons.read(scope).filter { it.enabled }
            .map { it.addon.identity() }.toSet())
    }

    suspend fun refresh(index: UnifiedStore.Index, api: LibrarySource, report: (Int) -> Unit): Boolean {
        val context = currentCoroutineContext()
        val scope = index.scope
        var complete = true
        var count = 0
        fun update(kind: Origin, owner: String, read: ((Version) -> Unit) -> Unit) {
            context.ensureActive()
            try {
                index.replace(kind, owner) { save ->
                    read { version ->
                        context.ensureActive()
                        save(version)
                        if (++count % 100 == 0) report(count)
                    }
                    context.ensureActive()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is SessionStorageError || e is ServerError && e.status == 401) throw e
                if (e is MediaDenied) index.replace(kind, owner) {}
                complete = false
            }
        }

        update(Origin.PLAYLIST, "playlist") { add ->
            var last = 0
            do {
                val rows = when (api) {
                    is Connect -> api.versions(last)
                    is LocalLibrary -> api.versions(last)
                    else -> error("Unknown library")
                }
                for (row in rows) { add(row); last = row.ref.toInt() }
            } while (rows.size == 200)
        }
        for (scan in scans(scope) { context.ensureActive() }) update(scan.kind,scan.owner,scan.read)
        return complete
    }

    class Scan(val kind:Origin,val owner:String,val label:String,val read:((Version)->Unit)->Unit)

    fun scans(scope:String,checkActive:()->Unit) = sequence {
        for (root in folders.roots(scope)) yield(Scan(Origin.FOLDER, root.id,root.label) { add ->
            folders.videos(scope, root) { file ->
                val episode = MediaMatch.episode(file.name)
                add(Version(Origin.FOLDER, root.id, positionDigest(file.path), file.name, root.label, episode,
                    MediaMatch.identify(file.name, episode), JSONObject().put("size", file.size)))
            }
        })
        for (account in servers.read(scope)) yield(Scan(Origin.SERVER,account.identity(),account.label) { add ->
            val api = account.api
            for (library in api.libraries()) {
                var page = 0
                var previous: String? = null
                do {
                    checkActive()
                    val rows = api.page(library, page++, versions = true)
                    val first = rows.videos.firstOrNull()?.id
                    require(first == null || first != previous)
                    previous = first
                    for (video in rows.videos) {
                        val owner = account.identity()
                        val match = video.match ?: if (video.cuts.size > 1)
                            "provider:" + positionDigest(owner, video.id) else null
                        val label = "${account.system.label} · ${account.label} · ${library.name}"
                        for (cut in video.cuts.ifEmpty { listOf(null) }) {
                            val info = JSONObject().put("library", library.id).put("video", video.id)
                                .put("duration", video.duration / 1000)
                                .put("serverLabel", label).put("videoLine", cut?.tracks?.video)
                                .put("audioLine", cut?.tracks?.audio).put("other", cut?.other)
                                .put("show", video.show).put("season", video.season).put("number", video.number)
                                .put("series", video.series?.let { positionDigest(owner, it) })
                                .put("year", video.year).put("cut", cut?.id).put("size", cut?.size).put("height", cut?.height)
                            val summary = listOfNotNull(label, cut?.height?.takeIf { it > 0 }?.let { "${it}p" },
                                cut?.formats?.takeIf { it.isNotBlank() }).joinToString(" · ")
                            add(Version(Origin.SERVER, owner, positionDigest(video.id, cut?.id.orEmpty()),
                                video.name, summary, video.episode, match, info))
                        }
                    }
                } while (rows.more)
            }
        })
    }

    suspend fun resolve(browser: UnifiedBrowser, version: Version, api: LibrarySource): ChoiceOfVersion {
        val scope = browser.scope
        val member = browser.member
        val data = version.extra
        return when (version.source) {
            Origin.PLAYLIST -> ChoiceOfVersion.Playlist(api.resolvePlaylist(version))
            Origin.FOLDER -> {
                val roots = folders.roots(scope)
                val root = roots.single { it.id == version.owner }
                val item = folders.video(scope, root, version.ref)
                require(item.name == version.title && data.getLong("size") == item.size)
                ChoiceOfVersion.Folder(FolderBrowser(member, scope, roots, root,
                    page = FolderPage(listOf(item), false), file = item))
            }
            Origin.SERVER -> {
                val accounts = servers.read(scope)
                val account = accounts.single { it.identity() == version.owner }
                val libs = account.api.libraries()
                val library = libs.single { it.id == data.getString("library") }
                val video = account.api.current(library, data.getString("video"))
                    .copy(selectedCut = data.opt("cut") as? String)
                require(video.name == version.title && video.episode == version.episode)
                ChoiceOfVersion.Server(ServerBrowser(member, scope, accounts, account, libs, library,
                    rows = ServerPage(listOf(video), false)), video)
            }
            Origin.CLOUD -> {
                val profiles = clouds.profiles(scope)
                val profile = profiles.single { it.enabled && it.prefix(scope) == version.owner }
                val file = CloudItem(data.getString("id"), version.title, false, data.getString("parent"), data.getLong("size"))
                require(profile.positionKey(scope, file) == version.ref)
                ChoiceOfVersion.Cloud(DebridBrowser(member, scope, profiles,
                    sections = listOf(CloudSection(profile, listOf(file))), selection = CloudSelection(profile, file)))
            }
            Origin.ADDON -> {
                val view = AddonBrowser(member, scope, addons.read(scope))
                val from = view.active.single { it.identity() == version.owner }
                val item = AddonItem(data.getString("id"), data.getString("type"), data.getString("name"), null, null, emptyList())
                val transport = AddonTransport()
                val videoId = data.getString("video")
                val links = mutableListOf<AddonLink>()
                for (source in view.active) {
                    currentCoroutineContext().ensureActive()
                    try {
                        if (source.supports("stream", item.type, videoId))
                            links += transport.links(source, item.type, videoId, "stream")
                        if (source.supports("meta", item.type, item.id))
                            links += transport.details(source, item).videos.find { it.id == videoId }?.inline.orEmpty()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { continue }
                }
                require(links.isNotEmpty())
                ChoiceOfVersion.Addon(view.copy(source = from, item = item,
                    video = AddonVideo(videoId, data.getString("label")), streams = links.distinctBy { it.url }))
            }
        }
    }
}
