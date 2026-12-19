package dev.nuvora.player

import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableBitArray
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VideoFormatTest {
    private fun video(transfer: Int) = Format.Builder().setSampleMimeType("video/hevc")
        .setColorInfo(ColorInfo.Builder().setColorTransfer(transfer).setColorSpace(C.COLOR_SPACE_BT2020)
            .setLumaBitdepth(10).build()).build()

    @Test fun transferSeparatesTenBitSdrFromHdr() {
        assertEquals("SDR", video(C.COLOR_TRANSFER_SDR).videoFormatName())
        assertEquals("HLG", video(C.COLOR_TRANSFER_HLG).videoFormatName())
        assertEquals("HDR10", video(C.COLOR_TRANSFER_ST2084).videoFormatName())
        assertNull(Format.Builder().build().videoFormatName())
    }

    @Test fun liveAndOnDemandCardsShowColorBesideCodecWithoutProfiles() {
        val pq = video(C.COLOR_TRANSFER_ST2084)
        val dolby = pq.buildUpon().setSampleMimeType("video/dolby-vision").setCodecs("dvhe.08.06").build()
        val frames = FrameFormat()
        frames.source = pq to "HDR10+ · Profile B"
        for (live in listOf(false, true)) {
            fun card(input: Format) = streamSummary(input, null, live, videoFormat = frames.name(input))
            assertEquals("HEVC (H.265) · SDR", card(video(C.COLOR_TRANSFER_SDR)))
            assertEquals("HEVC (H.265) · HLG", card(video(C.COLOR_TRANSFER_HLG)))
            assertEquals("HEVC (H.265) · Dolby Vision", card(dolby))
            assertEquals("HEVC (H.265) · HDR10+", card(pq))
            assertEquals("HEVC (H.265) · HDR10", streamSummary(pq, null, live))
        }
        assertEquals("Dolby Vision · Profile 8", frames.name(dolby))
        assertEquals("HDR10+ · Profile B", frames.name(pq))
    }

    @Test fun dolbyProfileIsSeparateFromLevelAndBaseCodec() {
        val base = video(C.COLOR_TRANSFER_ST2084).buildUpon().setSampleMimeType("video/dolby-vision")
        for ((tag, codec, profile) in listOf(
                Triple("dvhe.05.06", "HEVC (H.265)", 5), Triple("hvc1.2.4, DVH1.08.09", "HEVC (H.265)", 8),
                Triple("dvav.09.04", "AVC (H.264)", 9), Triple("dav1.10.06", "AV1", 10))) {
            val video = base.setCodecs(tag).build()
            assertEquals(codec, streamCodec(video.sampleMimeType, video.codecs))
            assertEquals("Dolby Vision · Profile $profile", video.videoFormatName())
        }
        assertEquals("Dolby Vision", base.setCodecs(null).build().videoFormatName())
    }

    private fun metadata(curve: Boolean): ByteBuffer {
        val bytes = ByteArray(72)
        val bits = ParsableBitArray(bytes)
        bits.putInt(0xb5003c, 24)
        bits.putInt(0x000104, 24)
        bits.putInt(1, 8)
        bits.putInt(1, 2)
        bits.putInt(if (curve) 1000 else 0, 27)
        bits.skipBits(1 + 68)
        bits.putInt(9, 4)
        bits.skipBits(9 * 24 + 10 + 1)
        if (curve) {
            bits.putInt(1, 1)
            bits.skipBits(24)
            bits.putInt(2, 4)
        }
        return ByteBuffer.wrap(bytes)
    }

    @Test fun hevcPrefixSeiWorksWithoutHdr10PlusDecoderSupport() {
        val data = ByteBuffer.allocateDirect(512)
        data.put(byteArrayOf(0,0,0,1, 0x40,1,6, 0,0,1, 0x4e,1, 4,72))
        var zeros = 0
        for (byte in metadata(true).array()) {
            if (zeros == 2 && byte.toInt() in 0..3) {
                data.put(3)
                zeros = 0
            }
            data.put(byte)
            zeros = if (byte.toInt() == 0) zeros + 1 else 0
        }
        data.put(byteArrayOf(-128, 0,0,0,1, 0x26,1))
        val end = data.position()
        assertEquals("HDR10+ · Profile B", hevcMetadata(data))
        assertEquals(end, data.position())
        assertEquals(512, data.limit())
        for (n in 0..end) hevcMetadata(data.apply { position(n) })
        assertNull(hevcMetadata(ByteBuffer.allocate(9000).apply { position(9000) }))
    }

    @Test fun dynamicMetadataFollowsTheActiveFormatWithoutMutatingDecoderBuffers() {
        val frames = FrameFormat()
        val pq = video(C.COLOR_TRANSFER_ST2084)
        for (curve in listOf(false, true)) {
            val buffer = metadata(curve)
            val output = MediaFormat().apply { setByteBuffer(MediaFormat.KEY_HDR10_PLUS_INFO, buffer) }
            frames.frame(pq, output)
            assertEquals(if (curve) "HDR10+ · Profile B" else "HDR10+ · Profile A", frames.name(pq))
            assertEquals(0, buffer.position())
            assertEquals("HLG", frames.name(video(C.COLOR_TRANSFER_HLG)))
        }
        frames.frame(pq, MediaFormat())
        assertEquals("HDR10", frames.name(pq))
        assertNull(hdr10Plus(ByteBuffer.allocate(20)))
        for (length in 0..72) hdr10Plus(metadata(true).apply { limit(length) })
    }
}
