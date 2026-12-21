package dev.nuvora.player

import android.graphics.Color
import android.text.InputType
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
import androidx.core.widget.doAfterTextChanged

// Retain unsaved input across activity recreation and ID search pages.
class GuideDraft(var channel: String, var minutes: String)

internal fun guideEditorView(design: Design, state: Screen.GuideEditor, model: LibraryModel): View = with(design) {
    val settings = state.settings
    val ids = settings.ids.items.toMutableList()
    val draft = state.draft
    val channel = input(R.string.guide_manual_id, limit = 256).apply {
        id = View.generateViewId()
        setText(draft.channel)
        doAfterTextChanged { draft.channel = it.toString() }
        imeOptions = EditorInfo.IME_ACTION_SEARCH
    }
    val minutes = input(R.string.guide_minutes,
        InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED, 5).apply {
        id = View.generateViewId()
        setText(draft.minutes)
        setSelectAllOnFocus(true)
        doAfterTextChanged { draft.minutes = it.toString() }
    }
    fun hideKeyboard() {
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(channel.windowToken, 0)
    }
    fun find() {
        hideKeyboard()
        channel.submitForm(model) { model.findGuideIds(draft.channel) }
    }
    channel.setOnEditorActionListener { _, action, _ ->
        if (action == EditorInfo.IME_ACTION_SEARCH) {
            find()
            true
        } else false
    }
    val save = button(context.getString(R.string.guide_save), true) {
        if (draft.minutes.toIntOrNull()?.let { it in -1440..1440 } != true) {
            minutes.error = context.getString(R.string.guide_offset_error)
            minutes.requestFocus()
        } else {
            hideKeyboard()
            channel.submitForm(model) { model.saveGuideEdit() }
        }
    }.apply { id = View.generateViewId() }
    channel.nextFocusDownId = minutes.id
    minutes.nextFocusRightId = save.id
    val reset = button(context.getString(R.string.guide_reset)) {
        channel.setText("")
        minutes.setText("0")
        minutes.error = null
        save.requestFocus()
    }
    val list = ListView(context).apply {
        divider = Color.TRANSPARENT.toDrawable()
        dividerHeight = dp(4)
        selector = control(Color.TRANSPARENT)
        setDrawSelectorOnTop(true)
        adapter = object : BaseAdapter() {
            override fun getCount() = ids.size
            override fun getItem(position: Int) = ids[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val label = recycled as? TextView ?: text("", 15, true).apply {
                    background = control()
                    minHeight = dp(48)
                    gravity = Gravity.CENTER_VERTICAL
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                }
                label.text = ids[position]
                label.setTextColor(if (ids[position] == settings.channel) accent else textColor)
                return label
            }
        }
        setOnItemClickListener { _, _, index, _ ->
            channel.setText(ids[index])
            hideKeyboard()
            if (tv) minutes.requestFocus()
        }
    }
    val compact = context.resources.configuration.screenHeightDp < 420
    column().apply {
        stack(row().apply {
            addView(button(context.getString(R.string.back)) {
                hideKeyboard()
                model.cancelGuideEdit()
            })
            flex(text(state.item.title, 19, true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, gap = 12)
            addView(reset)
        }, 0)
        val automatic = if (settings.provider.isBlank()) context.getString(R.string.guide_no_id)
            else context.getString(R.string.guide_automatic, settings.provider)
        stack(text(automatic, 14, true).apply {
            setTextColor(accent)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, 2)
        stack(row().apply {
            flex(channel)
            addView(button(context.getString(R.string.guide_id_find), click = ::find),
                LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(8) })
        }, 0)
        stack(row().apply {
            addView(text(context.getString(R.string.guide_minutes), 14).apply { labelFor = minutes.id })
            flex(minutes, gap = 8)
            addView(save, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(8) })
        }, 6)
        if (!compact) stack(text(context.getString(R.string.guide_edit_help), 14), 0)
        if (ids.isEmpty()) flex(text(context.getString(R.string.guide_id_empty), 14))
        else {
            if (!compact) stack(text(context.getString(R.string.guide_id_list), 14, true), 4)
            flex(list, gap = 4)
        }
        list.loadOnScroll({ state.settings.ids.more }) {
            val next = model.readMore(state) { it.guideSettings(requireNotNull(state.guide.position.playlist),
                state.item.id,state.query,ids.last()) }
            require(next.revision == settings.revision)
            ids.addAll(next.ids.items)
            state.settings = next.copy(ids=next.ids.copy(items=ids.toList()))
        }
        val target = if (state.browsing && ids.isNotEmpty()) list else channel
        if (tv) target.post {
            if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
        }
    }
}
