package dev.nuvora.player

import android.animation.ValueAnimator
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.widget.doAfterTextChanged

// Keep the editor mounted while the list below it changes.
internal fun EditText.searchOnPause(action: (String) -> Unit) {
    val submit = Runnable { if (isAttachedToWindow) action(text.toString().trim()) }
    doAfterTextChanged {
        removeCallbacks(submit)
        postDelayed(submit, if (it.isNullOrBlank()) 0 else 380)
    }
    doOnDetach { removeCallbacks(submit) }
}

internal fun Design.skeleton(hero: Boolean = false, lines: Boolean = false) = column().apply {
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    fun block() = View(context).apply { background = control(surface) }
    if (hero) addView(block(), MATCH, dp(if (tv) 252 else if (wide) 268 else 330))
    if (lines) repeat(3) { stack(block().apply { minimumHeight = dp(48) }, 8) }
    else repeat(if (hero) 1 else 2) {
        addView(block(), LinearLayout.LayoutParams(dp(140),dp(16)).apply { topMargin=dp(18) })
        stack(row().apply {
            repeat(if (wide) 7 else 3) { i ->
                flex(block().apply { minimumHeight=dp(if (wide) 164 else 142) },gap=if (i==0) 0 else 10)
            }
        },12)
    }
    doOnAttach {
        val percent=options.optInt("motion",100).coerceIn(0,150)
        if(percent==0 || android.os.Build.VERSION.SDK_INT>=26 && !ValueAnimator.areAnimatorsEnabled())return@doOnAttach
        val pulse = ValueAnimator.ofFloat(.55f,1f).apply {
            duration=780L*percent/100
            repeatCount=ValueAnimator.INFINITE
            repeatMode=ValueAnimator.REVERSE
            addUpdateListener { alpha=it.animatedValue as Float }
            start()
        }
        doOnDetach { pulse.cancel() }
    }
}
