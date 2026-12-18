package dev.nuvora.player

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.widget.Button
import androidx.core.content.edit
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SeekIntervalsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val movie = Title(1, "Movie", "", "vod", 0.0, false)
    private val custom = TrackDefaults(rewindSeconds = 10, forwardSeconds = 30)

    @Test fun missingOrUnsupportedIntervalsFallBackIndependently() {
        val prefs = context.getSharedPreferences("track-defaults", Context.MODE_PRIVATE)
        val store = TrackPreferences(context)
        prefs.edit { putString("audio:local", "en") }
        val original = TrackDefaults(audio = "en")
        assertEquals(original, store.read("local"))
        prefs.edit {
            putInt("rewind:local", 0)
            putInt("forward:local", 60)
        }
        assertEquals(original.copy(forwardSeconds = 60), store.read("local"))
        prefs.edit {
            putInt("rewind:local", 20)
            putInt("forward:local", Int.MAX_VALUE)
        }
        assertEquals(original.copy(rewindSeconds = 20), store.read("local"))
    }

    @Test fun onlyMoviesAndEpisodesUseSavedIntervals() {
        for (kind in listOf("vod", "episode", "live", "replay", "radio", null)) {
            val engine = playbackEngine(context, kind?.let { movie.copy(kind = it) }, custom)
            try {
                val eligible = kind == "vod" || kind == "episode"
                assertEquals(if (eligible) 10000L else 5000L, engine.seekBackIncrement)
                assertEquals(if (eligible) 30000L else 15000L, engine.seekForwardIncrement)
            } finally {
                engine.release()
            }
        }
    }

    @Test @Config(qualifiers="w360dp-h720dp-port")
    fun playerButtonsShowSavedAmountsAndRespectAvailableCommands() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val engine = playbackEngine(activity, movie, custom)
            val view = PlayerView(activity)
            activity.setContentView(view)
            val rewind = view.findViewById<Button>(androidx.media3.ui.R.id.exo_rew_with_amount)
            val forward = view.findViewById<Button>(androidx.media3.ui.R.id.exo_ffwd_with_amount)
            var back = 0
            var ahead = 0
            try {
                for (allowed in listOf(true, false)) {
                    view.player = object : ForwardingPlayer(engine) {
                        override fun isCommandAvailable(command: Int) = when (command) {
                            Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD -> allowed
                            else -> super.isCommandAvailable(command)
                        }
                        override fun seekBack() { back++ }
                        override fun seekForward() { ahead++ }
                    }
                    view.showController()
                    shadowOf(Looper.getMainLooper()).idle()
                    assertEquals(allowed, rewind.isEnabled)
                    assertEquals(allowed, forward.isEnabled)
                    if (allowed) {
                        assertEquals("10", rewind.text.toString())
                        assertEquals("30", forward.text.toString())
                        assertTrue(rewind.isShown && forward.isShown)
                        rewind.performClick()
                        forward.performClick()
                        assertEquals(1, back)
                        assertEquals(1, ahead)
                    }
                }
            } finally {
                view.player = null
                engine.release()
            }
        }
    }
}
