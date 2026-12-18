package dev.nuvora.player

import android.content.Context
import android.media.MediaCodecInfo.CodecProfileLevel
import android.view.Display
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OutputTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val original = OutputMode(10, 3840, 2160, 59.94006f)
    private val film = original.copy(id = 1, hz = 24f)
    private val fractional = film.copy(id = 2, hz = 23.976025f)
    private val hd = OutputMode(3, 1920, 1080, 120f)
    private val modes = listOf(original, film, fractional, hd)

    @Test fun matchingRespectsFractionalCadenceAndTheCurrentDisplaySize() {
        fun match(fps: Float) = matchMode(DisplayMatch.RATE, original, modes, 1920, 1080, fps)
        assertEquals(film, match(24f))
        assertEquals(fractional, match(24000f / 1001))
        assertEquals(original, match(29.97f))
        assertNull(match(30f))
        assertNull(match(25f))
        assertEquals(hd, matchMode(DisplayMatch.SOURCE, original, modes, 1920, 1080, 24f))
        assertEquals(fractional, matchMode(DisplayMatch.SOURCE, original, modes, 1920, 1080, 23.976f))
        assertEquals(film, matchMode(DisplayMatch.SOURCE, original, modes, 320, 180, 24f))
    }

    @Test fun missingRatePreservesRefreshAndOffOrSeamlessNeverForcesAMode() {
        for (rate in listOf(-1f, 0f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(original, matchMode(DisplayMatch.SOURCE, original, modes, 1920, 1080, rate))
        }
        for (setting in listOf(DisplayMatch.OFF, DisplayMatch.SEAMLESS))
            assertNull(matchMode(setting, original, modes, 1920, 1080, 24f))
        assertNull(matchMode(DisplayMatch.SOURCE, original, emptyList(), 1920, 1080, 24f))
    }

    @Test fun hardwareAndSoftwarePreferencesPreserveSecureCandidatesAndFallbackOrder() {
        fun codec(name: String, hardware: Boolean) = MediaCodecInfo.newInstance(
            name, MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H264, null, hardware, !hardware, hardware, false, true)
        val soft = codec("software", false)
        val first = codec("first", true)
        val last = codec("last", true)
        val ordered = listOf(first, soft, last)
        val base = MediaCodecSelector { _, secure, tunneled ->
            assertTrue(secure)
            assertTrue(tunneled)
            ordered
        }
        fun candidates(preference: Decoder, mime: String = MimeTypes.VIDEO_H264) =
            preference.selector(base).getDecoderInfos(mime, true, true)
        assertEquals(ordered, candidates(Decoder.AUTO))
        assertEquals(listOf(first, last, soft), candidates(Decoder.HARDWARE))
        assertEquals(listOf(soft, first, last), candidates(Decoder.SOFTWARE))
        assertEquals(ordered, candidates(Decoder.HARDWARE, MimeTypes.AUDIO_AAC))
    }

    @Test fun aPassthroughOnlyRouteKeepsTheOriginalMode() {
        fun audio(type: String, selected: Boolean, support: Int = C.FORMAT_HANDLED) =
            Tracks.Group(TrackGroup(type, Format.Builder().setSampleMimeType(type).build()), false,
                intArrayOf(support), booleanArrayOf(selected))
        val encoded = audio(MimeTypes.AUDIO_AC3, true)
        val alternative = audio(MimeTypes.AUDIO_AAC, false)
        val unsupported = audio(MimeTypes.AUDIO_AAC, false, C.FORMAT_UNSUPPORTED_TYPE)
        assertTrue(Tracks.EMPTY.canSwitchDisplay(null, false))
        assertTrue(Tracks(listOf(encoded)).canSwitchDisplay(C.ENCODING_PCM_16BIT, true))
        assertFalse(Tracks(listOf(encoded)).canSwitchDisplay(C.ENCODING_AC3, false))
        assertFalse(Tracks(listOf(encoded, unsupported)).canSwitchDisplay(C.ENCODING_AC3, false))
        assertTrue(Tracks(listOf(encoded, alternative)).canSwitchDisplay(C.ENCODING_AC3, false))
        assertFalse(Tracks(listOf(encoded, alternative)).canSwitchDisplay(C.ENCODING_AC3, true))
    }

    @Test fun pcmOnlyRefusesEncodedAudioAndAllowsDecodedSamples() {
        val sink = PcmSink(DefaultAudioSink.Builder(context).build())
        fun format(type: String) = Format.Builder().setSampleMimeType(type).setChannelCount(2)
            .setSampleRate(48000).setPcmEncoding(C.ENCODING_PCM_16BIT).build()
        assertTrue(sink.supportsFormat(format(MimeTypes.AUDIO_RAW)))
        for (mime in listOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_TRUEHD)) {
            assertFalse(sink.supportsFormat(format(mime)))
            assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(format(mime)))
        }
    }

    @Test fun missingAndObsoleteSettingsUseThePlatformDefaults() {
        val store = TrackPreferences(context)
        context.getSharedPreferences("track-defaults", Context.MODE_PRIVATE).edit {
            putString("match:local", "obsolete")
            putString("decoder:local", "invalid")
        }
        assertEquals(OutputSettings(), store.read("local").output)
        for (match in DisplayMatch.entries) {
            val defaults = TrackDefaults(output = OutputSettings(match))
            val player = playbackEngine(context, null, defaults)
            try {
                assertEquals(if (match == DisplayMatch.OFF) C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                    else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS, player.videoChangeFrameRateStrategy)
            } finally { player.release() }
        }
    }

    @Test fun outputReadingsFollowTheActiveDecoderAndRouteAndRetainTheFirstStart() {
        val player = playbackEngine(context, null, TrackDefaults())
        try {
            val info = PlaybackInfo()
            fun data() = info.lines(context, player).toMap()
            val empty = Timeline.EMPTY
            fun event(ms: Long) = AnalyticsListener.EventTime(
                ms, empty, 0, null, 0, empty, 0, null, 0, 0)
            val now = android.os.SystemClock.elapsedRealtime()
            val first = event(now + 321)
            info.onIsPlayingChanged(first, true)
            info.onIsPlayingChanged(event(now + 400), false)
            info.onIsPlayingChanged(event(now + 800), true)
            assertEquals("321 ms", data()[R.string.stats_start])
            info.onVideoDecoderInitialized(first, "test.decoder", 0, 0)
            assertEquals("test.decoder", data()[R.string.video_decoder])
            info.onVideoDecoderReleased(first, "test.decoder")
            assertNull(data()[R.string.video_decoder])
            fun track(encoding: Int) = AudioSink.AudioTrackConfig(encoding, 48000, 12, false, false, 4096)
            val previous = track(C.ENCODING_AC3)
            info.onAudioTrackInitialized(first, previous)
            assertEquals("AC3", data()[R.string.audio_output])
            info.onAudioTrackInitialized(first, track(C.ENCODING_PCM_16BIT))
            info.onAudioTrackReleased(first, previous)
            assertEquals("PCM-16", data()[R.string.audio_output])
            info.onAudioDisabled(first, DecoderCounters())
            assertNull(data()[R.string.audio_output])
        } finally { player.release() }
    }

    @Test fun hdrDiagnosticsDistinguishTenBitSdrAndDecodeProfilesFromDisplayTypes() {
        assertEquals("Dolby Vision", hdrName(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION))
        assertEquals("HLG", hdrName(Display.HdrCapabilities.HDR_TYPE_HLG))
        assertEquals("HDR10+", hdrName(Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS))
        assertNull(hdrName(0))
        assertNull(hdrProfile(MimeTypes.VIDEO_H265, CodecProfileLevel.HEVCProfileMain10))
        assertEquals("HEVC HDR10", hdrProfile(MimeTypes.VIDEO_H265, CodecProfileLevel.HEVCProfileMain10HDR10))
        assertEquals("AV1 HDR10+", hdrProfile(MimeTypes.VIDEO_AV1, CodecProfileLevel.AV1ProfileMain10HDR10Plus))
    }
}
