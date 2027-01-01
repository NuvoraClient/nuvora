package dev.nuvora.player

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** Explicit provider fields take precedence over release tags. Unknown is not SDR or a small file. */
internal data class SourceFacts(
    val height: Int = 0, val bytes: Long = 0, val range: String = "", val codec: String = "",
    val languages: Set<String> = emptySet(), val releaseType: String = "Unknown"
) {
    companion object {
        val releaseTypes = listOf("Remux", "Blu-ray", "WEB-DL", "WEBRip", "HDTV", "DVD", "Other", "Unknown")
        private val releaseTags = listOf(
            """(?:(?:bd|blu[ ._-]?ray|uhd|4k)[ ._-]?)?re[ ._-]?mux""", """blu[ ._-]?ray|b[dr][ ._-]?rip|bd(?:25|50|66|100)""",
            """web[ ._-]?dl""", """web[ ._-]?rip""", "hdtv", """dvd(?:[ ._-]?(?:rip|scr|r))?""",
            """hdcam|camrip|telesync|telecine|vhs(?:rip)?|screener|pdtv|sdtv"""
        ).map { Regex("""(?i)(?<![\p{L}\p{N}])(?:$it)(?![\p{L}\p{N}])""") }

        fun releaseType(name:String):String {
            val tags = name.take(4608)
            return releaseTypes.getOrNull(releaseTags.indexOfFirst { it.containsMatchIn(tags) }) ?: "Unknown"
        }

        private val pixels = Regex("""(?i)\b(\d{3,5})p\b""")
        private val dimensions = Regex("""(?i)\b\d{2,5}[x×](\d{2,5})p?\b""")
        private val ranges = Regex("""(?i)\b(?:dolby[ .-]?vision|dovi|dv|hdr10(?:\+|plus\b)|hdr10\b|hdr\b|hlg\b|sdr\b)(?![a-z0-9])""")
        private val codecs = Regex("""(?i)\b(hevc|[hx][ .-]?26[45]|avc1?|av0?1|vp9)\b""")
        private val audioTags = Regex("""\b\p{L}{2,24}\b""")
        private val aliases by lazy {
            buildMap {
                for (code in Locale.getISOLanguages()) {
                    val locale = Locale.forLanguageTag(code)
                    put(code, code)
                    runCatching { locale.isO3Language }.getOrNull()?.let { put(it, code) }
                    put(locale.getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ROOT), code)
                }
                putAll(mapOf("ger" to "de", "fre" to "fr", "dut" to "nl", "chi" to "zh",
                    "cze" to "cs", "gre" to "el", "rum" to "ro", "wel" to "cy"))
            }
        }

        fun language(code: String) = aliases[code.lowercase(Locale.ROOT)] ?: code.lowercase(Locale.ROOT)

        fun read(release: String, height: Int, bytes: Long, video: String, audio: String, needAudio: Boolean): SourceFacts {
            val name = release.take(4608).replace('_', ' ')
            fun resolution(tags: String): Int? =
                (dimensions.find(tags) ?: pixels.find(tags))?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..16384 }
            val size = resolution(video) ?: height.takeIf { it in 1..16384 } ?: resolution(name) ?: MediaMatch.quality(name)
            val range = when ((ranges.find(video) ?: ranges.find(name))?.value?.lowercase(Locale.ROOT)) {
                null -> ""
                "hdr10+", "hdr10plus" -> "HDR10+"
                "hdr10" -> "HDR10"
                "hdr" -> "HDR"
                "hlg" -> "HLG"
                "sdr" -> "SDR"
                else -> "Dolby Vision"
            }
            val codec = when (val tag = (codecs.find(video) ?: codecs.find(name))?.value?.lowercase(Locale.ROOT)) {
                null -> ""
                "av01", "av1" -> "AV1"
                "vp9" -> "VP9"
                else -> if (tag.endsWith("265") || tag == "hevc") "HEVC" else "H.264"
            }
            fun languages(tags: String, track: Boolean) = audioTags.findAll(tags).mapNotNull {
                val word = it.value
                val code = word.lowercase(Locale.ROOT)
                // Two-letter words in a film title often aren't language tags.
                if (!track && word.length == 2 && !word.all(Char::isUpperCase)) null
                else aliases[code] ?: code.takeIf { track && it.length == 3 && it !in setOf("aac","dts","pcm") }
            }.toSet()
            val voices = if (needAudio) languages(audio, true).ifEmpty { languages(name, false) } else emptySet()
            return SourceFacts(size, bytes, range, codec, voices, releaseType(name))
        }
    }
}

