package dev.nuvora.player

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

internal fun playerHeader(
    design: Design, title: Title?, hasLast: Boolean, back: () -> Unit, switch: (ChannelAction) -> Unit,
    guide: () -> Unit
) = with(design) {
    val live = title?.kind == "live"
    fun controls() = row().apply {
        fun channel(label: Int, description: Int, action: ChannelAction) {
            val control = button(context.getString(label)) { switch(action) }.apply {
                contentDescription = context.getString(description)
                if (action == ChannelAction.LAST && !hasLast) {
                    isEnabled = false
                    alpha = 0.5f
                }
            }
            if (wide) addView(control, LinearLayout.LayoutParams(WRAP, WRAP).apply {
                marginStart = dp(6)
            }) else flex(control, gap = 6)
        }
        val open = button(context.getString(R.string.mini_guide_short), true, guide).apply {
            contentDescription = context.getString(R.string.mini_guide)
        }
        if (wide) addView(open) else flex(open)
        channel(R.string.ch_down, R.string.channel_down, ChannelAction.DOWN)
        channel(R.string.ch_up, R.string.channel_up, ChannelAction.UP)
        channel(R.string.channel_last, R.string.previous_channel, ChannelAction.LAST)
    }
    column().apply {
        addView(row().apply {
            addView(button(context.getString(R.string.back), click = back))
            flex(text(title?.title ?: context.getString(R.string.player), 16, true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, gap = 12)
            if (live && wide) addView(controls())
        })
        if (live && !wide) stack(controls(), 6)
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
