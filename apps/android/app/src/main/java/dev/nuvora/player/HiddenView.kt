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

internal fun hiddenView(design: Design, state: Screen.Hidden, model: LibraryModel): View = with(design) {
    val back = button(context.getString(R.string.back), click = model::leaveHidden)
    val entries = state.page.items
    val list = ListView(context).apply {
        divider = Color.TRANSPARENT.toDrawable()
        dividerHeight = dp(6)
        selector = control(Color.TRANSPARENT)
        setDrawSelectorOnTop(true)
        adapter = object : BaseAdapter() {
            override fun getCount() = entries.size
            override fun getItem(position: Int) = entries[position]
            override fun getItemId(position: Int) = getItem(position).id.toLong()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val entry = getItem(position)
                val row = recycled as? LinearLayout ?: row().apply {
                    background = control()
                    setPadding(dp(16), dp(6), dp(16), dp(6))
                    flex(column().apply {
                        addView(text("", 17, true).apply {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        })
                        addView(text("", 14).apply { setPadding(0, 0, 0, dp(4)) })
                    })
                    addView(text(context.getString(R.string.restore_entry), 15, true).apply {
                        setPadding(dp(12), 0, 0, 0)
                        setTextColor(accent)
                    })
                }
                val labels = row.getChildAt(0) as LinearLayout
                val group = entry.media == null
                (labels.getChildAt(0) as TextView).text = if (group) groupName(context, entry.name) else entry.name
                (labels.getChildAt(1) as TextView).setText(if (group) R.string.hidden_category else R.string.hidden_station)
                return row
            }
        }
        setOnItemClickListener { _, _, index, _ -> model.restoreHidden(index) }
    }
    column().apply {
        stack(row().apply {
            addView(back)
            flex(text(context.getString(R.string.hidden_entries), 20, true), gap = 14)
        }, 0)
        state.notice?.let {
            stack(text(context.getString(it), 15, true).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }, 4)
        }
        val showList = !state.loading && entries.isNotEmpty()
        if (showList) {
            stack(text(context.getString(R.string.hidden_help), 14), 4)
            flex(list, gap = 8)
        } else {
            val label = if (state.loading) R.string.guide_lookup_loading else R.string.hidden_empty
            flex(text(context.getString(label)).apply { gravity = Gravity.CENTER })
        }
        if (!state.loading && (state.cursors.isNotEmpty() || state.page.more)) stack(row().apply {
            if (state.cursors.isNotEmpty()) addView(button(context.getString(R.string.previous)) { model.pageHidden(false) })
            flex(text(context.getString(R.string.page, state.cursors.size + 1)).apply { gravity = Gravity.CENTER })
            if (state.page.more) addView(button(context.getString(R.string.next)) { model.pageHidden(true) })
        })
        val target = if (showList) list else back
        target.post {
            if (tv) {
                if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
            }
            if (showList) list.setSelectionFromTop(state.focus.coerceAtMost(entries.lastIndex), list.height / 3)
        }
    }
}
