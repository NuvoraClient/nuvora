package dev.nuvora.player

import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import androidx.core.view.descendants
import android.view.View.OnAttachStateChangeListener
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

// Keep the actual editor, including masked values, focus order and selections, in its
// window until the write succeeds. No Activity or draft is saved in the ViewModel.
internal fun EditText.submitForm(model: LibraryModel, dialog: AlertDialog? = null, submit: () -> Unit) {
    if (!isEnabled) return
    hideKeyboard()
    error = null
    val root = rootView as? ViewGroup ?: return
    val action = dialog?.getButton(AlertDialog.BUTTON_POSITIVE) ?: root.findFocus() as? Button
    val original = action?.text
    val controls = root.descendants.filter { it.isEnabled && (it is EditText || it is Button) &&
        it !== dialog?.getButton(AlertDialog.BUTTON_NEGATIVE) }.toList()
    val result = model.submitForm(submit)
    if (!isAttachedToWindow) return
    controls.forEach { it.isEnabled = false }
    action?.setText(R.string.form_working)
    val scope = MainScope()
    val listener = object : OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) {
            view.removeOnAttachStateChangeListener(this)
            scope.cancel()
        }
    }
    addOnAttachStateChangeListener(listener)
    scope.launch {
        val message = result.await()
        removeOnAttachStateChangeListener(listener)
        controls.forEach { it.isEnabled = true }
        action?.text = original
        if (message != null) {
            if (isInTouchMode) requestFocusFromTouch() else requestFocus()
            setSelection(text.length)
            error = message
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        } else dialog?.dismiss()
    }
}

// Only results from explicit form submissions are interpreted here. Browser notices
// from other operations (including successful edits) keep their normal behavior.
internal fun Screen.formError(): Int? = when (this) {
    is Screen.Welcome -> message
    is Screen.Problem -> message
    is Screen.Servers -> browser.notice
    is Screen.Addons -> browser.notice
    is Screen.Folders -> browser.notice
    is Screen.Debrid -> browser.notice
    is Screen.Unified -> browser.notice
    is Screen.Playlists -> notice?.takeIf { it == R.string.playlist_stale }
    is Screen.Devices -> notice?.takeIf { it == R.string.devices_changed }
    is Screen.LogoEditor -> notice
    is Screen.ChannelGroups -> notice
    is Screen.Timeline -> notice?.takeIf { it == R.string.guide_changed || it == R.string.channel_unavailable }
    else -> null
}
