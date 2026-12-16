package dev.nuvora.player

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable

internal fun playlistView(
    design: Design, state: Screen.Playlists, back: () -> Unit,
    add: (Boolean) -> Unit, xtream: () -> Unit, portal: () -> Unit, select: (Playlist) -> Unit
): View = with(design) {
    val rows = state.rows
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
                val item = rows[position]
                val row = recycled as? LinearLayout ?: titleRow()
                val title = row.getChildAt(0) as TextView
                title.text = item.name
                title.setTextColor(if (item.enabled) textColor else secondary)
                title.setCompoundDrawablesRelative(icon(R.drawable.ic_playlists,
                    if (item.enabled) accent else secondary), null, null, null)
                title.compoundDrawablePadding = dp(8)
                (row.getChildAt(1) as TextView).text = context.getString(R.string.playlist_status,
                    context.getString(if (item.enabled) R.string.active_list else R.string.inactive_list),
                    context.getString(when {
                        item.portal -> R.string.portal
                        item.xtream -> R.string.xtream
                        item.linked -> R.string.saved_link
                        else -> R.string.no_link
                    }), item.entries)
                return row
            }
        }
        setOnItemClickListener { _, _, index, _ -> select(rows[index]) }
    }
    column().apply {
        stack(row().apply {
            addView(button(context.getString(R.string.back), click = back))
            flex(text(context.getString(R.string.playlists), 23, true), gap = 14)
        }, 0)
        stack(text(state.origin ?: context.getString(R.string.local_device), 14).apply {
            setTextColor(accent)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, 2)
        val remote = button(context.getString(R.string.add_url), true) { add(true) }
        stack(row().apply {
            flex(remote)
            flex(button(context.getString(R.string.add_file)) { add(false) }, gap = 10)
        })
        stack(row().apply {
            flex(button(context.getString(R.string.xtream), click = xtream))
            flex(button(context.getString(R.string.portal), click = portal), gap = 10)
        }, 8)

        val message = state.notice?.let(context::getString) ?: state.result?.let {
            context.getString(if (state.guide) R.string.guide_summary else R.string.summary, it.processed, it.skipped)
        }
        if (message != null) stack(text(message).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        if (rows.isEmpty()) flex(text(context.getString(R.string.no_playlists)).apply {
            gravity = Gravity.CENTER
        }) else flex(list, gap = 16)
        if (tv || state.focusId != null) post {
            val control = if (rows.isEmpty()) remote else list
            if (tv && control.isInTouchMode) control.requestFocusFromTouch() else control.requestFocus()
            if (rows.isNotEmpty()) list.setSelection(rows.indexOfFirst { it.id == state.focusId }.coerceAtLeast(0))
        }
    }
}
