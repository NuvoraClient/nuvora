package dev.nuvora.player

import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isNotEmpty

internal fun channelMoveView(design: Design, state: Screen.ChannelMove, model: LibraryModel): View = with(design) {
    val page = state.page
    val current = state.item
    val target = state.target
    val busy = state.loading || state.saving
    val cancel = button(context.getString(android.R.string.cancel), click = model::cancelChannelMove)
    val save = button(context.getString(R.string.order_save), true, model::saveChannelMove).apply {
        isEnabled = !busy && target != null
        if (!isEnabled) alpha = .45f
    }
    val list = ListView(context).apply {
        divider = Color.TRANSPARENT.toDrawable()
        dividerHeight = dp(6)
        selector = control(Color.TRANSPARENT)
        setDrawSelectorOnTop(true)
        adapter = object : BaseAdapter() {
            override fun getCount() = page.items.size
            override fun getItem(position: Int) = page.items[position]
            override fun getItemId(position: Int) = getItem(position).id.toLong()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val item = getItem(position)
                val row = recycled as? LinearLayout ?: row().apply {
                    background = control()
                    minimumHeight = dp(56)
                    setPadding(dp(14), dp(6), dp(14), dp(6))
                    flex(text("", 16, true).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        compoundDrawablePadding = dp(10)
                    })
                    addView(text("", 14).apply { setPadding(dp(10), 0, 0, 0) })
                }
                (row.getChildAt(0) as TextView).apply {
                    text = item.title
                    setTextColor(if (item.id == current.id) accent else textColor)
                    val glyph = when (item.id) {
                        current.id -> R.drawable.ic_order
                        target?.id -> R.drawable.ic_check
                        else -> null
                    }
                    setCompoundDrawablesRelative(glyph?.let { icon(it, accent) }, null, null, null)
                }
                (row.getChildAt(1) as TextView).setText(when {
                    item.id == current.id -> R.string.channel_current
                    item.channelPosition < current.channelPosition -> R.string.channel_before
                    else -> R.string.channel_after
                })
                return row
            }
        }
        setOnItemClickListener { _, _, index, _ -> model.chooseChannelPosition(index) }
    }
    column().apply {
        val heading = text(context.getString(R.string.move_channel), 21, true)
        if (!wide) addView(heading)
        stack(row().apply {
            if (wide) {
                flex(heading)
                addView(cancel)
                addView(save, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(10) })
            } else {
                flex(cancel)
                flex(save, gap = 8)
            }
        }, 0)
        if (busy) {
            flex(text(context.getString(R.string.working)).apply { gravity = Gravity.CENTER })
            return@apply
        }
        val single = page.items.size == 1 && page.previous == null && page.next == null
        val preview = when {
            target == null -> current.title
            target.channelPosition < current.channelPosition ->
                context.getString(R.string.channel_move_before, current.title, target.title)
            else -> context.getString(R.string.channel_move_after, current.title, target.title)
        }
        stack(text(preview, 17, true).apply {
            setTextColor(accent)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, 6)
        stack(text(context.getString(if (single) R.string.channel_move_single else R.string.channel_move_help), 14), 0)
        flex(list, gap = 6)
        if (page.previous != null || page.next != null) stack(row().apply {
            if (page.previous != null && page.previous > 0) {
                flex(button(context.getString(R.string.channel_first_page)) { model.pageChannelMove(0) })
            }
            page.previous?.let { cursor ->
                flex(button(context.getString(R.string.previous)) { model.pageChannelMove(cursor) }, gap = if (isNotEmpty()) 6 else 0)
            }
            page.next?.let { cursor ->
                flex(button(context.getString(R.string.next)) { model.pageChannelMove(cursor) }, gap = if (isNotEmpty()) 6 else 0)
            }
        })
        list.post {
            val focus = if (single) cancel else if (target != null) save else list
            if (tv) {
                if (focus.isInTouchMode) focus.requestFocusFromTouch() else focus.requestFocus()
            }
            list.setSelectionFromTop(state.focus, list.height / 3)
        }
    }
}
