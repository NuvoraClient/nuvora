package dev.nuvora.player

import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

internal const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
internal const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

// Setting the variable font axis on each TextView makes a new native
// typeface for every heading. Keep only the two bundled Manrope weights.
private val headings = LruCache<Pair<Typeface, Int>, Typeface>(2)

internal class Design(val context: Context, theme: String = "dark", val options:org.json.JSONObject=org.json.JSONObject()) {
    private val config = context.resources.configuration
    val tv = config.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    val mediaCategoryLabels by lazy { context.resources.getStringArray(R.array.categories) }
    val wide get() = tv || (config.screenWidthDp >= 560 && config.screenWidthDp > config.screenHeightDp)
    val light = theme == "light"
    fun color(key:String,fallback:Int):Int = options.optString(key).takeIf { it.matches(Regex("#[0-9a-fA-F]{6}")) }
        ?.let(android.graphics.Color::parseColor) ?: fallback
    fun contrast(color:Int,on:Int):Int {
        val surface=on or android.graphics.Color.BLACK
        if(androidx.core.graphics.ColorUtils.calculateContrast(color,surface)>=4.5)return color
        return if(androidx.core.graphics.ColorUtils.calculateLuminance(surface)>.179) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    val background = color("canvas",context.getColor(when(theme) {
        "light" -> R.color.paper
        "oled" -> R.color.oled
        else -> R.color.midnight
    }))
    val surface = androidx.core.graphics.ColorUtils.setAlphaComponent(color("panel",context.getColor(if(light) R.color.light_surface else R.color.surface)),
        options.optInt("opacity",100).coerceIn(60,100)*255/100)
    val textColor = contrast(color("ink",context.getColor(if(light) R.color.midnight else R.color.text)),background)
    val secondary = contrast(context.getColor(if(light) R.color.light_secondary else R.color.secondary),background)
    val accent = color("accent",context.getColor(if(light) R.color.violet else R.color.highlight))
    private val violet = color("accent",context.getColor(R.color.violet))
    val fontScale=options.optInt("fontScale",100).coerceIn(90,125)/100f
    val font=Typeface.create(options.optString("font").takeUnless { it.isBlank() || it=="Default" },Typeface.NORMAL)
    private val displayFont by lazy {
        if (options.optString("font") !in listOf("", "Default") || android.os.Build.VERSION.SDK_INT < 26) font
        else context.resources.getFont(R.font.manrope)
    }
    val brandAccent = color("accent", context.getColor(R.color.electric_violet))
    val raised = androidx.core.graphics.ColorUtils.blendARGB(surface, textColor, .055f)
    val focusInk = contrast(color("focusColor", accent), background)
    val targetSize get() = maxOf(dp(48), (48 * context.resources.displayMetrics.density).toInt())
    val pageInset get() = dp(if (tv) 22 else 16)
    val sidebarWidth get() = dp(if (tv && options.optBoolean("expand", true)) 52 else 176)
    val heroHeight get() = if (tv) (context.resources.displayMetrics.heightPixels * .45f).toInt()
        .coerceIn(dp(206), dp(360)) else dp(if (wide) 312 else 348)

    fun panel(fill: Int = surface, radius: Int = 14) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(options.optInt("radius", radius).coerceIn(0,20)).toFloat()
    }

    // Only the artwork changes scale. The focus bounds and neighbouring cards stay fixed.
    fun View.artworkMotion() {
        isDuplicateParentStateEnabled = true
        scaleFeedback(duration(Motion.FOCUS), focus = true)
    }
    val gap=options.factor("spacing")
    fun dp(value: Int) = (value * context.resources.displayMetrics.density * (options.optInt("uiScale",100).coerceIn(90,120)/100f)).toInt()
    fun channelLabel(item:Title):String {
        val name=options.optBoolean("channelNames",true)
        val label=item.title.substringBefore(" · ").toIntOrNull()
        val title=if(label==null)item.title else item.title.substringAfter(" · ")
        if(!name)return (label ?: item.channelPosition).toString()
        if(!options.has("channelNumbers"))return item.title
        return if(options.optBoolean("channelNumbers"))"${label ?: item.channelPosition} · $title" else title
    }
    fun text(value: String, size: Int = 16, bold: Boolean = false) = TextView(context).apply {
        text = value
        typeface=font
        textSize = fontScale * (size * .91f + if (tv) 1.5f else 0f).coerceAtLeast(12f)
        setTextColor(if (bold) textColor else secondary)
        if (bold) {
            if (size >= 18 && android.os.Build.VERSION.SDK_INT >= 28) {
                val weight = if (size >= 24) 800 else 700
                if (displayFont === font) typeface = Typeface.create(font, weight, false)
                else typeface = headings[displayFont to weight] ?: Paint().apply {
                    typeface = displayFont
                    fontVariationSettings = "'wght' $weight"
                }.typeface.also { headings.put(displayFont to weight, it) }
            } else setTypeface(if (size >= 18) displayFont else font, Typeface.BOLD)
            if(size>=20)letterSpacing=-.025f
        }
        setPadding(0, dp(6), 0, dp(6))
    }

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    fun scroll(content: View) = ContentScroll(context, scrollDuration).apply {
        isFillViewport = true
        addView(content, MATCH, WRAP)
    }

