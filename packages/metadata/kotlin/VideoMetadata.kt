package dev.nuvora.player

import java.net.URI
import java.net.URLEncoder
import org.json.JSONObject

internal class MetadataRequest(val origin: String, val path: String, val headers: Map<String, String>,
                               val body: JSONObject? = null)
internal class VideoMetadata(val title: String, val description: String, val credit: String,
                             val images: List<String>, val partial: Boolean = false,
                             val fields: JSONObject = JSONObject())

internal class MetadataProviders(private val config: JSONObject, private val fetch: (MetadataRequest) -> JSONObject) {
    private val language = config.optString("language", "en-US")
    private fun token(key: String) = config.getString(key).also { require(it.isNotBlank()) }
    private fun bearer(secret: String) = mapOf("Authorization" to "Bearer $secret")

    private fun JSONObject.text(key: String) = clean(key)
    private fun image(url: String, host: String) = url.takeIf {
        it.length <= 2048 && it.startsWith("https://$host/") && URI(it).rawAuthority == host
    }
    private fun tmdb(path: String) = fetch(MetadataRequest("https://api.themoviedb.org",
        "/3/$path" + (if ('?' in path) "&" else "?") + "language=$language", bearer(token("tmdb"))))

    // Never choose a top-ranked search hit in an ambiguous result set.
    private fun search(parts: List<String>, episode: Boolean): List<String> {
        val path = if (episode) "tv" else "movie"
        val year = if (episode) "first_air_date_year" else "primary_release_year"
        val result = tmdb("search/$path?$year=${parts[2]}&query=${URLEncoder.encode(parts[1],"UTF-8")}")
        require(result.getInt("total_pages") == 1)
        val rows = result.getJSONArray("results")
        val item = (0 until rows.length()).map { rows.getJSONObject(it) }.single {
            val name = it.text(if (episode) "name" else "title")
            val date = it.text(if (episode) "first_air_date" else "release_date")
            date.take(4) == parts[2] && MediaMatch.identify("$name (${parts[2]})", false) == "name:${parts[1]}:${parts[2]}"
        }
        return listOf("tmdb", item.getInt("id").also { require(it > 0) }.toString()) + parts.drop(3)
    }

    private fun fanart(id: Int, series: Boolean): String? {
        require(id > 0)
        val path = if (series) "tv" else "movies"
        val data = fetch(MetadataRequest("https://webservice.fanart.tv", "/v3.2/$path/$id",
            mapOf("api-key" to token("fanart"))))
        val fields = if (series) listOf("tvposter", "showbackground") else listOf("movieposter", "moviebackground")
        for (field in fields) {
            val list = data.optJSONArray(field) ?: continue
            val urls = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
                .sortedByDescending { it.text("lang") == language.take(2) }
            for (row in urls) {
                val url = row.text("url").replace("http://assets.fanart.tv/", "https://assets.fanart.tv/")
                image(url, "assets.fanart.tv")?.let { return it }
            }
        }
        return null
    }

    fun chart(chart: Chart): List<ChartTitle> = tmdb(chart.path).chartTitles(chart)

    fun series(key: String, season: Int?): VideoMetadata {
        val parts = key.split(':')
        val id = if (key.startsWith("name:")) search(parts, true)[1].toInt()
            else requireNotNull(MediaMatch.external(key, false)).also { require(it.startsWith("tmdb:")) }.substringAfter(':').toInt()
        val path = if (season == null) "tv/$id" else "tv/$id/season/$season"
        val row = tmdb("$path?append_to_response=credits,videos")
        if (season == null) require(row.getInt("id") == id) else require(row.getInt("season_number") == season)
        val poster = row.text("poster_path").takeIf { it.matches(Regex("/[a-zA-Z0-9._-]+")) }
        return VideoMetadata(row.text("name"), row.text("overview"), "TMDB",
            listOfNotNull(poster?.let { "https://image.tmdb.org/t/p/w500$it" }), fields = row.richFields())
    }

