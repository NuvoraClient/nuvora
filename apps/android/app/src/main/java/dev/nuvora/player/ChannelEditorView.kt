package dev.nuvora.player

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.widget.doAfterTextChanged

internal fun validChannelName(name: String) = name.isNotBlank() && name.length <= 80 &&
    name.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }

class ChannelDraft(label: ChannelLabel) {
    var name = label.name.orEmpty()
    var number = label.number?.toString().orEmpty()

    fun error() = when {
        name.isNotBlank() && !validChannelName(name) -> R.string.channel_invalid_name
        number.isNotEmpty() && number.toIntOrNull()?.let { it in 1..999999 } != true -> R.string.channel_invalid_number
        else -> null
    }
}

internal fun channelEditorView(design: Design, editor: Screen.ChannelEditor, model: LibraryModel): View = with(design) {
    if (editor.saving) return@with text(context.getString(R.string.working)).apply { gravity = Gravity.CENTER }
    val draft = editor.draft
    val name = input(R.string.channel_name, limit = 80).apply {
        id = View.generateViewId()
        hint = editor.label.original
        setText(draft.name)
        setSelectAllOnFocus(true)
        imeOptions = EditorInfo.IME_ACTION_NEXT
        doAfterTextChanged { draft.name = it.toString() }
    }
    val number = input(R.string.number_hint, InputType.TYPE_CLASS_NUMBER, 6).apply {
        id = View.generateViewId()
        setText(draft.number)
        setSelectAllOnFocus(true)
        imeOptions = EditorInfo.IME_ACTION_DONE
        doAfterTextChanged { draft.number = it.toString() }
    }
    fun hideKeyboard() {
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(name.windowToken, 0)
    }
    val save = button(context.getString(R.string.guide_save), true) {
        val problem = draft.error()
        if (problem != null) {
            val field = if (problem == R.string.channel_invalid_number) number else name
            field.error = context.getString(problem)
            field.requestFocus()
        } else {
            hideKeyboard()
            name.submitForm(model) { model.saveChannel() }
        }
    }.apply { id = View.generateViewId() }
    name.nextFocusDownId = number.id
    name.nextFocusForwardId = number.id
    number.nextFocusDownId = save.id
    number.setOnEditorActionListener { _, action, _ ->
        action == EditorInfo.IME_ACTION_DONE && save.performClick()
    }
    val reset = button(context.getString(R.string.guide_reset)) {
        name.text.clear()
        number.text.clear()
        hideKeyboard()
        save.requestFocus()
    }
    val form = column().apply {
        stack(row().apply {
            addView(button(context.getString(R.string.back)) { hideKeyboard(); model.cancelChannelEdit() })
            flex(text(context.getString(R.string.edit_channel), 22, true), gap = 14)
        }, 0)
        stack(text(context.getString(R.string.channel_original, editor.label.original), 16, true).apply {
            setTextColor(accent)
        })
        stack(text(context.getString(R.string.channel_help), 14), 0)
        editor.notice?.let {
            stack(text(context.getString(it), 15, true).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
        }
        stack(text(context.getString(R.string.channel_name), 14).apply { labelFor = name.id })
        stack(name, 0)
        stack(text(context.getString(R.string.channel_number), 14).apply { labelFor = number.id })
        stack(number, 0)
        stack(row().apply {
            flex(reset)
            flex(save, gap = 10)
        }, 18)
    }
    val target = if (editor.notice == R.string.number_in_use) number else name
    if (tv) target.post {
        if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
    }
    scroll(form)
}
