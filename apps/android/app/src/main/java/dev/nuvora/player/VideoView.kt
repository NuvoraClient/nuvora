package dev.nuvora.player

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout

// Child buttons and the time bar get first refusal in dispatchTouchEvent.
// Only background taps reach this view. Accessibility clicks still use PlayerView.performClick.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class VideoView(context: Context, attrs: android.util.AttributeSet) : PlayerView(context, attrs) {
    private var doubleTap = false
    var promptKey: ((KeyEvent) -> Boolean)? = null

    // PlayerView would otherwise consume the first Select to reveal the transport controls.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        promptKey?.invoke(event) == true || super.dispatchKeyEvent(event)

    companion object {
        operator fun invoke(context: Context, doubleTap: Boolean): VideoView {
            val view = android.view.View.inflate(context, R.layout.video_screen, null) as VideoView
            view.doubleTap = doubleTap
            return view
        }
    }

    private var sourceRatio = 0f
    private var picture = VideoSettings()

    override fun onContentAspectRatioChanged(frame: AspectRatioFrameLayout?, ratio: Float) {
        sourceRatio = ratio
        super.onContentAspectRatioChanged(frame, picture.ratio.aspect.takeIf { it > 0 } ?: ratio)
    }

    fun applyPicture(settings: VideoSettings) {
        picture = settings
        val frame = findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
        onContentAspectRatioChanged(frame, sourceRatio)
        // Scale only the surface. Keep controls and captions inside the viewport.
        clipChildren = false
        frame.clipChildren = false
        updateScale()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateScale()
    }

    private fun updateScale() {
        val surface = videoSurfaceView ?: return
        if (surface.width == 0 || surface.height == 0) return
        val fill = if (picture.crop) maxOf(width.toFloat() / surface.width, height.toFloat() / surface.height) else 1f
        val scale = fill * picture.zoom / 100f
        surface.scaleX = scale
        surface.scaleY = scale
    }

    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val config = ViewConfiguration.get(context)
    private val timeout = ViewConfiguration.getDoubleTapTimeout().toLong()
    private var downX = 0f
    private var downY = 0f
    private var tapping = false
    private var firstUp: Long? = null
    private val single = Runnable { performClick() }

    private fun near(event: MotionEvent, slop: Int): Boolean {
        val x = event.x - downX
        val y = event.y - downY
        return x * x + y * y <= slop * slop
    }

    override fun performClick(): Boolean {
        cancelTap()
        return super.performClick()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!doubleTap || accessibility.isTouchExplorationEnabled ||
            event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) {
            cancelTap()
            return super.onTouchEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val previous = firstUp
                if (previous != null) {
                    removeCallbacks(single)
                    if (event.eventTime - previous !in 0..timeout || !near(event, config.scaledDoubleTapSlop) ||
                        (downX < width / 2f) != (event.x < width / 2f)) performClick()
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
