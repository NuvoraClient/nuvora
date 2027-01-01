package dev.nuvora.player

import androidx.media3.common.C
import androidx.media3.common.Format
import org.json.JSONObject
import java.net.URI

private val forcedTag = Regex("(?i)(?<![a-z0-9])forced(?![a-z0-9])")
private val hearingTag = Regex("(?i)(?<![a-z0-9])(?:sdh|cc|hearing[ ._-]*impaired|closed[ ._-]*captions?)(?![a-z0-9])")
private val captionCodec = Regex("(?i)(?<![a-z0-9])(srt|subrip|webvtt|vtt|ass|ssa|pgs|sup|hdmv_pgs_subtitle)(?![a-z0-9])")

internal data class SubtitleInfo(val forced: Boolean, val sdh: Boolean, val format: String? = null) {
    val type get() = when {
        forced -> "Forced"
        sdh -> "SDH"
        else -> "Normal"
    }

    fun details(name: String) = listOfNotNull(format, "SDH".takeIf { sdh }, "Forced".takeIf { forced })
        .filterNot { name.contains(it, true) }.joinToString(" · ")
}

internal fun subtitleInfo(name: String, url: String, data: JSONObject? = null): SubtitleInfo {
    val filename = runCatching { URI(url).path.substringAfterLast('/') }.getOrDefault("")
    val tags = listOf(name, data?.optString("lang"), data?.optString("type"), data?.optString("filename"), filename)
        .joinToString(" ")
    val format = listOfNotNull(data?.optString("format"), data?.optString("codec"), filename, tags)
        .firstNotNullOfOrNull { captionCodec.find(it)?.value?.uppercase() }
    return SubtitleInfo(
        forcedTag.containsMatchIn(tags) || data?.optBoolean("forced") == true,
        hearingTag.containsMatchIn(tags) || data?.optBoolean("sdh") == true || data?.optBoolean("hearingImpaired") == true,
        when(format) {
            "SUBRIP" -> "SRT"
            "VTT", "WEBVTT" -> "WebVTT"
            "SUP", "HDMV_PGS_SUBTITLE" -> "PGS"
            else -> format
        }
    )
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun Format.subtitleInfo(): SubtitleInfo {
    val names = labels.joinToString(" ") { it.value } + " " + label.orEmpty()
    return SubtitleInfo(
        selectionFlags and C.SELECTION_FLAG_FORCED != 0 || forcedTag.containsMatchIn(names),
        roleFlags and (C.ROLE_FLAG_CAPTION or C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND) != 0 ||
            hearingTag.containsMatchIn(names)
    )
}
