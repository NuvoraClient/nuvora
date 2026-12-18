package dev.nuvora.player

import java.text.Normalizer

internal enum class VideoKind { MOVIE, SHOW, SEASON, EPISODE }
internal enum class Chart(val path: String, val shows: Boolean) {
    TRENDING_MOVIES("trending/movie/week", false), TRENDING_SHOWS("trending/tv/week", true),
    POPULAR_MOVIES("movie/popular", false), POPULAR_SHOWS("tv/popular", true)
}

internal data class SeriesPoint(val match: String, val title: String, val season: Int, val episode: Int)

internal object Discovery {
    private val marker = Regex("""(?i)(?<![\p{L}\p{N}])s(\d{1,4})[ ._-]*e(\d{1,5})(?!\d)""")
    private val separators = Regex("""[^\p{L}\p{N}]+""")
    private val accents = Regex("""\p{M}+""")
    private val year = Regex("""(?<!\d)(?:18[89]\d|19\d\d|20\d\d)(?!\d)""")
    private val trailer = Regex("[a-zA-Z0-9_-]{11}")

    fun trailerId(value: String) = value.takeIf(trailer::matches)
    fun year(title: String) = year.findAll(title).lastOrNull()?.value?.toInt()
    fun words(value: String) = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFKD)
        .replace(accents, "").split(separators).filter { it.isNotBlank() }.distinct()

    // Show grouping is for browsing. It must never merge episode versions.
    fun point(match: String, title: String, series: String?, label: String?, season: Int?, number: Int?): SeriesPoint? {
        val marker = marker.find(title)
        val head = marker?.let { title.take(it.range.first).trim(' ', '.', '-', '_') }.orEmpty()
        val name = label?.takeIf { it.isNotBlank() } ?: head.ifBlank { title }
        val parts = match.split(':')
        if ((parts.size == 4 && parts.first() == "tmdb") || (parts.size == 5 && parts.first() == "name")) {
            return SeriesPoint(parts.dropLast(2).joinToString(":"), name, parts[parts.size-2].toInt(), parts.last().toInt())
        }
        val s = season ?: marker?.groupValues?.get(1)?.toInt() ?: return null
        val e = number ?: marker?.groupValues?.get(2)?.toInt() ?: return null
        if (s !in 0..9999 || e !in 0..99999) return null
        val key = series?.takeIf { it.isNotBlank() } ?: words(head).joinToString(" ").ifBlank { return null }
        return SeriesPoint("series:$key", name, s, e)
    }
}
