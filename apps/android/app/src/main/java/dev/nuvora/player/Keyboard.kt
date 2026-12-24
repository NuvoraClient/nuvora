package dev.nuvora.player

import android.app.AlertDialog
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.view.descendants

internal fun View.hideKeyboard() {
    (rootView.findFocus() as? KeyboardInput)?.cancelPendingInput()
    val token = windowToken ?: return
    context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
}

// Opening a specific editor requests input once. Ordinary D-pad focus and
// returning from the system keyboard's Back action must not reopen it.
internal class KeyboardInput(context: Context) : EditText(context) {
    private var pending = false
    private val show = Runnable {
        if (pending && isAttachedToWindow && hasWindowFocus() && isFocused && isShown && isEnabled) {
            pending = false
            context.getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    init {
        isSingleLine = true
        isSaveEnabled = false
        editorAction(EditorInfo.IME_ACTION_DONE) { hideKeyboard() }
    }

    private val start = Runnable {
        if (!isAttachedToWindow || !isShown || !isEnabled || !requestFocus()) return@Runnable
        pending = true
        // A dialog can attach before its input connection has become active.
        post(show)
    }

    fun beginEditing() {
        cancelPendingInput()
        post(start)
    }

    fun cancelPendingInput() {
        pending = false
        removeCallbacks(start)
        removeCallbacks(show)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && pending) post(show)
    }

    override fun setError(error: CharSequence?, icon: Drawable?) {
        super.setError(error, icon)
        if (!error.isNullOrEmpty() && isAttachedToWindow) beginEditing()
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (focused || !isAttachedToWindow) return
        cancelPendingInput()
        val root = rootView
        root.post {
            if (root.hasWindowFocus() && root.findFocus() !is EditText) root.hideKeyboard()
        }
    }

    override fun onDetachedFromWindow() {
        cancelPendingInput()
        super.onDetachedFromWindow()
    }
}

// Touching a result should close the IME without swallowing the tap or
// flashing the keyboard closed between adjacent text fields.
internal fun ViewGroup.dismissOutsideEditor(event: MotionEvent) {
    if (event.actionMasked != MotionEvent.ACTION_DOWN) return
    val current = findFocus() as? EditText ?: return
    val bounds = Rect()
    if (descendants.filterIsInstance<EditText>().any {
        it.isEnabled && it.getGlobalVisibleRect(bounds) && bounds.contains(event.rawX.toInt(), event.rawY.toInt())
    }) return
    current.hideKeyboard()
}

internal fun EditText.editorAction(action: Int, perform: () -> Unit) {
    imeOptions = action
    setOnEditorActionListener { _, id, event ->
        when {
            event != null && event.keyCode != KeyEvent.KEYCODE_ENTER && event.keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER -> false
            event != null && event.action != KeyEvent.ACTION_DOWN -> true
            event != null && event.repeatCount != 0 -> true
            id != action && id != EditorInfo.IME_NULL && id != EditorInfo.IME_ACTION_DONE -> false
            else -> {
                if (isEnabled) perform()
                true
            }
        }
    }
}

internal fun editorSequence(fields: List<KeyboardInput>, start: KeyboardInput? = null,
    action: Int = EditorInfo.IME_ACTION_DONE, submit: (() -> Unit)? = null) {
    for ((field, next) in fields.zipWithNext()) {
        if (next.id == View.NO_ID) next.id = View.generateViewId()
        field.nextFocusForwardId = next.id
        field.editorAction(EditorInfo.IME_ACTION_NEXT) { next.beginEditing() }
    }
    fields.lastOrNull()?.let { last ->
        last.editorAction(action) {
            last.hideKeyboard()
            submit?.invoke()
        }
    }
    start?.beginEditing()
}

internal fun AlertDialog.editFields(vararg fields: KeyboardInput, start: KeyboardInput? = fields.firstOrNull(),
    submit: Boolean = true) {
    editorSequence(fields.toList(), start) {
        val button = getButton(AlertDialog.BUTTON_POSITIVE)
        if (submit && isShowing && button?.isEnabled == true) button.performClick()
    }
}
