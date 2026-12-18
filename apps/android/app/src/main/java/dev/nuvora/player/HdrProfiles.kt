package dev.nuvora.player

import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import androidx.media3.common.MimeTypes

// Enumerating codec profiles can block on vendor services. Only run on a
// worker when diagnostics are requested. These are advertised capabilities.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun hdrDecoderProfiles(): Set<String> = buildSet {
    for (codec in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
        if (codec.isEncoder) continue
        for (type in codec.supportedTypes) {
            if (type == MimeTypes.VIDEO_DOLBY_VISION) add("Dolby Vision")
            if (type != MimeTypes.VIDEO_H265 && type != MimeTypes.VIDEO_AV1 && type != MimeTypes.VIDEO_VP9) continue
            val levels = runCatching { codec.getCapabilitiesForType(type).profileLevels }.getOrNull() ?: continue
            for (level in levels) hdrProfile(type, level.profile)?.let { add(it) }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun hdrProfile(type: String, profile: Int): String? = when (type) {
    MimeTypes.VIDEO_H265 -> when (profile) {
        CodecProfileLevel.HEVCProfileMain10HDR10 -> "HEVC HDR10"
        CodecProfileLevel.HEVCProfileMain10HDR10Plus -> "HEVC HDR10+"
        else -> null
    }
    MimeTypes.VIDEO_AV1 -> when (profile) {
        CodecProfileLevel.AV1ProfileMain10HDR10 -> "AV1 HDR10"
        CodecProfileLevel.AV1ProfileMain10HDR10Plus -> "AV1 HDR10+"
        else -> null
    }
    MimeTypes.VIDEO_VP9 -> when (profile) {
        CodecProfileLevel.VP9Profile2HDR, CodecProfileLevel.VP9Profile3HDR -> "VP9 HDR"
        CodecProfileLevel.VP9Profile2HDR10Plus, CodecProfileLevel.VP9Profile3HDR10Plus -> "VP9 HDR10+"
        else -> null
    }
    else -> null
}
