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
        val diskBudget get() = artworkDiskBudget(configured)
        private val queue = ArtworkQueue { if (configured <= 8) 2 else if (configured >= 32) 4 else 3 }
        private val refresh = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val refreshing = mutableSetOf<String>()
        private const val ART_TTL = 86_400_000L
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
            val size = limit * 1024 * 1024 / 2
            backdrops.resize(size)
            tiles.resize(size)
            pages.resize(limit*3/2)
            details.resize(limit*2)
            previews.resize(limit*4)
            workers=Dispatchers.IO.limitedParallelism(if(limit<=8) 2 else if(limit>=32) 4 else 3)
        }
        private data class ImageKey(val scope: String, val address: String, val side: Int)
        private fun images() = object: LruCache<ImageKey,Cached<Bitmap>>(8*1024*1024) {
            override fun sizeOf(key: ImageKey, value: Cached<Bitmap>) = value.value.allocationByteCount
        }
        private val tiles = images()
        private val backdrops = images()
        private fun cache(key: ImageKey) = if (key.side >= 960) backdrops else tiles
        private fun memory(key: ImageKey) = cache(key).get(key)
            ?.takeIf { it.expires > android.os.SystemClock.elapsedRealtime() }?.value
        private data class Cached<T>(val value:T, val expires:Long)
        private val pages=LruCache<String,Cached<CatalogPage>>(24)
        private val details=LruCache<String,Cached<Film>>(32)
        private val previews = LruCache<String,Cached<Film>>(64)
        fun clearDetails() {
            details.evictAll()
            previews.evictAll()
        }
        fun clear() {
            pages.evictAll()
            clearDetails()
            refresh.coroutineContext.cancelChildren()
            tiles.evictAll()
            backdrops.evictAll()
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
    private val namespace = index.artwork.namespace
    private val available get() = online && index.artwork.active

    private fun permitted(address:String) {
        require(available && (address.startsWith(Cinemeta.origin+"/") || Cinemeta.art(address).isNotBlank()))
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

    private suspend fun <T> read(address:String, limit:Int, decode:(ByteArray)->T):T = withContext(workers) {
        permitted(address)
        val key=positionDigest(address)
        val cache=index.feed(key)
        if(cache!=null && System.currentTimeMillis()-cache.first in 0..10800000L) return@withContext decode(cache.second)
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
        read(url,4*1024*1024) { providerJson(it.decodeToString(throwOnInvalidSequence=true)) as JSONObject }
    }
    data class CatalogPage(val films:List<Film>,val more:Boolean)

    suspend fun page(series:Boolean,query:String="",genre:String="",year:Int?=null,offset:Int=0):CatalogPage {
        val url=Cinemeta.page(series,query,genre,year,offset)
        permitted(url)
        return cached(pages,namespace+url) {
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
        return cached(details,namespace+"|$managed|$provider|"+url) {
            // Managed metadata services do not supply episode lists. Keep the
            // catalog seed for movies and load episode coordinates for series.
            val base=if(provider!=null && !item.series)item else
                requireNotNull(Cinemeta.parse(json(url).getJSONObject("meta")))
                    .also { require(it.id==item.id && it.type==item.type) }
            if(!managed)base else runCatching { api?.enrich(base,provider) ?: base }
                .getOrElse { currentCoroutineContext().ensureActive();base }
        }
    }

    private fun previewKey(film: Film) = namespace + "|" + film.type + "|" + film.id

    fun preview(film: Film): Film? = if (!available) null else previews.get(previewKey(film))
        ?.takeIf { it.expires > android.os.SystemClock.elapsedRealtime() }?.value

    // Store only display fields. Playback and provider IDs still require fresh authorization.
    fun rememberPreview(film: Film) {
        if (!available) return
        val display = film.copy(episodes = emptyList(), trailer = null, credits = "")
        previews.put(previewKey(film), Cached(display,android.os.SystemClock.elapsedRealtime()+15*60*1000L))
    }

    fun cachedImage(address: String, side: Int): Bitmap? =
        if (available) memory(ImageKey(namespace,address,side)) else null

    suspend fun image(address: String, side: Int, priority: ArtPriority = ArtPriority.VISIBLE,
                      beforeLoad: suspend () -> Unit = {}): Bitmap? {
        if (address.isBlank() || !available) return null
        val key = ImageKey(namespace,address,side)
        memory(key)?.let { return it }
        beforeLoad()
        return withContext(Dispatchers.IO) {
            if (Cinemeta.art(address).isBlank()) return@withContext null
            val id = positionDigest(address)
            val source = namespace + "|" + id
            queue.run(source,priority) {
                memory(key)?.let { return@run it }
                // Existing installations can still use the old encrypted feed cache.
                val saved = index.artwork.read(id) ?: runCatching { index.feed(id) }.getOrNull()
                ensureActive()
                val decoded = saved?.let { runCatching { decode(it.second,side) }.getOrNull() }
                ensureActive()
                if (decoded != null) {
                    remember(key,decoded)
                    if (System.currentTimeMillis() - saved.first !in 0..ART_TTL)
                        refreshLater(source,id,key)
                    decoded
                } else fetch(id,key)
            }
        }
    }

    private suspend fun decode(data: ByteArray, side: Int): Bitmap {
        val context = currentCoroutineContext()
        return decodeArtwork(data,side,true) { context.ensureActive() }.also {
            context.ensureActive()
            it.prepareToDraw()
        }
    }

    private fun remember(key: ImageKey, image: Bitmap) {
        val store = cache(key)
        if (image.allocationByteCount <= store.maxSize())
            store.put(key,Cached(image,android.os.SystemClock.elapsedRealtime()+15*60*1000L))
    }

    private suspend fun fetch(id: String, key: ImageKey): Bitmap {
        val data = download(key.address,if (key.side >= 960) MAX_CATALOG_ART else 2*1024*1024)
        val bitmap = decode(data,key.side)
        currentCoroutineContext().ensureActive()
        // A full or unwritable cache must not prevent displaying valid artwork.
        runCatching { index.artwork.write(id,data) }
        currentCoroutineContext().ensureActive()
        remember(key,bitmap)
        return bitmap
    }

    private fun refreshLater(source: String, id: String, key: ImageKey) {
        if (!synchronized(refreshing) { refreshing.add(source) }) return
        refresh.launch {
            runCatching { queue.run(source,ArtPriority.BACKGROUND) { fetch(id,key) } }
        }.invokeOnCompletion { synchronized(refreshing) { refreshing.remove(source) } }
    }
}
