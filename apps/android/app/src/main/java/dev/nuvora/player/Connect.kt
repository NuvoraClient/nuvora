package dev.nuvora.player

import android.graphics.Bitmap
import android.util.Base64
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

open class ServerError(val status: Int) : IOException()
internal class SearchIndexing : ServerError(503)
internal class UnsupportedClient(val origin: String) : ServerError(409)
internal val clientHeader = "android/${BuildConfig.VERSION_CODE}/${BuildConfig.CONNECT_PROTOCOL}"
class UnsupportedStream : IOException()

internal fun webUri(value: String): URI {
    val uri = URI(value.trim())
    require((uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) && !uri.host.isNullOrBlank())
    require(!uri.rawAuthority.endsWith(':'))
    if (uri.host.all { it.isDigit() || it == '.' }) {
        val parts = uri.host.split('.')
        require(parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it })
    }
    require(uri.rawUserInfo == null && uri.port in -1..65535 && uri.port != 0)
    return uri
}

fun serverOrigin(address: String): String {
    val uri = webUri(address)
    require(uri.rawPath in listOf("", "/") && uri.rawQuery == null && uri.rawFragment == null)
    return "${uri.scheme.lowercase()}://${uri.rawAuthority}"
}

fun playbackUrl(value: String): String = try {
    webUri(value).toASCIIString()
} catch (_: Exception) {
    throw UnsupportedStream()
}

// Avoid generated toString methods for secrets and playable URLs.
class Session(address: String, val token: String, val refresh: String? = null) {
    @Volatile internal var selected=0
    val origin = serverOrigin(address)
    init {
        val format = Regex("[a-f0-9]{64}")
        require(token.matches(format) && (refresh == null || refresh.matches(format)))
    }
}

data class Member(
    val name: String, val theme: String, val managed: Boolean, val canImport: Boolean,
    val defaultTheme: String? = null, val preferredTheme: String? = theme,
    val groupTheme: String? = null, val deviceTheme: String? = null,
    val supportsDeviceTheme: Boolean = false, val deviceLimit: Int? = null,
    val playbackLimit: Int? = null, val accountId: Int = 0,
    val profileId:Int=0,val profileName:String?=null,val canEdit:Boolean=true,val localScope:String="local"
) {
    val storageId get()=if(profileId>0)"profile-$profileId" else if(localScope!="local")localScope else name
}
data class Device(
    val id: Int, val description: String, val current: Boolean, val started: String,
    val activePlaybacks: Int, val lastPlaybackId: Int?, val name: String? = null, val signOutReview: String? = null, val expires: String? = null
)
enum class DeviceAction { STOP, REVOKE }
data class ImportSummary(val processed: Int, val skipped: Int)
data class Title(val id: Int, val title: String, val group: String, val kind: String,
                 val seconds: Double, val favorite: Boolean, val duration: Int? = null,
                 val revision: Int? = null, val guide: List<Programme> = emptyList(),
                 val channelPosition: Int = id, val logo: Bitmap? = null, val watched: Boolean = false,
                 val playlistName: String? = null, val movieId: String? = null) {
    val canResume get() = kind == "vod" || kind == "episode"
    val canRestart get() = canResume && seconds > 0 && revision != null
}
// media is null for a provider category, including the empty (ungrouped) category.
data class HiddenEntry(val id: Int, val media: Int?, val name: String)
data class ChannelLabel(val original: String, val name: String?, val number: Int?, val revision: Int)
data class GuideSettings(val revision: Int, val provider: String, val channel: String?, val minutes: Int,
                         val ids: GuidePage<String>)
data class Page(val items: List<Title>, val next: Int?, val previous: Int? = null, val total:Int?=null, val preceding:Int=0)
data class Shelves(val ongoing: List<Title>, val favorites: List<Title>, val recent: List<Title>,
                   val history: List<Title> = emptyList(), val liveHistory: List<Title> = emptyList()) {
    val featured get() = ongoing.firstOrNull() ?: recent.firstOrNull()
}
data class Filter(val kind: String = "", val query: String = "", val after: Int = 0,
                  val playlist: Int? = null)
data class Position(val seconds: Double, val revision: Int, val watched: Boolean = false)
data class Episode(val id: Int, val playlist: Int, val title: String, val season: Int, val episode: Int,
                   val fraction: Float? = null)
data class Episodes(val playlist: Int, val previous: Episode?, val next: Episode?)
data class EpisodeStep(val id: Int, val playlist: Int, val next: Boolean)
class Stream(val url: String, val position: Position, val playbackId: Int? = null, val episodes: Episodes? = null,
             val connections: Int? = null, val portal: Boolean = false, val recordable: Boolean = false) {
    // The server expires reservations 45 seconds after the last accepted renewal.
    @Volatile internal var authorizedUntil=if(playbackId==null)Long.MAX_VALUE else android.os.SystemClock.elapsedRealtime()+45000L
    internal fun renew(api:Connect) {
        val id=playbackId ?: return
        val before=android.os.SystemClock.elapsedRealtime()
        api.renewPlayback(id)
        authorizedUntil=before+45000L
    }
    internal var formats = StreamFormats(url, null)
    internal var liveHandle: String? = null
    internal var capacityKey: String? = null

    internal fun withFormats(json: JSONObject): Stream {
        json.optJSONObject("formats")?.let { formats = StreamFormats(url, StreamConfig.read(url, it)) }
        capacityKey = json.optString("capacityKey").takeIf { it.isNotBlank() }
        liveHandle = json.optString("liveHandle").takeIf { it.isNotBlank() }
        return this
    }
    internal var catalogPosition:Position?=null
    internal var linkedPlay:CatalogPlay?=null
    internal var managed:String?=null
    internal var addonHints=JSONObject()
    internal var liveAlternatives: List<AddonLink> = emptyList()
    internal var addonLink:AddonLink?=null
    internal var folder: FolderPlayback? = null
    internal var cloud: CloudSelection? = null
    internal var addon: AddonLink? = null
    internal var external: ServerPlayback? = null
}

private fun JSONObject.position() = Position(getDouble("seconds"), getInt("revision"), optBoolean("watched"))
internal fun JSONObject.member() = Member(
    getString("username"), getString("theme"), !isNull("lockedTheme"), getBoolean("canImport"),
    if (isNull("defaultTheme")) null else getString("defaultTheme"),
    if (isNull("preferredTheme")) null else getString("preferredTheme"),
    if (isNull("groupTheme")) null else getString("groupTheme"),
    if (isNull("deviceTheme")) null else getString("deviceTheme"),
    has("deviceTheme"), if (isNull("deviceLimit")) null else getInt("deviceLimit"),
    if (isNull("playbackLimit")) null else getInt("playbackLimit"), optInt("id"), optInt("profileId"),if(isNull("profileName"))null else getString("profileName"),optBoolean("canEdit",true)
)

private class Response(val body: String, private val cookies: List<String>) {
    val json: JSONObject get() = JSONObject(body)
    fun session(origin: String, rotating: Boolean = false): Session {
        fun cookie(name: String) = cookies.singleOrNull { it.startsWith("$name=") }
            ?.substringBefore(';')?.substringAfter('=')
        val token = cookie("nuvora") ?: throw IOException("Missing session")
        val refresh = cookie("nuvora_refresh")
        if (rotating && refresh == null) throw IOException("Missing refresh cookie")
        return Session(origin, token, refresh)
    }
}

