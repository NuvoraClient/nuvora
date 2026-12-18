package dev.nuvora.player

import android.content.Context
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

internal fun Choice.display(context: Context) = if (kind == Catalog.SEASON)
    context.getString(R.string.season_number, season) else name

internal fun providerView(
    design: Design, state: Screen.Provider, model: LibraryModel, select: (Choice) -> Unit
): View = with(design) {
    val rows = state.options.rows
    val current = state.parent
    val list = ListView(context).apply {
        divider = Color.TRANSPARENT.toDrawable()
        dividerHeight = dp(8)
        selector = control(Color.TRANSPARENT)
        setDrawSelectorOnTop(true)
        adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val item = rows[position]
                val row = recycled as? LinearLayout ?: titleRow()
                val title = row.getChildAt(0) as TextView
                val symbol = when (item.kind) {
                    Catalog.LIVE -> R.drawable.ic_live
                    Catalog.RADIO -> R.drawable.ic_radio
                    Catalog.MOVIES -> R.drawable.ic_movie
                    else -> R.drawable.ic_episode
                }
                title.text = item.display(context)
                title.setCompoundDrawablesRelative(icon(symbol, accent), null, null, null)
                title.compoundDrawablePadding = dp(8)
                (row.getChildAt(1) as TextView).setText(when {
                    item.kind == Catalog.SEASON -> R.string.import_season
                    item.importable -> R.string.import_category
                    item.kind == Catalog.SHOW -> R.string.browse_seasons
                    item.id.isEmpty() -> R.string.browse_categories
                    else -> R.string.browse_series
                })
                return row
            }
        }
        setOnItemClickListener { _, _, index, _ ->
            val item = rows[index]
            if (item.importable) select(item) else model.browseProvider(item)
        }
    }
    column().apply {
        stack(row().apply {
            addView(button(context.getString(R.string.back), click = model::providerBack))
            flex(text(current?.name ?: context.getString(R.string.xtream), 22, true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, gap = 14)
        }, 0)
        val subtitle = state.notice ?: when {
            current == null -> R.string.provider_connected
            current.kind == Catalog.RADIO -> R.string.radio_import
            current.kind == Catalog.SHOW -> R.string.browse_seasons
            current.kind == Catalog.SERIES && current.id.isNotEmpty() -> R.string.browse_series
            else -> R.string.browse_categories
        }
        if (state.previous==null && state.page==0 && (state.portal || state.parent==null)) {
            val name=input(R.string.playlist_name,limit=48).apply { setText(if (state.portal) "My portal" else "My IPTV") }
            val parts=ContentPicker(design,if (state.portal) 1 else 15)
            val summary=column().apply {
                setPadding(dp(18),dp(10),dp(18),dp(12))
                stack(name,0)
                if (!state.portal) stack(parts.body)
                stack(text(when {
                    state.lists.origin==null -> context.getString(R.string.provider_local)
                    state.portal -> context.getString(R.string.portal_shared,state.lists.origin)
                    else -> context.getString(R.string.provider_shared,state.lists.origin)
                },14))
                stack(button("Import playlist",true) {
                    val label=name.text.toString().trim()
                    if (!playlistName.matches(label)) name.error=context.getString(R.string.invalid_name)
                    else if (parts.mask!=0) model.importProvider(label,parts.mask)
                })
            }
            flex(scroll(summary))
            stack(button("Browse individual categories") {
                removeViewAt(1)
                removeViewAt(1)
                flex(list)
                list.requestFocus()
            })
            return@apply
        }
        stack(text(context.getString(subtitle), 14).apply {
            setTextColor(accent)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        if (rows.isEmpty()) {
            val empty = if (current?.kind == Catalog.RADIO) R.string.radio_empty else R.string.provider_empty
            flex(text(context.getString(empty)))
        } else flex(list, gap = 10)
        if (current != null && (state.options.more || state.page > 0)) stack(row().apply {
            if (state.page > 0) addView(button(context.getString(R.string.previous)) {
                model.browseProvider(current, state.page - 1)
            })
            flex(text(context.getString(R.string.page, state.page + 1)).apply { gravity = Gravity.CENTER })
            if (state.options.more) addView(button(context.getString(R.string.next)) {
                model.browseProvider(current, state.page + 1)
            })
        })
        if (rows.isNotEmpty()) list.post {
            if (tv && list.isInTouchMode) list.requestFocusFromTouch() else if (tv) list.requestFocus()
            list.setSelection(state.focus.coerceAtMost(rows.lastIndex))
        }
    }
}
