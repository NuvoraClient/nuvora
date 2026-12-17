package dev.nuvora.player

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.isVisible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Keep the panel alongside the same PlayerView. Neither paging nor programme
// changes replace the player screen or acquire another playback reservation.
@android.annotation.SuppressLint("ViewConstructor") // Created with player callbacks, never inflated.
internal class MiniGuide(
    private val design: Design,
    private val scope: CoroutineScope,
    private val current: Int,
    private val read: suspend (Int?) -> Page?,
    private val tune: suspend (Int) -> Boolean,
    private val resize: (Boolean) -> Unit
) : LinearLayout(design.context) {
    private var task: Job? = null
    private val close = design.button(context.getString(R.string.mini_close)) { hide() }
    private val body = design.column()

    init {
        orientation = VERTICAL
        visibility = GONE
        with(design) {
            setPadding(dp(10), dp(4), dp(10), dp(8))
            setBackgroundColor(design.background)
            addView(row().apply {
                flex(text(context.getString(R.string.mini_guide), 19, true))
                addView(close)
            })
            flex(body, gap = 6)
        }
    }

    fun show() {
        if (isVisible) return
        visibility = VISIBLE
        resize(true)
        load(null)
    }

    fun hide() {
        if (!isVisible) return
        task?.cancel()
        task = null
        visibility = GONE
        body.removeAllViews()
        resize(false)
    }

    override fun onDetachedFromWindow() {
        task?.cancel()
        super.onDetachedFromWindow()
    }

    private fun message(label: Int, retry: Boolean) = with(design) {
        body.removeAllViews()
        body.flex(text(context.getString(label)).apply {
            gravity = Gravity.CENTER
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        })
        if (retry) {
            val reload = button(context.getString(R.string.mini_refresh)) { load(null) }
            body.stack(reload)
            focus(reload)
        } else focus(close)
    }

    private fun focus(target: View) {
        if (design.tv || !isInTouchMode) target.post {
            if (target.isShown) {
                if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
            }
        }
    }

    private fun choose(id: Int) {
        if (current == id) return hide()
        task?.cancel()
        message(R.string.loading, false)
        task = scope.launch {
            if (tune(id)) hide() else message(R.string.mini_changed, true)
        }
    }

    private fun load(after: Int?, before: Int? = null) {
        task?.cancel()
        message(R.string.guide_lookup_loading, false)
        task = scope.launch {
            val page = read(after)
            if (page == null) return@launch message(R.string.channel_lookup_failed, true)
            if (page.items.isEmpty()) return@launch message(R.string.mini_empty, true)
            val rows = display(page, before)
            var items = page.items
            while (true) {
                val now = System.currentTimeMillis()
                val boundary = items.asSequence().flatMap { it.guide.asSequence() }
                    .flatMap { sequenceOf(it.start * 1000, it.stop * 1000) }
                    .filter { it > now }.minOrNull() ?: now + 60000
                delay((boundary - now + 250).coerceIn(1000L, 60000L))
                // Update listings in place. Never move a channel under the viewer's focus.
                val fresh = read(after)?.items?.associateBy { it.id }
                if (fresh != null) items = items.map { it.copy(guide = fresh[it.id]?.guide.orEmpty()) }
                rows.forEachIndexed { index, row -> row.update(items[index]) }
            }
        }
    }

    private fun display(page: Page, before: Int?): List<MiniChannelRow> = with(design) {
        body.removeAllViews()
        val list = column()
        page.previous?.let { cursor ->
            list.stack(button(context.getString(R.string.previous)) {
                load(cursor, page.items.first().channelPosition)
            }, 0)
        }
        val rows = page.items.map { item ->
            MiniChannelRow(design, item, item.id == current) { choose(item.id) }.also { list.stack(it, 5) }
        }
        page.next?.let { cursor ->
            list.stack(button(context.getString(R.string.next)) { load(cursor) }, 5)
        }
        val viewport = scroll(list)
        body.addView(viewport, MATCH, MATCH)
        val index = if (before == null) 0 else
            page.items.indexOfLast { it.channelPosition < before }.coerceAtLeast(0)
        if (index > 0) viewport.post { viewport.scrollTo(0, rows[index].top) }
        focus(rows[index])
        rows
    }
}

@android.annotation.SuppressLint("ViewConstructor") // Created with player callbacks, never inflated.
internal class MiniChannelRow(
    private val design: Design, item: Title, private val playing: Boolean, click: () -> Unit
) : LinearLayout(design.context) {
    private val now = design.text("", 14)
    private val next = design.text("", 14)

    init {
        orientation = VERTICAL
        isFocusable = true
        background = design.control()
        setOnClickListener { click() }
        with(design) {
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(row().apply {
                flex(text(item.title, 16, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, 0, 0, dp(3))
                    compoundDrawablePadding = dp(8)
                    setCompoundDrawablesRelative(item.logo?.let { logoDrawable(it, 20) }, null, null, null)
                })
                if (playing) addView(text(context.getString(R.string.mini_playing), 13, true).apply {
                    setTextColor(accent)
                    setPadding(dp(8), 0, 0, 0)
                })
            })
            for (field in listOf(now, next)) {
                field.maxLines = 1
                field.ellipsize = TextUtils.TruncateAt.END
                field.setPadding(0, dp(1), 0, dp(1))
                addView(field, MATCH, WRAP)
            }
        }
        update(item)
    }

    fun update(item: Title, time: Long = System.currentTimeMillis() / 1000) = with(design) {
        val current = item.programmeAt(time)
        val upcoming = item.guide.firstOrNull { it.start > time }
        now.text = current?.let { guideTime(it, time) + "   " + it.title }
            ?: context.getString(R.string.guide_missing)
        now.setTextColor(if (current != null) textColor else secondary)
        next.text = upcoming?.let { guideTime(it, time) + "   " + it.title }
        next.isVisible = upcoming != null
        contentDescription = listOfNotNull(item.title, context.getString(R.string.mini_playing).takeIf { playing },
            now.text, next.text.takeIf { upcoming != null }).joinToString(", ")
    }
}
