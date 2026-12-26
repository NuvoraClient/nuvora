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
    private val audio = design.button("") { listen(!listening) }
    private val close = design.button(design.context.getString(R.string.multiview_close)) { hide() }
    private var listening = false
    private var title = ""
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
        title = item.title
        slot = stream
        retries = LiveRetries()
        primary.engine.addListener(this)
        try {
            val defaults = model.trackDefaults()
            val player = playbackEngine(design.context, item, defaults.copy(
                output = defaults.output.copy(match = DisplayMatch.OFF)))
            extra = player
            player.setAudioAttributes(AudioAttributes.DEFAULT, false)
            video.player = player
            listen(false)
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

    private fun listen(second: Boolean) {
        listening = second
        primary.engine.volume = if (second) 0f else 1f
        extra?.volume = if (second) 1f else 0f
        audio.text = design.context.getString(R.string.multiview_audio,
            if (second) primary.state.title?.title else title)
        audio.maxLines = 2
        audio.ellipsize = TextUtils.TruncateAt.END
        audio.isVisible = true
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
                Player.STATE_READY -> status.text = title
                Player.STATE_BUFFERING -> status.setText(R.string.loading)
                Player.STATE_ENDED -> if (!tryOriginal()) fail()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (tryOriginal()) return
            val delay = retries.retry(error.errorCode, SystemClock.elapsedRealtime()) ?: return fail()
            status.setText(R.string.reconnecting)
            video.postDelayed(retry, delay)
        }
    }

    private fun tryOriginal(): Boolean {
        if (!alternate) return false
        alternate = false
        status.setText(R.string.reconnecting)
        video.post(fallback)
        return true
    }

    private fun fail() {
        stop()
        status.setText(R.string.multiview_error)
        audio.isVisible = false
        if (design.tv) close.requestFocus()
    }

    private fun stop() {
        video.removeCallbacks(retry)
        video.removeCallbacks(fallback)
        alternate = false
        extra?.let {
            it.removeListener(secondary)
            video.player = null
            it.release()
        }
        extra = null
        primary.engine.volume = 1f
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
