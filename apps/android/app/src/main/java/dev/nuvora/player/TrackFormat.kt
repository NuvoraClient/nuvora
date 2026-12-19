package dev.nuvora.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.FileTypes
import androidx.media3.common.MimeTypes
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import java.util.Locale

// A transport stream inside an HLS playlist is still delivered over HLS.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun streamType(uri: Uri?, mime: String?, container: String?, hls: Boolean, dash: Boolean = false): String? {
    if (dash) return Delivery.DASH.label
    if (hls) return Delivery.HLS.label
    if (mime == MimeTypes.APPLICATION_MPD || container == MimeTypes.APPLICATION_MPD) return Delivery.DASH.label
    if (mime == MimeTypes.APPLICATION_M3U8 || container == MimeTypes.APPLICATION_M3U8) return Delivery.HLS.label
    val path = uri?.lastPathSegment
    if (path?.endsWith(".mpd", true) == true) return Delivery.DASH.label
    if (path?.endsWith(".m3u8", true) == true) return Delivery.HLS.label
    return when (containerName(uri, mime, container)) {
        Delivery.TS.label -> Delivery.TS.label
        null -> if (uri == null || uri == Uri.EMPTY) null else "Progressive"
        else -> "Progressive"
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun containerName(uri: Uri?, mime: String?, container: String?): String? {
    val type = FileTypes.inferFileTypeFromMimeType(container)
        .takeUnless { it == FileTypes.UNKNOWN } ?: FileTypes.inferFileTypeFromMimeType(mime)
        .takeUnless { it == FileTypes.UNKNOWN } ?: uri?.let(FileTypes::inferFileTypeFromUri)
    return when (type) {
        FileTypes.TS -> "MPEG-TS"
        FileTypes.PS -> "MPEG-PS"
        FileTypes.MP4 -> "MP4"
        FileTypes.MATROSKA -> if (container?.endsWith("/webm") == true) "WebM" else "Matroska"
        FileTypes.AVI -> "AVI"
        FileTypes.FLV -> "FLV"
        FileTypes.MP3 -> "MP3"
        FileTypes.ADTS -> "AAC (ADTS)"
        FileTypes.FLAC -> "FLAC"
        FileTypes.OGG -> "Ogg"
        FileTypes.WAV -> "WAV"
        else -> if (uri?.lastPathSegment?.endsWith(".m4s", true) == true) "MP4" else null
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun streamBitrate(video: Format?, audio: Format?, estimated: Double?): String? {
    val declared = (video ?: audio)?.bitrate ?: -1
    return when {
        declared > 0 -> "%.2f Mbps".format(Locale.ROOT, declared / 1e6)
        estimated != null -> "≈ %.2f Mbps".format(Locale.ROOT, estimated)
        else -> null
    }
}

internal fun Tracks.active(type:Int):Format? = groups.firstNotNullOfOrNull { group ->
    if(group.type!=type) null else (0 until group.length).firstOrNull { group.isTrackSelected(it) }
        ?.let { group.getTrackFormat(it) }
}

internal fun Format.trackDetails():String {
    val mime=if(sampleMimeType=="application/x-media3-cues") codecs?.substringBefore(',') else sampleMimeType
    val codec=when {
        mime=="audio/eac3-joc" -> "E-AC-3 Atmos"
        mime=="audio/eac3" -> "E-AC-3"
        mime=="audio/ac3" -> "AC-3"
        mime=="audio/vnd.dts.hd" && (codecs.equals("dtsl",true) ||
            label?.contains(Regex("""(?i)dts[ .-]*hd[ .-]*(ma|master audio)"""))==true) -> "DTS-HD MA"
        mime=="audio/vnd.dts.hd" -> "DTS-HD"
        mime=="audio/vnd.dts" -> "DTS"
        mime=="application/pgs" -> "PGS"
        mime=="application/x-subrip" -> "SRT"
        mime=="text/vtt" || mime=="application/x-mp4-vtt" -> "WebVTT"
        mime=="text/x-ssa" -> "ASS/SSA"
        mime=="application/x-quicktime-tx3g" -> "TX3G"
        mime=="application/ttml+xml" -> "TTML"
        mime=="application/x-media3-cues" -> null
        mime == "video/dolby-vision" || dolbyCodec(codecs) != null ->
            listOfNotNull(streamCodec(mime, codecs), videoFormatName()).joinToString(" · ")
        else -> streamCodec(mime,codecs) ?: mime?.substringAfter('/')?.uppercase(Locale.ROOT)
    }
    val audio=when(channelCount) {
        1 -> "1.0"
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        else -> if(channelCount>0) "$channelCount ch" else null
    }
    return listOfNotNull(codec,audio).joinToString(" ")
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun streamSummary(video: Format?, audio: Format?, live: Boolean, estimated: Double? = null,
                           fps: Float? = null, videoFormat: String? = video?.videoFormatName()): String = buildList {
    if(video!=null) {
        if(video.width>0 && video.height>0) add("${video.width}×${video.height}")
        val codec = streamCodec(video.sampleMimeType, video.codecs)
            ?: video.sampleMimeType?.takeUnless { it == "video/dolby-vision" }?.substringAfter('/')?.uppercase(Locale.ROOT)
        add(listOfNotNull(codec, videoFormat?.substringBefore(" · Profile ")).joinToString(" · "))
        val rate=video.frameRate.takeIf { it>0 } ?: fps
        if(rate!=null && rate>0) add("%.2f".format(Locale.ROOT,rate).removeSuffix(".00")+" fps")
    }
    if(audio!=null) add(audio.trackDetails())
    if (live) streamBitrate(video, audio, estimated)?.let { add(it) }
}.filter(String::isNotBlank).joinToString("   ·   ")
