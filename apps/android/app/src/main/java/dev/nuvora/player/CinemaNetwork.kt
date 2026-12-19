package dev.nuvora.player

import android.graphics.Bitmap
import android.util.LruCache
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import org.json.JSONObject

internal class CinemaNetwork(private val index:UnifiedStore.Index, private val policy:AddonPolicy) {
    companion object {
        private val workers=Dispatchers.IO.limitedParallelism(3)
        private val bitmaps=object: LruCache<String,Bitmap>(16*1024*1024) {
            override fun sizeOf(key:String,value:Bitmap)=value.byteCount
        }
        fun clear()=bitmaps.evictAll()
    }
    private fun permitted(address:String) {
        require(policy.permits(Cinemeta.origin) && policy.rules[addonOrigin(address)]!="blocked")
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
                permitted(url)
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
        val rows=json(Cinemeta.page(series,query,genre,year,offset)).getJSONArray("metas")
        val films=(0 until minOf(rows.length(),50)).mapNotNull { rows.optJSONObject(it)?.let(Cinemeta::parse) }
            .filter { it.series==series }.distinctBy { it.id }
        return CatalogPage(films,rows.length()>=50)
    }
    suspend fun titles(series:Boolean,year:Int?=null)=page(series,year=year).films

    suspend fun details(item:Film)=requireNotNull(Cinemeta.parse(json(Cinemeta.details(item)).getJSONObject("meta")))
        .also { require(it.id==item.id && it.type==item.type) }

    suspend fun image(address:String,side:Int):Bitmap?=withContext(workers) {
        if (Cinemeta.art(address).isBlank()) return@withContext null
        permitted(address)
        val key=positionDigest(index.scope,address,side.toString())
        bitmaps.get(key) ?: readImage(bytes(address,true,2*1024*1024).inputStream(),side) {
            ensureActive()
        }.also { bitmaps.put(key,it) }
    }
}
