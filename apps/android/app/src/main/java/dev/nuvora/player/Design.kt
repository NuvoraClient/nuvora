package dev.nuvora.player

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

internal const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
internal const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

internal class Design(val context: Context, theme: String = "dark") {
    private val config = context.resources.configuration
    val tv = config.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    val wide = tv || (config.screenWidthDp >= 560 && config.screenWidthDp > config.screenHeightDp)
    val light = theme == "light"
    val background = context.getColor(when (theme) {
        "light" -> R.color.paper
        "oled" -> R.color.oled
        else -> R.color.midnight
    })
    val surface = context.getColor(if (light) R.color.light_surface else R.color.surface)
    val textColor = context.getColor(if (light) R.color.midnight else R.color.text)
    val secondary = context.getColor(if (light) R.color.light_secondary else R.color.secondary)
    val accent = context.getColor(if (light) R.color.violet else R.color.highlight)
    private val violet = context.getColor(R.color.violet)

    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    fun text(value: String, size: Int = 16, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = (size + if (tv) 3 else 0).toFloat()
        setTextColor(if (bold) textColor else secondary)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(6), 0, dp(6))
    }

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    fun scroll(content: View) = ScrollView(context).apply {
        isFillViewport = true
        addView(content, MATCH, WRAP)
    }

    fun icon(resource: Int, tint: Int, size: Int = 20) =
        requireNotNull(context.getDrawable(resource)).mutate().apply {
            setTint(tint)
            setBounds(0, 0, dp(size), dp(size))
        }

    private fun shape(fill: Int, focused: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(fill)
        if (focused) setStroke(dp(3), accent)
    }
    fun control(fill: Int = surface) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), shape(fill, true))
        addState(intArrayOf(android.R.attr.state_pressed), shape(fill, true))
        addState(intArrayOf(android.R.attr.state_selected), shape(fill, true))
        addState(intArrayOf(), shape(fill, false))
    }

    fun button(label: String, primary: Boolean = false, click: () -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        textSize = if (tv) 17f else 15f
        setTextColor(if (primary) context.getColor(R.color.text) else textColor)
        background = control(if (primary) violet else surface)
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        setOnClickListener { click() }
    }

    fun input(label: Int, type: Int = InputType.TYPE_CLASS_TEXT, limit: Int = 256) = EditText(context).apply {
        hint = context.getString(label)
        isSingleLine = true
        inputType = type
        isSaveEnabled = false
        filters = arrayOf(InputFilter.LengthFilter(limit))
        setTextColor(textColor)
        setHintTextColor(secondary)
        textSize = if (tv) 18f else 16f
        background = control()
        minHeight = dp(52)
        setPadding(dp(12), 0, dp(12), 0)
    }

    fun brand() = text(context.getString(R.string.app_name), 24, true).apply {
        gravity = Gravity.CENTER_VERTICAL
        compoundDrawablePadding = dp(8)
        val mark = requireNotNull(context.getDrawable(R.drawable.nuvora))
        mark.setBounds(0, 0, dp(34), dp(34))
        setCompoundDrawables(mark, null, null, null)
    }

    fun titleRow() = column().apply {
        background = control()
        setPadding(dp(16), dp(7), dp(16), dp(7))
        for (i in 0..1) addView(text("", if (i == 0) 17 else 14, i == 0).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, dp(2))
        })
    }

    fun LinearLayout.stack(child: View, gap: Int = 10) {
        addView(child, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(gap) })
    }

    fun LinearLayout.flex(child: View, weight: Float = 1f, gap: Int = 0) {
        val horizontal = orientation == LinearLayout.HORIZONTAL
        val params = if (horizontal) LinearLayout.LayoutParams(0, WRAP, weight)
            else LinearLayout.LayoutParams(MATCH, 0, weight)
        if (horizontal) params.marginStart = dp(gap) else params.topMargin = dp(gap)
        addView(child, params)
    }
}
