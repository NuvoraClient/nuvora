package dev.nuvora.player

import java.text.Normalizer

// Episode files have different URLs, hashes and sizes. Compare the release information
// that remains after the episode number and title, retaining format and group names.
internal object EpisodeRelease {
    private val point = Regex("""(?i)(?<![\p{L}\p{N}])(?:s(\d{1,4})[ ._-]*e|(\d{1,4})x)(\d{1,5})(?!\d)""")
    private val size = Regex("""(?i)\b\d+(?:[.,]\d+)?\s*[kmgt]i?b\b""")
    private val rate = Regex("""(?i)~?\d+(?:[.,]\d+)?\s*[kmg](?:bps|b/s)""")
    private val peers = Regex("""(?:👤|👥)\s*\d+""")
    private val extension = Regex("""(?i)\.(?:mkv|mp4|avi|m4v|webm|ts)$""")
    private val separators = Regex("""[^\p{L}\p{N}+]+""")
    private val format = Regex("""\b(?:2160p|1080[pi]|720p|480p|4k|uhd|hdr10\+?|hdr|sdr|dv|dolby vision|blu ?ray|remux|web ?(?:dl|rip)|hdtv|hevc|[xh] ?26[45]|av1|aac|ddp?|eac3|ac3|truehd|dts|atmos)\b""")
    private val quality = Regex("""\b(?:2160p|1080[pi]|720p|480p|4k|uhd)\b""")

    private fun words(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
        .lowercase().replace("&", " and ").replace(separators, " ").trim()

    fun describe(text: String, season: Int, number: Int, title: String, label: String = ""): String? {
        val parts = linkedSetOf<String>()
        val episodeTitle = words(title)
        // The addon label can distinguish two debrid services offering the same file.
        val labels = label.lines().toSet()
        for (line in text.lineSequence()) {
            if ("://" in line || '?' in line) continue
            val clean = line.trim().replace(rate, " ").replace(size, " ").replace(peers, " ").trim().replace(extension, "")
            val marker = point.find(clean)
            var end = 0
            // Some providers repeat the episode code in both the title and filename.
            for (match in generateSequence(marker) { it.next() }) {
                val (s, x, e) = match.destructured
                if ((s.ifBlank { x }).toInt() != season || e.toInt() != number) return null
                end = match.range.last + 1
            }
            val tail = words(clean.substring(end))
            var tags = tail.removePrefix("$episodeTitle ").takeUnless { it == episodeTitle }.orEmpty()
            if (marker != null) {
                // A localized catalog title need not appear verbatim in a release filename.
                if (tags == tail) quality.find(tags)?.let { tags = tags.substring(it.range.first) }
                val prefix = words(clean.substring(0, marker.range.first))
                if (prefix.isNotBlank()) parts.add(prefix)
            }
            if (tags.isNotEmpty() && (marker != null || line in labels || format.containsMatchIn(tags)))
                parts.add(tags)
        }
        return parts.joinToString("|")
    }

    // A provider name or a resolution alone cannot identify a particular release.
    fun distinctRelease(description: String): Boolean {
        val formats = format.findAll(description).map { it.value }.toSet()
        return formats.size >= 2 || description.split('|').any { line ->
            val resolution = quality.find(line) ?: return@any false
            line.substring(resolution.range.last + 1).isNotBlank()
        }
    }
}
