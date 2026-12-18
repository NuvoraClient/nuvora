package dev.nuvora.player

import android.util.JsonReader
import android.util.JsonToken
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal class AddonFailure(val messageId: Int) : IOException()

internal fun addonOrigin(address: String): String {
    val uri = URI(address)
    require(address.length <= 16384 && uri.scheme == "https" && uri.rawFragment == null &&
        uri.rawUserInfo == null && uri.host != null && !uri.host.endsWith('.') &&
        uri.port in -1..65535 && uri.port != 0 && uri.rawAuthority.length <= 504)
    return mediaOrigin("https://${uri.rawAuthority}")
}

internal fun addonAddress(address: String): String {
    val uri = URI(address)
    require(address.length <= 4096 && uri.rawQuery == null && uri.rawPath.endsWith("/manifest.json"))
    require(uri.normalize() == uri && !Regex("(?i)%2e|%5c|%0[ad]").containsMatchIn(uri.rawPath))
    return addonOrigin(address) + uri.rawPath
}

// Reject excessive nesting and duplicate keys. Android's JSONObject(String)
// alone also accepts comments and trailing data.
internal fun addonJson(text: String): JSONObject = JsonReader(text.reader()).use { reader ->
    var remaining = 60000
    fun value(depth: Int): Any {
        require(depth <= 24 && --remaining >= 0)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                val row = JSONObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(key.length <= 256 && !row.has(key))
                    row.put(key, value(depth + 1))
                }
                reader.endObject()
                row
            }
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                val list = JSONArray()
                while (reader.hasNext()) list.put(value(depth + 1))
                reader.endArray()
                list
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextDouble().also { require(it.isFinite()) }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> throw IOException()
        }
    }
    val result = value(0) as JSONObject
    require(reader.peek() == JsonToken.END_DOCUMENT)
    result
}

private object AddonQuota {
    private val requests = mutableMapOf<String, MutableList<Long>>()
    @Synchronized fun check(origin: String) {
        val now = System.nanoTime()
        requests.values.removeAll { times ->
            times.removeAll { now - it >= TimeUnit.MINUTES.toNanos(1) }
            times.isEmpty()
        }
        val times = requests.getOrPut(origin) { mutableListOf() }
        if (times.size >= 60) throw AddonFailure(R.string.throttled)
        times.add(now)
    }
}

internal class AddonTransport(private val timeout: Int = 5000) {
    suspend fun bytes(address: String, limit: Int = 1024 * 1024): ByteArray {
        val origin = addonOrigin(address)
        AddonQuota.check(origin)
        val http = ServerTransport(origin, emptyMap()).connection(address)
        http.connectTimeout = timeout
        http.readTimeout = timeout
        val started = System.nanoTime()
        try {
            when (http.responseCode) {
                200 -> Unit
                429 -> throw AddonFailure(R.string.throttled)
                in 300..399 -> throw AddonFailure(R.string.addon_redirect)
                else -> throw AddonFailure(R.string.addon_network)
            }
            return http.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val block = ByteArray(8192)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (System.nanoTime() - started > TimeUnit.MILLISECONDS.toNanos(timeout.toLong()))
                        throw SocketTimeoutException()
                    val n = input.read(block)
                    if (n < 0) break
                    require(out.size() + n <= limit)
                    out.write(block, 0, n)
                }
                out.toByteArray()
            }
        } catch (_: SocketTimeoutException) {
            throw AddonFailure(R.string.addon_timeout)
        } catch (e: IOException) {
            throw e as? AddonFailure ?: AddonFailure(R.string.addon_network)
        } finally { http.disconnect() }
    }

    suspend fun json(address: String, limit: Int = 1024 * 1024) =
        addonJson(bytes(address, limit).decodeToString(throwOnInvalidSequence = true))

    suspend fun manifest(url: String): Addon {
        val address = addonAddress(url)
        return Addon(address, json(address, 128 * 1024))
    }
}
