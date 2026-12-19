package dev.nuvora.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.container.NalUnitUtil
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.SampleStream
import java.nio.ByteBuffer

// Some devices decode only the HDR10 base image. Check the prefix SEI in
// clear HEVC keyframes before the decoder discards dynamic metadata.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class HdrSamples(val source: SampleStream, private val frames: FrameFormat) : SampleStream by source {
    private var format: Format? = null
    private var attempts = 0

    override fun readData(holder: FormatHolder, buffer: DecoderInputBuffer, flags: Int): Int {
        val result = source.readData(holder, buffer, flags)
        if (result == C.RESULT_FORMAT_READ) {
            format = holder.format?.takeIf { it.sampleMimeType == MimeTypes.VIDEO_H265 }
            attempts = 0
            frames.source = null
        }
        val input = format ?: return result
        if (result != C.RESULT_BUFFER_READ || !buffer.isKeyFrame || buffer.isEncrypted ||
            flags and (SampleStream.FLAG_PEEK or SampleStream.FLAG_OMIT_SAMPLE_DATA) != 0) return result
        val data = buffer.data ?: return result
        val label = hevcMetadata(data)
        if (label != null) frames.source = input to label
        if (label != null || ++attempts >= 3) format = null
        return result
    }
}

// Media3 supplies Annex B samples in write mode. Search a bounded copy and
// leave the decoder input, including its limit and position, untouched.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun hevcMetadata(data: ByteBuffer): String? {
    val bytes = ByteArray(minOf(data.position(), 8192))
    data.duplicate().apply { flip(); get(bytes) }
    var start = NalUnitUtil.findNalUnit(bytes, 0, bytes.size, BooleanArray(3))
    while (start + 5 < bytes.size) {
        val type = (bytes[start + 3].toInt() shr 1) and 63
        if (type < 32) break
        val end = NalUnitUtil.findNalUnit(bytes, start + 5, bytes.size, BooleanArray(3))
        if (type == 39) {
            val sei = bytes.copyOfRange(start + 5, end)
            val limit = NalUnitUtil.unescapeStream(sei, sei.size)
            var cursor = 0
            fun number(): Int? {
                var value = 0
                while (cursor < limit) {
                    val part = sei[cursor++].toInt() and 255
                    value += part
                    if (part != 255) return value
                }
                return null
            }
            while (cursor < limit) {
                val kind = number() ?: break
                val size = number() ?: break
                if (size > limit - cursor) break
                if (kind == 4) hdr10Plus(ByteBuffer.wrap(sei, cursor, size))?.let { return it }
                cursor += size
            }
        }
        start = end
    }
    return null
}
