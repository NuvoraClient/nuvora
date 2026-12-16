package dev.nuvora.player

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

    @Test fun conflictOrLostResponseStopsSubsequentWrites() {
        var attempts = 0
        val writer = ProgressWriter(Position(0.0, 0)) { attempts++; throw ServerError(409) }
        assertThrows(ServerError::class.java) { writer.record(10.0) }
        writer.record(15.0)
        assertEquals(1, attempts)
    }

    @Test fun liveChannelsAndRadioDoNotResume() {
        val title = Title(1, "Example", "", "live", 5.0, false)
        assertFalse(title.canResume)
        assertFalse(title.copy(kind="radio").canResume)
        assertTrue(title.copy(kind="episode").canResume)
        assertTrue(title.copy(kind="vod").canResume)
    }
}
