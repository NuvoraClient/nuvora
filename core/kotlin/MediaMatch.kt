package dev.nuvora.player

import java.text.Normalizer

// Bare IMDb and TVDB IDs identify the episode. A series ID includes both coordinates.
internal object MediaMatch {
    private val movieId = Regex("""(?:tt[0-9]{7,10}|(?:tmdb|tvdb):[1-9][0-9]{0,8})""")
    private val episodeId = Regex("""(?:tt[0-9]{7,10}|tvdb:[1-9][0-9]{0,8}|(?:tt[0-9]{7,10}|tmdb:[1-9][0-9]{0,8}):[0-9]{1,4}:[0-9]{1,5})""")
    private val marker = Regex("""(?i)(?<![\p{L}\p{N}])s(\d{1,4})[ ._-]*e(\d{1,5})(?!\d)""")
    private val release = Regex("""(?<![\p{L}\p{N}])(?:18[89]\d|19\d\d|20\d\d)(?![\p{L}\p{N}])""")
    private val breaks = Regex("""[^\p{L}\p{N}]+""")
    private val resolution = Regex("""(?i)(?<![\p{L}\p{N}])(2160p|4k|1080p|720p|480p)\b""")
    private val variants = setOf("2160p", "4k", "1080p", "720p", "480p", "hdr", "sdr", "uhd",
        "hevc", "av1", "h264", "h265", "x264", "x265", "mp4", "mkv", "webm", "avi", "mov", "m4v", "ts")
    private val tag = Regex("""[\[{](tt[0-9]+|(?:tmdb|tvdb):[0-9:]+)[\]}]""")

    fun external(value: String, episode: Boolean): String? {
        val id = value.lowercase().removePrefix("imdb:")
        if (!(if (episode) episodeId else movieId).matches(id)) return null
        if (!episode || id.count { it == ':' } < 2) return id
        val prefix = id.substringBeforeLast(':')
        return prefix.substringBeforeLast(':') + ":" + prefix.substringAfterLast(':').toInt() +
            ":" + id.substringAfterLast(':').toInt()
    }

    fun episode(name: String) = marker.containsMatchIn(name)
    fun quality(name: String) = when (resolution.find(name.replace('_', ' '))?.value?.lowercase()) {
        "2160p", "4k" -> 2160
        "1080p" -> 1080
        "720p" -> 720
        "480p" -> 480
        else -> 0
    }

    fun identify(name: String, episode: Boolean, supplied: String = "", season: Int? = null,
                 number: Int? = null): String? {
        external(supplied, episode)?.let { return it }
        tag.find(name)?.let { external(it.groupValues[1], episode)?.let { key -> return key } }
        val point = marker.find(name)
        val coordinate = if (episode) {
            val s = point?.groupValues?.get(1)?.toInt() ?: season ?: return null
            val e = point?.groupValues?.get(2)?.toInt() ?: number ?: return null
            if (season != null && s != season || number != null && e != number) return null
            ":$s:$e"
        } else ""
        // A bare title or an episode number without a series year is too ambiguous.
        val head = if (episode && point != null) name.take(point.range.first) else name
        val year = release.findAll(head).lastOrNull() ?: return null
        // Unknown words after a year may distinguish sequels or different works.
        val suffix = head.substring(year.range.last + 1).lowercase()
        if (breaks.split(suffix).any { it.isNotEmpty() && it !in variants }) return null
        val title = Normalizer.normalize(head.take(year.range.first), Normalizer.Form.NFKC)
            .lowercase().replace(breaks, " ").trim()
        return if (title.isBlank()) null else "name:$title:${year.value}$coordinate"
    }

    fun correction(input: String, episode: Boolean): String? {
        val value = input.trim().lowercase()
        if (value.isEmpty()) return null
        return external(value, episode) ?: value.also {
            require(it == "separate" || it.matches(Regex("""custom:[\p{L}\p{N} ._-]{1,80}""")))
        }
    }
}
