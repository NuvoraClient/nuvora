package dev.nuvora.player

import android.app.Activity
import android.os.Looper
import android.view.KeyEvent
import android.widget.Button
import androidx.core.view.descendants
import androidx.media3.common.*
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.extractor.metadata.Chapter
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], qualifiers="w960dp-h540dp-land-television")
class EpisodePromptTest {
    private class EpisodePlayer(engine: Player) : ForwardingPlayer(engine) {
        var position = 0L
        var seeks = 0
        var finalCredits = true
        override fun getCurrentPosition() = position
        override fun getDuration() = 100000L
        override fun getPlaybackState() = if (position == duration) Player.STATE_ENDED else Player.STATE_READY
        override fun getPlayWhenReady() = true
        override fun isPlaying() = playbackState == Player.STATE_READY
        override fun isCommandAvailable(command: Int) = true
        override fun getCurrentTimeline() = SinglePeriodTimeline(duration * 1000, true, false, false, null, MediaItem.EMPTY)
        override fun getCurrentPeriodIndex() = 0
        override fun seekTo(positionMs: Long) { position = positionMs; seeks++ }
        override fun getCurrentTracks(): Tracks {
            fun marker(start: Long, name: String) = Chapter.Builder().setStartTimeMs(start).setTitle(Label(null,name)).build()
            val data = Metadata(marker(0,"Intro"), marker(5000,"Story"), marker(87000,"Credits"),
                marker(91000,"Scene"), marker(96500,"Preview"), marker(98000,if (finalCredits) "Credits" else "Scene"))
            val format = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setMetadata(data).build()
            return Tracks(listOf(Tracks.Group(TrackGroup("video",format),false,
                intArrayOf(C.FORMAT_HANDLED),booleanArrayOf(true))))
        }
    }

    private var advances = 0
    private lateinit var video: VideoView
    private lateinit var source: EpisodePlayer
    private lateinit var prompts: ChapterSkip

    private fun player(next: Boolean = true, modes: Map<Segment,SkipMode> = emptyMap(), test: () -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val engine = playbackEngine(activity,null,TrackDefaults())
            video = VideoView(activity,false)
            activity.setContentView(video)
            controller.windowFocusChanged(true)
            source = EpisodePlayer(engine)
            video.setControllerAnimationEnabled(false)
            video.player = source
            video.requestFocusFromTouch()
            shadowOf(Looper.getMainLooper()).idle()
            video.hideController()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(video.isControllerFullyVisible)
            val following = if (next) Episode(1,1,"Another episode",1,2) else null
            prompts = ChapterSkip(Design(activity),source,video,null,next,modes,following,{ null }) { advances++ }
            try { test() } finally {
                prompts.release()
                video.player = null
                engine.release()
            }
        }
    }

    private fun at(ms: Long) {
        source.position = ms
        prompts.onEvents(source,Player.Events(FlagSet.Builder().add(Player.EVENT_TRACKS_CHANGED).build()))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun labels() = video.descendants.filterIsInstance<Button>().filter { it.isShown }
        .map { it.text.toString().substringBefore(" ·") }.filter { it.startsWith("Skip") || it=="Play next" }.toList()

    private fun key(code: Int = KeyEvent.KEYCODE_DPAD_CENTER) {
        assertTrue(video.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,code)))
        assertTrue(video.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,code)))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun firstSelectSkipsOrAdvancesWithoutOpeningTransport() = player {
        at(1000)
        assertEquals(listOf("Skip intro"),labels())
        key()
        assertEquals(5000L,source.position)
        assertEquals(1,source.seeks)
        assertFalse(video.isControllerFullyVisible)
        at(98000)
        assertEquals(listOf("Play next"),labels())
        key()
        assertEquals(1,advances)
        assertEquals(1,source.seeks)
        assertFalse(video.isControllerFullyVisible)
    }

    @Test fun skipKeepsTheSceneAndPreviewSeparateFromFinalCredits() = player {
        at(88000)
        assertEquals(listOf("Skip credits"),labels())
        key(KeyEvent.KEYCODE_ENTER)
        assertEquals(91000L,source.position)
        assertTrue(labels().isEmpty())
        at(97000)
        assertEquals(listOf("Skip preview"),labels())
        key()
        assertEquals(98000L,source.position)
        assertEquals(listOf("Play next"),labels())
        assertEquals(0,advances)
    }

    @Test fun movingToDismissDoesNotOpenControlsOrPlayNext() = player {
        at(99000)
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        key()
        assertTrue(prompts.dismissed)
        assertTrue(labels().isEmpty())
        assertEquals(0,advances)
        assertFalse(video.isControllerFullyVisible)
    }

    @Test fun aPressCannotCarryAcrossTwoPrompts() = player {
        at(97000)
        video.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER))
        at(98000)
        video.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(0,advances)
        assertEquals(0,source.seeks)
        assertFalse(video.isControllerFullyVisible)
    }

    @Test fun aPreviewTakesPriorityEvenAfterTheFallbackThreshold() = player {
        source.finalCredits = false
        at(96000)
        assertEquals(listOf("Play next"),labels())
        at(97000)
        assertEquals(listOf("Skip preview"),labels())
        key()
        assertEquals(listOf("Play next"),labels())
        assertEquals(0,advances)
    }

    @Test fun ordinaryControllerKeysStillWorkOutsideThePrompt() = player {
        at(30000)
        assertTrue(labels().isEmpty())
        video.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER))
        video.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(video.isControllerFullyVisible)
        var opened = false
        val tool = Design(video.context).button("Tracks") { opened = true }
        video.findViewById<android.widget.LinearLayout>(R.id.playback_panel).addView(tool,0)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(tool.requestFocusFromTouch())
        at(98000)
        assertTrue(tool.isFocused)
        video.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER))
        video.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(opened)
        assertEquals(0,advances)
    }

    @Test fun moviesAndFinalEpisodesKeepSkipCredits() = player(next=false) {
        at(99000)
        assertEquals(listOf("Skip credits"),labels())
        key()
        assertTrue(prompts.skippedEnd)
        assertTrue(labels().isEmpty())
    }

    @Test fun automaticCreditsRespectTheViewersPreference() = player(modes=mapOf(Segment.CREDITS to SkipMode.AUTO)) {
        at(98000)
        assertEquals(100000L,source.position)
        assertEquals(0,advances)
        assertEquals(listOf("Play next"),labels())
    }
}
