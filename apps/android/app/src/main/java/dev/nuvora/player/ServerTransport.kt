package dev.nuvora.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

internal class MediaDenied : IOException()
internal class MediaUnavailable : IOException()

internal fun mediaOrigin(address: String): String {
    val uri = URI(serverOrigin(address))
    return "https://${uri.host.lowercase()}" + if (uri.port in listOf(-1, 443)) "" else ":${uri.port}"
}

// Never delegate redirect handling to Android. HLS playlists can point to
// arbitrary hosts, including on subsequent variant, key and segment reads.
internal class ServerTransport(val origin: String, private val headers: Map<String, String>) {
    fun connection(address: String): HttpsURLConnection {
        val uri = try { URI(address) } catch (_: Exception) { throw MediaUnavailable() }
        if (uri.scheme != "https" || uri.rawAuthority != URI(origin).rawAuthority ||
            uri.rawFragment != null || address.length > 16384) throw MediaUnavailable()
        return (URL(address).openConnection() as HttpsURLConnection).apply {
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
        } finally { http.disconnect() }
    }

    fun json(path: String, body: JSONObject? = null) = JSONObject(request(path, body))
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ServerDataSource(private val transport: ServerTransport) : BaseDataSource(true) {
    private var http: HttpsURLConnection? = null
    private var input: InputStream? = null
    private var address: Uri? = null
    private var remaining = -1L
    override fun getUri() = address
    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val connection = transport.connection(dataSpec.uri.toString())
        http = connection
        try {
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (dataSpec.position > 0 || dataSpec.length >= 0) {
                val end = if (dataSpec.length >= 0) (dataSpec.position + dataSpec.length - 1).toString() else ""
                connection.setRequestProperty("Range", "bytes=${dataSpec.position}-$end")
            }
            val status = connection.responseCode
            if (status !in listOf(200, 206) || (dataSpec.position > 0 && status != 206)) throw MediaUnavailable()
            remaining = if (dataSpec.length >= 0) dataSpec.length
                else connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            input = connection.inputStream
            address = dataSpec.uri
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
