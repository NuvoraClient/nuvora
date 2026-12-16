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

internal fun channelGroupsView(
    design: Design, state: Screen.ChannelGroups, back: () -> Unit,
    create: () -> Unit, select: (ChannelGroup) -> Unit
): View = with(design) {
    val editing = state.item != null
    val full = state.rows.size >= MAX_CHANNEL_GROUPS
    val add = button(context.getString(R.string.create_group), true, create).apply {
        isEnabled = !state.loading && !full
        if (!isEnabled) alpha = .45f
    }
    val list = ListView(context).apply {
        divider = Color.TRANSPARENT.toDrawable()
        dividerHeight = dp(7)
        selector = control(Color.TRANSPARENT)
        setDrawSelectorOnTop(true)
        adapter = object : BaseAdapter() {
            override fun getCount() = state.rows.size
            override fun getItem(position: Int) = state.rows[position]
            override fun getItemId(position: Int) = getItem(position).id.toLong()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val group = getItem(position)
                val active = if (editing) group.member else group.id == state.guide.position.custom?.id
                val row = recycled as? LinearLayout ?: row().apply {
                    background = control()
                    minimumHeight = dp(56)
                    setPadding(dp(16), dp(6), dp(16), dp(6))
                    flex(text("", 17, true).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setCompoundDrawablesRelative(icon(R.drawable.ic_live, accent), null, null, null)
                        compoundDrawablePadding = dp(12)
                    })
                    addView(text("", 14, true).apply { setPadding(dp(12), 0, 0, 0) })
                }
                (row.getChildAt(0) as TextView).text = group.name
                (row.getChildAt(1) as TextView).apply {
                    visibility = if (editing || active) View.VISIBLE else View.GONE
                    setText(when {
                        !editing -> R.string.group_active
                        active -> R.string.group_member
                        else -> R.string.group_add
                    })
                    setTextColor(if (active) accent else secondary)
                    setCompoundDrawablesRelative(if (active) icon(R.drawable.ic_check, accent, 18) else null, null, null, null)
                    compoundDrawablePadding = dp(4)
                }
                return row
            }
        }
        setOnItemClickListener { _, _, index, _ -> select(state.rows[index]) }
    }
    column().apply {
        val title = text(context.getString(R.string.my_groups), 21, true)
        if (!wide) addView(title)
        val exit = button(context.getString(R.string.back), click = back)
        stack(row().apply {
            addView(exit)
            if (wide) {
                flex(title, gap = 14)
                addView(add)
            } else flex(add, gap = 10)
        }, 0)
        state.item?.let {
            stack(text(it.title, 18, true).apply {
                setTextColor(accent)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        state.notice?.let {
            stack(text(context.getString(it), 15).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE })
        }
        if (state.loading || state.rows.isEmpty()) {
            val label = when {
                state.saving -> R.string.saving_group
                state.loading -> R.string.guide_lookup_loading
                editing -> R.string.first_channel_group
                else -> R.string.no_custom_groups
            }
            flex(text(context.getString(label)).apply { gravity = Gravity.CENTER })
        } else {
            stack(text(context.getString(if (editing) R.string.group_membership else R.string.manage_groups), 14), 3)
            if (full) stack(text(context.getString(R.string.group_limit), 14), 0)
            flex(list, gap = 6)
        }
        val target = when {
            state.loading -> exit
            state.rows.isEmpty() -> add
            else -> list
        }
        target.post {
            if (tv) {
                if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
            }
            if (target == list) {
                val index = state.rows.indexOfFirst { it.id == state.focusId }.coerceAtLeast(0)
                list.setSelectionFromTop(index, list.height / 3)
            }
        }
    }
}
