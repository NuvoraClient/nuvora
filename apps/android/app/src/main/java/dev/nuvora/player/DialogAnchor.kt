package dev.nuvora.player

import android.app.Dialog
import android.view.View

// The anchor often survives many openings of the same picker.
internal fun Dialog.dismissOnDetach(anchor: View, onDismiss: () -> Unit = {}) {
    val listener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = dismiss()
    }
    anchor.addOnAttachStateChangeListener(listener)
    setOnDismissListener {
        anchor.removeOnAttachStateChangeListener(listener)
        onDismiss()
    }
}