    private fun omdb(key: String, episode: Boolean): VideoMetadata {
        val auth = URLEncoder.encode(token("omdb"), "UTF-8")
        val row = fetch(MetadataRequest("https://www.omdbapi.com", "/?i=$key&plot=full&apikey=$auth", emptyMap()))
        require(row.getString("Response") == "True" && row.getString("imdbID") == key)
        require(row.getString("Type") == if (episode) "episode" else "movie")
        val title = row.text("Title").also { require(it.isNotBlank() && it != "N/A") }
        val plot = row.text("Plot").takeUnless { it == "N/A" }
        val rating = row.optDouble("imdbRating").takeIf { it in 0.0..10.0 }
        val poster = image(row.text("Poster"), "m.media-amazon.com")
        return VideoMetadata(title, listOfNotNull(plot, rating?.let { "$it / 10" }).joinToString(" · "),
            "OMDb", listOfNotNull(poster))
    }

    fun lookup(key: String, episode: Boolean): VideoMetadata {
        require(language.matches(Regex("[a-z]{2}(-[A-Z]{2})?")))
        if (key.startsWith("tt")) {
            require(MediaMatch.external(key, episode) == key)
            if (config.has("omdb") && !config.has("imdb")) return omdb(key, episode)
            val origin = token("imdbOrigin")
            val body = JSONObject().put("query", """query { title(id: "$key") {
                id titleText { text } titleType { id } releaseYear { year } ratingsSummary { aggregateRating }
            } }""")
            val row = fetch(MetadataRequest(origin, "/graphql", bearer(token("imdb")), body))
                .getJSONObject("data").getJSONObject("title")
            require(row.getString("id") == key)
            val type = row.getJSONObject("titleType").getString("id")
            require(if (episode) type == "tvEpisode" else type in listOf("movie", "tvMovie", "short", "video"))
            val rating = row.optJSONObject("ratingsSummary")?.optDouble("aggregateRating")?.takeIf { it in 0.0..10.0 }
            val year = row.optJSONObject("releaseYear")?.optInt("year")?.takeIf { it in 1880..2100 }
            return VideoMetadata(row.getJSONObject("titleText").text("text").also { require(it.isNotBlank()) },
                listOfNotNull(year, rating?.let { "$it / 10" }).joinToString(" · "), "IMDb", emptyList())
        }
        val parts = if (key.startsWith("name:")) search(key.split(':'), episode)
            else requireNotNull(MediaMatch.external(key, episode)).split(':')
        val id = parts[1].toInt()
        var artwork: String? = null
        var fanId: Int? = null
        var title = ""
        var overview = ""
        var credit = ""
        var partial = false
        var fields = JSONObject()
        if (parts.first() == "tvdb") {
            val origin = "https://api4.thetvdb.com"
            val login = JSONObject().put("apikey", token("tvdb")).put("pin", config.opt("pin"))
            val access = fetch(MetadataRequest(origin, "/v4/login", emptyMap(), login)).getJSONObject("data").getString("token")
            val path = if (episode) "episodes" else "movies"
            val row = fetch(MetadataRequest(origin, "/v4/$path/$id/extended", bearer(access))).getJSONObject("data")
            require(row.getInt("id") == id)
            title = row.text("name")
            overview = row.text("overview")
            credit = "TheTVDB.com"
            artwork = image(row.text("image"), "artworks.thetvdb.com")
            if (episode) fanId = row.optInt("seriesId").takeIf { it > 0 }
        } else {
            if (!episode) fanId = id
            if (config.has("tmdb")) try {
                val path = if (episode) "tv/$id/season/${parts[2]}/episode/${parts[3]}" else "movie/$id"
                val row = tmdb("$path?append_to_response=credits,videos")
                if (episode) require(row.getInt("season_number") == parts[2].toInt() &&
                    row.getInt("episode_number") == parts[3].toInt() &&
                    (!row.has("show_id") || row.getInt("show_id") == id)) else require(row.getInt("id") == id)
                fields = row.richFields()
                title = row.text(if (episode) "name" else "title")
                overview = row.text("overview")
                credit = "TMDB"
                val file = row.text(if (episode) "still_path" else "poster_path")
                if (file.matches(Regex("/[a-zA-Z0-9._-]+"))) artwork = "https://image.tmdb.org/t/p/w500$file"
            } catch (e: Exception) {
                if (fanId == null || !config.has("fanart")) throw e
                partial = true
            }
        }
        val poster = if (fanId != null && config.has("fanart")) try {
            fanart(fanId, episode)
        } catch (_: Exception) { partial = true; null } else null
        require(title.isNotBlank() || poster != null)
        if (poster != null) credit = listOf(credit, "Fanart.tv").filter { it.isNotBlank() }.joinToString(" · ")
        return VideoMetadata(title, overview, credit, listOfNotNull(poster, artwork), partial, fields)
    }
}
