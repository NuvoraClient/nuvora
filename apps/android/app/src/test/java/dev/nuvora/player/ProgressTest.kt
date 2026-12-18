package dev.nuvora.player

import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test

class ProgressTest {
    @Test fun progressUsesAcknowledgedRevisionsSkipsDuplicatesAndResetsAtEnd() {
        val sent = mutableListOf<Position>()
        val writer = ProgressWriter(Position(3.0, 2)) {
            sent.add(it)
            it.copy(revision = it.revision + 1)
        }
        listOf(3.0, Double.NaN, -1.0, 8.5, 8.5, 0.0, 0.0).forEach(writer::record)
        assertEquals(listOf(Position(8.5, 2), Position(0.0, 3)), sent)
    }

    @Test fun shortEpisodesCanFinishAndRestartBeforeTheFirstTimedCheckpoint() {
        val sent = mutableListOf<Position>()
        val writer = ProgressWriter(Position(0.0, 0)) { sent.add(it); it.copy(revision = it.revision + 1) }
        writer.record(0.0, watched = true)
        writer.record(0.0, watched = true)
        writer.record(0.0)
        writer.record(1.0)
        assertEquals(listOf(Position(0.0, 0, true), Position(0.0, 1), Position(1.0, 2)), sent)
    }

    @Test fun conflictOrLostResponseStopsSubsequentWrites() {
        var attempts = 0
        val writer = ProgressWriter(Position(0.0, 0)) { attempts++; throw ServerError(409) }
        assertThrows(ServerError::class.java) { writer.record(10.0) }
        writer.record(15.0)
        assertEquals(1, attempts)
    }

    @Test fun replayAfterEndRequiresANewReservationEvenWithoutPlayIntentChange() {
        val actions = mutableListOf<String>()
        val listener = ReservationListener(
            pause = { actions.add("pause") },
            release = { actions.add("release") },
            reopen = { actions.add("reopen") }
        )
        listener.onIsPlayingChanged(true)
        listener.onIsPlayingChanged(false)
        listener.onPlaybackStateChanged(Player.STATE_BUFFERING)
        assertTrue(actions.isEmpty())
        listener.onPlaybackStateChanged(Player.STATE_ENDED)
        assertEquals(listOf("release", "pause"), actions)
        listener.onIsPlayingChanged(true)
        listener.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.close()
        assertEquals(listOf("release", "pause", "pause", "reopen"), actions)
    }

    @Test fun pauseAndResumeReleasesOnceAndReopensBeforePlaying() {
        val actions = mutableListOf<String>()
        val listener = ReservationListener(
            pause = { actions.add("pause") },
            release = { actions.add("release") },
            reopen = { actions.add("reopen") }
        )
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        listener.onIsPlayingChanged(true)
        listener.close()
        assertEquals(listOf("release", "pause", "reopen"), actions)
    }

    @Test fun liveChannelsAndRadioDoNotResume() {
        val title = Title(1, "Example", "", "live", 5.0, false)
        assertFalse(title.canResume)
        assertFalse(title.copy(kind="radio").canResume)
        assertTrue(title.copy(kind="episode").canResume)
        assertTrue(title.copy(kind="vod").canResume)
    }
}