    fun icon(resource: Int, tint: Int, size: Int = 20) =
        requireNotNull(context.getDrawable(resource)).mutate().apply {
            setTint(tint)
            setBounds(0, 0, dp(size), dp(size))
        }

    private fun shape(fill: Int, focused: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(options.optInt("radius",12).coerceIn(0,20)).toFloat()
        val raised=focused && fill==surface
        setColor(if(raised)androidx.core.graphics.ColorUtils.blendARGB(fill,accent,.085f) else fill)
        if (focused) setStroke(dp(3), contrast(color("focusColor",accent),if(fill==0) background else fill))
    }
    fun sidebarItem(selected: Boolean, focused: Boolean) =
        shape(if (selected) androidx.core.graphics.ColorUtils.blendARGB(surface,accent,.14f) else android.graphics.Color.TRANSPARENT, focused)

    fun control(fill: Int = surface) = StateListDrawable().apply {
        fun tint(amount: Float) = androidx.core.graphics.ColorUtils.blendARGB(fill, accent, amount)
        addState(intArrayOf(android.R.attr.state_pressed), shape(tint(.24f), true))
        addState(intArrayOf(android.R.attr.state_focused), shape(fill, true))
        addState(intArrayOf(android.R.attr.state_hovered), shape(tint(.13f), false))
        addState(intArrayOf(android.R.attr.state_selected), shape(if (fill == surface) tint(.16f) else fill, false))
        addState(intArrayOf(), shape(fill, false))
    }

    fun button(label: String, primary: Boolean = false, click: () -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        typeface=if (primary) Typeface.create(font, Typeface.BOLD) else font
        textSize = fontScale * (if (tv) 15f else 14f)
        setTextColor(if(primary) contrast(context.getColor(R.color.text),violet) else contrast(textColor,surface))
        background = control(if (primary) violet else surface)
        minimumWidth = targetSize
        minHeight = targetSize
        minWidth = targetSize
        setPadding(dp(14), dp(7), dp(14), dp(7))
        scaleFeedback(duration(Motion.PRESS))
        letterSpacing=0f
        setOnClickListener { click() }
    }

    fun input(label: Int, type: Int = InputType.TYPE_CLASS_TEXT, limit: Int = 256) = KeyboardInput(context).apply {
        hint = context.getString(label)
        isSingleLine = true
        inputType = type
        isSaveEnabled = false
        filters = arrayOf(InputFilter.LengthFilter(limit))
        setTextColor(textColor)
        setHintTextColor(secondary)
        textSize = if (tv) 16f else 15f
        background = control()
        minHeight = maxOf(dp(52),(48*resources.displayMetrics.density).toInt())
        setPadding(dp(12), 0, dp(12), 0)
    }

    fun brand() = text(context.getString(R.string.app_name), 24, true).apply {
        gravity = Gravity.CENTER_VERTICAL
        compoundDrawablePadding = dp(8)
        val mark = requireNotNull(context.getDrawable(R.drawable.nuvora))
        mark.setBounds(0, 0, dp(34), dp(34))
        setCompoundDrawables(mark, null, null, null)
    }

    fun browseHeader(title: String, navigate: () -> Unit, label: Int = R.string.back,
                     symbol: Int = R.drawable.ic_back) = row().apply {
        addView(action(context.getString(label),symbol,navigate))
        flex(text(title,if (wide) 26 else 23,true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        },gap=14)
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
        addView(child, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = (dp(gap)*this@Design.gap).toInt() })
    }

    fun LinearLayout.flex(child: View, weight: Float = 1f, gap: Int = 0) {
        val horizontal = orientation == LinearLayout.HORIZONTAL
        val params = if (horizontal) LinearLayout.LayoutParams(0, WRAP, weight)
            else LinearLayout.LayoutParams(MATCH, 0, weight)
        if (horizontal) params.marginStart = dp(gap) else params.topMargin = (dp(gap)*this@Design.gap).toInt()
        addView(child, params)
    }
}
