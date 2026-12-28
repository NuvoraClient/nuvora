package dev.nuvora.player

import android.graphics.drawable.ClipDrawable
import androidx.core.graphics.drawable.toDrawable
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import androidx.core.view.isVisible
import org.json.JSONObject

internal fun watchFraction(position: Double, duration: Long, watched: Boolean = false): Float? = when {
    watched -> 1f
    position <= 0 || !position.isFinite() || duration <= 0 -> null
    else -> (position / duration).toFloat().coerceIn(0f, 1f)
}

internal val Title.movieFraction: Float?
    get() = if (kind == "vod") watchFraction(seconds, duration?.toLong() ?: 0L, watched) else null

// Use the actual image width, including when a card has padding or is resized.
internal fun Design.watchMeter(fraction: Float?) = View(context).apply {
    setBackgroundColor(0x55ffffff)
    foreground = ClipDrawable(accent.toDrawable(), Gravity.START, ClipDrawable.HORIZONTAL)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    if(!options.optBoolean("progressBars",true))tag="disabled-meter"
    showFraction(fraction)
}

internal fun View.showFraction(fraction: Float?) {
    val partial = fraction?.takeIf { it > 0f && it < 1f }
    isVisible = partial != null && tag!="disabled-meter"
    foreground.level = partial?.let { (it * 10000).toInt().coerceIn(1, 10000) } ?: 0
}

internal fun Float?.watchLabel() = when (this) {
    null -> ""
    1f -> " · Watched"
    else -> " · ${(this * 100).toInt()}% watched"
}

internal data class CatalogPlay(val film:Film,val episode:Installment?,val provider:EpisodeSource?=null,
    val videoId: String = film.resourceId + episode?.id?.removePrefix(film.id).orEmpty()) {
    fun next(today:String, completed:Set<String> = emptySet()):Installment? {
        val current=episode ?: return null
        val index=film.episodes.indexOfFirst { it.id==current.id }
        if(index<0)return null
        return film.episodes.drop(index+1).firstOrNull { it.season>0 && it.number>0 && it.id !in completed }
            ?.takeIf { it.date.isBlank() || it.date<=today }
    }
    val label get()=episode?.let {
        val code="S${it.season}E${it.number}"
        val name=it.title.removePrefix(film.title).trim(' ','-','·')
            .replace(Regex("""(?i)^S0*${it.season}\s*E0*${it.number}\b"""),"").trim(' ','-','·')
        listOf(film.title,code,name).filter(String::isNotBlank).distinct().joinToString("  ·  ")
    } ?: film.title
}

// The work owns the checkpoint. Each source still authorizes playback independently.
internal data class ContinueItem(val play:CatalogPlay,val seconds:Long,val media:Int=0,val duration:Long=0) {
    val fraction get()=watchFraction(seconds.toDouble(), duration)
    val remaining get()=if(duration>seconds) {
        val minutes=(duration-seconds+59)/60
        if(minutes<60) "$minutes min left" else "${minutes/60}h ${minutes%60}m left"
    } else elapsed
    val elapsed get()=DateUtils.formatElapsedTime(seconds)
    val action get()=play.episode?.let { "Resume S${it.season}E${it.number} · $elapsed" } ?: "Resume · $elapsed"
    // Backups and sync share an explicit set of portable fields. URLs and
    // provider display metadata stay in the encrypted local library.
    fun portable(): JSONObject {
        val film = play.film
        val episode = play.episode
        return JSONObject().put("id",film.id).put("title",film.title).put("year",film.year).put("tmdb",film.tmdb)
            .put("video",episode?.id).put("season",episode?.season).put("episode",episode?.number)
            .put("name",episode?.title).put("tvdb",episode?.tvdb)
            .put("seconds",seconds).put("media",media).put("duration",duration)
    }
    fun syncValue(watched: Boolean): JSONObject = portable().apply {
        put("watched",watched)
        put("title",play.film.title.take(512))
        play.episode?.let { put("name",it.title.take(512)) }
    }
    fun localValue(): JSONObject = portable().apply {
        val film = play.film
        put("poster",film.poster)
        put("art",film.background)
        put("logo",film.logo)
        put("description",film.description)
        put("rating",film.rating)
        put("runtime",film.runtime)
        put("genres",film.genres)
        put("image",play.episode?.image)
    }
    fun encode(): ByteArray = localValue().toString().toByteArray()
    companion object {
        fun decode(json:JSONObject):ContinueItem=with(json) {
            fun number(key:String)=optInt(key).takeIf { it>0 }
            val episode=if(has("video")) Installment(getString("video"),getInt("season"),getInt("episode"),
                getString("name"),optString("image"),"","",number("tvdb")) else null
            val film=Film(getString("id"),getString("title"),episode!=null,number("year"),number("tmdb"),
                optString("poster"),optString("art"),optString("description"),optString("rating"),
                optString("runtime"),optString("genres"),logo=optString("logo").takeIf(String::isNotBlank)?.let(Cinemeta::art).orEmpty())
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
