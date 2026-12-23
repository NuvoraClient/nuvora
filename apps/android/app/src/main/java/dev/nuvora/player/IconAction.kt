package dev.nuvora.player

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.PopupWindow

// A fixed target keeps nearby labels still when focus moves or a toggle changes.
@Suppress("ViewConstructor")
internal class IconAction(private val design: Design) : ImageButton(design.context) {
    private val hint = design.text("", 13, true).apply {
        background = GradientDrawable().apply {
            setColor(design.textColor)
            cornerRadius = design.dp(7).toFloat()
        }
        setTextColor(design.background)
        setPadding(design.dp(10), design.dp(5), design.dp(10), design.dp(5))
    }
    private val tip = PopupWindow(hint, WRAP, WRAP, false).apply { isTouchable = false }
    private val show = Runnable {
        if (isAttachedToWindow && isShown) {
            hint.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            val pos = IntArray(2)
            getLocationInWindow(pos)
            val y = if (pos[1] > hint.measuredHeight + design.dp(8)) pos[1] - hint.measuredHeight - design.dp(4)
                else pos[1] + height + design.dp(4)
            tip.showAtLocation(this, Gravity.TOP or Gravity.START,
                (pos[0] + (width - hint.measuredWidth) / 2).coerceIn(0, (rootView.width - hint.measuredWidth).coerceAtLeast(0)), y)
        }
    }

    init {
        isFocusable = true
        scaleType = ScaleType.CENTER_INSIDE
        val size = maxOf(design.dp(48), (48 * resources.displayMetrics.density).toInt())
        minimumWidth = size
        minimumHeight = size
        setPadding(design.dp(12), design.dp(12), design.dp(12), design.dp(12))
        background = design.control()
        stateListAnimator = null
        setOnFocusChangeListener { _, _ -> updateHint() }
        setOnHoverListener { _, event ->
            when(event.actionMasked) {
                android.view.MotionEvent.ACTION_HOVER_ENTER -> updateHint(true)
                android.view.MotionEvent.ACTION_HOVER_EXIT -> updateHint(false)
            }
            false
        }
        setOnLongClickListener {
            removeCallbacks(show)
            show.run()
            postDelayed({ tip.dismiss() }, 2000)
            true
        }
    }

    private fun updateHint(hover: Boolean = isHovered) {
        removeCallbacks(show)
        tip.dismiss()
        if (isFocused || hover) postDelayed(show, design.scrollDuration + 65)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(show)
        tip.dismiss()
        super.onDetachedFromWindow()
    }

    fun display(label: String, symbol: Int, active: Boolean = false) {
        contentDescription = label
        hint.text = label
        setImageDrawable(design.icon(symbol, if (active) design.accent else design.textColor, 24))
        updateHint()
    }

    fun watched(value: Boolean) = display(context.getString(if (value) R.string.mark_unwatched else R.string.mark_watched),
        if (value) R.drawable.ic_watched else R.drawable.ic_unwatched, value)

    fun saved(value: Boolean) = display(if (value) "Remove from My list" else "Add to My list",
        if (value) R.drawable.ic_heart_filled else R.drawable.ic_heart, value)
}

internal fun Design.action(label: String, symbol: Int, click: () -> Unit) = IconAction(this).apply {
    display(label, symbol)
    setOnClickListener { click() }
}
