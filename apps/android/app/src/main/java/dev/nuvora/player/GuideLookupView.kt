package dev.nuvora.player

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.doOnDetach
import androidx.core.view.isVisible
import kotlinx.coroutines.*

internal fun groupName(context: Context, group: String) = group.ifBlank { context.getString(R.string.ungrouped) }

internal fun GuidePosition.filterLabel(context: Context) =
    custom?.let { context.getString(R.string.personal_filter, it.name) } ?: group?.let { groupName(context, it) }

internal fun guideLookupView(design: Design, state: Screen.GuideLookup, model: LibraryModel): View = with(design) {
    val search = state.query != null
    val pos = state.guide.position
    val resultCount = if (search) state.channels.items.size + state.hits.items.size else state.groups.items.size
    val back = button(context.getString(R.string.back), click = model::leaveLookup)
    val field = input(R.string.programme_hint, limit = 120).apply {
        if(!search) hint="Filter groups"
        setText(state.query ?: state.groupFilter)
        setSelection(text.length)
        imeOptions = EditorInfo.IME_ACTION_SEARCH
    }
    fun submit() {
        val query = field.text.toString()
        if (query.none { it.isLetterOrDigit() }) {
            field.error = context.getString(R.string.programme_prompt)
            field.requestFocus()
            return
        }
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(field.windowToken, 0)
        field.submitForm(model) { model.searchGuide(query) }
    }
    field.setOnEditorActionListener { _, action, _ ->
        if (action != EditorInfo.IME_ACTION_SEARCH) false else {
            submit()
            true
        }
    }
    val all = button(context.getString(R.string.all_groups)) { model.selectGuideResult(-1) }
    val list = ListView(context).apply {
        divider = Color.TRANSPARENT.toDrawable()
        dividerHeight = dp(6)
        selector = control(Color.TRANSPARENT)
        setDrawSelectorOnTop(true)
        adapter = object : BaseAdapter() {
            override fun getCount() = if (search) state.channels.items.size + state.hits.items.size else state.groups.items.size
            override fun getItem(position: Int) = when {
                !search -> groupName(context, state.groups.items[position])
                position < state.channels.items.size -> state.channels.items[position].name
                else -> state.hits.items[position-state.channels.items.size].show.title
            }
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val row = recycled as? LinearLayout ?: titleRow()
                val name = row.getChildAt(0) as TextView
                val detail = row.getChildAt(1) as TextView
                name.text = getItem(position)
                val icon = if (search && position>=state.channels.items.size) R.drawable.ic_guide else R.drawable.ic_live
                name.setCompoundDrawablesRelative(design.icon(icon, accent), null, null, null)
                name.compoundDrawablePadding = dp(8)
                if (search) {
                    val hit = state.hits.items.getOrNull(position-state.channels.items.size)
                    detail.text = if(hit==null) context.getString(R.string.live_tv)
                        else context.getString(R.string.programme_result, programmeRange(context, hit.show), hit.channel)
                    detail.setPadding(dp(28), 0, 0, dp(4))
                } else {
                    detail.visibility = View.GONE
                    name.setPadding(0, dp(8), 0, dp(8))
                    name.setTextColor(if (state.groups.items[position] == pos.group) accent else textColor)
                }
                return row
            }
        }
        setOnItemClickListener { _, _, index, _ -> model.selectGuideResult(index) }
    }

    column().apply {
        stack(row().apply {
            addView(back)
            val title = if (search) R.string.find_programme else R.string.guide_groups
            flex(text(context.getString(title), 20, true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, gap = 12)
            if (!search && wide) addView(all)
            if (!search) addView(button(context.getString(R.string.hidden), click = model::openHidden).apply {
                isEnabled = !state.loading
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(8) })
        }, 0)
        if (!search) stack(row().apply {
            if (!wide) flex(all)
            flex(button(context.getString(R.string.my_groups), pos.custom != null) {
                model.openChannelGroups()
            }.apply { isEnabled = !state.loading }, gap = if (wide) 0 else 8)
        }, 6)
        if (!search) stack(field)
        if (search) stack(row().apply {
            flex(field)
            addView(button(context.getString(R.string.search), true, ::submit),
                LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(8) })
        })
        val filters = listOfNotNull(
            if (search) pos.filterLabel(context) else null,
            if (pos.favorites) context.getString(R.string.favorites) else null
        )
        if (filters.isNotEmpty()) stack(text(filters.joinToString("   ·   "), 14, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(accent)
        }, 4)
        val empty=text(context.getString(when {
            state.loading -> R.string.guide_lookup_loading
            !search && pos.favorites -> R.string.guide_no_favorites
            !search -> R.string.guide_empty
            state.query.isNullOrEmpty() -> R.string.programme_prompt
            else -> R.string.no_programmes
        })).apply { gravity=Gravity.CENTER; isVisible=state.loading || resultCount==0 }
        flex(empty)
        list.isVisible=!empty.isVisible
        flex(list,gap=12)
        val lifetime=MainScope()
        doOnDetach { lifetime.cancel() }
        var task: Job?=null
        if(!state.loading) field.searchOnPause { query ->
            task?.cancel()
            task=lifetime.launch {
                list.isVisible=false
                empty.isVisible=true
                empty.setText(R.string.guide_lookup_loading)
                try {
                    if(search) {
                        if(query.none(Char::isLetterOrDigit)) {
                            state.channels=GuidePage()
                            state.hits=GuidePage()
                        } else {
                            val (channels,programmes)=model.readMore(state) {
                                it.searchChannels(pos.request,query,0) to it.searchGuide(pos.request,query,null)
                            }
                            state.channels=channels
                            state.hits=programmes
                        }
                        state.query=query
                        empty.setText(if(query.isBlank()) R.string.programme_prompt else R.string.no_programmes)
                    } else {
                        state.groups=model.readMore(state) { it.guideGroups(pos.request,null,query) }
                        state.groupFilter=query
                        empty.setText(R.string.no_matching_groups)
                    }
                    (list.adapter as BaseAdapter).notifyDataSetChanged()
                    list.setSelection(0)
                    list.isVisible=list.adapter.count>0
                    empty.isVisible=!list.isVisible
                } catch (_:Exception) {
                    ensureActive()
                    empty.setText(R.string.search_unavailable)
                }
            }
        }
        if (!state.loading) list.loadOnScroll({ if (search) state.channels.more || state.hits.more else state.groups.more }) {
            if (search && state.channels.more) {
                val rows=state.channels.items
                val query=requireNotNull(state.query)
                val next=model.readMore(state) { it.searchChannels(pos.request,query,rows.last().id) }
                if(query!=state.query) return@loadOnScroll
                state.channels=next.copy(items=rows+next.items)
            } else if (search) {
                val hits = state.hits.items
                val query=requireNotNull(state.query)
                val next = model.readMore(state) { it.searchGuide(pos.request,query,hits.last().cursor) }
                if(query!=state.query) return@loadOnScroll
                state.hits = next.copy(items=hits+next.items)
            } else {
                val groups = state.groups.items
                val query=state.groupFilter
                val next = model.readMore(state) { it.guideGroups(pos.request,groups.last(),query) }
                if(query!=state.groupFilter) return@loadOnScroll
                state.groups = next.copy(items=groups+next.items)
            }
        }
        val target = when {
            state.loading -> back
            resultCount > 0 -> list
            search -> field
            else -> all
        }
        if (tv || target == field) target.post {
            if (tv && target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
            if (target == list && !search) list.setSelection(state.groups.items.indexOf(pos.group).coerceAtLeast(0))
        }
    }
}
