package dev.nuvora.player

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView

// Child buttons and the time bar get first refusal in dispatchTouchEvent.
// Only background taps reach this view. Accessibility clicks still use PlayerView.performClick.
@android.annotation.SuppressLint("ViewConstructor")
internal class VideoView(context: Context, private val doubleTap: Boolean) : PlayerView(context) {
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val config = ViewConfiguration.get(context)
    private val timeout = ViewConfiguration.getDoubleTapTimeout().toLong()
    private var downX = 0f
    private var downY = 0f
    private var tapping = false
    private var firstUp: Long? = null
    private val single = Runnable {
        firstUp = null
        performClick()
    }

    private fun near(event: MotionEvent, slop: Int): Boolean {
        val x = event.x - downX
        val y = event.y - downY
        return x * x + y * y <= slop * slop
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!doubleTap || accessibility.isTouchExplorationEnabled ||
            event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val previous = firstUp
                if (previous != null) {
                    removeCallbacks(single)
                    if (event.eventTime - previous !in 0..timeout || !near(event, config.scaledDoubleTapSlop) ||
                        (downX < width / 2f) != (event.x < width / 2f)) single.run()
                }
                downX = event.x
                downY = event.y
                tapping = true
            }
            MotionEvent.ACTION_MOVE -> if (!near(event, config.scaledTouchSlop)) cancelTap()
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelTap()
            MotionEvent.ACTION_UP -> {
                if (!tapping || !near(event, config.scaledTouchSlop) ||
                    event.eventTime - event.downTime > ViewConfiguration.getLongPressTimeout()) {
                    cancelTap()
                } else if (firstUp == null) {
                    firstUp = event.eventTime
                    postDelayed(single, timeout)
                } else {
                    cancelTap()
                    val forward = downX >= width / 2f
                    val command = if (forward) Player.COMMAND_SEEK_FORWARD else Player.COMMAND_SEEK_BACK
                    val engine = player
                    if (engine == null || engine.playerError != null || !engine.isCommandAvailable(command)) {
                        showController()
                    } else if (forward) engine.seekForward() else engine.seekBack()
                }
            }
        }
        return true
    }

    private fun cancelTap() {
        tapping = false
        firstUp = null
        removeCallbacks(single)
    }

    override fun onDetachedFromWindow() {
        cancelTap()
        super.onDetachedFromWindow()
    }
}
