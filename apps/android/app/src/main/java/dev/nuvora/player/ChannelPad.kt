package dev.nuvora.player

import android.view.Gravity
import android.view.KeyEvent
import android.widget.Button
import android.widget.ScrollView
import androidx.core.view.isVisible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@android.annotation.SuppressLint("ViewConstructor") // Built with player callbacks, never inflated.
internal class ChannelPad(
    private val design: Design,
    private val scope: CoroutineScope,
    private val tune: suspend (Int) -> Int?,
    private val resize: (Boolean) -> Unit
) : ScrollView(design.context) {
    private var digits = ""
    private var lookup: Job? = null
    private val numberText = design.text("", 28, true).apply {
        gravity = Gravity.CENTER
        letterSpacing = .12f
        setTextColor(design.accent)
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val notice = design.text("", 14).apply {
        gravity = Gravity.CENTER
        minLines = 2
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val confirm = design.button(context.getString(R.string.tune_confirm), true, ::submit)
    private lateinit var first: Button

    init {
        visibility = GONE
        isFillViewport = true
    }

    private fun buildPad() = with(design) {
        val content = column().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            addView(row().apply {
                flex(text(context.getString(R.string.channel_number), 18, true))
                addView(button(context.getString(R.string.mini_close)) { hide() })
            })
            addView(numberText, MATCH, WRAP)
            addView(notice, MATCH, WRAP)
            for (line in 0..3) {
                stack(row().apply {
                    for (column in 0..2) {
                        val index = line * 3 + column
                        val key = when (index) {
                            9 -> button(context.getString(R.string.tune_delete), click = ::erase).apply {
                                contentDescription = context.getString(R.string.tune_erase)
                            }
                            11 -> confirm
                            else -> {
                                val digit = if (index == 10) 0 else index + 1
                                button(digit.toString()) { append(digit) }
                            }
                        }
                        if (index == 0) first = key
                        flex(key, gap = if (column == 0) 0 else 6)
                    }
                }, 6)
            }
        }
        addView(content, MATCH, WRAP)
    }

    fun show() {
        if (isVisible) return
        if (!::first.isInitialized) buildPad()
        resize(true)
        visibility = VISIBLE
        edit("")
        scrollTo(0, 0)
        if (design.tv || !isInTouchMode) focus(first)
    }

    private fun focus(key: Button) {
        key.post {
            if (!key.isShown || (key === first && digits.isNotEmpty())) return@post
            if (isInTouchMode) key.requestFocusFromTouch() else key.requestFocus()
        }
    }

    fun hide() {
        if (!isVisible) return
        lookup?.cancel()
        visibility = GONE
        resize(false)
    }

    override fun onDetachedFromWindow() {
        lookup?.cancel()
        super.onDetachedFromWindow()
    }

    private fun edit(value: String) {
        lookup?.cancel()
        digits = value
        numberText.text = digits.ifEmpty { "—" }
        notice.setText(if (digits.length > 6) R.string.tune_invalid else R.string.tune_hint)
    }

    private fun append(digit: Int) {
        // Keep one excess digit visible so a long entry cannot tune its six-digit prefix.
        if (digits.length <= 6) edit(digits + digit)
    }

    private fun erase() = edit(digits.dropLast(1))

    private fun submit() {
        if (lookup?.isActive == true) return
        val number = digits.toIntOrNull()
        if (digits.length > 6 || number == null || number !in 1..999999) {
            notice.setText(R.string.tune_invalid)
            return
        }
        notice.setText(R.string.tune_loading)
        lookup = scope.launch {
            val error = tune(number)
            if (error == null) hide() else notice.setText(error)
        }
    }

    // Only physical digits open the pad. D-pad navigation remains native so
    // a remote without number keys can activate each button normally.
    fun handle(event: KeyEvent): Boolean {
        val code = event.keyCode
        val digit = when (code) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> code - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> code - KeyEvent.KEYCODE_NUMPAD_0
            else -> null
        }
        if (digit == null && (!isVisible ||
                (code != KeyEvent.KEYCODE_DEL && code != KeyEvent.KEYCODE_NUMPAD_ENTER))) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when {
                digit != null -> {
                    show()
                    append(digit)
                    focus(confirm)
                }
                code == KeyEvent.KEYCODE_DEL -> erase()
                else -> submit()
            }
        }
        return true
    }
}
