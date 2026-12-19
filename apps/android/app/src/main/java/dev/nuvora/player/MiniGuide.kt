package dev.nuvora.player

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.core.view.doOnNextLayout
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

    fun scopes(picker:PlayerScope) {
        addView(picker.control(design) { load(0) },1,LayoutParams(MATCH,WRAP))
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

    private fun load(after: Int?) {
        task?.cancel()
        message(R.string.guide_lookup_loading, false)
        task = scope.launch {
            val first = read(after)
            if (first == null) return@launch message(R.string.channel_lookup_failed, true)
            if (first.items.isEmpty()) return@launch message(R.string.mini_empty, true)
            val list = design.column()
            val viewport = design.scroll(list)
            body.removeAllViews()
            body.addView(viewport, MATCH, MATCH)
            val stations = mutableSetOf<Int>()
            fun append(page: Page, cursor: Int?, before: Boolean = false) {
                var items = page.items.filter { stations.add(it.id) }
                if (items.isEmpty()) return
                val rows = items.mapIndexed { i,item ->
                    MiniChannelRow(design,item,item.id==current) { choose(item.id) }.also {
                        list.addView(it,if(before) i else list.childCount,
                            LayoutParams(MATCH,WRAP).apply { topMargin=design.dp(5) })
                    }
                }
                if (before) {
                    val oldHeight = list.height
                    val oldY = viewport.scrollY
                    list.doOnNextLayout { viewport.scrollTo(0,oldY+list.height-oldHeight) }
                }
                if (!before) page.next?.let { next ->
                    rows.last().whenVisible { launch { read(next)?.let { append(it,next) } } }
                }
                if (before || page===first) page.previous?.let { previous ->
                    rows.first().whenVisible { launch { read(previous)?.let { append(it,previous,true) } } }
                }
                // Refresh programme text only for a visible batch.
                launch {
                    while (true) {
                        val now = System.currentTimeMillis()
                        val boundary = items.asSequence().flatMap { it.guide.asSequence() }
                            .flatMap { sequenceOf(it.start * 1000, it.stop * 1000) }
                            .filter { it > now }.minOrNull() ?: now + 60000
                        delay((boundary - now + 250).coerceIn(1000L, 60000L))
                        if (rows.none { it.getGlobalVisibleRect(android.graphics.Rect()) }) continue
                        val fresh = read(cursor)?.items?.associateBy { it.id }
                        if (fresh != null) items = items.map { it.copy(guide = fresh[it.id]?.guide.orEmpty()) }
                        rows.forEachIndexed { index, row -> row.update(items[index]) }
                    }
                }
                if (page===first) focus(rows.first())
            }
            append(first,after)
        }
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
                flex(text(channelLabel(item), 16, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, 0, 0, dp(3))
                    compoundDrawablePadding = dp(8)
                    setCompoundDrawablesRelative(item.logo?.takeIf { options.optBoolean("channelLogos",true) }?.let { logoDrawable(it, (20*options.factor("logoSize")).toInt()) }, null, null, null)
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
