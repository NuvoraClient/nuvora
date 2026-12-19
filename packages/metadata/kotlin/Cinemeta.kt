package dev.nuvora.player

import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

internal data class Film(
    val id:String, val title:String, val series:Boolean, val year:Int?=null, val tmdb:Int?=null,
    val poster:String="", val background:String="", val description:String="", val rating:String="",
    val runtime:String="", val genres:String="", val credits:String="", val trailer:String?=null,
    val episodes:List<Installment> = emptyList(),val logo:String=""
) {
    val type get()=if(series) "series" else "movie"
}

internal data class Installment(val id:String,val season:Int,val number:Int,val title:String,
    val image:String,val description:String,val date:String,val tvdb:Int?)

internal object Cinemeta {
    const val origin="https://v3-cinemeta.strem.io"
    private val imdb=Regex("tt[0-9]{7,10}")
    private val hosts=setOf("images.metahub.space","episodes.metahub.space","image.tmdb.org","artworks.thetvdb.com","assets.fanart.tv","m.media-amazon.com")
    fun art(value:String) = runCatching {
        val uri=URI(value)
        require(value.length<=2048 && uri.scheme=="https" && uri.rawAuthority in hosts && uri.fragment==null)
        value
    }.getOrDefault("")

    fun page(series:Boolean, query:String="", genre:String="", year:Int?=null, offset:Int=0):String {
        val args=mutableListOf<String>()
        val kind=if(series) "series" else "movie"
        val filter=when {
            query.isNotBlank() -> "search" to query.take(120)
            year!=null -> "genre" to year.toString()
            genre.isNotBlank() -> "genre" to genre
            else -> null
        }
        if(filter!=null) args.add(filter.first+"="+URLEncoder.encode(filter.second,"UTF-8").replace("+","%20"))
        if(offset>0) args.add("skip=$offset")
        val extra=if(args.isEmpty()) "" else args.joinToString("&","/")
        return "$origin/catalog/$kind/"+(if (year!=null && query.isBlank()) "year" else "top")+extra+".json"
    }

    fun details(film:Film):String {
        require(imdb.matches(film.id))
        return "$origin/meta/${film.type}/${film.id}.json"
    }

    // Accept only the expected CDN destination for each kind of request.
    fun redirect(from:String,location:String):String {
        val path=URI(from).rawPath
        if(from.startsWith("$origin/catalog/") && path.matches(Regex("/catalog/(movie|series)/(top|year)(/.*)?[.]json"))) {
            val feed=path.split('/')[3].substringBefore('.')
            require(location=="https://cinemeta-catalogs.strem.io/$feed$path")
        } else if (art(from).startsWith("https://images.metahub.space/")) {
            require(location == from.replaceFirst("https://images.metahub.space/", "https://live.metahub.space/"))
        } else require(from.startsWith("https://episodes.metahub.space/") && art(location).startsWith("https://image.tmdb.org/t/p/"))
        return location
    }

    fun parse(row:JSONObject):Film? {
        val id=row.clean("id")
        val type=row.clean("type")
        val title=row.clean("name").take(300)
        if (!imdb.matches(id) || title.isBlank() || type !in listOf("movie","series") || row.optBoolean("adult")) return null
        fun strings(key:String):String {
            val arr=row.optJSONArray(key) ?: return ""
            return (0 until minOf(6,arr.length())).mapNotNull { (arr.opt(it) as? String)?.take(60) }.joinToString(", ")
        }
        val videos=row.optJSONArray("videos")
        val episodes=if(videos==null) emptyList() else (0 until minOf(videos.length(),5000)).mapNotNull { index ->
            val video=videos.optJSONObject(index) ?: return@mapNotNull null
            val s=video.optInt("season",-1)
            val e=video.optInt("episode",video.optInt("number",-1))
            if(s !in 1..9999 || e !in 0..99999) return@mapNotNull null
            Installment("$id:$s:$e",s,e,video.clean("title").ifBlank { video.clean("name") }.ifBlank { "Episode $e" },
                art(video.clean("thumbnail")),video.clean("overview").ifBlank { video.clean("description") },
                video.clean("released").take(10),video.optInt("tvdb_id").takeIf { it>0 })
        }.distinctBy { it.id }.sortedWith(compareBy({ it.season },{ it.number }))
        val trailer=row.optJSONArray("trailers")?.optJSONObject(0)?.clean("source")?.let(Discovery::trailerId)
        return Film(id,title,type=="series",Discovery.year(row.clean("releaseInfo").ifBlank { row.optString("year") }.take(4)),
            row.optInt("moviedb_id").takeIf { it>0 },art(row.clean("poster")),art(row.clean("background")),
            row.clean("description"),row.clean("imdbRating").take(5),row.clean("runtime").take(30),
            strings("genres").ifBlank { strings("genre") },strings("cast"),trailer,episodes,art(row.clean("logo")))
    }
}
