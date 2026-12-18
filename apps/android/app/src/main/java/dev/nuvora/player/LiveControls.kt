package dev.nuvora.player

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.isNotEmpty

internal fun playerHeader(
    design: Design, title: Title?, hasLast: Boolean, back: () -> Unit, switch: (ChannelAction) -> Unit,
    guide: () -> Unit, keypad: () -> Unit, info: () -> Unit, tracks: () -> Unit, speed: PlaybackSpeed? = null,
    options: () -> Unit
) = with(design) {
    val live = title?.kind == "live"
    fun controls() = row().apply {
        fun action(label: Int, description: Int, primary: Boolean = false, click: () -> Unit) {
            val control = button(context.getString(label), primary, click).apply {
                contentDescription = context.getString(description)
                if (!wide) setPadding(dp(4), dp(6), dp(4), dp(6))
                if (label == R.string.channel_last && !hasLast) {
                    isEnabled = false
                    alpha = 0.5f
                }
            }
            val gap = if (isNotEmpty()) 6 else 0
            if (wide) addView(control, LinearLayout.LayoutParams(WRAP, WRAP).apply {
                marginStart = dp(gap)
            }) else flex(control, gap = gap)
        }
        fun channel(label: Int, description: Int, command: ChannelAction) =
            action(label, description) { switch(command) }

        action(R.string.mini_guide_short, R.string.mini_guide, true, guide)
        action(R.string.tune_keypad, R.string.tune_open, click = keypad)

        channel(R.string.ch_down, R.string.channel_down, ChannelAction.DOWN)
        channel(R.string.ch_up, R.string.channel_up, ChannelAction.UP)
        channel(R.string.channel_last, R.string.previous_channel, ChannelAction.LAST)
    }
    column().apply {
        val config = context.resources.configuration
        val stacked = (speed != null || live) && !wide && config.screenWidthDp < 320 * config.fontScale
        val compact = live && wide && config.screenWidthDp < 780 * config.fontScale
        val heading = text(title?.title ?: context.getString(R.string.player), 16, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(row().apply {
            val exit = button(context.getString(R.string.back), click = back)
            exit.minWidth = dp(48)
            if (!wide) exit.setPadding(dp(6), dp(6), dp(6), dp(6))
            if (stacked) flex(exit) else {
                addView(exit)
                flex(heading, gap = 12)
            }
            addView(button("⋯", click = options).apply {
                contentDescription = context.getString(R.string.player_options)
                setPadding(0, 0, 0, 0)
                textSize = 22f
            }, LinearLayout.LayoutParams(dp(48), WRAP).apply { if (speed == null) marginEnd = dp(6) else marginStart = dp(6) })
            if (speed != null) addView(speed.button, LinearLayout.LayoutParams(WRAP, WRAP).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            })
            addView(button(context.getString(R.string.tracks), click = tracks).apply {
                contentDescription = context.getString(R.string.track_menu)
                if (!wide) setPadding(dp(6), dp(6), dp(6), dp(6))
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { if (live) marginEnd = dp(6) })
            if (live) addView(button(context.getString(R.string.channel_info_short), click = info).apply {
                minWidth = dp(48)
                contentDescription = context.getString(R.string.channel_info)
                if (!wide) setPadding(dp(6), dp(6), dp(6), dp(6))
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(6) })
            if (live && wide && !compact) addView(controls())
        })
        if (stacked) addView(heading)
        if (live && (!wide || compact)) stack(controls(), 6)
    }
}

internal fun tuningView(design: Design, state: Screen.Tuning, model: LibraryModel, back: () -> Unit) =
    with(design) {
        val exit = button(context.getString(R.string.back), click = back)
        val retry = button(context.getString(R.string.retry_channel)) { model.play(state.title) }
        val previous = button(context.getString(R.string.previous_channel), true) {
            model.switchChannel(ChannelAction.LAST)
        }
        val offerLast = state.error != null && model.hasLast(state.title)
        val focus: View = when {
            offerLast -> previous
            state.error != null -> retry
            else -> exit
        }
        if (tv) focus.post {
            if (focus.isInTouchMode) focus.requestFocusFromTouch() else focus.requestFocus()
        }
        scroll(column().apply {
            gravity = Gravity.CENTER_VERTICAL
            stack(text(state.title.title, 20, true))
            stack(text(context.getString(state.error ?: R.string.loading)))
            if (offerLast) stack(previous)
            if (state.error != null) stack(retry)
            stack(exit)
        })
    }
