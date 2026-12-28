package dev.nuvora.player

import android.animation.ValueAnimator
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.core.animation.doOnEnd
import kotlinx.coroutines.CompletableDeferred

internal enum class Motion(val millis: Long) {
    PRESS(90), FOCUS(130), SIDEBAR(160), PAGE(180), BACKDROP(250)
}

internal fun Design.duration(motion: Motion): Long {
    val speed = options.optInt("motion", 100).coerceIn(0, 150)
    if (speed == 0) return 0
    val enabled = if (android.os.Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled()
        else android.provider.Settings.Global.getFloat(context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    return if (enabled) motion.millis * speed / 100 else 0
}

internal val Design.scrollDuration get() = duration(Motion.PAGE)

// Animating the drawing properties leaves layout and hit targets stationary.
internal fun View.scaleFeedback(time: Long, focus: Boolean = false) {
    if (time == 0L) {
        stateListAnimator = null
        return
    }
    val target = this
    stateListAnimator = android.animation.StateListAnimator().apply {
        fun zoom(scale: Float) = android.animation.ObjectAnimator.ofPropertyValuesHolder(target,
            android.animation.PropertyValuesHolder.ofFloat("scaleX", scale),
            android.animation.PropertyValuesHolder.ofFloat("scaleY", scale)).apply {
            duration = time
            interpolator = DecelerateInterpolator()
        }
        addState(intArrayOf(android.R.attr.state_pressed), zoom(.97f))
        if (focus) {
            addState(intArrayOf(android.R.attr.state_focused), zoom(1.035f))
            addState(intArrayOf(android.R.attr.state_hovered), zoom(1.025f))
        }
        addState(intArrayOf(), zoom(1f))
    }
}

internal fun Design.reveal(view: View, back: Boolean = false, motion: Motion = Motion.PAGE) {
    view.animate().cancel()
    val time = duration(motion)
    if (time == 0L) {
        view.alpha = 1f
        view.translationY = 0f
        return
    }
    view.alpha = .78f
    view.translationY = dp(if (back) -6 else 8).toFloat()
    view.animate().alpha(1f).translationY(0f).setDuration(time)
        .setInterpolator(DecelerateInterpolator()).start()
}

// Keep Android's focus and visibility calculations, easing only the synchronous
// jump requested by requestChildFocus. Touch, flings and restoring offsets stay native.
internal class FocusMotion(private val duration: Long, private val move: (Int) -> Unit) {
    private var animation: ValueAnimator? = null
    private var destination = 0
    var focusing = false
        private set

    fun focus(request: () -> Unit) {
        focusing = duration > 0
        try { request() } finally { focusing = false }
    }

    fun animate(from: Int, to: Int) {
        if (to == destination && animation?.isStarted == true) return
        destination = to
        cancel()
        if (from == to) return
        animation = ValueAnimator.ofInt(from, to).apply {
            duration = this@FocusMotion.duration
            interpolator = DecelerateInterpolator()
            addUpdateListener { move(it.animatedValue as Int) }
            start()
        }
    }

    val moving get() = animation?.isStarted == true

    suspend fun awaitIdle() {
        while (true) {
            val active = animation?.takeIf { it.isStarted } ?: return
            val end = CompletableDeferred<Unit>()
            val listener = active.doOnEnd { end.complete(Unit) }
            try { end.await() } finally { active.removeListener(listener) }
        }
    }

    fun cancel() { animation?.cancel(); animation = null }
}

internal fun Design.carousel(heading: View? = null) = Carousel(this, heading)

@Suppress("ViewConstructor")
internal class Carousel(design: Design, val heading: View?) : HorizontalScrollView(design.context) {
    private val motion = FocusMotion(design.scrollDuration) { super.scrollTo(it, 0) }
    init { isHorizontalScrollBarEnabled = false; isFocusable = false }
    override fun requestChildFocus(child: View, focused: View) =
        motion.focus { super.requestChildFocus(child, focused) }
    override fun scrollTo(x: Int, y: Int) {
        if (motion.focusing) motion.animate(scrollX, x)
        else if (x != scrollX || y != scrollY) { motion.cancel(); super.scrollTo(x, y) }
    }
    override fun onDetachedFromWindow() { motion.cancel(); super.onDetachedFromWindow() }
}

// Only the selected tab (or last button) participates when entering from a
// different row. Left and right still see every action in this row.
internal class ActionRow(context: android.content.Context) : LinearLayout(context) {
    private var last: View? = null
    init { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    override fun requestChildFocus(child: View, focused: View) {
        last = child
        super.requestChildFocus(child, focused)
    }

    override fun addFocusables(views: ArrayList<View>, direction: Int, mode: Int) {
        if (!hasFocus() && (direction == FOCUS_UP || direction == FOCUS_DOWN)) {
            val target = (0 until childCount).map { getChildAt(it) }.firstOrNull { it.isSelected } ?: last
            if (target != null && target.parent === this && target.isShown && target.isFocusable && target.isEnabled) {
                target.addFocusables(views, direction, mode)
                return
            }
        }
        super.addFocusables(views, direction, mode)
    }
}

@Suppress("ViewConstructor")
internal class PosterGrid(private val design: Design) : GridView(design.context) {
    private var navigating = false
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        navigating = keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
        return try { super.onKeyDown(keyCode, event) } finally { navigating = false }
    }

    override fun layoutChildren() {
        val anchor = firstVisiblePosition + childCount / 2
        val before = if (navigating) getChildAt(anchor - firstVisiblePosition)?.y else null
        super.layoutChildren()
        if (before == null || design.scrollDuration == 0L) return
        val delta = before - (getChildAt(anchor - firstVisiblePosition)?.top ?: return)
        if (delta == 0f) return
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.animate().cancel()
            child.translationY = delta
            child.animate().translationY(0f).setDuration(design.scrollDuration).setInterpolator(DecelerateInterpolator()).start()
        }
    }
}
