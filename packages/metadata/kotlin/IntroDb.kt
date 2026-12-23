package dev.nuvora.player

import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

internal enum class Segment { RECAP, INTRO, CREDITS, PREVIEW }
internal data class SegmentTime(val segment:Segment,val start:Long,val end:Long)

internal object IntroDb {
    private const val endpoint="https://api.theintrodb.org/v4/media?"
    private var retryAt=0L
    private val cache=linkedMapOf<String,Pair<Long,List<SegmentTime>>>()

    fun query(film:Film,episode:Installment?,duration:Long):String? {
        if(film.series!=(episode!=null) || duration !in 300000L..21600000L)return null
        val id=when {
            film.id.matches(Regex("tt[0-9]{7,10}")) -> "imdb_id="+film.id
            film.tmdb!=null && film.tmdb>0 -> "tmdb_id="+film.tmdb
            else -> return null
        }
        val point=episode?.let {
            if(it.season<0 || it.number<0)return null
            "&season=${it.season}&episode=${it.number}"+(it.tvdb?.takeIf { n -> n>0 }?.let { n -> "&tvdb_episode_id=$n" } ?: "")
        }.orEmpty()
        return "$id$point&duration_ms=$duration"
    }

    fun parse(data:JSONObject,episode:Installment?,duration:Long):List<SegmentTime> {
        if(data.optString("type")!=if(episode==null)"movie" else "tv")return emptyList()
        if(episode!=null && (episode.season!=data.optInt("season",-1) ||
            episode.number!=data.optInt("episode",-1)))return emptyList()
        val times=mutableListOf<SegmentTime>()
        for(kind in Segment.entries) {
            val rows=data.optJSONArray(kind.name.lowercase()) ?: continue
            for(i in 0 until minOf(32,rows.length())) {
                val row=rows.optJSONObject(i) ?: continue
                val opening=kind==Segment.INTRO || kind==Segment.RECAP
                val from=if(opening && row.isNull("start_ms"))0 else row.optLong("start_ms",-1)
                val to=if(!opening && row.isNull("end_ms"))duration else row.optLong("end_ms",-1)
                if(from<0 || to>duration || from>=to || opening && to==duration)continue
                val max=when(kind){Segment.INTRO->300000L;Segment.RECAP->1200000L;else->1800000L}
                if(to-from !in 5000L..max || to-from==duration)continue
                times.add(SegmentTime(kind,from,to))
            }
        }
        return times.sortedBy { it.start }.filter { candidate ->
            times.none { it!=candidate && it.start<candidate.end && candidate.start<it.end }
        }.distinct()
    }

    @Synchronized fun load(film:Film,episode:Installment?,duration:Long):List<SegmentTime> {
        val key=query(film,episode,duration) ?: return emptyList()
        val now=System.currentTimeMillis()
        cache[key]?.let { if(it.first>now)return it.second }
        if(now<retryAt)return emptyList()
        val http=URL(endpoint+key).openConnection() as HttpsURLConnection
        try {
            http.connectTimeout=3500
            http.readTimeout=4000
            http.instanceFollowRedirects=false
            http.useCaches=false
            val result=when(http.responseCode) {
                429 -> {
                    retryAt=now+1000L*(http.getHeaderField("Retry-After")?.toLongOrNull() ?: 60L).coerceIn(1,86400)
                    return emptyList()
                }
                404 -> emptyList()
                200 -> http.inputStream.use {
                    val bytes=ByteArray(65537)
                    var size=0
                    while(size<bytes.size) {
                        val count=it.read(bytes,size,bytes.size-size)
                        if(count<0)break
                        size+=count
                    }
                    require(size<bytes.size)
                    parse(JSONObject(String(bytes,0,size,Charsets.UTF_8)),episode,duration)
                }
                else -> return emptyList()
            }
            cache[key]=(now+if(result.isEmpty())900000L else 86400000L) to result
            if(cache.size>128)cache.remove(cache.keys.first())
            return result
        } finally { http.disconnect() }
    }
}
