package dev.nuvora.player

import android.app.Activity
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import androidx.core.view.descendants
import androidx.media3.common.*
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import kotlin.math.abs

private val episode = Installment("tt1234567:1:1", 1, 1, "Arrival", "", "", "", null)
private val film = Film("tt1234567", "Fixture", true, 2025, 123,
    episodes = listOf(episode, episode.copy(id = "tt1234567:1:2", number = 2)))

class PartyTest {
    @Test fun roomMetadataOmitsProviderReferencesAndReconstructsTheEpisode() {
        val play = CatalogPlay(film, episode, EpisodeSource(Origin.ADDON, "private", "cut"), "privateId")
        val raw = play.partyWork()
        assertEquals(setOf("imdb", "title", "year", "tmdb", "season", "episode"), raw.keys().asSequence().toSet())
        assertEquals("tt1234567:1:1", raw.partyTitle().episode?.id)
        assertFalse(raw.toString().contains("private"))
        val movie = CatalogPlay(Film("tt1234567", "Fixture", false), null)
        assertEquals(movie, movie.partyWork().partyTitle())
        assertThrows(IllegalArgumentException::class.java) {
            movie.copy(film = movie.film.copy(id = "addon:private:1")).partyWork()
        }
    }

    @Test fun clockFiltersSlowSamplesAndCorrectsPersistentDriftOnly() {
        val clock = PartyClock()
        clock.observe(10000, 10100, 3050)
        clock.observe(10200, 12000, 3250)
        assertEquals(5000, clock.serverTime(12000))
        assertFalse(clock.correct(10, 0, 500, false))
        assertFalse(clock.correct(20, 0, 510, false))
        assertTrue(clock.correct(620, 0, 510, false))
        assertFalse(clock.correct(1200, 0, 510, false))
        assertFalse(clock.correct(2300, 0, 510, false))
        assertTrue(clock.correct(2400, 0, 510, true))
    }

    @Test fun eightClocksFollowTwoHoursOfSimulatedPlayback() {
        val clients = List(8) { PartyClock() }
        val position = LongArray(8)
        var corrections = 0
        var outside = 0
        for (step in 0..72_000) {
            val server = 100L * step
            for ((i, clock) in clients.withIndex()) {
                val local = server + 90_000_000L * i + server * i / 40_000
                if (step % 30 == 0) clock.observe(local - 20 - i*10, local + 25 + i*8, server)
                if (step > 0) position[i] += 100L
                if (step == 1200 && i == 5) position[i] -= 1800
                if (clock.correct(local, position[i], clock.serverTime(local), false)) {
                    position[i] = clock.serverTime(local)
                    corrections++
                }
                if (abs(server - position[i]) > 500) outside++
            }
        }
        assertEquals(1, corrections)
        assertTrue(outside in 1..7)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], qualifiers="w960dp-h540dp-land-television")
