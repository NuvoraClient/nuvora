package dev.nuvora.player

import android.graphics.Bitmap
import android.util.LruCache
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

// MiB. A profile follows the viewer, the hardware ceiling follows the device.
internal fun artBudget(profile:String, heapMiB:Int, lowRam:Boolean):Int {
    val requested = when(profile) {
        "Low memory" -> 8
        "High performance" -> 32
        else -> 16
    }
    return minOf(requested, if(lowRam) 8 else 32, maxOf(1,heapMiB/8))
}

internal class CinemaNetwork(private val index:UnifiedStore.Index, private val online:Boolean, private val api:Connect?=null) {
    companion object {
        @Volatile private var workers=Dispatchers.IO.limitedParallelism(3)
        private val http by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .connectTimeout(5,TimeUnit.SECONDS).readTimeout(7,TimeUnit.SECONDS).build()
        }
        private val requests = Array(64) { Mutex() }
        private fun lock(key:String) = requests[key.hashCode() and 63]
        @Volatile private var configured = 16
        val canRetainHome get() = configured > 8
        fun backdropSize(width: Int): Int = when {
            configured <= 4 -> 960
            configured <= 8 -> 1280
            configured >= 24 && width > 1920 -> 2560
            else -> 1920
        }
        @Synchronized fun configure(context:android.content.Context, profile:String) {
            val manager=context.getSystemService(android.app.ActivityManager::class.java)
            val limit=artBudget(profile,manager.memoryClass,manager.isLowRamDevice)
            if (limit==configured) return
            configured=limit
            bitmaps.resize(limit*1024*1024)
            pages.resize(limit*3/2)
            details.resize(limit*2)
            workers=Dispatchers.IO.limitedParallelism(if(limit<=8) 2 else if(limit>=32) 4 else 3)
        }
        private val bitmaps=object: LruCache<String,Bitmap>(16*1024*1024) {
            override fun sizeOf(key:String,value:Bitmap)=value.byteCount
        }
        private data class Cached<T>(val value:T, val expires:Long)
        private val pages=LruCache<String,Cached<CatalogPage>>(24)
        private val details=LruCache<String,Cached<Film>>(32)
        fun clearDetails() = details.evictAll()
        fun clear() {
            pages.evictAll()
            details.evictAll()
            bitmaps.evictAll()
        }
        private suspend fun <T> cached(cache:LruCache<String,Cached<T>>, key:String, fetch:suspend ()->T):T {
            val now=android.os.SystemClock.elapsedRealtime()
            cache.get(key)?.takeIf { it.expires>now }?.let { return it.value }
            return withContext(workers) {
                lock(key).withLock {
                    val time=android.os.SystemClock.elapsedRealtime()
                    cache.get(key)?.takeIf { it.expires>time }?.let { return@withLock it.value }
                    val value=fetch()
                    ensureActive()
                    cache.put(key,Cached(value,time+15*60*1000L))
                    value
                }
            }
        }
    }
    private fun permitted(address:String) {
        require(online && (address.startsWith(Cinemeta.origin+"/") || Cinemeta.art(address).isNotBlank()))
    }
    // Execute on the existing bounded IO workers. Cancel the socket read
    // even when a superseded request is still waiting for its first byte.
    private suspend fun download(address:String,limit:Int):ByteArray {
        var url=address
        repeat(2) { hop ->
            currentCoroutineContext().ensureActive()
            val call=http.newCall(Request.Builder().url(url).build())
            val data=suspendCancellableCoroutine<ByteArray?> { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                continuation.resumeWith(runCatching {
                    call.execute().use { response ->
                        if(hop==0 && response.code in listOf(301,302,307,308)) {
                            url=Cinemeta.redirect(url,requireNotNull(response.header("Location")))
                            return@use null
                        }
                        val body=response.body
                        require(response.code==200 && body.contentLength()<=limit)
                        val input=body.byteStream()
                        val out=java.io.ByteArrayOutputStream()
                        val chunk=ByteArray(16384)
                        while(true) {
                            continuation.context.ensureActive()
                            val n=input.read(chunk)
                            if(n<0)break
                            require(n>0 && out.size()+n<=limit)
                            out.write(chunk,0,n)
                        }
                        out.toByteArray()
                    }
                })
            }
            if(data!=null)return data
        }
        error("Invalid catalog response")
    }

    private suspend fun <T> read(address:String, art:Boolean, limit:Int, decode:(ByteArray)->T):T = withContext(workers) {
        permitted(address)
        val key=positionDigest(address)
        val cache=index.feed(key)
        if(cache!=null && System.currentTimeMillis()-cache.first in 0..(if(art) 86400000L else 10800000L)) return@withContext decode(cache.second)
        try {
            val data=download(address,limit)
            ensureActive()
            val value=decode(data)
            ensureActive()
            index.cacheFeed(key,data)
            value
        } catch(e:java.io.IOException) { ensureActive();decode(cache?.second ?: throw e) }
    }
    private suspend fun json(url:String) = withContext(workers) {
        require(url.startsWith(Cinemeta.origin+"/"))
        read(url,false,4*1024*1024) { providerJson(it.decodeToString(throwOnInvalidSequence=true)) as JSONObject }
    }
    data class CatalogPage(val films:List<Film>,val more:Boolean)

    suspend fun page(series:Boolean,query:String="",genre:String="",year:Int?=null,offset:Int=0):CatalogPage {
        val url=Cinemeta.page(series,query,genre,year,offset)
        permitted(url)
        return cached(pages,index.scope+url) {
            val rows=json(url).getJSONArray("metas")
            val films=(0 until minOf(rows.length(),50)).mapNotNull { rows.optJSONObject(it)?.let(Cinemeta::parse) }
                .filter { it.series==series }.distinctBy { it.id }
            CatalogPage(films,rows.length()>=50)
        }
    }
    suspend fun titles(series:Boolean,year:Int?=null)=page(series,year=year).films

    suspend fun details(item:Film,managed:Boolean=true,provider:Int?=null):Film {
        val url=Cinemeta.details(item)
        permitted(url)
        return cached(details,index.scope+"|$managed|$provider|"+url) {
            // Managed metadata services do not supply episode lists. Keep the
            // catalog seed for movies and load episode coordinates for series.
            val base=if(provider!=null && !item.series)item else
                requireNotNull(Cinemeta.parse(json(url).getJSONObject("meta")))
                    .also { require(it.id==item.id && it.type==item.type) }
            if(!managed)base else runCatching { api?.enrich(base,provider) ?: base }
                .getOrElse { currentCoroutineContext().ensureActive();base }
        }
    }

    suspend fun image(address:String,side:Int,beforeLoad:suspend ()->Unit={}):Bitmap? {
        if (Cinemeta.art(address).isBlank()) return null
        permitted(address)
        val key=positionDigest(index.scope,address,side.toString())
        bitmaps.get(key)?.let { return it }
        beforeLoad()
        return withContext(workers) {
            lock(key).withLock {
                val limit = if (side >= 960) MAX_CATALOG_ART else 2 * 1024 * 1024
                bitmaps.get(key) ?: decodeArtwork(read(address,true,limit) { it },side,true) {
                    ensureActive()
                }.also { ensureActive();bitmaps.put(key,it) }
            }
        }
    }
}
