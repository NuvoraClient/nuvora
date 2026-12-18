package dev.nuvora.player

import org.json.JSONObject

internal data class ChartTitle(val match: String, val title: String, val year: Int?, val overview: String)

internal fun JSONObject.clean(key: String) = (opt(key) as? String)?.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ")
    ?.trim()?.take(2048).orEmpty()

private fun JSONObject.rows(key: String): List<JSONObject> {
    val rows = optJSONArray(key) ?: return emptyList()
    return (0 until minOf(rows.length(), 100)).mapNotNull { rows.optJSONObject(it) }
}

internal fun JSONObject.chartTitles(chart: Chart): List<ChartTitle> {
    require(has("results") && optJSONArray("results") != null)
    return rows("results").mapNotNull {
        val id = (it.opt("id") as? Number)?.toString()?.toIntOrNull() ?: return@mapNotNull null
        val name = it.clean(if (chart.shows) "name" else "title")
        if (id !in 1..999999999 || name.isBlank() || it.optBoolean("adult")) return@mapNotNull null
        val date = it.clean(if (chart.shows) "first_air_date" else "release_date")
        ChartTitle("tmdb:$id", name.take(300), Discovery.year(date.take(4)), it.clean("overview"))
    }.distinctBy { it.match }.take(20)
}

internal fun JSONObject.richFields(): JSONObject {
    val people = optJSONObject("credits") ?: JSONObject()
    val cast = (people.rows("cast") + people.rows("guest_stars") + rows("guest_stars"))
        .map { it.clean("name").take(80) }.filter { it.isNotEmpty() }.distinct().take(12)
    val crew = (people.rows("crew") + rows("crew")).mapNotNull {
        val job = it.clean("job")
        val person = it.clean("name").take(80)
        if (job.isBlank() || person.isBlank()) null else job.take(48) to person
    }.distinct().sortedBy { it.first !in listOf("Director","Writer","Screenplay","Executive Producer") }
        .take(8).map { (job, person) -> "$person ($job)" }
    val videos = optJSONObject("videos")?.rows("results").orEmpty().filter {
        it.clean("type") == "Trailer" && it.clean("site") == "YouTube"
    }.sortedByDescending { it.optBoolean("official") }
    val genres = rows("genres").map { it.clean("name").take(60) }.filter { it.isNotBlank() }.distinct().take(8)
    val date = listOf("release_date", "first_air_date", "air_date").map { clean(it) }
        .firstOrNull { it.matches(Regex("""\d{4}(-\d{2}-\d{2})?""")) }
    return JSONObject().put("cast", cast.joinToString(", ")).put("crew", crew.joinToString(", "))
        .put("genres", genres.joinToString(" · ")).put("date", date)
        .put("rating", optDouble("vote_average").takeIf { it > 0 && it <= 10 })
        .put("runtime", optInt("runtime").takeIf { it in 1..1440 })
        .put("trailer", videos.firstNotNullOfOrNull { Discovery.trailerId(it.clean("key")) })
}
