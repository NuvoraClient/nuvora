package dev.nuvora.player

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import javax.crypto.SecretKey
import java.net.HttpURLConnection

internal fun libraryScope(origin: String?, member: Member): String {
    if (origin == null) return member.localScope
    return MessageDigest.getInstance("SHA-256").digest("$origin\u0000${member.storageId}".toByteArray())
        .joinToString("") { "%02x".format(it) }
}

data class Playlist(val id: Int, val name: String, val enabled: Boolean, val revision: Int,
                    val handle: String, val entries: Int, val linked: Boolean = false, val xtream: Boolean = false,
                    val portal: Boolean = false, val refresh: RefreshStatus = RefreshStatus(),
                    val guideRefresh: RefreshStatus? = null, val radioOnly: Boolean = false, val parts: Int = 15, val quick: Boolean = false,val connectionRef:String?=null,val connection:Int?=null,val connectionKind:String?=null) {
    // Connected libraries share playlist storage, but have their own settings.
    internal val isPlaylist get() = connection == null && connectionKind == null ||
        managedProviders.any { it.kind == connectionKind && it.live }
    val remotePlaylist get() = linked && !xtream && !portal
}
data class PlaylistTarget(val name: String, val previous: Playlist? = null, val guide: Boolean = false,
                          val portal: Boolean = false, val keepUnmatched: Boolean = false, val automatic: Boolean = false,
                          val parts: Int = previous?.parts ?: 15, val append: Boolean = false,
                          val replayCache: java.io.File? = null)
data class Published(val handle: String, val result: ImportSummary)

internal const val MAX_ORDER_SIZE = 10_000
internal val playlistName = Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N} ._'()-]{0,47}""")

// A new handle on each publication prevents another device's refresh from
// silently reusing this device's old URL. Never return the link in screen state.
internal class PlaylistLinks(context: Context, origin: String?, member: String,
                             private val key: () -> SecretKey) {
    private val scope = if (origin == null) member.takeIf { it.offlineScope() } ?: "local" else "$origin\n$member"
    private val digest = MessageDigest.getInstance("SHA-256").digest(scope.toByteArray())
    private val prefs = context.getSharedPreferences(
        "playlist-" + Base64.encodeToString(digest, Base64.NO_WRAP or Base64.URL_SAFE), Context.MODE_PRIVATE)

    // Snapshot candidates before reading the library so a concurrent worker's
    // newly rotated URL is never deleted based on an older playlist page.
    fun snapshot() = prefs.all.keys.toSet()

    fun list(rows: List<Playlist>, candidates: Set<String> = snapshot()): List<Playlist> {
        val stale = candidates - rows.map { it.handle }.toSet()
        if (stale.isNotEmpty()) prefs.edit { stale.forEach { remove(it) } }
        return rows.map {
            val value = prefs.getString(it.handle, null)
            it.copy(linked = value != null, xtream = value?.startsWith("xc:") == true,
                portal = value?.startsWith("mag:") == true)
        }
    }

    private fun binding(handle: String) = digest + handle.toByteArray()

    @Suppress("UseKtx") // An unsuccessful commit must be reported.
    fun save(handle: String, value: String, xtream: Boolean = false, portal: Boolean = false) {
        val prefix = when {
            portal -> "mag:"
            xtream -> "xc:"
            else -> ""
        }
        val encrypted = Envelope.encrypt(key(), value.toByteArray(), binding(prefix + handle))
        check(prefs.edit().putString(handle, prefix + Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit())
    }

    fun forget(handle: String) = prefs.edit { remove(handle) }

    fun account(row: Playlist, fresh: Boolean = false): Pair<CatalogAccount, Choice> =
        if (row.portal) Portal.restore(read(row.handle), fresh) else Xtream.restore(read(row.handle))

    fun xtream(handle: String): Xtream? =
        if (prefs.getString(handle, null)?.startsWith("xc:") == true) Xtream.restore(read(handle)).first else null

    fun resolve(handle: String, reference: String): String {
        if (prefs.getString(handle, null)?.startsWith("mag:") != true) throw PortalUnavailable()
        val (portal, category) = Portal.restore(read(handle))
        return portal.resolve(reference, category)
    }

    fun read(handle: String): String {
        val value = requireNotNull(prefs.getString(handle, null))
        val prefix = when {
            value.startsWith("mag:") -> "mag:"
            value.startsWith("xc:") -> "xc:"
            else -> ""
        }
        val bytes = Base64.decode(value.removePrefix(prefix), Base64.NO_WRAP)
        return String(Envelope.decrypt(key(), bytes, binding(prefix + handle)), Charsets.UTF_8)
    }
}

internal fun playlistUrl(value: String): String {
    val url = playbackUrl(value)
    require(url.length <= 8192 && URI(url).rawFragment == null)
    return url
}

// Provider requests are independent of Connect and never carry a Nuvora cookie.
internal fun <T> downloadPlaylist(value: String, use: (InputStream) -> T): T =
    providerRequest(value, {}, use)

internal fun <T> providerRequest(value: String, configure: HttpURLConnection.() -> Unit,
                                use: (InputStream) -> T): T =
    providerRead(value, configure, 512L * MIB, use)

// A live transport stream is read incrementally. Its storage and time bounds
// are enforced by the recorder instead of the playlist import size limit.
internal fun <T> providerRead(value: String, configure: HttpURLConnection.() -> Unit,
                              limit: Long, use: (InputStream) -> T): T {
    return readResource(playlistUrl(value), configure, limit, use)
}

internal fun <T> readResource(value: String, configure: HttpURLConnection.() -> Unit,
                             limit: Long, use: (InputStream) -> T): T {
    val connection = connectionFor(value)
    try {
        PickerCalls.register(connection)
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 8000
        connection.readTimeout = 12000
        connection.useCaches = false
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.configure()
        if (connection.responseCode == 401 || connection.responseCode == 403) throw ProviderDenied()
        if (connection.responseCode != 200) throw IOException("Playlist unavailable")
        val expected = connection.contentLengthLong
        if (expected > limit) throw PlaylistTooLarge()
        val checked = object : FilterInputStream(connection.inputStream) {
            private var received = 0L
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                val count = super.read(bytes, offset, length)
                if (count > 0) received += count
                if (received > limit) throw PlaylistTooLarge()
                if (count == -1 && expected >= 0 && received != expected) throw IOException("Incomplete playlist")
                return count
            }
        }
        return checked.use(use)
    } finally {
        PickerCalls.close(connection)
    }
}

internal fun InputStream.readNBytesCompat(max: Int): ByteArray {
    val bytes=ByteArray(max)
    var used=0
    while(used<max) {
        val n=read(bytes,used,max-used)
        if(n<=0) break
        used+=n
        if ((used-n until used).any { bytes[it]==10.toByte() }) break
    }
    return bytes.copyOf(used)
}

internal fun guideFromHeader(header:String):String? {
    val value=Regex("""(?i)(?:^|\s)(?:url-tvg|x-tvg-url|tvg-url)\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s]+))""")
        .find(header)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() } ?: return null
    // A guide discovered in a file has no confirmation step.
    return value.split(',').firstNotNullOfOrNull { link ->
        link.trim().takeIf { it.startsWith("https://", true) }?.let { runCatching { playlistUrl(it) }.getOrNull() }
    }
}