internal data class SourceRules(
    val mode: String = PROVIDER_FIRST, val quality: Int = 0, val maxHeight: Int = 0,
    val hdr: String = "Auto", val codec: String = "Auto", val audio: String = "",
    val maxGB: Double = 0.0, val waitSeconds: Int = 3,
    val releaseOrder: List<String> = emptyList(), val includeRemux: Boolean = false
) {
    companion object {
        const val PROVIDER_FIRST = "Provider first"
        const val BEST_MATCH = "Best match"
        const val ASK = "Always ask"
        val modes = listOf(PROVIDER_FIRST, BEST_MATCH, ASK)
        val heights = listOf(0, 2160, 1080, 720, 480)
        val ranges = listOf("Auto", "SDR", "HDR10", "HDR10+", "Dolby Vision")
        val codecs = listOf("Auto", "HEVC", "H.264", "AV1", "VP9")
        val waits = listOf(0, 1, 3, 5, 10, 15)
    }

    private val maxBytes = (maxGB * 1_000_000_000L).roundToLong()
    val limited get() = maxHeight > 0 || maxBytes > 0
    val rankedTypes get() = releaseOrder.filter { includeRemux || it != "Remux" }
    val needsTags get() = releaseOrder.isNotEmpty() || mode == BEST_MATCH || quality != 0 || maxHeight != 0 ||
        hdr != "Auto" || codec != "Auto" || audio.isNotEmpty()

    fun needsTracks(facts: SourceFacts) = (maxBytes == 0L || facts.bytes in 1..maxBytes) &&
        (maxHeight > 0 && facts.height <= maxHeight ||
            facts.height == 0 && (quality > 0 || mode == BEST_MATCH || releaseOrder.isNotEmpty()) ||
            hdr != "Auto" && facts.range.isEmpty() || codec != "Auto" && facts.codec.isEmpty() ||
            audio.isNotEmpty() && facts.languages.isEmpty())

    fun allowed(facts: SourceFacts) = (includeRemux || facts.releaseType != "Remux") &&
        (maxHeight == 0 || facts.height in 1..maxHeight) &&
        (maxBytes == 0L || facts.bytes in 1..maxBytes)

    // Lower sorts first. Equal ranks preserve the publisher's original order.
    fun rank(provider: Int, facts: SourceFacts): SourceRank? {
        if (mode == ASK || !allowed(facts)) return null
        val resolution = when {
            quality > 0 -> if (facts.height > 0) abs(quality - facts.height) else Int.MAX_VALUE
            mode == BEST_MATCH || releaseOrder.isNotEmpty() -> if (facts.height > 0) -facts.height else Int.MAX_VALUE
            else -> 0
        }
        val format = hdr == "Auto" || hdr == facts.range
        val voice = audio.isEmpty() || SourceFacts.language(audio) in facts.languages
        val encoding = codec == "Auto" || codec == facts.codec
        val type = if (releaseOrder.isEmpty()) 0 else rankedTypes.indexOf(facts.releaseType).let { if (it < 0) releaseOrder.size else it }
        val exact = type == 0 && mode == PROVIDER_FIRST && provider == 0 && resolution == 0 && format && voice && encoding
        return SourceRank(if (mode == PROVIDER_FIRST) provider else 0, resolution, type, !format, !voice, !encoding, provider, exact)
    }
}

internal data class SourceRank(
    val priority: Int, val resolution: Int, val release: Int, val rangeMiss: Boolean, val audioMiss: Boolean,
    val codecMiss: Boolean, val provider: Int, val immediate: Boolean
) : Comparable<SourceRank> {
    override fun compareTo(other: SourceRank) = compareValuesBy(this, other, SourceRank::priority,
        SourceRank::resolution, SourceRank::release, SourceRank::rangeMiss, SourceRank::audioMiss, SourceRank::codecMiss, SourceRank::provider)
}

// Retain only the best completed match and the bounded set of pending checks.
// A provider can contradict its own release label. Keep the original position
// for ties even when track replies arrive out of order.
internal class SourceRanking<T>(private val rules: SourceRules) {
    private data class Choice<T>(val item: T, val order: Long, val rank: SourceRank?)
    private var sequence = 0L
    private var confirmed: Choice<T>? = null
    private val checking = mutableMapOf<T,Choice<T>>()

    private fun Choice<T>.beats(other: Choice<T>?): Boolean {
        val score = rank ?: return false
        val current = other?.rank ?: return true
        return score < current || score == current && order < other.order
    }

    fun update(item: T, provider: Int, facts: SourceFacts, pending: Boolean = false) {
        val order = checking.remove(item)?.order ?: sequence++
        // Never race an outstanding height check against a hard limit.
        val score = if (pending && rules.maxHeight > 0) null else rules.rank(provider,facts)
        val choice = Choice(item,order,score)
        if (pending) checking[item] = choice
        else if (choice.beats(confirmed)) confirmed = choice
    }

    fun best(): Pair<T,SourceRank>? {
        var winner = confirmed
        for (option in checking.values) if (option.beats(winner)) winner = option
        return winner?.let { it.item to requireNotNull(it.rank) }
    }
}
