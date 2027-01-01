package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.Color
import android.view.Gravity
import android.widget.Button
import androidx.core.graphics.drawable.toDrawable
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import java.text.NumberFormat

private val rates = (1..8).map { it / 4f }

internal class PlaybackSpeed private constructor(
    private val design: Design, private val player: Player, private val state: Screen.Playing
) : Player.Listener {
    companion object {
        fun forTitle(design: Design, player: Player, state: Screen.Playing) =
            if (state.title?.canResume == true) PlaybackSpeed(design, player, state) else null
    }

    var change:(Float)->Unit = player::setPlaybackSpeed
    private val context = design.context
    private val numbers = NumberFormat.getNumberInstance(context.resources.configuration.locales[0])
    private var dialog: AlertDialog? = null
    val button = design.button("") { show() }.apply {
        minWidth = design.dp(56)
        if (!design.wide) setPadding(design.dp(8), design.dp(6), design.dp(8), design.dp(6))
    }

    init {
        player.addListener(this)
        if (state.speed != 1f && player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
            player.setPlaybackSpeed(state.speed)
        }
        update()
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        state.speed = playbackParameters.speed
        update()
    }

    override fun onAvailableCommandsChanged(availableCommands: Player.Commands) = update()
    override fun onPlayerErrorChanged(error: PlaybackException?) = update()

    private fun update() {
        val label = context.getString(R.string.speed_value, numbers.format(player.playbackParameters.speed))
        if (button.text != label) dismiss()
        button.text = label
        button.contentDescription = context.getString(R.string.speed_current, label)
        button.isEnabled = player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH) && player.playerError == null
        button.alpha = if (button.isEnabled) 1f else .5f
        if (!button.isEnabled) dismiss()
    }

    fun release() {
        player.removeListener(this)
        dismiss()
    }

    private fun dismiss() {
        dialog?.dismiss()
        dialog = null
    }

    private fun show() = with(design) {
        if (dialog?.isShowing == true) return@with
        val current = player.playbackParameters.speed
        val rows = column()
        var active: Button? = null
        for (rate in rates) {
            val value = context.getString(R.string.speed_value, numbers.format(rate))
            val label = if (rate == 1f) context.getString(R.string.speed_normal, value) else value
            val selected = current == rate
            val option = button(label, selected) {
                dismiss()
                if (player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) change(rate)
            }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                if (selected) {
                    active = this
                    setCompoundDrawablesRelative(null, null, icon(R.drawable.ic_check, textColor), null)
                    contentDescription = context.getString(R.string.track_selected, label)
                }
            }
            rows.stack(option, 5)
        }
        val close = button(context.getString(R.string.mini_close)) { dismiss() }
        val content = column().apply {
            background = control(design.background)
            val inset = dp(16)
            setPadding(inset, inset, inset, inset)
            addView(row().apply {
                flex(text(context.getString(R.string.playback_speed), 19, true))
                addView(close)
            })
            stack(scroll(rows).apply { isFillViewport = false }, 6)
        }
        dialog = AlertDialog.Builder(context).setView(content).show().also {
            it.window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            it.window?.setLayout(minOf(dp(360), context.resources.displayMetrics.widthPixels - dp(32)), WRAP)
            it.setOnDismissListener { dismissed -> if (dialog === dismissed) dialog = null }
        }
        val target = active ?: close
        target.post {
            if (tv) {
                if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
            }
            target.requestRectangleOnScreen(android.graphics.Rect(0, 0, target.width, target.height), true)
        }
    }
}

internal fun playbackClock(context:android.content.Context, now:Long, duration:Long, position:Long, speed:Float, options:org.json.JSONObject=org.json.JSONObject()):String {
    val clock=options.clock(context)
    val current=clock.format(java.util.Date(now))
    if(duration<=0 || position<0 || !speed.isFinite() || speed<=0f)return current
    val end=now+((duration-position).coerceAtLeast(0)/speed.toDouble()).toLong()
    val day=java.util.Calendar.getInstance(clock.timeZone)
    day.timeInMillis=now
    val date=day.get(java.util.Calendar.DAY_OF_YEAR)
    day.timeInMillis=end
    val tomorrow=if(day.get(java.util.Calendar.DAY_OF_YEAR)!=date)" tomorrow" else ""
    return current+"\nEnds"+tomorrow+" at "+clock.format(java.util.Date(end))
}
