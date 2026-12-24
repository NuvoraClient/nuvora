package dev.nuvora.player

import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout

internal fun profileChooser(
    design: Design, state: Screen.Profiles, refresh: () -> Unit, leave: () -> Unit,
    add: () -> Unit, select: (Viewer) -> Unit
): View = with(design) {
    val config = context.resources.configuration
    val compact = config.screenHeightDp < 420
    val inset = if (tv) 40 else if (wide) 28 else 16
    val margin = if (tv) 16 else if (compact) 2 else 10
    val header = row().apply {
        setPadding(dp(inset),dp(margin),dp(inset),0)
        flex(brand().apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
    }
    val tools = buildList {
        if (!state.offline) add(action("Refresh profiles", R.drawable.ic_refresh, refresh))
        add(action(if (state.offline) "Exit Offline mode" else "Sign out", R.drawable.ic_exit, leave))
    }
    for (tool in tools) {
        tool.background = control(Color.TRANSPARENT)
        header.addView(tool)
    }
    tools.first().id = View.generateViewId()
    val profiles: List<Viewer?> = if (state.offline) state.viewers + null else state.viewers
    val available = (config.screenWidthDp * context.resources.displayMetrics.density).toInt() - 2*dp(inset)
    val limit = (available / dp(if (wide && !compact) 148 else 122)).coerceIn(1, if (wide) 5 else 3)
    // Balance the last row so a sixth profile never sits alone below five.
    val rows = (profiles.size + limit - 1) / limit
    val columns = if (rows == 0) 1 else (profiles.size + rows - 1) / rows
    val dense = wide && rows > 1 && config.screenHeightDp < 640
    val content = column().apply {
        gravity = Gravity.CENTER
        setPadding(dp(inset), dp(if (compact || dense) 4 else 16), dp(inset),
            dp(when { compact -> 12; dense -> 24; else -> 64 }))
        stack(text("Who’s watching?", when { compact -> 26; wide && !dense -> 40; else -> 32 }, true).apply {
            gravity = Gravity.CENTER
            androidx.core.view.ViewCompat.setAccessibilityHeading(this,true)
        }, 0)
    }
    val message = state.error ?: if (state.viewers.isNotEmpty()) null else if (state.offline)
        "Add a profile to use Offline mode." else "Ask your administrator to assign a profile."
    if (message != null) with(content) {
        stack(text(message).apply {
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, 4)
    }

    val ideal = when {
        compact -> 124
        dense -> 144
        !wide -> if (profiles.size == 1) 182 else 152
        profiles.size <= 3 -> 182
        else -> 164
    }
    val cell = minOf(dp(ideal), available / columns).coerceAtLeast(dp(80))
    val portrait = when {
        dense -> minOf(cell - dp(14),dp(116))
        wide -> cell - dp(14)
        else -> cell - dp(8)
    }
    var first: View? = null
    for ((index, group) in profiles.chunked(columns).withIndex()) {
        val line = row().apply { gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP }
        for (viewer in group) {
            val label = viewer?.name ?: "Add profile"
            val art = ProfileArtwork(design, viewer?.avatar, viewer?.protected == true)
            val name = text(label, if (wide) 19 else 17, true).apply {
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(5),dp(if (dense) 0 else 4),dp(5),dp(5))
                setTextColor(if (tv) secondary else textColor)
            }
            val tile = column().apply {
                id = View.generateViewId()
                isFocusable = true
                gravity = Gravity.CENTER_HORIZONTAL
                contentDescription = if (viewer?.protected == true) "$label, PIN required" else label
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                name.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                addView(art, portrait, portrait)
                addView(name, MATCH, WRAP)
                setOnClickListener { if (viewer == null) add() else select(viewer) }
                fun highlight(active: Boolean) {
                    art.isSelected = active
                    art.invalidate()
                    name.setTextColor(if (active || !tv) textColor else secondary)
                    val scale = if (active) 1.045f else 1f
                    art.animate().scaleX(scale).scaleY(scale).setDuration(scrollDuration).start()
                }
                setOnFocusChangeListener { _, focused ->
                    highlight(focused || isHovered)
                    if (focused) tools.forEach { it.nextFocusDownId = id }
                }
                setOnHoverListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_HOVER_ENTER) highlight(true)
                    if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) highlight(isFocused)
                    false
                }
                if (index == 0) nextFocusUpId = tools.first().id
            }
            if (first == null) first = tile
            line.addView(tile, cell, WRAP)
        }
        with(content) { stack(line, if (compact || dense) 6 else if (index == 0 && wide) 28 else 14) }
    }
    val pane = column().apply {
        addView(header, MATCH, WRAP)
        flex(scroll(content))
    }
    FrameLayout(context).apply {
        addView(ProfileSky(design, dense || compact), MATCH, MATCH)
        addView(pane, MATCH, MATCH)
        post {
            if (!tv && isInTouchMode) return@post
            val target = first ?: tools.first()
            if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
        }
    }
}
