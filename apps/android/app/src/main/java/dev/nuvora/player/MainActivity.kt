package dev.nuvora.player

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

class MainActivity : Activity() {
    private lateinit var screen: PlayerView
    private lateinit var status: TextView
    private var player: ExoPlayer? = null
    private var source: Uri? = null
    private var position = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (24 * resources.displayMetrics.density).toInt()
        val address = EditText(this).apply {
            hint = getString(R.string.address)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            isSaveEnabled = false
        }
        status = TextView(this).apply {
            textSize = 20f
            text = getString(R.string.player)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        screen = PlayerView(this)
        val play = Button(this).apply {
            text = getString(R.string.play)
            setOnClickListener {
                val uri = Uri.parse(address.text.toString().trim())
                if (uri.scheme != "https" || uri.host.isNullOrEmpty() || uri.userInfo != null) {
                    status.setText(R.string.invalid)
                    return@setOnClickListener
                }
                source = uri
                position = 0L
                startPlayback()
                screen.requestFocus()
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(getColor(R.color.midnight))
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets,view)
                    .getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                view.setPadding(padding+bars.left, padding+bars.top, padding+bars.right, padding+bars.bottom)
                insets
            }
            addView(status)
            addView(address)
            addView(play)
            addView(screen, LinearLayout.LayoutParams(-1, 0, 1f))
        })
    }

    private fun startPlayback() {
        val uri = source ?: return
        val engine = player ?: ExoPlayer.Builder(this).build().also {
            player = it
            screen.player = it
            it.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    status.setText(R.string.failed)
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) status.setText(R.string.player)
                    if (state == Player.STATE_BUFFERING) status.setText(R.string.loading)
                }
            })
        }
        engine.setMediaItem(MediaItem.fromUri(uri), position)
        engine.prepare()
        engine.play()
    }

    override fun onStart() {
        super.onStart()
        startPlayback()
    }

    override fun onStop() {
        position = player?.currentPosition ?: 0L
        screen.player = null
        player?.release()
        player = null
        super.onStop()
    }
}