class PartyControlsTest {
    @Test fun playerViewAndMediaKeysCannotMoveAGuestOrPlayLocallyAsHost() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val engine = playbackEngine(activity, null, TrackDefaults())
            val view = VideoView(activity, true)
            activity.setContentView(view)
            try {
                val sent = mutableListOf<String>()
                val guest = PartyControls(engine, false) { name, _ -> sent.add(name) }
                view.player = guest
                assertFalse(guest.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
                guest.play()
                guest.seekTo(3000)
                assertTrue(sent.isEmpty())
                val host = PartyControls(engine, true) { name, _ -> sent.add(name) }
                view.player = host
                host.play()
                assertEquals(listOf("play"), sent)
                assertFalse(engine.playWhenReady)
                assertFalse(host.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH))
                assertEquals(0, engine.currentPosition)
            } finally {
                view.player = null
                engine.release()
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], qualifiers="w960dp-h540dp-land-television")
class PartyServerContractTest {
    private class Video(engine: Player, val runtime: Long = 90_000L) : ForwardingPlayer(engine) {
        var position = 0L
        var running = false
        var stalled = false
        override fun getCurrentPosition() = position
        override fun getDuration() = runtime
        override fun getPlaybackState() = when {
            stalled -> Player.STATE_BUFFERING
            position >= duration -> Player.STATE_ENDED
            else -> Player.STATE_READY
        }
        override fun getPlayWhenReady() = running
        override fun play() { running = true }
        override fun pause() { running = false }
        override fun isCurrentMediaItemSeekable() = true
        override fun isCurrentMediaItemLive() = false
        override fun getCurrentTimeline() = SinglePeriodTimeline(duration*1000, true, false, false, null, MediaItem.EMPTY)
        override fun getCurrentPeriodIndex() = 0
        override fun seekTo(positionMs: Long) { position = positionMs }
        override fun getCurrentTracks(): Tracks {
            val format = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()
            return Tracks(listOf(Tracks.Group(TrackGroup("video", format), false,
                intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))))
        }
    }

    @Test fun hostAndGuestFollowOneTimeline() {
        val origin = System.getenv("NUVORA_FIXTURE_ORIGIN").orEmpty()
        assumeTrue(origin.isNotEmpty())
        withFixtureCertificate {
            fun client(key: String) = Connect(Session(origin, System.getenv().getValue(key))).also { it.me() }
            val host = client("NUVORA_PARTY_HOST")
            val guest = client("NUVORA_PARTY_GUEST")
            val a = host.reserveFolder()
            var b = guest.reserveServer("https://media.invalid")
            val play = CatalogPlay(film, episode)
            val ticket = PartyTicket(host, requireNotNull(host.recordingScope), play)
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val view = VideoView(activity, false)
                activity.setContentView(view)
                val engine = playbackEngine(activity, null, TrackDefaults())
                val left = Video(engine)
                val right = Video(engine)
                val looper = shadowOf(Looper.getMainLooper())
                fun waitFor(label: String, check: () -> Boolean) {
                    repeat(300) {
                        looper.idleFor(Duration.ofMillis(40))
                        if (check()) return
                        Thread.sleep(15)
                    }
                    fail(label)
                }
                fun button(label: String) = ShadowDialog.getShownDialogs().asSequence()
                    .filter { it.isShowing }
                    .flatMap { (it.window!!.decorView as ViewGroup).descendants }
                    .filterIsInstance<Button>().single { it.text == label && it.isShown }
                val changes = mutableListOf<PartyTicket>()
                fun player(source: Video, slot: Int, room: PartyTicket) =
                    PartyPlayer(Design(activity), slot, { true }, room, source, view, {}, {},
                        { changes.add(room) }, { fail("Unexpected exit") })
                val main = player(left, a, ticket)
                var other: PartyPlayer? = null
                try {
                    main.start()
                    waitFor("Lobby") { ticket.snapshot != null }
                    val code = JSONObject().put("code", requireNotNull(ticket.snapshot?.code))
                    val joined = PartySnapshot(guest.party("/join", code))
                    assertNull(joined.code)
                    val guestTicket = PartyTicket(guest, requireNotNull(guest.recordingScope), play, joined)
                    val wrongCut = Video(engine, 96_000)
                    other = player(wrongCut, b, guestTicket)
                    other.start()
                    waitFor("Incompatible runtime") { changes.singleOrNull() === guestTicket }
                    assertFalse(wrongCut.running)
                    other.release()
                    assertFalse(guestTicket.closed)
                    changes.clear()
                    guest.releasePlayback(b)
                    val link = AddonLink(sampleAddon(), "https://cdn.invalid/movie", "Standard", emptyList())
                    b = guest.reserveAddon(AddonBrowser(guest.me(), guestTicket.scope), link)
                    other = player(right, b, guestTicket)
                    other.start()
                    waitFor("Readiness") { ticket.snapshot?.members?.count { it.state == "ready" } == 2 }
                    assertFalse(left.running || right.running)
                    val window = ShadowDialog.getShownDialogs().last { it.isShowing }.window!!
                    assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                    button("Start watching").performClick()
                    waitFor("Synchronized play") { left.running && right.running }
                    right.stalled = true
                    waitFor("Guest stall") { ticket.snapshot?.members?.last()?.state == "buffering" }
                    assertTrue(left.running)
                    right.position = 50_000
                    right.stalled = false
                    waitFor("Guest resync") { right.running && right.position < 45_000 }
                    val room = requireNotNull(ticket.snapshot)
                    host.party("/current/control", ticket.body().put("revision",room.revision)
                        .put("action","pause").put("position",15000))
                    waitFor("Shared pause") { !left.running && !right.running && left.position == 15000L && right.position == 15000L }
                    assertEquals(2, PartySnapshot(host.party("/current")).members.size)
                    left.position = left.duration
                    waitFor("Episode end") { ticket.snapshot?.ended == true && guestTicket.snapshot?.ended == true }
                    assertTrue(changes.isEmpty())
                    button("Play next").performClick()
                    waitFor("Fresh source selection") { changes.size == 2 }
                    for (change in changes) {
                        assertEquals(1L, change.generation)
                        assertEquals(2, change.play.episode?.number)
                        assertFalse(requireNotNull(change.snapshot).playing)
                        change.close()
                    }
                } finally {
                    other?.release()
                    main.release()
                    engine.release()
                    host.releasePlayback(a)
                    guest.releasePlayback(b)
                }
            }
        }
    }
}
