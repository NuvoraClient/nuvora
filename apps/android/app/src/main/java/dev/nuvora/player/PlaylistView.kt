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

internal fun Design.refreshDetail(status: RefreshStatus, enabled: Boolean): String {
    if (!enabled) return context.getString(R.string.auto_paused)
    fun date(seconds: Long) = android.text.format.DateUtils.formatDateTime(context, seconds * 1000,
        android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_ABBREV_MONTH or
            android.text.format.DateUtils.FORMAT_SHOW_TIME)
    val result = when (status.result) {
        RefreshResult.WAITING -> null
        RefreshResult.UPDATED -> context.getString(R.string.auto_updated, date(status.attempted))
        RefreshResult.RETRY -> context.getString(R.string.auto_retry)
        RefreshResult.FAILED -> context.getString(R.string.auto_failed)
        RefreshResult.DENIED -> context.getString(R.string.auto_denied)
        RefreshResult.CHANGED -> context.getString(R.string.auto_changed)
    }
    val previous = status.updated.takeIf { it > 0 && status.result != RefreshResult.UPDATED }
        ?.let { context.getString(R.string.auto_updated, date(it)) }
    return listOfNotNull(result, previous, context.getString(R.string.auto_next, date(status.next))).joinToString("  ·  ")
}

internal fun playlistView(
    design: Design, state: Screen.Playlists, back: () -> Unit,
    add: (Boolean) -> Unit, xtream: () -> Unit, portal: () -> Unit, reorder: () -> Unit, quick: () -> Unit, select: (Playlist) -> Unit
): View = with(design) {
    val rows = state.visibleRows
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
                    managedProviders.firstOrNull { it.kind == item.connectionKind }?.label ?: context.getString(when {
                        item.portal -> R.string.portal
                        item.xtream -> R.string.xtream
                        item.linked -> R.string.saved_link
                        else -> R.string.no_link
                    }), item.entries)
                val schedules = buildList {
                    fun display(value: RefreshStatus) = when {
                        value.result == RefreshResult.CHANGED -> context.getString(R.string.auto_changed)
                        !item.enabled -> context.getString(R.string.auto_paused)
                        value.result in listOf(RefreshResult.WAITING, RefreshResult.UPDATED) ->
                            value.schedule?.label() ?: context.resources.getQuantityString(R.plurals.auto_hours, value.hours, value.hours)
                        else -> refreshDetail(value, true).substringBefore("  ·  ")
                    }
                    if (item.refresh.hours > 0 || item.refresh.result == RefreshResult.CHANGED)
                        add(context.getString(R.string.auto_summary, display(item.refresh)))
                    item.guideRefresh?.takeIf { it.hours > 0 }?.let {
                        add(context.getString(R.string.auto_xml, display(it)))
                    }
                }
                if (row.childCount == 2) row.addView(text("", 13).apply { setTextColor(accent) })
                (row.getChildAt(2) as TextView).apply {
                    visibility = if (schedules.isEmpty()) View.GONE else View.VISIBLE
                    text = schedules.joinToString("     ")
                }
                return row
            }
        }
        setOnItemClickListener { _, _, index, _ -> select(rows[index]) }
    }
    column().apply {
        stack(row().apply {
            addView(button(context.getString(R.string.back), click = back))
            flex(text(context.getString(R.string.playlists), 23, true), gap = 14)
            if (state.member.canImport && rows.size > 1) addView(button(if (wide) context.getString(R.string.reorder) else "", click = reorder).apply {
                contentDescription = context.getString(R.string.reorder_playlists)
                setCompoundDrawablesRelative(icon(R.drawable.ic_order, accent, 24), null, null, null)
                compoundDrawablePadding = if (wide) dp(8) else 0
            })
        }, 0)
        stack(text(state.origin ?: context.getString(R.string.local_device), 14).apply {
            setTextColor(accent)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, 2)
        val remote = button(context.getString(R.string.add_url), true) { add(true) }
        if(state.member.canImport){
        stack(row().apply {
            if(state.origin==null)flex(remote)
            flex(button(context.getString(R.string.import_m3u), click=quick), gap=8)
            flex(button(context.getString(R.string.add_file)) { add(false) }, gap = 10)
        })
        stack(text("Import M3U merges into Imported files. Add file creates a separate named playlist.", 13)
            .apply { setTextColor(secondary) }, 5)
        if(state.origin==null)stack(row().apply {
            flex(button(context.getString(R.string.xtream), click = xtream))
            flex(button(context.getString(R.string.portal), click = portal), gap = 10)
        }, 8)

        }
        if(state.origin!=null)stack(text("Manage providers and refresh schedules in Settings → Sources → Server connections.",14))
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
            val control = if (rows.isEmpty() && state.origin==null) remote else list
            if (tv && control.isInTouchMode) control.requestFocusFromTouch() else control.requestFocus()
            if (rows.isNotEmpty()) list.setSelection(rows.indexOfFirst { it.id == state.focusId }.coerceAtLeast(0))
        }
    }
}
