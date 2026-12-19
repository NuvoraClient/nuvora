package dev.nuvora.player

import android.text.format.DateUtils
import org.json.JSONObject

internal data class CatalogPlay(val film:Film,val episode:Installment?) {
    val label get()=episode?.let {
        val code="S${it.season}E${it.number}"
        val name=it.title.removePrefix(film.title).trim(' ','-','·')
            .replace(Regex("""(?i)^S0*${it.season}\s*E0*${it.number}\b"""),"").trim(' ','-','·')
        listOf(film.title,code,name).filter(String::isNotBlank).distinct().joinToString("  ·  ")
    } ?: film.title
}

// The underlying source remains authoritative for playback, permission and seek position.
internal data class ContinueItem(val play:CatalogPlay,val seconds:Long,val media:Int=0,val duration:Long=0) {
    val fraction get()=if(duration>0) (seconds.toFloat()/duration).coerceIn(0f,1f) else null
    val elapsed get()=DateUtils.formatElapsedTime(seconds)
    val action get()=play.episode?.let { "Resume S${it.season}E${it.number} · $elapsed" } ?: "Resume · $elapsed"
    fun encode():ByteArray {
        val film=play.film
        val ep=play.episode
        return JSONObject().put("id",film.id).put("title",film.title).put("year",film.year).put("tmdb",film.tmdb)
            .put("poster",film.poster).put("art",film.background).put("description",film.description)
            .put("video",ep?.id).put("season",ep?.season).put("episode",ep?.number).put("name",ep?.title)
            .put("image",ep?.image).put("tvdb",ep?.tvdb).put("seconds",seconds).put("media",media).put("duration",duration)
            .toString().toByteArray()
    }
    companion object {
        fun decode(json:JSONObject):ContinueItem=with(json) {
            fun number(key:String)=optInt(key).takeIf { it>0 }
            val episode=if(has("video")) Installment(getString("video"),getInt("season"),getInt("episode"),
                getString("name"),optString("image"),"","",number("tvdb")) else null
            val film=Film(getString("id"),getString("title"),episode!=null,number("year"),number("tmdb"),
                optString("poster"),optString("art"),optString("description"))
            ContinueItem(CatalogPlay(film,episode),getLong("seconds"),optInt("media"),optLong("duration"))
        }
    }
}

internal fun cleanEpisodeName(title:String):String {
    val marker=Regex("""(?i)\bS0*(\d+)\s*E0*(\d+)\b""")
    val first=marker.find(title) ?: return title
    val show=title.take(first.range.first).trim(' ','-','·')
    val episode=title.substring(first.range.last+1).trim(' ','-','·')
        .removePrefix(show).trim(' ','-','·')
        .replaceFirst(Regex("""(?i)^S0*${first.groupValues[1]}\s*E0*${first.groupValues[2]}\b"""),"")
        .trim(' ','-','·')
    return listOf(show,first.value,episode).filter(String::isNotBlank).distinct().joinToString("  ·  ")
}