class SessionStorageError : IOException()

// Only relative, application-defined API paths enter this transport. Provider traffic
// belongs to Media3 and must never carry an account cookie.
private fun request(
    origin: String, path: String, method: String, payload: JSONObject?, session: Session?,
    installation: String? = null, staySignedIn: Boolean = false, scheduleVersion: Int = 2,
    caption: ((InputStream) -> Unit)? = null, upload: ((OutputStream) -> Unit)? = null
): Response {
    val connection = connectionFor("$origin/api/$path")
    try {
        if (path != "refresh") PickerCalls.register(connection)
        connection.apply {
            instanceFollowRedirects = false
            connectTimeout = 8000
            // The final atomic publish can take longer than the upload on large libraries.
            readTimeout = when {
                path.startsWith("watch-parties") -> 4000
                payload?.has("upload") == true || (path.endsWith("/comparison") && payload?.has("changes") == true) -> 120_000
                path.startsWith("media/") && path.substringBefore("?").endsWith("/playback") -> 35_000
                path.endsWith("/addon") && payload?.optString("resource")=="stream" -> 40_000
                path.endsWith("/streams") || path.endsWith("/episodes") ||
                    path.startsWith("library/versions?") || path.contains("/shows?") -> 40_000
                path.startsWith("connections") && method != "GET" -> 25_000
                else -> 12_000
            }
            useCaches = false
            requestMethod = method
            setRequestProperty("User-Agent", "Nuvora Android/${BuildConfig.VERSION_NAME}")
            setRequestProperty("X-Nuvora-Client", clientHeader)
            setRequestProperty("X-Nuvora-Schedules", scheduleVersion.toString())
            setRequestProperty("X-Nuvora", "1")
            setRequestProperty("Accept", if (caption == null) "application/json" else "application/octet-stream")
            if (installation != null) {
                require(installation.matches(Regex("[a-f0-9]{32}")))
                setRequestProperty("X-Nuvora-Installation", installation)
                if (staySignedIn && path in setOf("login", "pairing/redeem"))
                    setRequestProperty("X-Nuvora-Stay-Signed-In", "1")
            }
            if (session != null) {
                require(session.origin == origin)
                if(session.selected>0)setRequestProperty("X-Nuvora-Profile",session.selected.toString())
                val renewal = if (session.refresh != null && path in listOf("refresh", "logout"))
                    "; nuvora_refresh=${session.refresh}" else ""
                setRequestProperty("Cookie", "nuvora=${session.token}$renewal")
            }
            if (upload != null) {
                doOutput = true
                setChunkedStreamingMode(64 * 1024)
                setRequestProperty("Content-Type", "text/plain")
                // Closing the stream sends a successful chunk terminator. On failure,
                // disconnect in finally without marking a partial upload complete.
                val output = outputStream
                upload(output)
                output.close()
            } else if (method != "GET") {
                // Android can label an empty write as form data, which the JSON API rejects.
                val bytes = (payload ?: JSONObject()).toString().toByteArray()
                doOutput = true
                setFixedLengthStreamingMode(bytes.size)
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(bytes) }
            }
        }
        val status = connection.responseCode
        if (status == 409 && connection.getHeaderField("X-Nuvora-Error") == "CLIENT_UNSUPPORTED")
            throw UnsupportedClient(origin)
        if (status == 503 && connection.getHeaderField("X-Nuvora-Error") == "SEARCH_INDEXING")
            throw SearchIndexing()
        if (status !in 200..299) throw ServerError(status)
        val cookies = connection.headerFields.entries
            .firstOrNull { it.key.equals("Set-Cookie", ignoreCase = true) }?.value.orEmpty()
        if (status == 204) return Response("{}", cookies)
        if (caption != null) {
            connection.inputStream.use(caption)
            return Response("{}", cookies)
        }
        val limit = when {
            path.startsWith("sync/") || path == "playlists" || path.endsWith("/streams") || path.startsWith("guide?") -> 4_194_304
            path == "channel-logos" -> 2_097_152
            else -> 1_048_576
        }
        val buffer = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val bytes = ByteArray(8192)
            while (true) {
                val size = input.read(bytes)
                if (size == -1) break
                if (buffer.size() + size > limit) throw IOException("Oversized API response")
                buffer.write(bytes, 0, size)
            }
        }
        return Response(buffer.toString("UTF-8"), cookies)
    } finally {
        PickerCalls.close(connection)
    }
}

internal fun copyPlaylist(input: InputStream, output: OutputStream, limit: Int = 512 * 1024 * 1024,
                          checkActive: () -> Unit) {
    val buffer = ByteArray(64 * 1024)
    var remaining = limit
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) break
        if (count > remaining) throw ServerError(413)
        remaining -= count
        checkActive()
        output.write(buffer, 0, count)
    }
}

// Only the shared library operations are available in standalone mode.
interface LibrarySource {
    val origin: String?
    fun importGuide(row: Playlist, input: InputStream, report: (Int) -> Unit, checkActive: () -> Unit,
                    keepUnmatched: Boolean = false, automatic:Boolean=false): ImportSummary
    fun programmeArtwork(media: Int, playlist: Int?, show: Programme): String?
    fun guideSettings(playlist: Int, media: Int, query: String = "", after: String? = null): GuideSettings
    fun saveGuideSettings(playlist: Int, media: Int, revision: Int, channel: String?, minutes: Int)
    fun guidePlaylists(): List<LiveList> = playlists().filter { it.enabled && !it.radioOnly }.map { LiveList(it.id,it.name) }
    fun sections(id: Int, kind: String, query: String, offset: Int): GroupChoices = throw UnsupportedOperationException()
    fun chooseGroup(id: Int, revision: Int, kind: String, code: String?, enabled: Boolean): Int = throw UnsupportedOperationException()
    fun shows(id: Int, query: String, offset: Int, provider:String?=null): List<ProviderShow> = emptyList()
    fun playlists(): List<Playlist>
    fun pickerPlaylists(): List<Playlist> = playlists()
    fun reorderPlaylists(expected: List<Int>, order: List<Int>)
    fun changePlaylist(previous: Playlist, name: String?, enabled: Boolean)
    fun publish(target: PlaylistTarget, input: InputStream, report: (Int) -> Unit, checkActive: () -> Unit): Published
    fun me(): Member
    fun setTheme(theme: String?, device: Boolean = false): Member
    fun home(): Shelves
    fun clearLiveHistory()
    fun library(filter: Filter): Page
    fun timeline(request: GuideRequest): Page
    fun channelInfo(request: GuideRequest, media: Int): Title?
    fun channelByNumber(request: GuideRequest, number: Int): Title?
    fun moveChannel(source: Title, target: Title, playlist: Int? = null)
    fun hiddenEntries(before: Int? = null): GuidePage<HiddenEntry>
    fun hideChannel(media: Int, playlist: Int? = null, group: String? = null)
    fun restoreHidden(id: Int)
    fun artwork(ids:List<Int>, playlist:Int?):Map<Int,String> = emptyMap()
    fun channelLogo(media: Int, playlist: Int?): ChannelLogo
    fun saveLogo(media: Int, playlist: Int?, logo: ChannelLogo)
    fun channelLabel(media: Int, playlist: Int?): ChannelLabel
    fun saveChannelLabel(media: Int, playlist: Int?, label: ChannelLabel)
    fun channelGroups(media: Int? = null): List<ChannelGroup>
    fun createChannelGroup(name: String, media: Int?): Int
    fun changeChannelGroup(group: ChannelGroup, name: String?)
    fun setChannelGroup(group: ChannelGroup, media: Int, member: Boolean)
    fun guideGroups(request: GuideRequest, after: String?, query: String = ""): GuidePage<String>
    fun searchChannels(request:GuideRequest, query:String, after:Int):GuidePage<ChannelHit> = GuidePage()
    fun searchGuide(request: GuideRequest, query: String, after: ProgrammeCursor?): GuidePage<ProgrammeHit>
    fun replay(id: Int, request: Replay): Stream
    fun episode(item: Title, playlist: Int?, from: EpisodeStep? = null): Stream
    fun canCapture(id: Int): Boolean
    fun capture(id: Int, recording: String? = null): Stream
    fun liveStream(id: Int, playlist: Int?, resolve: (String, String) -> String): Stream = stream(id, resolve)
    fun stream(id: Int, resolve: (String, String) -> String = { _, _ -> throw PortalUnavailable() }): Stream
    fun favorite(id: Int, enabled: Boolean)
    fun save(id: Int, position: Position): Position
    fun importPlaylist(input: InputStream, report: (Int) -> Unit, checkActive: () -> Unit): ImportSummary
}

