package dev.nuvora.player

import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import java.util.Locale

// Addons commonly mix ISO 639-2 codes and names with Media3's BCP 47 tags.
private val languageCodes by lazy {
    buildMap {
        for (code in Locale.getISOLanguages()) {
            val language = Locale.forLanguageTag(code)
            put(code, code)
            runCatching { language.isO3Language }.getOrNull()?.takeIf { it.isNotBlank() }?.let { put(it, code) }
            put(language.getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ROOT), code)
        }
        putAll(mapOf("fre" to "fr", "ger" to "de", "dut" to "nl", "chi" to "zh", "cze" to "cs",
            "gre" to "el", "rum" to "ro", "slo" to "sk", "per" to "fa", "wel" to "cy", "ice" to "is",
            "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "geo" to "ka", "mac" to "mk",
            "mao" to "mi", "may" to "ms", "tib" to "bo", "pob" to "pt", "ptbr" to "pt"))
    }
}

internal fun captionLanguage(value: String?): String {
    val tag = value.orEmpty().trim().lowercase(Locale.ROOT)
    val base = tag.substringBefore('-').substringBefore('_').substringBefore(' ')
    return languageCodes[tag] ?: languageCodes[base] ?: tag.ifBlank { "und" }
}

internal fun captionTitle(code: String): String = when {
    code == "und" -> "Other subtitles"
    code in languageCodes -> Locale.forLanguageTag(code).displayLanguage
    else -> code.replaceFirstChar { it.titlecase() }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun preferredCaptions(mode: String, parameters: TrackSelectionParameters, tracks: Tracks): String? {
    if (tracks.isEmpty || mode == TrackDefaults.OFF || mode == TrackDefaults.FORCED ||
        C.TRACK_TYPE_TEXT in parameters.disabledTrackTypes ||
        parameters.overrides.keys.any { it.type == C.TRACK_TYPE_TEXT }) return null
    val preferred = if (mode.isBlank()) parameters.preferredTextLanguages.firstOrNull() ?: return null else mode
    val code = captionLanguage(preferred)
    if (code == "und") return null
    for (group in tracks.groups) {
        if (group.type != C.TRACK_TYPE_TEXT) continue
        for (index in 0 until group.length) {
            val format = group.getTrackFormat(index)
            if (group.isTrackSupported(index) && format.selectionFlags and C.SELECTION_FLAG_FORCED == 0 &&
                captionLanguage(format.language) == code) return null
        }
    }
    return code
}
