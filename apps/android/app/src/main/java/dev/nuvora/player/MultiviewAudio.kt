package dev.nuvora.player

import android.text.TextUtils
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView

// HDMI passthrough can ignore a gain of zero. Detach the other renderer
// before starting the requested one, without changing either media source.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class MultiviewAudio(
    private val design: Design, primary: Playback, secondaryView: PlayerView,
    secondary: ExoPlayer, title: String, private val button: Button
) {
    private val first = Output(primary.engine, primary.view as PlayerView, primary.state.title?.title.orEmpty())
    private val second = Output(secondary, secondaryView, title)
    private var audible = first
    private var pending: Output? = null
    private var starting = true
    private var closed = false
    private val timeout = Runnable { pending?.let(::failed) }

    private inner class Output(val player: ExoPlayer, view: PlayerView, val name: String) :
        Player.Listener, AnalyticsListener {
        val badge = ImageView(design.context).apply {
            contentDescription = context.getString(R.string.multiview_sound, name)
            setImageDrawable(design.icon(android.R.drawable.ic_lock_silent_mode_off, design.textColor))
            background = design.panel(design.background, 16)
            val inset = design.dp(6)
            setPadding(inset, inset, inset, inset)
            isVisible = false
            view.overlayFrameLayout?.addView(this, FrameLayout.LayoutParams(
                design.dp(32), design.dp(32), Gravity.TOP or Gravity.START).apply {
                topMargin = inset
                marginStart = inset
            })
        }
        val selected get() = player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
        val supported get() = player.currentTracks.isTypeSupported(C.TRACK_TYPE_AUDIO, true)
        fun enable(value: Boolean) {
            val params = player.trackSelectionParameters
            if (value == (C.TRACK_TYPE_AUDIO in params.disabledTrackTypes))
                player.trackSelectionParameters = params.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !value).build()
        }
        fun attach() {
            player.addListener(this)
            player.addAnalyticsListener(this)
        }
        fun detach() {
            player.removeAnalyticsListener(this)
            player.removeListener(this)
            (badge.parent as? FrameLayout)?.removeView(badge)
        }
        override fun onTracksChanged(tracks: Tracks) = reconcile()
        override fun onPlaybackStateChanged(playbackState: Int) = reconcile()
        override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
            if (closed || pending !== this || !selected) return
            button.removeCallbacks(timeout)
            pending = null
            audible = this
            render()
        }
    }

    init {
        button.maxLines = 2
        button.ellipsize = TextUtils.TruncateAt.END
        button.isVisible = true
        second.enable(false)
        first.attach()
        second.attach()
        render()
    }

    private fun render() {
        first.badge.isVisible = audible === first && first.selected
        second.badge.isVisible = audible === second && second.selected
        button.text = design.context.getString(R.string.multiview_audio,
            if (audible === first) second.name else first.name)
    }

    fun switch() {
        if (closed || pending != null) return
        starting = false
        val target = if (audible === first) second else first
        if (!target.supported || target.player.playbackState != Player.STATE_READY) {
            unavailable(target)
            return
        }
        pending = target
        button.postDelayed(timeout, 6000)
        audible.enable(false)
        reconcile()
    }

    private fun reconcile() {
        if (closed) return
        val target = pending
        if (target != null) {
            if (!audible.selected) target.enable(true)
            return
        }
        if (starting && second.player.playbackState == Player.STATE_READY) {
            switch()
            return
        }
        // Choosing a primary audio track in the Tracks menu also selects that pane.
        if (audible === second && (first.selected || second.player.playerError != null ||
                (second.player.playbackState == Player.STATE_READY && !second.supported))) {
            second.enable(false)
            audible = first
            first.enable(true)
        }
        render()
    }

    private fun unavailable(output: Output) {
        Toast.makeText(design.context, design.context.getString(R.string.multiview_silent, output.name),
            Toast.LENGTH_SHORT).show()
    }

    private fun failed(target: Output) {
        pending = null
        target.enable(false)
        audible.enable(true)
        unavailable(target)
        render()
    }

    fun close() {
        closed = true
        button.removeCallbacks(timeout)
        first.detach()
        second.detach()
        second.enable(false)
        first.enable(true)
    }
}