class Connect(initial: Session, private val persist: (Session) -> Unit = {}) : LibrarySource {
    override val origin get() = session.origin
    @Volatile var session = initial
        private set

    companion object {
        internal fun updateRules(origin: String) =
            ClientRules.read(request(serverOrigin(origin), "status", "GET", null, null).json)

        private fun authenticate(address: String, path: String, body: JSONObject, installation: String?, staySignedIn: Boolean): Connect {
            val origin = serverOrigin(address)
            val response = request(origin, path, "POST", body, null, installation, staySignedIn)
            return Connect(response.session(origin))
        }

        fun preview(address: String, code: String): String {
            require(code.matches(Regex("[0-9a-fA-F]{12}")))
            val body = JSONObject().put("code", code)
            val name = request(serverOrigin(address), "pairing/preview", "POST", body, null)
                .json.getString("username")
            if (!name.matches(Regex("[a-zA-Z0-9_.-]{3,48}"))) throw IOException("Invalid pairing response")
            return name
        }

        fun pair(address: String, code: String, installation: String? = null, username: String? = null, staySignedIn: Boolean = false): Connect {
            require(code.matches(Regex("[0-9a-fA-F]{12}")))
            val body = JSONObject().put("code", code)
            if (username != null) body.put("username", username)
            return authenticate(address, "pairing/redeem", body, installation, staySignedIn)
        }

        fun login(address: String, username: String, password: String, installation: String? = null, staySignedIn: Boolean = false): Connect =
            authenticate(address, "login", JSONObject().put("username", username).put("password", password), installation, staySignedIn)
    }

    // A concurrent request may have already renewed the same expired access token.
    @Synchronized private fun renew(previous: Session) {
        if (session !== previous) return
        val next = request(previous.origin, "refresh", "POST", null, previous)
            .session(previous.origin, rotating = true)
        next.selected=previous.selected
        try {
            persist(next)
        } catch (_: Exception) {
            runCatching { request(next.origin, "logout", "POST", null, next) }
            throw SessionStorageError()
        }
        session = next
    }

    internal val scheduleVersion get() = when (profile?.optInt("syncVersion") ?: 0) {
        in 9..Int.MAX_VALUE -> 4
        8 -> 3
        else -> 2
    }

    private fun exchange(path: String, method: String = "GET", data: JSONObject? = null, caption: ((InputStream) -> Unit)? = null): Response {
        val current = session
        try {
            return request(current.origin, path, method, data, current, scheduleVersion = scheduleVersion, caption = caption)
        } catch (error: ServerError) {
            if (error.status != 401 || current.refresh == null) throw error
            renew(current)
            return request(current.origin, path, method, data, session, scheduleVersion = scheduleVersion, caption = caption)
        }
    }

    private fun call(path: String, method: String = "GET", data: JSONObject? = null): JSONObject =
        exchange(path, method, data).json

    internal fun party(path: String, body: JSONObject? = null,
                       method: String = if (body == null) "GET" else "POST") =
        call("watch-parties$path", method, body)

    fun issueCode(): String {
        val code = call("pairing", "POST").getString("code")
        if (!code.matches(Regex("[A-Fa-f0-9]{12}"))) throw IOException("Invalid pairing response")
        return code
    }

    fun remaining(code: String): Int =
        call("pairing/status", "POST", JSONObject().put("code", code)).getInt("remaining")

    fun cancelCode(code: String): Boolean =
        call("pairing/cancel", "POST", JSONObject().put("code", code)).getBoolean("cancelled")

