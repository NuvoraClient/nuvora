package dev.nuvora.player

import android.os.SystemClock
import android.text.TextUtils
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.media3.common.AudioAttributes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

// Exactly one additional, independently authorized stream. The primary remains
// the audio focus owner and controls the lifetime of the pair.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class Multiview(
    private val design: Design,
    private val primary: Playback,
    private val model: LibraryModel
) : Player.Listener {
    val pane = design.column()
    private val video = PlayerView(design.context).apply {
        useController = false
        isFocusable = false
        descendantFocusability = LinearLayout.FOCUS_BLOCK_DESCENDANTS
    }
    private val status = design.text("", 14).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private var extra: ExoPlayer? = null
    private var slot: Stream? = null
    private var retries = LiveRetries()
    private var alternate = false
    private val fallback = Runnable {
        val formats = slot?.formats ?: return@Runnable
        extra?.apply {
            setLiveChannel(design.context, formats.item(formats.primary), model.trackDefaults().buffer)
            prepare()
        }
    }
    private val retry = Runnable {
        extra?.apply {
            seekToDefaultPosition()
            prepare()
        }
    }
    private val audio = design.button("") { sound?.switch() }
    private val close = design.button(design.context.getString(R.string.multiview_close)) { hide() }
    private var sound: MultiviewAudio? = null
    private var previous: View? = null
    val showing get() = pane.isVisible

    init {
        with(design) {
            pane.visibility = View.GONE
            pane.setPadding(dp(4), 0, dp(4), 0)
            pane.addView(row().apply {
                flex(audio)
                flex(close, gap = 6)
            })
            pane.flex(video)
            pane.addView(status)
            status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    }

    fun show(item: Title, stream: Stream) {
        previous = pane.rootView.findFocus()
        pane.isVisible = true
        showStatus(R.string.loading)
        slot = stream
        retries = LiveRetries()
        primary.engine.addListener(this)
        try {
            val defaults = model.trackDefaults()
            val player = playbackEngine(design.context, item, defaults.copy(
                output = defaults.output.copy(match = DisplayMatch.OFF)), secondary = true)
            extra = player
            player.setAudioAttributes(AudioAttributes.DEFAULT, false)
            video.player = player
            player.trackSelectionParameters = defaults.applyTo(player.trackSelectionParameters)
            sound = MultiviewAudio(design, primary, player, item.title, audio)
            player.addListener(secondary)
            alternate = stream.formats.selected != stream.formats.primary
            player.setLiveChannel(design.context, stream.formats.item(), defaults.buffer)
            player.prepare()
            player.play()
        } catch (_: RuntimeException) {
            fail()
        }
        close.post { if (showing && design.tv) close.requestFocusFromTouch() }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) hide()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) hide()
    }

    private val secondary = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) retries.playing(SystemClock.elapsedRealtime())
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_IDLE -> Unit
                Player.STATE_READY -> status.isVisible = false
                Player.STATE_BUFFERING -> showStatus(R.string.loading)
                Player.STATE_ENDED -> if (!tryOriginal()) fail()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (tryOriginal()) return
            val delay = retries.retry(error.errorCode, SystemClock.elapsedRealtime()) ?: return fail()
            showStatus(R.string.reconnecting)
            video.postDelayed(retry, delay)
        }
    }

    private fun showStatus(message: Int) {
        status.setText(message)
        status.isVisible = true
    }

    private fun tryOriginal(): Boolean {
        if (!alternate) return false
        alternate = false
        showStatus(R.string.reconnecting)
        video.post(fallback)
        return true
    }

    private fun fail() {
        stop()
        showStatus(R.string.multiview_error)
        audio.isVisible = false
        if (design.tv) close.requestFocus()
    }

    private fun stop() {
        video.removeCallbacks(retry)
        video.removeCallbacks(fallback)
        alternate = false
        sound?.close()
        sound = null
        extra?.let {
            it.removeListener(secondary)
            video.player = null
            it.release()
        }
        extra = null
        slot?.let(model::releasePlayback)
        slot = null
    }

    fun hide() {
        if (!showing) return
        primary.engine.removeListener(this)
        stop()
        pane.isVisible = false
        if (previous?.requestFocus() != true) primary.view.requestFocus()
        previous = null
    }
}
