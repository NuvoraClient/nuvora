package dev.nuvora.player

import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import org.json.JSONObject

internal class MediaDenied : IOException()
internal class MediaUnavailable(reason:String?=null) : IOException(reason)

internal fun mediaOrigin(address: String): String {
    val uri = URI(serverOrigin(address))
    val standard = if (uri.scheme == "https") 443 else 80
    return "${uri.scheme}://${uri.host.lowercase()}" + if (uri.port in listOf(-1, standard)) "" else ":${uri.port}"
}

// Never delegate redirect handling to Android. HLS playlists can point to
// arbitrary hosts, including on subsequent variant, key and segment reads.
internal class ServerTransport(val origin: String, private val headers: Map<String, String>) {
    fun connection(address: String): HttpURLConnection {
        val uri = try { URI(address) } catch (_: Exception) { throw MediaUnavailable() }
        val expected = URI(origin)
        if (uri.scheme !in listOf("http", "https") || uri.scheme != expected.scheme ||
            uri.rawAuthority != expected.rawAuthority || uri.rawUserInfo != null ||
            uri.rawFragment != null || address.length > 16384) throw MediaUnavailable()
        return connectionFor(address).apply {
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 8000
            readTimeout = 15000
            headers.forEach { (key, value) -> setRequestProperty(key, value) }
        }
    }

    fun request(path: String, body: JSONObject? = null, method: String = if (body == null) "GET" else "POST"): String {
        val http = connection(origin + path)
        try {
            PickerCalls.register(http)
            http.requestMethod = method
            http.setRequestProperty("Accept", "application/json")
            if (body != null) {
                val data = body.toString().toByteArray()
                http.setRequestProperty("Content-Type", "application/json")
                http.doOutput = true
                http.setFixedLengthStreamingMode(data.size)
                http.outputStream.use { it.write(data) }
            }
            when (http.responseCode) {
                401, 403, 404 -> throw MediaDenied()
                204 -> return ""
                !in 200..299 -> throw MediaUnavailable()
            }
            return http.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val block = ByteArray(16384)
                while (true) {
                    val n = input.read(block)
                    if (n < 0) break
                    if (out.size() + n > 4 * 1024 * 1024) throw MediaUnavailable()
                    out.write(block, 0, n)
                }
                out.toString("UTF-8")
            }
        } finally { PickerCalls.close(http) }
    }

    fun json(path: String, body: JSONObject? = null) = JSONObject(request(path, body))
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ServerDataSource(private val transport: ServerTransport, private val redirects: AddonMedia? = null) : BaseDataSource(true) {
    private var http: HttpURLConnection? = null
    private var input: InputStream? = null
    private var address: Uri? = null
    private var remaining = -1L
    override fun getUri() = address
    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        try {
            var url = dataSpec.uri.toString()
            var hops = 0
            var connection: HttpURLConnection
            while (true) {
                connection = redirects?.connect(url, hops) ?: transport.connection(url)
                http = connection
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (dataSpec.position > 0 || dataSpec.length >= 0) {
                    val end = if (dataSpec.length >= 0) (dataSpec.position + dataSpec.length - 1).toString() else ""
                    connection.setRequestProperty("Range", "bytes=${dataSpec.position}-$end")
                }
                if (redirects == null || connection.responseCode !in listOf(301, 302, 303, 307, 308)) break
                val location = connection.getHeaderField("Location") ?: throw MediaUnavailable()
                url = URI(url).resolve(location).toASCIIString()
                connection.disconnect()
                hops++
            }
            val status = connection.responseCode
            if (status !in listOf(200, 206) || (dataSpec.position > 0 && status != 206)) throw MediaUnavailable()
            remaining = if (dataSpec.length >= 0) dataSpec.length
                else connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            input = connection.inputStream
            redirects?.accepted(url, connection.contentType)
            address = url.toUri()
            transferStarted(dataSpec)
            return remaining
        } catch (e: Exception) {
            close()
            throw MediaUnavailable()
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val size = if (remaining < 0) length else minOf(length.toLong(), remaining).toInt()
        val n = requireNotNull(input).read(buffer, offset, size)
        if (n < 0 && remaining > 0) throw java.io.EOFException()
        if (n > 0) {
            if (remaining > 0) remaining -= n
            bytesTransferred(n)
        }
        return n
    }

    override fun close() {
        try { input?.close() } finally {
            input = null
            http?.disconnect()
            http = null
            if (address != null) {
                address = null
                transferEnded()
            }
        }
    }
}

// One selected stream only. No account headers, no inherited authentication,
// and adaptive stream children must belong to the initial or a successfully resolved origin.
internal class AddonMedia(private val initial: String,private val headers:Map<String,String> = emptyMap(),private val mimeHint:String?=null) {
    private val hosts = mutableSetOf(initial)

    @Volatile var problem: Int? = null
        private set

    @Synchronized fun connect(url: String, hops: Int): HttpURLConnection {
        val origin = addonOrigin(url)
        if (hops !in 0..4 || origin !in hosts && (hops == 0 || !origin.startsWith("https://"))) {
            problem = R.string.addon_media_redirect
            throw MediaUnavailable()
        }
        return ServerTransport(origin, if(origin==initial)headers else emptyMap()).connection(url)
    }

    @Volatile var manifest: Delivery? = null
        private set

    @Synchronized fun accepted(url: String, contentType: String? = null) {
        val mime = (mimeHint?.takeIf { addonOrigin(url)==initial && manifest==null } ?: contentType)?.substringBefore(';')?.trim()?.lowercase()
        if (mime == "text/html" || mime == "application/xhtml+xml") {
            problem = R.string.addon_media_page
            throw MediaUnavailable()
        }
        problem = null
        if (manifest == null) manifest = when (mime) {
            "application/dash+xml" -> Delivery.DASH
            "application/x-mpegurl", "application/vnd.apple.mpegurl", "audio/mpegurl" -> Delivery.HLS
            else -> Delivery.from(url)?.takeUnless { it == Delivery.TS }
        }
        if (hosts.size < 8) hosts.add(addonOrigin(url))
    }
}