    fun devices(): List<Device> {
        val rows = JSONArray(exchange("devices").body)
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            Device(row.getInt("id"), row.getString("device"), row.getBoolean("current"),
                row.getString("started"), row.getInt("activePlaybacks"),
                if (row.isNull("lastPlaybackId")) null else row.getInt("lastPlaybackId"),
                if (row.isNull("name")) null else row.getString("name"),
                if (row.isNull("signOutReview")) null else row.getString("signOutReview")
                    .takeIf { it.matches(Regex("[a-f0-9]{64}")) }, row.optString("expires").takeIf { it.isNotBlank() })
        }
    }

    fun signOutOthers(review: String) {
        call("devices/sign-out-others", "POST", JSONObject().put("review", review))
    }

    fun renameDevice(id: Int, name: String?) {
        call("devices/$id/name", "PUT", JSONObject().put("name", name ?: JSONObject.NULL))
    }

    fun changeDevice(device: Device, action: DeviceAction) {
        val path = "devices/${device.id}"
        when (action) {
            DeviceAction.REVOKE -> {
                require(!device.current)
                call(path, "DELETE")
            }
            DeviceAction.STOP -> {
                require(device.activePlaybacks > 0)
                call("$path/stop-playback", "POST", JSONObject()
                    .put("activePlaybacks", device.activePlaybacks)
                    .put("lastPlaybackId", requireNotNull(device.lastPlaybackId)))
            }
        }
    }

    @Volatile internal var supportsSync=false
    internal fun sync(path:String,body:JSONObject?=null)=call("sync/$path",if(body==null)"GET" else "POST",body)
    @Volatile private var guideArtwork: Boolean? = null
    @Volatile internal var recordingScope: String? = null
        private set
    @Volatile internal var playlistMember: String? = null
        private set
    @Volatile internal var accountScope: String? = null
        private set

    internal var profile:JSONObject?=null
    internal fun directActivity(service:Pair<Int,Int>,body:JSONObject,write:Boolean)=
        call("connections/"+service.first+"/direct-activity",if(write)"PUT" else "POST",body.put("revision",service.second))
    internal fun directLayout(service:Pair<Int,Int>,layout:JSONObject)=call("connections/"+service.first+"/direct-layout","PUT",JSONObject().put("revision",service.second).put("layout",layout))
    internal suspend fun addonCaption(service: Pair<Int,Int>, ticket: String): ExternalSubtitle {
        if ((profile?.optInt("syncVersion") ?: 0) < 6) {
            val data = addonResource(service, "caption", ticket = ticket)
            return ExternalSubtitle.read(android.util.Base64.decode(data.getString("bytes"), android.util.Base64.DEFAULT).inputStream())
        }
        val job = kotlinx.coroutines.currentCoroutineContext()
        lateinit var file: ExternalSubtitle
        exchange("connections/${service.first}/addon", "POST", JSONObject().put("revision", service.second)
            .put("resource", "caption").put("ticket", ticket)) { file = ExternalSubtitle.parse(it, job) }
        return file
    }

    internal fun addonResource(service:Pair<Int,Int>,resource:String,type:String?=null,id:String?=null,
        extra:Map<String,String> = emptyMap(),ticket:String?=null)=call("connections/"+service.first+"/addon","POST",
        JSONObject().put("revision",service.second).put("resource",resource).put("type",type).put("id",id)
            .put("extra",JSONObject(extra)).put("ticket",ticket))
    internal fun hideAddon(service:Pair<Int,Int>,hidden:Set<String>)=call("connections/"+service.first+"/addon-hidden","PUT",
        JSONObject().put("revision",service.second).put("hidden",JSONArray(hidden)))
    internal fun directService(id:Int)=call("connections/$id/direct","POST")
    internal fun reserveDirect(service:Pair<Int,Int>)=call("connections/"+service.first+"/direct-playback","POST",
        JSONObject().put("revision",service.second)).getInt("playbackId")
    internal fun managedStreams(id:Int, type:String,video:String)=
        call("connections/$id/streams","POST",JSONObject().put("type",type).put("video",video))

    internal fun managedPlayback(selection:String,position:Position):Stream {
        val data=call("connections/playback","POST",JSONObject().put("selection",selection))
        val slot=data.getInt("playbackId")
        return try {
            Stream(connectPlayback(origin, data.getString("url"), data.optBoolean("directHttp")),position,slot).also { it.managed=selection; it.addonHints=data.optJSONObject("addonMedia")?:JSONObject() }
        } catch(e:Exception) {
            runCatching { releasePlayback(slot) }
            throw e
        }
    }

    internal fun enrich(film:Film,provider:Int?=null):Film {
        if(!film.id.matches(Regex("tt[0-9]{7,10}")))return film
        val filter=provider?.let { "&provider=$it" }.orEmpty()
        val data=call("metadata/"+film.id+"?type="+film.type+filter).optJSONObject(film.type) ?: return film
        return film.withManagedDetails(data)
    }

    internal fun linkPlex(ticket: String?) = if (ticket == null) call("connections/plex/link", "POST")
        else call("connections/plex/servers", "POST", JSONObject().put("ticket",ticket))

    internal fun services()=call("connections").getJSONArray("items").objectsList()
    internal fun service(id:Int?,operation:String,body:JSONObject?=null) {
        val path=if(id==null)"connections" else "connections/$id"
        when(operation) {
            "remove" -> call("$path?revision="+requireNotNull(body).getInt("revision"),"DELETE")
            "refresh" -> call("$path/refresh","POST")
            "test" -> call("$path/test","POST")
            "enabled" -> call("$path/enabled","PUT",body)
            "save" -> call(path,if(id==null)"POST" else "PUT",body)
            else -> error("Unknown operation")
        }
    }
    internal fun viewers():List<Viewer> {
        val array=exchange("profiles").let { org.json.JSONArray(it.body) }
        return List(array.length()) { i->array.getJSONObject(i).let { Viewer(it.getInt("id").toString(),it.getString("name"),it.getString("avatar"),it.getBoolean("protected")) } }
    }
    internal fun lockViewer(){
        call("profiles/lock","POST")
        profile=null;session.selected=0;accountScope=null;recordingScope=null;playlistMember=null;shelves=null
    }
    internal fun unlockViewer(id:String,pin:String){
        call("profiles/$id/unlock","POST",JSONObject().apply { if(pin.isNotEmpty())put("pin",pin) })
        session.selected=id.toInt()
    }
    // A departing client must never rotate or overwrite a replacement session.
    internal fun reportUnsupported() {
        request(origin, "devices/version", "POST", versionReport(), session)
    }

    internal fun reportVersion(data: JSONObject): String? =
        call("devices/version", "POST", data).let { if(it.isNull("reminder")) null else it.getString("reminder") }

    override fun me(): Member = bind(call("me"))
    internal fun bind(data:JSONObject):Member = data.also { profile=it; guideArtwork = it.optBoolean("guideArtwork"); supportsSync=it.optInt("syncVersion")>=1 }.member().also {
        session.selected=it.profileId
        val selected=!data.has("profileId") || it.profileId>0
        playlistMember = it.storageId.takeIf { selected }
        recordingScope = if(selected)recordingScope(origin, it) else null
        accountScope = if(selected)libraryScope(origin, it) else null
    }
    @Synchronized fun logout() { request(session.origin, "logout", "POST", null, session) }
    override fun setTheme(theme: String?, device: Boolean) = call(
        if (device) "settings/device/appearance" else "settings/appearance",
        "PUT", JSONObject().put("theme", theme ?: JSONObject.NULL)
    ).member()

    override fun importPlaylist(input: InputStream, report: (Int) -> Unit, checkActive: () -> Unit): ImportSummary {
        val json = request(session.origin, "playlist", "POST", null, session) { output ->
            copyPlaylist(input, output, checkActive = checkActive)
        }.json
        return ImportSummary(json.getInt("processed"), json.getInt("skipped"))
    }

    // Scoped to this account session. At most 64 fixed-size images (1.5 MiB).
    private val thumbnails = LruCache<Pair<Int, Int>, Bitmap>(64)

    private fun JSONArray.titles(limit: Int, programmeLimit: Int = 2, playlist: Int? = null): List<Title> {
        require(length() <= limit)
        val images = mutableMapOf<Int, Bitmap>()
        val missing = mutableMapOf<Int, Int>()
        for (index in 0 until length()) {
            val row = getJSONObject(index)
            val revision = row.optInt("logoVersion")
            if (revision <= 0 || row.getString("kind") != "live") continue
            val id = row.getInt("id")
            val image = thumbnails.get(id to revision)
            if (image != null) images[id] = image else missing[id] = revision
        }
        if (missing.isNotEmpty()) {
            try {
                val data = JSONObject().put("ids", JSONArray(missing.keys.toList()))
                if (playlist != null) data.put("playlist", playlist)
                val rows = call("channel-logos", "POST", data).getJSONArray("items")
                require(rows.length() <= missing.size)
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    val id = row.getInt("id")
                    val version = row.getInt("revision")
                    if (missing[id] != version) continue
                    val image = decodeLogo(row.getString("pixels"))
                    images[id] = image
                    thumbnails.put(id to version, image)
                }
            } catch (e: Exception) {
                // Optional artwork must never block browsing or hide an expired session.
                if (e is SessionStorageError || e is ServerError && e.status == 401) throw e
            }
        }
        return List(length()) { index ->
            val row = getJSONObject(index)
            Title(row.getInt("id"), row.getString("title"), row.getString("group"),
                row.getString("kind"), row.getDouble("seconds"), row.getBoolean("favorite"),
                row.optInt("duration").takeIf { it in 1..31536000 },
                row.optInt("revision", -1).takeIf { it >= 0 }, row.optJSONArray("guide")?.let { guide ->
                    require(guide.length() <= programmeLimit)
                    List(guide.length()) { n ->
                        val show = guide.getJSONObject(n)
                        Programme(show.getLong("start"), show.getLong("stop"),
                            show.getString("title"), show.getString("description"), show.optBoolean("hasArtwork"),
                            show.optInt("archiveDays"))
                    }
                }.orEmpty(), row.optInt("channelPosition", row.getInt("id")), images[row.getInt("id")], row.optBoolean("watched"),
                row.optString("playlistName").takeIf { it.isNotBlank() },row.opt("movieId") as? String)
        }
    }

    override fun importGuide(row: Playlist, input: InputStream, report: (Int) -> Unit,
                             checkActive: () -> Unit, keepUnmatched: Boolean, automatic:Boolean): ImportSummary {
        // Older servers strictly reject unknown record fields. Preserve their text imports.
        if (guideArtwork == null) me()
        val includeArt = guideArtwork == true
        val path = "playlists/${row.id}/guide?revision=${row.revision}&keepUnmatched=$keepUnmatched"
        val result = request(origin, path, "PUT", null, session) { output ->
            val writer = output.bufferedWriter()
            val count = readGuide(input, checkActive, report, automatic=automatic) { channel, programme, artwork ->
                val record = programme.json(channel)
                if (includeArt && artwork != null) record.put("artwork", artwork)
                val line = record.toString()
                writer.append(if (line.length <= 8192) line else programme.json(channel).toString()).append('\n')
            }
            checkActive()
            writer.append(JSONObject().put("end", count).toString()).append('\n')
            writer.flush()
        }.json
        return ImportSummary(result.getInt("processed"), result.getInt("skipped"))
    }

    override fun programmeArtwork(media: Int, playlist: Int?, show: Programme): String? {
        return previewArtwork(media,playlist,show,false)
    }

    internal fun previewArtwork(media: Int, playlist: Int?, show: Programme, library:Boolean): String? {
        val scope = playlist?.let { "&playlist=$it" }.orEmpty()
        val lookup = if (library) "&library=1" else ""
        val result = call("guide/artwork?media=$media&start=${show.start}$scope$lookup")
        if (result.isNull("url") || result.getLong("stop") != show.stop || result.getString("title") != show.title) return null
        return connectArtwork(origin, result.getString("url"))?.takeIf { it.length <= 2048 }
    }

    override fun guideSettings(playlist: Int, media: Int, query: String, after: String?): GuideSettings {
        val cursor = after?.let { "&after=${encoded(it)}" }.orEmpty()
        val data = call("playlists/$playlist/guide/$media?q=${encoded(query)}$cursor")
        val ids = data.getJSONArray("ids")
        require(ids.length() <= GUIDE_RESULTS)
        return GuideSettings(data.getInt("revision"), data.getString("provider"),
            if (data.isNull("channel")) null else data.getString("channel"), data.getInt("minutes"),
            GuidePage(List(ids.length()) { ids.getString(it) }, data.getBoolean("more")))
    }

    override fun saveGuideSettings(playlist: Int, media: Int, revision: Int, channel: String?, minutes: Int) {
        call("playlists/$playlist/guide/$media", "PUT", JSONObject().put("revision", revision)
            .put("channel", channel ?: JSONObject.NULL).put("minutes", minutes))
    }

    override fun guidePlaylists(): List<LiveList> {
        val rows = call("guide/playlists").getJSONArray("items")
        return List(rows.length()) { rows.getJSONObject(it).run { LiveList(getInt("id"),getString("name")) } }
    }

    override fun sections(id: Int, kind: String, query: String, offset: Int): GroupChoices {
        val data = call("playlists/$id/groups?kind=$kind&q=${encoded(query)}&offset=$offset")
        val rows = data.getJSONArray("items")
        return GroupChoices(data.getInt("revision"),data.getBoolean("all"),List(rows.length()) {
            rows.getJSONObject(it).run { SourceGroup(getString("code"), getString("name"), getInt("entries"),getBoolean("enabled")) }
        })
    }

    fun moveGroup(id:Int,revision:Int,kind:String,category:String,direction:String) {
        call("playlists/$id/group-order","PUT",JSONObject().put("revision",revision).put("kind",kind).put("category",category).put("direction",direction))
    }
    override fun chooseGroup(id: Int, revision: Int, kind: String, code: String?, enabled: Boolean): Int =
        call("playlists/$id/groups","PUT",JSONObject().put("revision",revision).put("kind",kind)
            .put("code",code).put("enabled",enabled)).getInt("revision")

    internal fun expandManaged(id:Int,ref:String)=call("playlists/$id/shows/"+encoded(ref)+"/episodes","POST").getInt("episodes")
    override fun shows(id: Int, query: String, offset: Int, provider:String?): List<ProviderShow> {
        val match=provider?.takeIf { scopedCatalog }?.let { "&provider="+encoded(it) }.orEmpty()
        val rows = call("playlists/$id/shows?kind=episode&q=${encoded(query)}&offset=$offset$match").getJSONArray("items")
        return List(rows.length()) { rows.getJSONObject(it).run {
            ProviderShow(id,getString("ref"),getString("title"),getString("code"),getString("category"),logoLink(optString("poster")),opt("provider") as? String)
        } }
    }

    override fun playlists() = readPlaylists(false)
    override fun pickerPlaylists() = readPlaylists(catalogFilters)
    private fun readPlaylists(picker:Boolean): List<Playlist> {
        val path=if(profile?.optBoolean("canImport")==false)"profile-playlists" else "playlists"
        val rows = JSONArray(exchange(if(picker)"$path?picker=1" else path).body)
        return List(rows.length()) { index ->
            val item = rows.getJSONObject(index)
            Playlist(item.getInt("id"), item.getString("name"), item.getBoolean("enabled"),
                item.getInt("revision"), item.getString("handle"), if(picker) 0 else item.getInt("entries"),
                radioOnly = item.optBoolean("radioOnly"),parts=item.optInt("parts",15),quick=item.optBoolean("quick"),connectionRef=item.opt("connectionRef") as? String,connection=item.optInt("connection").takeIf { it>0 },connectionKind=item.opt("connectionKind") as? String)
        }
    }

    override fun reorderPlaylists(expected: List<Int>, order: List<Int>) {
        val body = JSONObject().put("expected", JSONArray(expected)).put("order", JSONArray(order))
        val saved = call("playlists/order", "PUT", body).getJSONArray("order")
        require(saved.length() == order.size && order.indices.all { saved.getInt(it) == order[it] })
    }

    override fun changePlaylist(previous: Playlist, name: String?, enabled: Boolean) {
        val body = JSONObject().put("revision", previous.revision)
        if (name == null) call("playlists/${previous.id}", "DELETE", body)
        else call("playlists/${previous.id}", "PUT", body.put("name", name).put("enabled", enabled))
    }

    override fun publish(target: PlaylistTarget, input: InputStream, report: (Int) -> Unit,
                         checkActive: () -> Unit): Published {
        val list = target.previous
        val cache = target.replayCache
        if (list != null && cache != null && !list.quick && list.connection == null &&
            !list.xtream && !list.portal && !target.portal && !target.append && !target.guide &&
            list.parts == 15 && target.parts == 15 && (profile?.optInt("playlistDeltaVersion") ?: 0) >= 1 &&
            cache.usableSpace >= 1024L * 1024 * 1024) {
            val path = "playlists/${list.id}/comparison"
            val query = JSONObject().put("revision", list.revision)
            val blocks = call(path, "POST", query).optJSONArray("blocks")
            if (blocks != null && blocks.length() in 1..4096) {
                val patch = PlaylistDelta(blocks)
                return encryptedReplay(cache, input, checkActive, patch::observe, {
                    patch.finish()?.let { changes ->
                        checkActive()
                        val saved = call(path, "POST", query.put("changes",changes))
                        if (saved.optBoolean("full")) null
                        else Published(saved.getString("handle"), ImportSummary(saved.getInt("processed"),0))
                    }
                }, { replay -> fullUpload(target,replay,checkActive) })
            }
        }
        return fullUpload(target,input,checkActive)
    }

    private fun fullUpload(target: PlaylistTarget, input: InputStream, checkActive: () -> Unit): Published {
        val path = if (target.portal) "portal-uploads" else "playlist-uploads"
        val staged = request(origin, if(target.parts==15) path else "$path?parts=${target.parts}", "POST", null, session) { output ->
            copyPlaylist(input, output, checkActive = checkActive)
        }.json
        checkActive()
        if (target.automatic && staged.getInt("skipped") != 0) throw InvalidPlaylist()
        val body = JSONObject().put("upload", staged.getString("upload"))
        if (target.parts != 15 || target.previous?.parts?.let { it != 15 } == true) body.put("parts",target.parts)
        if (target.append) body.put("append",true)
        val previous = target.previous
        val row = if (previous == null) call("playlists", "POST", body.put("name", target.name))
            else call("playlists/${previous.id}", "PUT", body.put("revision", previous.revision))
        return Published(row.getString("handle"), ImportSummary(staged.getInt("processed"), staged.getInt("skipped")))
    }

    internal var shelves:JSONObject?=null
    override fun home(): Shelves = decodeHome(call("home"))
    internal fun decodeHome(json:JSONObject):Shelves {
        shelves=json
        return Shelves(json.getJSONArray("continueWatching").titles(10),
            json.getJSONArray("favorites").titles(10), json.getJSONArray("recent").titles(10),
            liveHistory = json.optJSONArray("liveHistory")?.titles(10).orEmpty())
    }

    private fun encoded(value: String) = URLEncoder.encode(value, "UTF-8")

    private fun GuideRequest.scope(includeGroup: Boolean = true) = buildString {
        append("favorites=$favorites")
        playlist?.let { append("&playlist=$it") }
        if (includeGroup && customGroup != null) append("&customGroup=$customGroup")
        if (includeGroup && group != null) append("&group=${encoded(group)}")
    }

    override fun hiddenEntries(before: Int?): GuidePage<HiddenEntry> {
        val data = call("guide/hidden" + (before?.let { "?before=$it" } ?: ""))
        val items = data.getJSONArray("items")
        require(items.length() <= GUIDE_RESULTS)
        return GuidePage(List(items.length()) {
            val row = items.getJSONObject(it)
            HiddenEntry(row.getInt("id"), if (row.isNull("media")) null else row.getInt("media"), row.getString("name"))
        }, data.getBoolean("more"))
    }

    override fun hideChannel(media: Int, playlist: Int?, group: String?) {
        val body = JSONObject().put("media", media)
        if (playlist != null) body.put("playlist", playlist)
        if (group != null) body.put("group", group)
        call("guide/hidden", "POST", body)
    }

    override fun restoreHidden(id: Int) {
        call("guide/hidden/$id", "DELETE")
    }

    override fun artwork(ids:List<Int>,playlist:Int?):Map<Int,String> {
        val rows=call("media-artwork","POST",JSONObject().put("ids",JSONArray(ids)).put("playlist",playlist))
            .getJSONArray("items")
        return buildMap {
            for(i in 0 until rows.length()) with(rows.getJSONObject(i)) {
                val id=getInt("id")
                if(id in ids) connectArtwork(origin, getString("url"))?.let { put(id,it) }
            }
        }
    }

    override fun channelLogo(media: Int, playlist: Int?): ChannelLogo {
        val scope = playlist?.let { "?playlist=$it" }.orEmpty()
        val data = call("media/$media/logo$scope")
        return ChannelLogo(data.getInt("revision"),
            if (data.isNull("pixels")) null else decodeLogo(data.getString("pixels")),
            if (data.isNull("provider")) null else connectArtwork(origin, data.getString("provider")))
    }

    override fun saveLogo(media: Int, playlist: Int?, logo: ChannelLogo) {
        val pixels = logo.image?.let { Base64.encodeToString(it.logoPixels(), Base64.NO_WRAP) }
        val data = JSONObject().put("revision", logo.revision).put("pixels", pixels ?: JSONObject.NULL)
        if (playlist != null) data.put("playlist", playlist)
        call("media/$media/logo", "PUT", data)
    }

    override fun channelLabel(media: Int, playlist: Int?): ChannelLabel {
        val scope = playlist?.let { "?playlist=$it" }.orEmpty()
        val data = call("media/$media/channel$scope")
        return ChannelLabel(data.getString("original"), if (data.isNull("name")) null else data.getString("name"),
            if (data.isNull("number")) null else data.getInt("number"), data.getInt("revision"))
    }

    override fun saveChannelLabel(media: Int, playlist: Int?, label: ChannelLabel) {
        val data = JSONObject().put("revision", label.revision).put("name", label.name ?: JSONObject.NULL)
            .put("number", label.number ?: JSONObject.NULL)
        if (playlist != null) data.put("playlist", playlist)
        call("media/$media/channel", "PUT", data)
    }

    override fun channelGroups(media: Int?): List<ChannelGroup> {
        val path = if (media == null) "channel-groups" else "channel-groups?media=$media"
        val rows = call(path).getJSONArray("groups")
        require(rows.length() <= MAX_CHANNEL_GROUPS)
        return List(rows.length()) {
            val row = rows.getJSONObject(it)
            ChannelGroup(row.getInt("id"), row.getString("name"), row.getInt("revision"), row.getBoolean("member"))
        }
    }

    override fun createChannelGroup(name: String, media: Int?): Int {
        val body = JSONObject().put("name", name)
        if (media != null) body.put("media", media)
        return call("channel-groups", "POST", body).getInt("id")
    }

    override fun changeChannelGroup(group: ChannelGroup, name: String?) {
        val body = JSONObject().put("revision", group.revision)
        if (name == null) call("channel-groups/${group.id}", "DELETE", body)
        else call("channel-groups/${group.id}", "PUT", body.put("name", name))
    }

    override fun setChannelGroup(group: ChannelGroup, media: Int, member: Boolean) {
        call("channel-groups/${group.id}/members/$media", "PUT",
            JSONObject().put("revision", group.revision).put("member", member))
    }

    override fun guideGroups(request: GuideRequest, after: String?, query: String): GuidePage<String> {
        val cursor = after?.let { "&afterGroup=${encoded(it)}" }.orEmpty()
        val term = if (query.isBlank()) "" else "&q=${encoded(query)}"
        val json = call("guide/groups?${request.scope(false)}$cursor$term")
        val groups = json.getJSONArray("groups")
        require(groups.length() <= GUIDE_RESULTS)
        return GuidePage(List(groups.length()) { groups.getString(it) }, json.getBoolean("more"))
    }

    override fun searchChannels(request:GuideRequest, query:String, after:Int):GuidePage<ChannelHit> {
        if(!catalogFilters)return GuidePage()
        val json=call("guide/channels?${request.scope()}&q=${encoded(query)}&after=$after")
        val rows=json.getJSONArray("items")
        require(rows.length()<=GUIDE_RESULTS)
        return GuidePage(List(rows.length()) {
            val row=rows.getJSONObject(it)
            ChannelHit(row.getInt("id"),row.getString("channel"))
        },json.getBoolean("more"))
    }

    override fun searchGuide(request: GuideRequest, query: String, after: ProgrammeCursor?): GuidePage<ProgrammeHit> {
        val cursor = after?.let { "&afterStart=${it.start}&afterChannel=${it.channel}" }.orEmpty()
        val json = call("guide/search?${request.scope()}&q=${encoded(query)}$cursor")
        val hits = json.getJSONArray("items")
        require(hits.length() <= GUIDE_RESULTS)
        return GuidePage(List(hits.length()) {
            val row = hits.getJSONObject(it)
            ProgrammeHit(row.getInt("id"), row.getString("channel"), Programme(row.getLong("start"),
                row.getLong("stop"), row.getString("title"), ""))
        }, json.getBoolean("more"))
    }

    override fun moveChannel(source: Title, target: Title, playlist: Int?) {
        fun slot(item: Title) = JSONObject().put("id", item.id).put("position", item.channelPosition)
        val body = JSONObject().put("source", slot(source)).put("target", slot(target))
        if (playlist != null) body.put("playlist", playlist)
        call("guide/order", "PUT", body)
    }

    override fun channelInfo(request: GuideRequest, media: Int): Title? {
        val data = try {
            call("guide/channel?media=$media&start=${request.start}&${request.scope()}")
        } catch (e: ServerError) {
            if (e.status != 404) throw e
            // Older servers only have the paged guide. A hidden anchor may return its neighbour.
            return timeline(request.copy(anchor = media, after = 0, nowNext = true))
                .items.firstOrNull()?.takeIf { it.id == media }
        }
        return data.getJSONArray("items").titles(1, playlist = request.playlist)
            .singleOrNull()?.takeIf { it.id == media }
    }

    override fun channelByNumber(request: GuideRequest, number: Int): Title? {
        require(number in 1..999999)
        val data = call("guide/number?number=$number&${request.scope()}")
        return data.getJSONArray("items").titles(1, playlist = request.playlist).singleOrNull()
    }

    internal val deferredGuideCounts get() = (profile?.optInt("guideCountsVersion") ?: 0) >= 1

    internal fun guideCounts(request: GuideRequest, first: Title): GuideCounts {
        val data = call("guide/counts?anchor=${first.id}&position=${first.channelPosition}&${request.scope()}")
        return GuideCounts(data.getInt("total"), data.getInt("preceding")).also {
            require(it.preceding >= 0 && it.preceding < it.total)
        }
    }

    override fun timeline(request: GuideRequest): Page {
        val cursor = request.anchor?.let { "anchor=$it" } ?: "after=${request.after}"
        val path = "guide?ordered=true&start=${request.start}&$cursor&${request.scope()}"
        val json = if (!request.nowNext && deferredGuideCounts) call(path)
        else if (!request.nowNext) try { call("$path&totals=true") } catch (e:ServerError) {
            if(e.status!=400) throw e
            call(path)
        } else try {
            call("$path&nowNext=true")
        } catch (e: ServerError) {
            // Older servers only understand the three-hour guide window.
            if (e.status != 400) throw e
            call(path)
        }
        val items = json.getJSONArray("items").titles(GUIDE_ROWS, GUIDE_SHOWS, request.playlist)
        val next = if (json.isNull("next")) null else json.getInt("next")
        val previous = if (json.isNull("previous")) null else json.getInt("previous")
        val after = if (request.anchor == null) request.after else items.firstOrNull()?.channelPosition?.minus(1)
        require(items.zipWithNext().all { (a, b) -> a.channelPosition < b.channelPosition })
        require(next == null || next > (after ?: 0) && next == items.lastOrNull()?.channelPosition)
        require(previous == null || previous >= 0 && (after == null || previous < after))
        return Page(items, next, previous,json.optInt("total",-1).takeIf { it>=0 },json.optInt("preceding"))
    }

    internal fun episodes(id:Int,playlist:Int,after:Int):List<Episode> {
        val rows=call("media/$id/episodes?playlist=$playlist&after=$after").getJSONArray("items")
        require(rows.length()<=200)
        return List(rows.length()) { i ->
            val row=rows.getJSONObject(i)
            Episode(row.getInt("id"),row.getInt("playlist"),row.getString("title"),row.getInt("season"),row.getInt("episode"),
                watchFraction(row.optDouble("seconds", 0.0), row.optLong("duration"), row.optBoolean("watched")))
        }
    }

    internal fun sourceTracks(id: Int) = trackLines(call("media/$id/tracks"))

    internal fun versions(after: Int, filter: VersionFilter? = null): List<Version> {
        val word = filter?.let { "&word=${encoded(it.word)}" + (it.playlist?.takeIf { scopedCatalog }?.let { id -> "&playlist=$id" } ?: "") }.orEmpty()
        val ids = filter?.ids?.takeIf { it.isNotEmpty() }?.let { "&providers=${encoded(it.joinToString(","))}" }.orEmpty()
        val kind = if(catalogFilters && filter!=null)"&kind=${filter.kind}" else ""
        return decodeVersions(after,call("library/versions?after=$after$word$ids$kind"))
    }

    internal val catalogMatches get() = (profile?.optInt("catalogVersion") ?: 0) >= 4

    internal fun matchShows(playlist: Int, film: Film, afterRef: String): List<ProviderShow> {
        val request = JSONObject().put("kind", "series").put("title", film.title)
            .put("playlist", playlist).put("afterRef", afterRef)
            .put("providers", JSONArray(listOfNotNull(film.tmdb?.let { "tmdb:$it" })))
        val rows = call("library/matches", "POST", request).getJSONArray("items")
        require(rows.length() <= 200)
        return List(rows.length()) { rows.getJSONObject(it).run {
            ProviderShow(playlist, getString("ref"), getString("title"), getString("code"),
                getString("category"), null, opt("provider") as? String, optBoolean("expanded"), opt("series") as? String)
        } }
    }

    internal fun matchVersions(film: Film, episode: Installment?, playlist: Int?, after: Int,
                               exclude: List<Int>, corrected: List<Int>): List<Version> {
        val providers = film.matches(episode).mapNotNull { MediaMatch.external(it, film.series) }
        val request = JSONObject().put("kind", if (episode == null) "vod" else "episode")
            .put("title", film.title).put("year", film.year).put("providers", JSONArray(providers))
            .put("season", episode?.season).put("episode", episode?.number)
            .put("playlist", playlist).put("after", after)
            .put("exclude", JSONArray(exclude)).put("corrected", JSONArray(corrected))
        return decodeVersions(after,call("library/matches", "POST", request))
    }

    private fun decodeVersions(after: Int, response: JSONObject): List<Version> {
        val rows = response.getJSONArray("items")
        require(rows.length() <= 200)
        var last = after
        return List(rows.length()) { i ->
            val row = rows.getJSONObject(i)
            val id = row.getInt("id")
            require(id > last && row.getString("kind") in setOf("vod","episode"))
            last = id
            playlistVersion(id, row.getString("title"), row.getString("name"), row.getString("kind"),
                row.optString("provider"), row.optInt("season",-1).takeIf { it >= 0 },
                row.optInt("episode",-1).takeIf { it >= 0 }, row.opt("series") as? String).also {
                it.extra.put("category", row.opt("category") as? String)
                it.extra.put("duration", row.optInt("duration"))
                it.extra.put("mode", row.opt("mode") as? String)
                it.extra.put("connectionKind",row.opt("connectionKind") as? String)
                it.extra.put("connection",row.optInt("connection")).put("playlist",row.optInt("playlist"))
            }
        }
    }

    override fun library(filter: Filter): Page {
        require(filter.query.length <= 120 && filter.after >= 0)
        val query = URLEncoder.encode(filter.query, "UTF-8")
        val category = if (filter.kind.isEmpty()) "" else "&kind=" + URLEncoder.encode(filter.kind, "UTF-8")
        val playlist = filter.playlist?.let { "&playlist=$it" }.orEmpty()
        val json = call("library?after=${filter.after}&q=$query$category$playlist")
        val items = json.getJSONArray("items").titles(50, playlist = filter.playlist)

        val next = if (json.isNull("next")) null else json.getInt("next")
        require(next == null || if (filter.kind == "liveHistory")
            next > 0 && (filter.after == 0 || next < filter.after) else next > filter.after)
        return Page(items, next)
    }

    override fun replay(id: Int, request: Replay): Stream {
        val show = request.show
        val json = call("media/$id/replay", "POST", JSONObject().put("playlist", request.playlist)
            .put("start", show.start).put("stop", show.stop).put("title", show.title))
        val playbackId = json.getInt("playbackId")
        try {
            if(json.has("url")) return Stream(connectPlayback(origin, json.getString("url"), json.optBoolean("directHttp")),Position(0.0,0),playbackId)
            return request.timeshift(json.getString("liveUrl"), json.getString("zone"), playbackId)
        } catch (e: Exception) {
            runCatching { releasePlayback(playbackId) }
            throw e
        }
    }

    override fun episode(item: Title, playlist: Int?, from: EpisodeStep?): Stream {
        val data = JSONObject().put("title", item.title)
        if (playlist != null) data.put("playlist", playlist)
        if (from != null) data.put("from", JSONObject().put("id", from.id).put("playlist", from.playlist)
            .put("direction", if (from.next) "next" else "previous"))
        val json = call("media/${item.id}/episode-playback", "POST", data)
        val slot = json.getInt("playbackId")
        try {
            val nav = json.getJSONObject("navigation")
            fun neighbor(key: String) = nav.optJSONObject(key)?.run {
                Episode(getInt("id"), getInt("playlist"), getString("title"), getInt("season"), getInt("episode"))
            }
            return Stream(connectPlayback(origin, json.getString("url"), json.optBoolean("directHttp")), json.position(), slot,
                Episodes(nav.getInt("playlist"), neighbor("previous"), neighbor("next"))).withFormats(json)
        } catch (e: Exception) {
            runCatching { releasePlayback(slot) }
            throw e
        }
    }

    override fun canCapture(id: Int) = call("media/$id/capture").optBoolean("allowed")

    override fun capture(id: Int, recording: String?): Stream {
        val route = if (recording == null) "capture" else "recording-playback"
        val json = call("media/$id/$route", "POST")
        val slot = json.getInt("playbackId")
        try {
            if (recording != null) return Stream(recording, Position(0.0, 0), slot)
            return Stream(connectPlayback(origin, json.getString("url"), json.optBoolean("directHttp")), json.position(), slot,
                connections = json.optInt("connections").takeIf { it > 0 }, recordable = true)
        } catch (e: Exception) {
            runCatching { releasePlayback(slot) }
            throw e
        }
    }

    override fun stream(id: Int, resolve: (String, String) -> String) = liveStream(id, null, resolve)

    override fun liveStream(id: Int, playlist: Int?, resolve: (String, String) -> String): Stream {
        val suffix = if (playlist != null && (profile?.optInt("syncVersion") ?: 0) >= 6) "?playlist=$playlist" else ""
        val json = call("media/$id/playback$suffix", "POST")
        val playbackId = json.getInt("playbackId")
        try {
            val address = if (json.has("portal")) {
                val url = resolve(json.getString("handle"), json.getString("portal"))
                // The provider round trips may outlast the reservation or a remote stop.
                renewPlayback(playbackId)
                url
            } else json.getString("url")
            return Stream(connectPlayback(origin, address, json.optBoolean("directHttp")), json.position(), playbackId,
                connections = json.optInt("connections").takeIf { it in 1..999999 }, portal = json.has("portal"),
                recordable = json.optBoolean("recordable")).withFormats(json)
        } catch (e: Exception) {
            runCatching { releasePlayback(playbackId) }
            throw e
        }
    }

    fun liveStarted(id: Int) { call("playback/$id/started", "POST") }
    override fun clearLiveHistory() { call("live-history", "DELETE") }

    internal fun reserveAddon(view: AddonBrowser, link: AddonLink) = call("addons/playback", "POST",
        JSONObject().put("origin", link.origin)
            .put("addons", JSONArray(view.origins(link)))).getInt("playbackId")

    internal fun reserveFolder() = call("folders/playback", "POST", JSONObject()).getInt("playbackId")

    internal fun reserveServer(origin: String) = call("media-server/playback", "POST",
        JSONObject().put("origin", origin)).getInt("playbackId")

    private val catalogFilters get()=(profile?.optInt("catalogVersion") ?: 0)>=3
    private val scopedCatalog get()=(profile?.optInt("catalogVersion") ?: 0)>=2
    internal val bufferedPause get()=profile?.optBoolean("bufferedPause")==true
    internal fun pauseStream(id:Int,paused:Boolean) {
        call("playback/$id/"+if(paused)"pause" else "resume","POST")
    }

    fun renewPlayback(id: Int) { call("playback/$id", "PUT") }
    fun releasePlayback(id: Int) { call("playback/$id", "DELETE") }

    override fun favorite(id: Int, enabled: Boolean) {
        call("media/$id/favorite", "PUT", JSONObject().put("favorite", enabled))
    }

    override fun save(id: Int, position: Position): Position =
        call("media/$id/progress", "PUT", JSONObject()
            .put("seconds", position.seconds).put("watched", position.watched).put("revision", position.revision)).position()
}
