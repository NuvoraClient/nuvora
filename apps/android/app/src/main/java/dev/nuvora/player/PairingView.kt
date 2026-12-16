package dev.nuvora.player

import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.CountDownTimer
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.zxing.BarcodeFormat
import com.google.zxing.WriterException
import com.google.zxing.qrcode.QRCodeWriter

private fun qrImage(design: Design, state: Screen.Pairing): Bitmap? {
    val link = "${state.origin}/#pair=${state.code}"
    val matrix = try {
        QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 384, 384)
    } catch (_: WriterException) {
        return null // Manual entry remains available for unusually long server addresses.
    }
    val dark = design.context.getColor(R.color.oled)
    val light = design.context.getColor(R.color.light_surface)
    val pixels = IntArray(matrix.width * matrix.height) { i ->
        if (matrix[i % matrix.width, i / matrix.width]) dark else light
    }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}

internal fun pairingView(design: Design, state: Screen.Pairing, model: LibraryModel): View = with(design) {
    val image = qrImage(design, state)?.let { bitmap ->
        ImageView(context).apply {
            isSaveEnabled = false
            contentDescription = context.getString(R.string.pair_qr)
            setImageBitmap(bitmap)
            adjustViewBounds = true
            maxWidth = dp(if (tv) 300 else 220)
            maxHeight = maxWidth
        }
    }
    val countdown = text("", 15)
    val details = column().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        stack(text(context.getString(R.string.pair_account, state.previous.member.name), 22, true))
        stack(text(context.getString(R.string.pair_instructions)))
        stack(text(state.origin, 16, true))
        if (!wide && image != null) addView(image, WRAP, WRAP)
        stack(text(state.code, 26, true).apply {
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setTextColor(accent)
            isSaveEnabled = false
        })
        countdown.gravity = Gravity.CENTER
        stack(countdown, 0)
        stack(row().apply {
            flex(button(context.getString(R.string.cancel_code), click = model::cancelCode))
            flex(button(context.getString(R.string.new_code), click = model::issueCode), gap = 8)
        })
    }
    val content = if (wide && image != null) row().apply {
        addView(image, LinearLayout.LayoutParams(0, WRAP, 1f))
        flex(details, 1.4f, 24)
    } else details
    val root = scroll(content)
    val remaining = state.deadline - SystemClock.elapsedRealtime()
    val timer = object : CountDownTimer(remaining, 1000) {
        override fun onTick(millis: Long) {
            countdown.text = context.getString(R.string.pair_time, DateUtils.formatElapsedTime((millis + 999) / 1000))
        }
        override fun onFinish() {
            if (model.screen.value === state) model.hideCode(R.string.code_expired)
        }
    }
    root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) { timer.start() }
        override fun onViewDetachedFromWindow(view: View) {
            timer.cancel()
            image?.setImageDrawable(null)
        }
    })
    root
}
