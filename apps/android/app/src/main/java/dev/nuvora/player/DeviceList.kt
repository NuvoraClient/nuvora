package dev.nuvora.player

import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable

internal fun Device.label(context: android.content.Context): String {
    val number = context.getString(if (current) R.string.current_device else R.string.device_label, id)
    return if (name == null) number else "$number · $name"
}

internal fun deviceList(
    design: Design, state: Screen.Devices, back: () -> Unit,
    refresh: () -> Unit, pair: () -> Unit, review: () -> Unit, confirm: () -> Unit, select: (Device) -> Unit
): View = with(design) {
    val rows = if (state.reviewing) state.rows.filterNot { it.current } else state.rows
    val list = ListView(context).apply {
        divider = Color.TRANSPARENT.toDrawable()
        dividerHeight = dp(8)
        selector = control(Color.TRANSPARENT)
        setDrawSelectorOnTop(true)
        adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = rows[position].id.toLong()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val device = rows[position]
                val row = recycled as? LinearLayout ?: column().apply {
                    background = control()
                    setPadding(dp(16), dp(6), dp(16), dp(6))
                    addView(text("", 18, true))
                    addView(text("", 14))
                    addView(text("", 14).apply {
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                }
                val date = device.started.take(16).replace('T', ' ')
                (row.getChildAt(0) as TextView).text = device.label(context)
                (row.getChildAt(1) as TextView).text =
                    device.expires?.let { context.getString(R.string.device_expires, device.activePlaybacks, date, it.take(16).replace('T', ' ')) }
                        ?: context.getString(R.string.device_status, device.activePlaybacks, date)
                (row.getChildAt(2) as TextView).text = device.description
                return row
            }
        }
        if (!state.reviewing) setOnItemClickListener { _, _, index, _ -> select(rows[index]) }
    }
    column().apply {
        if (state.reviewing) {
            stack(text(context.resources.getQuantityString(R.plurals.review_others, rows.size, rows.size), 22, true), 0)
            stack(text(context.getString(R.string.others_consequences, state.member.name), 15), 0)
            val cancel = button(context.getString(android.R.string.cancel), click = back)
            stack(row().apply {
                flex(cancel)
                flex(button(context.getString(R.string.logout), click = confirm), gap = 12)
            }, 4)
            if (tv) cancel.post { cancel.requestFocus() }
        } else {
            stack(row().apply {
                addView(button(context.getString(R.string.back), click = back))
                flex(text(context.getString(R.string.devices), 22, true), gap = 12)
                addView(button(context.getString(R.string.refresh), click = refresh))
            }, 0)
            stack(row().apply {
                flex(text(context.getString(R.string.devices_for, state.member.name)))
                addView(button(context.getString(R.string.issue_code), true, pair))
            }, 4)
            state.notice?.let { notice ->
                stack(text(context.getString(notice)).apply {
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }, 4)
            }
            if (state.review != null) {
                stack(button(context.getString(R.string.sign_out_others), click = review), 6)
            }
        }
        if (rows.isEmpty()) flex(text(context.getString(R.string.no_devices)))
        else {
            flex(list, gap = 8)
            if (!state.reviewing && (tv || state.focusId != null)) list.post {
                val index = rows.indexOfFirst { it.id == state.focusId }.coerceAtLeast(0)
                if (tv) {
                    if (list.isInTouchMode) list.requestFocusFromTouch() else list.requestFocus()
                }
                list.setSelection(index)
            }
        }
    }
}
