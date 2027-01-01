package dev.nuvora.player

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal class AddonFailure(val messageId: Int) : IOException()

internal fun addonOrigin(address: String) = providerOrigin(address)

internal fun addonAddress(address: String): String {
    if(address.startsWith("stremio://",true))return addonAddress("https://"+address.substringAfter("://"))
    val uri = URI(address)
    require(address.length <= 4096 && uri.rawQuery == null && uri.rawPath.endsWith("/manifest.json"))
    require(uri.normalize() == uri && !Regex("(?i)%2e|%5c|%0[ad]").containsMatchIn(uri.rawPath))
    return addonOrigin(address) + uri.rawPath
}

internal fun addonJson(text: String) = providerJson(text) as JSONObject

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
    private suspend fun <T> download(address: String, read: suspend (java.io.InputStream, Long) -> T): T {
        val origin = addonOrigin(address)
        AddonQuota.check(origin)
        val http = ServerTransport(origin, emptyMap()).connection(address)
        http.connectTimeout = timeout
        http.readTimeout = timeout
        val started = System.nanoTime()
        try {
            PickerCalls.register(http)
            when (http.responseCode) {
                200 -> Unit
                429 -> throw AddonFailure(R.string.throttled)
                in 300..399 -> throw AddonFailure(R.string.addon_redirect)
                else -> throw AddonFailure(R.string.addon_network)
            }
            return http.inputStream.use { read(it, started) }
        } catch (_: SocketTimeoutException) {
            throw AddonFailure(R.string.addon_timeout)
        } catch (e: IOException) {
            throw e as? AddonFailure ?: AddonFailure(R.string.addon_network)
        } finally { PickerCalls.close(http) }
    }

    suspend fun subtitle(address: String) = download(address) { input, started ->
        ExternalSubtitle.read(object : java.io.FilterInputStream(input) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (System.nanoTime() - started > TimeUnit.MILLISECONDS.toNanos(timeout.toLong()))
                    throw SocketTimeoutException()
                return super.read(buffer, offset, length)
            }
        })
    }

    suspend fun bytes(address: String, limit: Int = 1024 * 1024): ByteArray =
        download(address) { input, started ->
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

    suspend fun json(address: String, limit: Int = 1024 * 1024) =
        addonJson(bytes(address, limit).decodeToString(throwOnInvalidSequence = true))

    suspend fun resource(source:Addon,key:String,type:String,id:String,args:Map<String,String> = emptyMap()):JSONObject {
        if(source.proxy!=null) return source.proxy.addonResource(requireNotNull(source.service),key,type,id,args)
        return json(source.url(key,type,id,args))
    }
    suspend fun manifest(url: String): Addon {
        val address = addonAddress(url)
        return Addon(address, json(address, 128 * 1024))
    }
}
