package dev.nuvora.player

import org.json.JSONObject
import java.util.Locale

internal data class TrackLines(val video: String = "", val audio: String = "") {
    val complete get() = video.isNotEmpty() && audio.isNotEmpty()
    val empty get() = video.isEmpty() && audio.isEmpty()
}

internal class SourceTracks(
    val known: TrackLines = TrackLines(),
    lookup: (() -> TrackLines)? = null
) {
    // A bounded automatic check and a manual card may need the same metadata.
    private val resolved by lazy {
        val found = lookup?.invoke() ?: return@lazy known
        TrackLines(found.video.ifBlank { known.video }, found.audio.ifBlank { known.audio })
    }
    val lookup: (() -> TrackLines)? = if (lookup == null) null else ({ resolved })
}

private fun JSONObject.field(vararg keys: String) =
    keys.firstNotNullOfOrNull { (opt(it) as? String)?.takeIf(String::isNotBlank) }?.lowercase(Locale.ROOT).orEmpty()

internal fun videoLine(v: JSONObject, fallback: JSONObject = v): String {
    val width = v.optInt("width", v.optInt("Width", fallback.optInt("width")))
    val height = v.optInt("height", v.optInt("Height", fallback.optInt("height")))
    val ratio = v.field("avg_frame_rate", "r_frame_rate").split('/')
    val fps = if (ratio.size == 2) (ratio[0].toDoubleOrNull() ?: 0.0) / (ratio[1].toDoubleOrNull() ?: 0.0)
        else v.optDouble("fps", v.optDouble("RealFrameRate", v.optDouble("AverageFrameRate", v.optDouble("frameRate"))))
    val codec = v.field("codec", "Codec", "codec_name", "videoCodec").ifBlank { fallback.field("videoCodec") }
    return listOfNotNull(
        when {
            height !in 1..16384 -> null
            width in 1..16384 -> "${width}×${height}"
            else -> "${height}p"
        },
        when (codec) {
            "hevc", "h265", "h.265", "dvhe", "dvh1" -> "HEVC (H.265)"
            "avc", "avc1", "h264", "h.264" -> "H.264"
            "av1", "av01" -> "AV1"
            "vp8", "vp9", "vc1", "mpeg4" -> codec.uppercase(Locale.ROOT)
            "mpeg2video" -> "MPEG-2"
            "mpeg1video" -> "MPEG-1"
            else -> null
        },
        when (v.field("range", "VideoRangeType", "VideoRange", "color_transfer")) {
            "dovi", "doviwithhdr10", "doviwithhdr10plus", "doviwithsdr", "doviwithhlg", "dv", "dolbyvision", "dolby vision" -> "Dolby Vision"
            "hdr10+", "hdr10plus" -> "HDR10+"
            "hdr10" -> "HDR10"
            "hdr", "smpte2084" -> "HDR"
            "sdr" -> "SDR"
            "hlg", "arib-std-b67" -> "HLG"
            else -> null
        },
        fps.takeIf { it > 0 && it <= 240 }?.let { "%.3f".format(Locale.ROOT,it).trimEnd('0').trimEnd('.') + " fps" }
    ).joinToString(" · ")
}

internal fun audioLine(a: JSONObject): String {
    val profile = a.field("profile", "Profile")
    val codec = a.field("codec", "Codec", "codec_name", "audioCodec")
    val language = a.field("language", "Language", "languageCode").ifEmpty { a.optJSONObject("tags")?.field("language").orEmpty() }
    val channels = a.optInt("channels", a.optInt("Channels", a.optInt("audioChannels")))
    return listOfNotNull(
        when (codec) {
            "ac3", "ac-3" -> "AC-3"
            "eac3", "eac-3", "eac3-joc", "eac-3-joc" ->
                if ("joc" in codec || "joc" in profile || "atmos" in profile) "E-AC-3 Atmos" else "E-AC-3"
            "truehd", "mlp" -> if ("atmos" in profile) "TrueHD Atmos" else "TrueHD"
            "dts", "dca", "dtshd", "dts-hd", "dts-hd-ma", "dtshdma" -> when {
                "ma" in codec || "master audio" in profile || "hd ma" in profile -> "DTS-HD MA"
                "hd" in codec || "hd" in profile -> "DTS-HD"
                else -> "DTS"
            }
            "aac", "mp2", "mp3", "alac", "flac", "opus", "vorbis" -> codec.uppercase(Locale.ROOT)
            else -> if (codec.startsWith("pcm")) "PCM" else null
        },
        when (channels) {
            1 -> "1.0"
            2 -> "2.0"
            6 -> "5.1"
            8 -> "7.1"
            in 3..32 -> "$channels ch"
            else -> null
        },
        language.takeIf { it != "und" && it.matches(Regex("[a-z]{2,3}")) }?.uppercase(Locale.ROOT)
    ).joinToString(" ")
}

internal fun List<String>.audioSummary() = filter(String::isNotBlank).distinct()
    .joinToString("  /  ", limit = 4, truncated = "…")

internal fun trackLines(info: JSONObject): TrackLines {
    val audio = info.optJSONArray("audio")
    val video = info.optJSONObject("video") ?: info.optJSONArray("video")?.optJSONObject(0)
    return TrackLines(video?.let { videoLine(it) }.orEmpty(),
        if (audio == null) info.optJSONObject("audio")?.let(::audioLine).orEmpty()
        else (0 until minOf(audio.length(),16)).mapNotNull { audio.optJSONObject(it)?.let(::audioLine) }.audioSummary())
}

// Some playlists publish only a release name. Use explicit tags as a fallback,
// never assume channel layout, language or a codec from resolution alone.
internal fun titleTracks(title: String): TrackLines {
    val name = title.replace('_', ' ')
    val video = Regex("""(?i)\b(hevc|[xh]\.?26[45]|av1|vp9)\b""").find(name)?.value
    val audio = Regex("""(?i)\b(e-?ac-?3|ac-?3|aac|truehd|dts(?:-hd(?:-ma)?)?|opus|flac)\b""").find(name)?.value
    return TrackLines(
        videoLine(JSONObject().put("height", MediaMatch.quality(name)).put("codec", video?.lowercase()?.replace("x", "h"))),
        audioLine(JSONObject().put("codec", audio?.lowercase()?.replace("e-ac", "eac")))
    )
}

internal fun xtreamTrackLines(entry: JSONObject): TrackLines {
    fun unpack(value: Any?): Any? {
        if (value !is String || value.length > 131072) return value
        return runCatching { org.json.JSONTokener(value).nextValue() }.getOrNull()
    }
    val info = unpack(entry.opt("info")) as? JSONObject ?: entry
    fun field(key: String) = unpack(info.opt(key)) ?: unpack(entry.opt(key))
    val streams = field("streams") as? org.json.JSONArray
    val rows = (0 until minOf(streams?.length() ?: 0, 64)).mapNotNull { streams?.optJSONObject(it) }
    val video = field("video") ?: rows.firstOrNull { it.optString("codec_type") == "video" } ?: info
    val audio = field("audio") ?: rows.filter { it.optString("codec_type") == "audio" }
        .takeIf { it.isNotEmpty() }?.let { org.json.JSONArray(it) } ?: info
    return trackLines(JSONObject().put("video", video).put("audio", audio))
}
