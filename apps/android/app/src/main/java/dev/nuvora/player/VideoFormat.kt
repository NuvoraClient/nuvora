package dev.nuvora.player

import android.media.MediaFormat
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableBitArray
import java.nio.ByteBuffer

private val dolbyTag = Regex("""(?:^|,)\s*(dvhe|dvh1|dvav|dva1|dav1)(?:\.(\d{1,2}))?(?=\.|,|\s|$)""",
    RegexOption.IGNORE_CASE)

internal fun dolbyCodec(codecs: String?) = codecs?.let { dolbyTag.find(it)?.groupValues }

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun Format.videoFormatName(plus: String? = null): String? {
    val tag = dolbyCodec(codecs)
    if (sampleMimeType == "video/dolby-vision" || tag != null) {
        val profile = tag?.get(2)?.toIntOrNull()
        return if (profile == null) "Dolby Vision" else "Dolby Vision · Profile $profile"
    }
    if (plus != null) return plus
    return when (colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_HLG -> "HLG"
        C.COLOR_TRANSFER_ST2084 -> if (colorInfo?.hdrStaticInfo != null ||
            colorInfo?.colorSpace == C.COLOR_SPACE_BT2020 && colorInfo?.lumaBitdepth == 10)
            "HDR10" else "HDR (PQ)"
        C.COLOR_TRANSFER_SDR, C.COLOR_TRANSFER_SRGB, C.COLOR_TRANSFER_GAMMA_2_2 -> "SDR"
        else -> null
    }
}

// ST 2094-40, application 4. A and B differ in the target luminance and
// tone mapping curve, not the application version. Never advance the codec's buffer.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun hdr10Plus(buffer: ByteBuffer): String? {
    if (buffer.remaining() !in 7..1024) return null
    val bytes = ByteArray(buffer.remaining())
    buffer.duplicate().get(bytes)
    val bits = ParsableBitArray(bytes)
    if (bits.readBits(24) != 0xb5003c || bits.readBits(24) != 0x000104) return null
    val generic = "HDR10+"
    if (bits.readBits(8) != 1 || bits.bitsLeft() < 115 || bits.readBits(2) != 1) return generic
    val target = bits.readBits(27)
    if (bits.readBit()) return generic
    bits.skipBits(4 * 17) // MaxSCL and average MaxRGB
    val percentiles = bits.readBits(4)
    if (bits.bitsLeft() < 24 * percentiles + 13) return generic
    bits.skipBits(24 * percentiles + 10)
    if (bits.readBit()) return generic // mastering display peak luminance grid
    val curve = bits.readBit()
    if (!curve && target == 0) return "HDR10+ · Profile A"
    if (!curve || target == 0 || bits.bitsLeft() < 29) return generic
    bits.skipBits(24) // knee point
    val anchors = bits.readBits(4)
    return if (anchors > 0 && bits.bitsLeft() >= 10 * anchors + 1) "HDR10+ · Profile B" else generic
}

// The frame callback runs on the playback thread. Publish only the derived
// label, scoped to this input format, never the vendor's buffer or MediaFormat.
internal class FrameFormat {
    @Volatile var source: Pair<Format, String>? = null
    private var lastInput: Format? = null
    private var lastOutput: MediaFormat? = null
    @Volatile private var detected: Pair<Format, String>? = null

    fun frame(input: Format, output: MediaFormat?) {
        if (Build.VERSION.SDK_INT < 29) return
        if (input === lastInput && output === lastOutput) return
        lastInput = input
        lastOutput = output
        val label = runCatching { output?.getByteBuffer(MediaFormat.KEY_HDR10_PLUS_INFO)?.let(::hdr10Plus) }
            .getOrNull()
        detected = label?.let { input to it }
    }

    fun name(input: Format): String? = input.videoFormatName(
        source?.takeIf { it.first == input }?.second ?: detected?.takeIf { it.first == input }?.second
    )
}
