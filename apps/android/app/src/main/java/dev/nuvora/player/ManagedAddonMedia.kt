package dev.nuvora.player

import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response

// Server-managed addons can use a separate HTTPS CDN for HLS segments.
// Only the selected origin can be on the LAN. Apply the same rule to
// literal addresses (which OkHttp can use without calling Dns.lookup).
internal fun publicDeliveryAddress(ip: InetAddress): Boolean {
    if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress ||
        ip.isSiteLocalAddress || ip.isMulticastAddress) return false
    val bytes = ip.address
    val first = bytes[0].toInt() and 255
    val second = bytes[1].toInt() and 255
    return if (bytes.size == 16) first in 32..63
        else first in 1..223 && !(first == 100 && second in 64..127) &&
            !(first == 198 && second in 18..19)
}

internal fun HttpUrl.permittedDelivery(source: HttpUrl): Boolean =
    isHttps && username.isEmpty() && password.isEmpty() && fragment == null &&
        (port == 443 || host == source.host && port == source.port)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ManagedAddonMedia(address: String, detection: AddonMedia,headers:Map<String,String> = emptyMap()) {
    private val source = address.toHttpUrl()
    // Media3 initially selects a progressive extractor for extensionless URLs.
    // Reuse the initial manifest exactly once when switching to the right parser.
    private val initial = AtomicReference<Response?>()
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .connectTimeout(10,TimeUnit.SECONDS)
        .readTimeout(20,TimeUnit.SECONDS)
        .dns(object: Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val addresses = Dns.SYSTEM.lookup(hostname)
                if (hostname != source.host && !addresses.all(::publicDeliveryAddress))
                    throw UnknownHostException("Unavailable delivery host")
                return addresses
            }
        })
        .addNetworkInterceptor { chain ->
            val url = chain.request().url
            val remote = chain.connection()?.route()?.socketAddress?.address ?: throw MediaUnavailable()
            if (url.host != source.host && !publicDeliveryAddress(remote)) throw MediaUnavailable()
            chain.proceed(chain.request())
        }
        .addInterceptor { chain ->
            val request = chain.request()
            if (request.url == source) initial.getAndSet(null)?.let { return@addInterceptor it }
            var url = request.url
            for (hop in 0..4) {
                if (!url.permittedDelivery(source)) throw MediaUnavailable("Unsupported delivery origin")
                val response = chain.proceed(request.newBuilder().url(url)
                    .apply { if(url.scheme==source.scheme && url.host==source.host && url.port==source.port)
                        headers.forEach { (key,value)->header(key,value) } }
                    .removeHeader("Authorization").removeHeader("Cookie").build())
                if (response.isRedirect) {
                    response.close()
                    url = response.header("Location")?.let(url::resolve) ?: throw MediaUnavailable()
                    continue
                }
                if (!response.isSuccessful) {
                    response.close()
                    throw MediaUnavailable("HTTP ${response.code}")
                }
                try {
                    val before = detection.manifest
                    detection.accepted(url.toString(),response.header("Content-Type"))
                    if (request.url == source && before == null && detection.manifest != null &&
                        Delivery.from(address) == null) {
                        val body = response.peekBody(1024L * 1024 + 1)
                        if (body.contentLength() <= 1024L * 1024)
                            initial.set(response.newBuilder().body(body).build())
                    }
                } catch (e: Exception) {
                    response.close()
                    throw MediaUnavailable()
                }
                return@addInterceptor response
            }
            throw MediaUnavailable()
        }.build()
    val factory = OkHttpDataSource.Factory(client).setUserAgent("Nuvora/1")
}
