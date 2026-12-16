package dev.nuvora.player

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

class Playback(
    context: Context,
    private val state: Screen.Playing,
    private val model: LibraryModel,
    private val status: (Int?) -> Unit,
) : Player.Listener {
    private val engine = ExoPlayer.Builder(context).build()
    val view = PlayerView(context).also { it.player = engine }
    private var ready = false
    private var ended = false
    private var released = false

    private fun releaseSlot() {
        if (state.title == null || released) return
        released = true
        model.releasePlayback(state.stream)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        val title = state.title ?: return
        if (!playWhenReady) {
            save()
            releaseSlot()
        } else if (released) {
            // Native replay controls must obtain a fresh reservation before resuming.
            engine.pause()
            model.play(title)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (engine.isPlaying) {
                save()
                view.postDelayed(this, 5000)
            }
        }
    }

    init {
        engine.addListener(this)
        val start = when {
            state.title == null -> model.localPosition
            state.title.canResume -> (state.stream.position.seconds * 1000).toLong()
            else -> 0L
        }
        val item = MediaItem.fromUri(state.stream.url)
        if (start > 0) engine.setMediaItem(item, start) else engine.setMediaItem(item)
        engine.prepare()
        engine.play()
    }

    private fun save() {
        if (!ready || ended) return
        if (state.title == null) model.localPosition = engine.currentPosition
        else if (state.title.canResume) model.checkpoint(engine.currentPosition)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        view.removeCallbacks(ticker)
        if (isPlaying) {
            ended = false
            view.postDelayed(ticker, 5000)
        } else if (engine.playbackState != Player.STATE_ENDED) save()
    }

    override fun onPlayerError(error: PlaybackException) {
        releaseSlot()
        status(R.string.failed)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_IDLE -> Unit
            Player.STATE_BUFFERING -> status(R.string.loading)
            Player.STATE_READY -> { ready = true; status(null) }
            Player.STATE_ENDED -> {
                ended = true
                releaseSlot()
                if (state.title == null) model.localPosition = 0
                else if (state.title.canResume) model.checkpoint(0)
            }
        }
    }

    fun release() {
        save()
        releaseSlot()
        view.removeCallbacks(ticker)
        engine.removeListener(this)
        view.player = null
        engine.release()
    }
}
