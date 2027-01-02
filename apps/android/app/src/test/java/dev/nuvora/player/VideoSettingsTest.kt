package dev.nuvora.player

import android.content.Context
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Label
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.extractor.metadata.Chapter
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VideoSettingsTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun playbackThreadReuseIsLimitedToAndroid11Shield() {
        assertTrue(needsShieldPlaybackThread(30, "NVIDIA", "SHIELD Android TV"))
        assertTrue(needsShieldPlaybackThread(30, "nvidia", "Shield TV Pro"))
        assertFalse(needsShieldPlaybackThread(31, "NVIDIA", "SHIELD Android TV"))
        assertFalse(needsShieldPlaybackThread(30, "NVIDIA", "Tablet"))
        assertFalse(needsShieldPlaybackThread(30, "Other", "SHIELD"))
    }

    @Test fun idleDecoderExpiresWithoutReleasingAnActiveDecoder() {
        val looper = android.os.Looper.getMainLooper()
        val released = mutableListOf<Int>()
        val slot = IdleDecoder<Int>(android.os.Handler(looper)) { released.add(it) }
        slot.save("avc", 1)
        assertEquals(1, slot.take("avc"))
        assertNull(slot.take("avc"))
        org.robolectric.Shadows.shadowOf(looper).idleFor(8, java.util.concurrent.TimeUnit.SECONDS)
        slot.save("avc", 2)
        org.robolectric.Shadows.shadowOf(looper).idleFor(3, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(released.isEmpty())
        org.robolectric.Shadows.shadowOf(looper).idleFor(7, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf(2), released)
        assertNull(slot.take("avc"))
    }

    @Test fun incompatibleReplacedAndTrimmedDecodersAreReleasedOnce() {
        val released = mutableListOf<Int>()
        val slot = IdleDecoder<Int>(android.os.Handler(android.os.Looper.getMainLooper())) { released.add(it) }
        slot.save("aac", 1)
        assertNull(slot.take("ac3"))
        slot.save("ac3", 2)
        slot.save("ac3", 3)
        slot.clear()
        slot.clear()
        assertNull(slot.take("ac3"))
        assertEquals(listOf(1, 2, 3), released)
    }

    @Test fun xtreamTrackValuesUseOnlyTechnicalFields() {
        val info = org.json.JSONObject("""{"video":{"codec_name":"hevc","avg_frame_rate":"24000/1001","height":2160,"color_transfer":"smpte2084"},
            "audio":{"codec_name":"dts","profile":"DTS-HD MA","channels":8,"tags":{"language":"eng"}}}""")
        assertEquals(TrackLines("2160p · HEVC (H.265) · HDR · 23.976 fps", "DTS-HD MA 7.1 ENG"), trackLines(info))
        val arrays = org.json.JSONObject("""{"video":[{"codec_name":"av1"}],"audio":[{"codec_name":"aac"},{"codec_name":"ac3"}]}""")
        assertEquals(TrackLines("AV1", "AAC  /  AC-3"), trackLines(arrays))
        assertTrue(trackLines(org.json.JSONObject("""{"video":[],"audio":[]}""")).empty)
        assertTrue(trackLines(org.json.JSONObject("""{"audio":{"codec":"https://private","language":"secret"}}""")).empty)
    }

    @Test fun timingUsesAudioClockAndKeepsCaptionAdjustmentIndependent() {
        val timing = VideoTiming(VideoSettings(250, -300))
        assertEquals(0L, timing.offsetUs(C.TRACK_TYPE_VIDEO))
        assertEquals(300000L, timing.offsetUs(C.TRACK_TYPE_TEXT))
        timing.hasAudio = true
        assertEquals(250000L, timing.offsetUs(C.TRACK_TYPE_VIDEO))
        assertEquals(550000L, timing.offsetUs(C.TRACK_TYPE_TEXT))
        timing.settings = VideoSettings(-150, 500)
        assertEquals(-150000L, timing.offsetUs(C.TRACK_TYPE_VIDEO))
        assertEquals(-650000L, timing.offsetUs(C.TRACK_TYPE_TEXT))
        assertEquals(0L, timing.offsetUs(C.TRACK_TYPE_AUDIO))
        timing.settings = VideoSettings()
        assertEquals(0L, timing.offsetUs(C.TRACK_TYPE_TEXT))
    }

    @Test fun independentVideoSettingsSurviveReopenAndRejectInvalidData() {
        val local = TrackDefaults("fr", "it", video = VideoSettings(-1000, 5000, VideoRatio.WIDE, true, 200))
        val member = TrackDefaults(video = VideoSettings(1000, -5000, VideoRatio.CINEMA, false, 130))
        TrackPreferences(context).apply {
            save("local", local)
            save("member", member)
        }
        val store = TrackPreferences(context)
        assertEquals(local, store.read("local"))
        assertEquals(member, store.read("member"))
        context.getSharedPreferences("track-defaults", Context.MODE_PRIVATE).edit {
            putString("ratio:local", "obsolete")
            putInt("audioDelay:local", -2000)
            putInt("zoom:local", 101)
            putInt("textDelay:local", 5010)
        }
        assertEquals(local.copy(video = VideoSettings(crop = true)), store.read("local"))
        store.save("local", TrackDefaults())
        assertEquals(TrackDefaults(), store.read("local"))
        assertEquals(member, store.read("member"))
    }

    @Test fun diagnosticsUseOnlyValidTransferSamplesFromThisPlayer() {
        val engine = playbackEngine(context, null, TrackDefaults())
        try {
            val info = PlaybackInfo()
            val empty = androidx.media3.common.Timeline.EMPTY
            val time = androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime(
                0, empty, 0, null, 0, empty, 0, null, 0, 0)
            fun reading(key: Int) = info.lines(context, engine).toMap()[key]
            val missing = context.getString(R.string.stats_missing)
            assertEquals(missing, reading(R.string.stats_video))
            assertEquals(missing, reading(R.string.stats_audio))
            info.onBandwidthEstimate(time, 0, 1, 2000000)
            assertEquals(missing, reading(R.string.stats_transfer))
            info.onBandwidthEstimate(time, 500, 1000000, 7000000)
            assertEquals(context.getString(R.string.stats_mbps, 16.0), reading(R.string.stats_transfer))
            assertEquals(context.getString(R.string.stats_mbps, 7.0), reading(R.string.stats_estimate))
            assertEquals(missing, PlaybackInfo().lines(context, engine).toMap()[R.string.stats_estimate])
        } finally {
            engine.release()
        }
    }

    @Test fun streamTypeUsesActiveManifestOrContainerWithoutPrintingTheUrl() {
        val uri = android.net.Uri.parse("https://example.test/secret/movie.ts?token=hidden")
        assertEquals("HLS", streamType(uri, null, "video/mp2t", true))
        assertEquals("HLS", streamType(uri, MimeTypes.APPLICATION_M3U8, null, false))
        assertEquals("MPEG-TS", streamType(uri, null, null, false))
        assertEquals("Progressive", streamType(uri, null, "video/mp4", false))
        assertEquals("MP4", containerName(uri, null, "video/mp4"))
        assertEquals("MPEG-TS", containerName(uri, null, "video/mp2t"))
        assertEquals("MPEG-DASH", streamType(uri, MimeTypes.APPLICATION_M3U8, "video/mp4", false, true))
        assertEquals("HLS", streamType(uri, MimeTypes.APPLICATION_MPD, "video/mp2t", true))
        assertEquals("MP4", containerName(android.net.Uri.parse("https://example.test/part.m4s"), null, null))
        assertNull(containerName(null, MimeTypes.APPLICATION_M3U8, null))
        assertEquals("MPEG-TS", streamType(android.net.Uri.EMPTY, null, "video/mp2t", false))
        assertNull(streamType(android.net.Uri.EMPTY, null, null, false))
    }

    @Test fun continuousBitrateUsesBufferedMediaTimeAndRetainsLastSampleDuringStalls() {
        val rate = ContinuousBitrate()
        assertNull(rate.sample(100_000, 200))
        assertEquals(4.0, rate.sample(2_000_000, 4_000))
        assertEquals(4.0, rate.sample(2_500_000, 4_000))
        assertEquals(2.0, rate.sample(3_000_000, 8_000))
        assertEquals(2.0, rate.sample(3_000_000, 8_000))
        assertEquals(2.0, rate.sample(3_000_000, 7_999))
        assertNull(rate.sample(3_500_000, 0))
        assertEquals(3.0, rate.sample(5_000_000, 4_000))
    }

    private fun chapterTracks(): Tracks {
        fun point(start: Long, name: String, hidden: Boolean = false) =
            Chapter.Builder().setStartTimeMs(start).setHidden(hidden).setTitle(Label(null, name)).build()
        val data = Metadata(point(3000, ""), point(4000, "Hidden", true), point(0, "Past"),
            point(3000, "Second"), point(11000, "End"), point(1000, "First"))
        val format = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setMetadata(data).build()
        return Tracks(listOf(Tracks.Group(TrackGroup("video", format), false,
            intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))))
    }

    @Test fun chaptersAreVisibleUniqueSortedAndRelativeToThePlaybackWindow() {
        assertTrue(chapterPoints(Tracks.EMPTY, 0, C.TIME_UNSET).isEmpty())
        assertEquals(listOf(ChapterPoint(0, "First"), ChapterPoint(2000, "Second")),
            chapterPoints(chapterTracks(), -1000L, 10000L))
        assertEquals(4, chapterPoints(chapterTracks(), 0, C.TIME_UNSET).size)
    }

    @Test fun skipRangesRequireNamedChaptersAndDoNotSkipPostCreditScenes() {
        assertTrue(skips(emptyList(), 9000).isEmpty())
        assertTrue(skips(listOf(ChapterPoint(0, "Opening scene"), ChapterPoint(8000, "Intro")), 9000).isEmpty())
        assertTrue(skips(listOf(ChapterPoint(0, "Intro", 9000)), 9000).isEmpty())
        assertTrue(skips(listOf(ChapterPoint(5000, "Credits")), C.TIME_UNSET).isEmpty())
        assertTrue(skips(listOf(ChapterPoint(3000, "Intro", 2000), ChapterPoint(4000, "Credits", 10000)), 9000).isEmpty())
        val markers = listOf(ChapterPoint(50, "INTRO"), ChapterPoint(3000, "Story"),
            ChapterPoint(6000, "Closing credits", 7500), ChapterPoint(8000, "Epilogue"))
        assertEquals(listOf(Skip(R.string.skip_intro, 50, 3000), Skip(R.string.skip_credits, 6000, 7500)),
            skips(markers, 9000))
        assertEquals(listOf(Skip(R.string.skip_credits, 8000, 9000)),
            skips(listOf(ChapterPoint(8000, "End credits")), 9000))
    }

    @Test fun chapterSelectionRechecksCommandAvailabilityAndMetadata() {
        val engine = playbackEngine(context, null, TrackDefaults())
        try {
            engine.setMediaItem(androidx.media3.common.MediaItem.fromUri("https://media.invalid/example"))
            var allowed = false
            var target = -1L
            val player = object : ForwardingPlayer(engine) {
                override fun getCurrentTracks() = chapterTracks()
                override fun isCommandAvailable(command: Int) =
                    command != Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM || allowed
                override fun seekTo(positionMs: Long) { target = positionMs }
            }
            val second = ChapterPoint(3000, "Second")
            assertFalse(player.jumpTo(second))
            allowed = true
            assertFalse(player.jumpTo(second.copy(title = "Other")))
            assertEquals(-1L, target)
            assertTrue(player.jumpTo(second))
            assertEquals(3000L, target)
            assertFalse(player.playWhenReady)
        } finally {
            engine.release()
        }
    }
}
