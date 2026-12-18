package dev.nuvora.player

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-port")
class VideoViewTest {
    private val looper get() = shadowOf(Looper.getMainLooper())
    private var allowed = true
    private var back = 0
    private var ahead = 0
    private var clicks = 0

    private fun player(enabled: Boolean = true, test: VideoView.() -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val engine = playbackEngine(activity, null, TrackDefaults())
            val view = VideoView(activity, enabled)
            activity.setContentView(view)
            view.setOnClickListener { clicks++ }
            view.player = object : ForwardingPlayer(engine) {
                override fun isCommandAvailable(command: Int) = when (command) {
                    Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD -> allowed
                    else -> super.isCommandAvailable(command)
                }
                override fun seekBack() { back++ }
                override fun seekForward() { ahead++ }
            }
            try {
                view.setControllerAnimationEnabled(false)
                view.showController()
                looper.idle()
                view.test()
            } finally {
                view.player = null
                engine.release()
            }
        }
    }

    private fun VideoView.tap(x: Float, y: Float = height * .15f, end: Int = MotionEvent.ACTION_UP) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, end)) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, y, 0)
            dispatchTouchEvent(event)
            event.recycle()
            looper.idleFor(Duration.ofMillis(35))
        }
    }

    @Test fun doubleTapsUsePlayerCommandsWithoutTogglingOrResuming() = player {
        repeat(2) { tap(width * .2f) }
        repeat(2) { tap(width * .8f) }
        allowed = false
        repeat(2) { tap(width * .2f) }
        repeat(2) { tap(width * .8f) }
        looper.idleFor(Duration.ofMillis(400))
        assertEquals(1, back)
        assertEquals(1, ahead)
        assertEquals(0, clicks)
        assertFalse(player!!.playWhenReady)
    }

    @Test fun singleClickUsesPlayerViewAndCancelledGestureCannotSeek() = player {
        tap(width * .2f)
        looper.idleFor(Duration.ofMillis(400))
        assertEquals(1, clicks)
        tap(width * .2f, end = MotionEvent.ACTION_CANCEL)
        tap(width * .2f)
        looper.idleFor(Duration.ofMillis(400))
        assertEquals(2, clicks)
        assertEquals(0, back)
    }

    @Test fun buttonTapsNeverReachBackgroundGesture() = player {
        val arrow = findViewById<View>(androidx.media3.ui.R.id.exo_ffwd_with_amount)
        val rect = android.graphics.Rect(0, 0, arrow.width, arrow.height)
        offsetDescendantRectToMyCoords(arrow, rect)
        repeat(2) { tap(rect.exactCenterX(), rect.exactCenterY()) }
        assertEquals(2, ahead)
        assertEquals(0, clicks)
    }

    @Test fun touchExplorationKeepsNativeClicks() = player {
        shadowOf(context.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(true)
        repeat(2) { tap(width * .2f) }
        assertEquals(0, back)
        assertEquals(2, clicks)
    }

    @Test fun disabledGesturesLeaveClicksAlone() = player(false) {
        repeat(2) { tap(width * .2f) }
        assertEquals(0, back)
        assertEquals(2, clicks)
    }
}
