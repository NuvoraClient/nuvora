package dev.nuvora.player

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.core.view.isVisible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// The overlay owns its clock and reads. It never replaces the playing screen.
@android.annotation.SuppressLint("ViewConstructor")
internal class ChannelInfo(
    private val design: Design,
    private val scope: CoroutineScope,
    private val station: Title,
    private val read: suspend () -> Title?,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
    private val panel: (Boolean) -> Unit
) : FrameLayout(design.context) {
    private var task: Job? = null
    private val close = design.button(context.getString(R.string.mini_close)) { hide() }
    private val retry = design.button(context.getString(R.string.mini_refresh)) { load() }
    private val heading = line(17, true)
    private val time = line(14, true).apply { setTextColor(design.accent) }
    private val remaining = line(13)
    private val title = line(21, true)
    private val nextTime = line(14).apply { setTextColor(design.accent) }
    private val nextTitle = line(17, true)
    private val upcoming = design.column()
    private val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        progressTintList = ColorStateList.valueOf(design.accent)
        progressBackgroundTintList = ColorStateList.valueOf(design.secondary)
    }
    private val schedule = if (design.wide) design.row() else design.column()
    private val message = line(15).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }

    private fun line(size: Int, bold: Boolean = false) = design.text("", size, bold).apply {
        setPadding(0, 0, 0, 0)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    init {
        visibility = GONE
        setOnClickListener { hide() }
        isFocusable = false
        with(design) {
            val inset = dp(if (tv) 28 else 14)
            this@ChannelInfo.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, design.background))
            val current = column().apply {
                addView(row().apply {
                    flex(time)
                    addView(remaining)
                })
                stack(title, 4)
                stack(bar, 3)
            }
            upcoming.stack(nextTime, 0)
            upcoming.stack(nextTitle, 5)
            if (wide) {
                schedule.flex(current, 1.25f)
                schedule.flex(upcoming, gap = 28)
            } else {
                schedule.stack(current, 0)
                schedule.stack(upcoming, 12)
            }
            val card = column().apply {
                background = control()
                isClickable = true
                isFocusable = false
                val padding = dp(if (tv) 22 else 16)
                setPadding(padding, dp(10), padding, padding)
                stack(row().apply {
                    flex(heading)
                    addView(close)
                }, 0)
                stack(message)
                stack(retry)
                stack(schedule, 8)
            }
            addView(scroll(card).apply { isFillViewport = false },
                LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { setMargins(inset, inset, inset, inset) })
        }
    }

    fun show() {
        if (isVisible) return
        panel(true)
        visibility = VISIBLE
        load()
    }

    fun hide() {
        if (!isVisible) return
        task?.cancel()
        task = null
        visibility = GONE
        panel(false)
    }

    override fun onDetachedFromWindow() {
        task?.cancel()
        super.onDetachedFromWindow()
    }

    private fun channel(item: Title) = with(design) {
        heading.text = item.title
        heading.compoundDrawablePadding = dp(10)
        val icon = item.logo?.let { logoDrawable(it, 28) } ?: icon(R.drawable.ic_live, accent, 22)
        heading.setCompoundDrawablesRelative(icon, null, null, null)
    }

    private fun notice(label: Int, failed: Boolean) {
        message.setText(label)
        message.isVisible = true
        schedule.isVisible = false
        retry.isVisible = failed
    }

    private fun load() {
        task?.cancel()
        channel(station)
        notice(R.string.guide_lookup_loading, false)
        if (design.tv || !isInTouchMode) close.post {
            if (isShown) {
                if (close.isInTouchMode) close.requestFocusFromTouch() else close.requestFocus()
            }
        }
        task = scope.launch {
            while (true) {
                val item = read()
                ensureActive()
                if (item == null || item.id != station.id || item.kind != "live") {
                    notice(R.string.channel_info_failed, true)
                    return@launch
                }
                channel(item)
                val now = clock()
                val current = item.programmeAt(now)
                val next = item.guide.firstOrNull { it.start > now }
                display(current, next, now)
                // Tick locally. Only fetch listings at a boundary or after one minute.
                val boundary = minOf(now + 60, current?.stop ?: Long.MAX_VALUE, next?.start ?: Long.MAX_VALUE)
                while (true) {
                    delay(if (current == null) (boundary - now) * 1000 else 1000L)
                    val at = clock()
                    if (at >= boundary || at < now || current == null) break
                    tick(current, at)
                }
                // Do not keep showing a finished programme during a slow refresh.
                if (clock() >= boundary && (boundary == current?.stop || boundary == next?.start))
                    notice(R.string.guide_lookup_loading, false)
            }
        }
    }

    private fun display(current: Programme?, next: Programme?, now: Long) = with(design) {
        message.isVisible = false
        schedule.isVisible = true
        time.isVisible = current != null
        remaining.isVisible = current != null
        bar.isVisible = current != null
        title.text = current?.title ?: context.getString(R.string.guide_missing)
        if (current != null) {
            time.text = guideTime(current, now, true)
            bar.max = (current.stop - current.start).toInt()
            tick(current, now)
        }
        upcoming.isVisible = next != null
        if (next != null) {
            nextTime.text = guideTime(next, now)
            nextTitle.text = next.title
        }
    }

    private fun tick(current: Programme, now: Long) {
        bar.progress = (now - current.start).toInt()
        val minutes = (current.stop - now + 59) / 60
        remaining.text = context.getString(R.string.channel_remaining, minutes)
    }
}
