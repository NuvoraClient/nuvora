package dev.nuvora.player

import android.content.res.ColorStateList
import android.graphics.Rect
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import kotlinx.coroutines.Job

internal fun Design.loadingCircle() = FrameLayout(context).apply {
    setBackgroundColor(this@loadingCircle.background)
    val indicator = ProgressBar(context).apply {
        contentDescription = context.getString(R.string.working)
        isIndeterminate = true
        indeterminateTintList = ColorStateList.valueOf(accent)
    }
    val size = dp(if (tv) 46 else 40)
    addView(indicator,FrameLayout.LayoutParams(size,size,Gravity.CENTER))
}

// Keep the real page attached so layout can identify the first viewport.
// Off-screen rows, slow optional feeds and server refreshes never gate entry.
internal class BrowseStartup(private val design: Design) {
    private val mask = design.loadingCircle()
    private val pending = mutableMapOf<View, Job>()
    private val bounds = Rect()
    private var deadline = 0L
    private var contentReady = false
    private var waitingForHeader = false
    private var scheduled = false
    var active = true
        private set
    val remaining get() = if (!active) 500L else if (deadline == 0L) 2000L else (deadline - SystemClock.uptimeMillis()).coerceAtLeast(1L)

    private val timeout = Runnable { finish() }
    private val check = Runnable {
        scheduled = false
        if (active && contentReady && !waitingForHeader &&
            pending.none { (view,job) -> job.isActive && view.isShown && view.getGlobalVisibleRect(bounds) }) finish()
    }

    fun cover(content: View): View = object : FrameLayout(design.context) {
        init {
            addView(content,MATCH,MATCH)
            content.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            mask.isClickable = true
            addView(mask,MATCH,MATCH)
            doOnAttach {
                deadline = SystemClock.uptimeMillis()+2000L
                postDelayed(timeout,2000L)
                doOnDetach {
                    removeCallbacks(timeout)
                    mask.removeCallbacks(check)
                    mask.animate().cancel()
                    active = false
                    pending.clear()
                }
            }
        }

        private var ignoredKey = KeyEvent.KEYCODE_UNKNOWN
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            // A hold that started under the mask must not trigger a title or
            // open a menu after it clears. Directional input can still skip it.
            val key = event.keyCode
            if (ignoredKey != KeyEvent.KEYCODE_UNKNOWN && key == ignoredKey) {
                if (event.action == KeyEvent.ACTION_UP) ignoredKey = KeyEvent.KEYCODE_UNKNOWN
                return true
            }
            if (active && event.action == KeyEvent.ACTION_DOWN) {
                when (key) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                        ignoredKey = key
                        finish(immediate=true)
                        return true
                    }
                    in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT -> finish(immediate=true)
                }
            }
            return super.dispatchKeyEvent(event)
        }
    }

    fun expectHeader() { if (active) waitingForHeader = true }
    fun headerReady() { waitingForHeader = false; schedule() }
    fun card(view: View, job: Job? = null) {
        if (!active) return
        contentReady = true
        if (job != null && job.isActive) {
            pending[view] = job
            job.invokeOnCompletion {
                mask.post {
                    if (pending[view] === job) pending.remove(view)
                    schedule()
                }
            }
        }
        schedule()
    }

    private fun schedule() {
        if (active && contentReady && !scheduled) {
            scheduled = true
            // Let this frame's bind and visibility callbacks register their images.
            mask.postOnAnimation(check)
        }
    }

    fun finish(immediate: Boolean = false) {
        if (!active) return
        active = false
        pending.clear()
        mask.removeCallbacks(check)
        val parent = mask.parent as? FrameLayout ?: return
        parent.removeCallbacks(timeout)
        parent.getChildAt(0).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        val duration = if (immediate) 0L else design.duration(Motion.FOCUS)
        if (duration == 0L) parent.removeView(mask)
        else mask.animate().alpha(0f).setDuration(duration).withEndAction { parent.removeView(mask) }.start()
    }
}
