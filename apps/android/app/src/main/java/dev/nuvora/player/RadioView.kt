package dev.nuvora.player

import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.media3.common.Player

// The station stays visible while buffering or paused. Media keys and the
// focused button use the same action, including after a lease was released.
@android.annotation.SuppressLint("ViewConstructor")
internal class RadioView(
    design: Design, station: Title, val player: Player, private val reopen: () -> Unit
) : ScrollView(design.context), Player.Listener {
    private val status = design.text("", 14, true).apply {
        gravity = Gravity.CENTER
        setTextColor(design.accent)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val action = design.button(context.getString(R.string.listen), true) { toggle() }
    private val stopped get() = player.playerError != null || player.playbackState == Player.STATE_ENDED

    init {
        isFillViewport = true
        with(design) {
            val size = dp(if (wide) 148 else 126)
            val art = ImageView(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(context.getColor(R.color.tile_cobalt), context.getColor(R.color.violet),
                        context.getColor(R.color.tile_orchid))).apply { cornerRadius = dp(26).toFloat() }
                setImageDrawable(icon(R.drawable.ic_radio, context.getColor(R.color.text)))
                val inset = size / 4
                setPadding(inset, inset, inset, inset)
            }
            val content = column().apply {
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(12), dp(20), dp(20))
                addView(art, size, size)
                stack(status, 16)
                stack(text(station.title, 26, true).apply {
                    gravity = Gravity.CENTER
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }, 0)
                if (station.group.isNotBlank()) stack(text(station.group, 16).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, 0)
                addView(action, LinearLayout.LayoutParams(dp(192), WRAP).apply { topMargin = dp(18) })
            }
            addView(content, MATCH, WRAP)
            if (tv) action.post {
                if (action.isInTouchMode) action.requestFocusFromTouch() else action.requestFocus()
            }
        }
        player.addListener(this)
        update()
    }

    private fun toggle() {
        when {
            stopped -> reopen()
            player.playWhenReady -> player.pause()
            else -> player.play()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val playing = !stopped && player.playWhenReady
        val change = when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> true
            KeyEvent.KEYCODE_MEDIA_PLAY -> !playing
            KeyEvent.KEYCODE_MEDIA_PAUSE -> playing
            else -> return super.dispatchKeyEvent(event)
        }
        if (change && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) toggle()
        return true
    }

    override fun onEvents(player: Player, events: Player.Events) = update()

    private fun update() {
        status.setText(when {
            player.playerError != null -> R.string.failed
            stopped -> R.string.radio_ended
            player.isPlaying -> R.string.on_air
            !player.playWhenReady -> R.string.auto_paused
            else -> R.string.loading
        })
        action.setText(when {
            stopped -> R.string.retry_channel
            player.playWhenReady -> R.string.pause
            else -> R.string.listen
        })
    }
}
