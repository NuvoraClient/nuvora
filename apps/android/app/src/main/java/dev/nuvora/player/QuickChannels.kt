package dev.nuvora.player

import android.app.Dialog
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.Window
import androidx.core.graphics.drawable.toDrawable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// A shared picker for adding a pane and assigning a backup.
// Its lifetime includes the final availability check and slot acquisition.
internal class QuickChannels(
    private val design: Design,
    private val scope: CoroutineScope,
    private val purpose: Int,
    private val current: Int,
    private val backup: Int?,
    private val read: suspend (Int) -> Page?,
    private val select: suspend (Title) -> Boolean
) : Dialog(design.context) {
    private val rows = design.column()
    private val viewport = design.scroll(rows).apply { isFillViewport = false }
    private val close = design.button(context.getString(R.string.mini_close)) { dismiss() }
    private var task: Job? = null

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        with(design) {
            setContentView(column().apply {
                background = control(design.background)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                addView(row().apply {
                    flex(text(context.getString(purpose), 18, true))
                    addView(close)
                })
                stack(viewport, 6)
            })
        }
    }

    fun scopes(picker:PlayerScope) {
        val content=viewport.parent as android.widget.LinearLayout
        content.addView(picker.control(design) { load(0) },1,android.widget.LinearLayout.LayoutParams(MATCH,WRAP))
    }

    override fun onStart() {
        super.onStart()
        window?.apply {
            setLayout(minOf(design.dp(408), context.resources.displayMetrics.widthPixels - design.dp(24)), WRAP)
            if (design.wide) {
                setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
                setDimAmount(.25f)
            }
        }
        load(0)
    }

    override fun onStop() {
        task?.cancel()
        super.onStop()
    }

    private fun focus(view: View) {
        if (design.tv || !view.isInTouchMode) view.post {
            if (view.isShown && view.isEnabled) {
                if (view.isInTouchMode) view.requestFocusFromTouch() else view.requestFocus()
            }
        }
    }

    private fun message(label: Int, after: Int? = null) = with(design) {
        rows.removeAllViews()
        rows.stack(text(context.getString(label)).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        if (after == null) focus(close) else {
            val retry = button(context.getString(R.string.mini_refresh)) { load(after) }
            rows.stack(retry)
            focus(retry)
        }
    }

    private fun choose(item: Title, after: Int) {
        if (item.id == current) return dismiss()
        task?.cancel()
        message(R.string.loading)
        task = scope.launch {
            try {
                if (select(item)) dismiss() else message(R.string.mini_changed, after)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                message(if (e is ServerError && e.status == 409) R.string.multiview_limit
                    else R.string.multiview_error, after)
            }
        }
    }

    private fun load(after: Int, append:Boolean=false) {
        task?.cancel()
        if (!append) message(R.string.guide_lookup_loading)
        task = scope.launch {
            val page = read(after) ?: return@launch message(R.string.channel_lookup_failed, after)
            if (append && page.items.isEmpty()) return@launch
            if (page.items.isEmpty()) return@launch message(R.string.mini_empty, after)
            display(page, after, append)
        }
    }

    private fun display(page: Page, after: Int, append:Boolean) = with(design) {
        if (!append) {
            rows.removeAllViews()
            viewport.scrollTo(0, 0)
            if(purpose!=R.string.start_channel)rows.stack(text(context.getString(if (purpose == R.string.multiview)
                R.string.multiview_help else R.string.backup_help), 14), 0)
        }
        var target: View? = null
        for (station in page.items) {
            val playing = station.id == current
            val selected = purpose == R.string.backup_choose && station.id == backup
            val name = if (playing) context.getString(R.string.track_preference,
                channelLabel(station), context.getString(R.string.mini_playing)) else channelLabel(station)
            val row = button(name, selected) { choose(station, after) }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                isEnabled = !playing
                if (!isEnabled) alpha = .6f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                compoundDrawablePadding = dp(8)
                setCompoundDrawablesRelative(station.logo?.takeIf { options.optBoolean("channelLogos",true) }?.let { logoDrawable(it, (22*options.factor("logoSize")).toInt()) }, null,
                    if (selected) icon(R.drawable.ic_check, textColor) else null, null)
            }
            if (target == null && row.isEnabled) target = row
            rows.stack(row, 4)
        }
        page.next?.let { cursor -> rows.loadAtEnd { load(cursor,true) } }
        if (!append) focus(target ?: close)
    }
}
