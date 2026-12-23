package dev.nuvora.player

import android.graphics.Bitmap
import android.util.LruCache
import java.net.URL
import javax.net.ssl.HttpsURLConnection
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
        private val requests = Array(64) { Mutex() }
        private fun lock(key:String) = requests[key.hashCode() and 63]
        private var configured = 16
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
    private suspend fun bytes(address:String, art:Boolean, limit:Int):ByteArray = withContext(workers) {
        permitted(address)
        val key=positionDigest(address)
        val cache=index.feed(key)
        if(cache!=null && System.currentTimeMillis()-cache.first in 0..(if(art) 86400000L else 10800000L)) return@withContext cache.second
        try {
            var url=address
            repeat(2) { hop ->
                ensureActive()
                // The first URL was validated above. Cinemeta.redirect checks the exact CDN target.
                val http=URL(url).openConnection() as HttpsURLConnection
                try {
                    http.instanceFollowRedirects=false
                    http.useCaches=false
                    http.connectTimeout=5000
                    http.readTimeout=7000
                    if (hop==0 && http.responseCode in listOf(301,302,307,308)) {
                        url=Cinemeta.redirect(url,http.getHeaderField("Location"))
                        return@repeat
                    }
                    require(http.responseCode==200 && http.contentLengthLong<=limit)
                    val data=http.inputStream.use { input ->
                        val out=java.io.ByteArrayOutputStream()
                        val chunk=ByteArray(16384)
                        while(true) {
                            ensureActive()
                            val n=input.read(chunk)
                            if(n<0) break
                            require(n>0 && out.size()+n<=limit)
                            out.write(chunk,0,n)
                        }
                        out.toByteArray()
                    }
                    if(!art) providerJson(data.decodeToString(throwOnInvalidSequence=true))
                    index.cacheFeed(key,data)
                    return@withContext data
                } finally { http.disconnect() }
            }
            error("Invalid catalog response")
        } catch(e:java.io.IOException) { cache?.second ?: throw e }
    }
    private suspend fun json(url:String) = withContext(workers) {
        require(url.startsWith(Cinemeta.origin+"/"))
        providerJson(bytes(url,false,4*1024*1024).decodeToString()) as JSONObject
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

    suspend fun image(address:String,side:Int):Bitmap? {
        if (Cinemeta.art(address).isBlank()) return null
        permitted(address)
        val key=positionDigest(index.scope,address,side.toString())
        return bitmaps.get(key) ?: withContext(workers) {
            lock(key).withLock {
                bitmaps.get(key) ?: readImage(bytes(address,true,2*1024*1024).inputStream(),side) {
                    ensureActive()
                }.also { bitmaps.put(key,it) }
            }
        }
    }
}
