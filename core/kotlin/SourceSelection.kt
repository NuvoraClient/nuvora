package dev.nuvora.player

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** Explicit provider fields take precedence over release tags. Unknown is not SDR or a small file. */
internal data class SourceFacts(
    val height: Int = 0, val bytes: Long = 0, val range: String = "", val codec: String = "",
    val languages: Set<String> = emptySet()
) {
    companion object {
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
            return SourceFacts(size, bytes, range, codec, voices)
        }
    }
}

internal data class SourceRules(
    val mode: String = PROVIDER_FIRST, val quality: Int = 0, val maxHeight: Int = 0,
    val hdr: String = "Auto", val codec: String = "Auto", val audio: String = "",
    val maxGB: Double = 0.0, val waitSeconds: Int = 3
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
    val needsTags get() = mode == BEST_MATCH || quality != 0 || maxHeight != 0 ||
        hdr != "Auto" || codec != "Auto" || audio.isNotEmpty()

    fun needsTracks(facts: SourceFacts) = (maxBytes == 0L || facts.bytes in 1..maxBytes) &&
        (facts.height == 0 && (maxHeight > 0 || quality > 0 || mode == BEST_MATCH) ||
            hdr != "Auto" && facts.range.isEmpty() || codec != "Auto" && facts.codec.isEmpty() ||
            audio.isNotEmpty() && facts.languages.isEmpty())

    fun allowed(facts: SourceFacts) = (maxHeight == 0 || facts.height in 1..maxHeight) &&
        (maxBytes == 0L || facts.bytes in 1..maxBytes)

    // Lower sorts first. Equal ranks preserve the publisher's original order.
    fun rank(provider: Int, facts: SourceFacts): SourceRank? {
        if (mode == ASK || !allowed(facts)) return null
        val resolution = when {
            quality > 0 -> if (facts.height > 0) abs(quality - facts.height) else Int.MAX_VALUE
            mode == BEST_MATCH -> -facts.height
            else -> 0
        }
        val format = hdr == "Auto" || hdr == facts.range
        val voice = audio.isEmpty() || SourceFacts.language(audio) in facts.languages
        val encoding = codec == "Auto" || codec == facts.codec
        val exact = mode == PROVIDER_FIRST && provider == 0 && resolution == 0 && format && voice && encoding
        return SourceRank(if (mode == PROVIDER_FIRST) provider else 0, resolution, !format, !voice, !encoding, provider, exact)
    }
}

internal data class SourceRank(
    val priority: Int, val resolution: Int, val rangeMiss: Boolean, val audioMiss: Boolean,
    val codecMiss: Boolean, val provider: Int, val immediate: Boolean
) : Comparable<SourceRank> {
    override fun compareTo(other: SourceRank) = compareValuesBy(this, other, SourceRank::priority,
        SourceRank::resolution, SourceRank::rangeMiss, SourceRank::audioMiss, SourceRank::codecMiss, SourceRank::provider)
}
