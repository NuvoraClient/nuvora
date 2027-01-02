package dev.nuvora.player

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.TextureView
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// Included only in a temporary test-only application. Use real Android players,
// profile sessions, menus and source selection on two independent emulators.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PartySmoke : Instrumentation() {
    companion object { lateinit var fixture: String }
    private lateinit var args: Bundle
    private lateinit var activity: MainActivity
    private lateinit var model: LibraryModel
    private var step = "startup"
    private val root get() = activity.window.decorView as ViewGroup
    private val video get() = root.descendants.filterIsInstance<PlayerView>().firstOrNull()
    private val player get() = video?.player
    private val ticket get() = (model.screen.value as? Screen.Playing)?.party
    private val room get() = ticket?.snapshot
    private val host get() = args.getString("role") == "host"
    private val series get() = args.getString("work") == "series"
    private val key get() = if (series) "series" else "movie"

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        args = arguments
        fixture = "http://10.0.2.2:${arguments.getString("port")}"
        start()
    }

    private fun <T> ui(action: () -> T): T {
        var result: Result<T>? = null
        runOnMainSync { result = runCatching(action) }
        return requireNotNull(result).getOrThrow()
    }

    private fun await(label: String, condition: () -> Boolean) {
        step = label
        val start = SystemClock.elapsedRealtime()
        var checkOverlay = start + 1500
        while (!ui(condition)) {
            val now = SystemClock.elapsedRealtime()
            check(now - start < 30000)
            if (now >= checkOverlay) {
                checkOverlay = now + 1000
                if (ui { video != null && panel() == null && !root.hasWindowFocus() }) dismissFullscreenTutorial()
            }
            SystemClock.sleep(50)
        }
    }

    // Android can put its first-use tutorial over the player on a new AVD.
    // Match only that system button, never an arbitrary app confirmation.
    private fun dismissFullscreenTutorial() {
        val automation = uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        for (window in automation.windows) {
            val system = window.root ?: continue
            if (system.packageName.toString() != "com.android.systemui") continue
            system.findAccessibilityNodeInfosByViewId("com.android.systemui:id/ok").singleOrNull {
                it.text.toString() == "Got it" && it.className.toString() == "android.widget.Button"
            }?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    private fun panels() = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
        .filter { it !== root && it.isShown }

    private fun panel() = panels().lastOrNull { it.hasWindowFocus() }

    private fun click(label: Int, main: Boolean = false) {
        await(activity.getString(label)) {
            val views = if (main) listOf(root) else panels().asReversed()
            views.asSequence().flatMap { it.descendants }.filterIsInstance<Button>().firstOrNull {
                it.isShown && it.isEnabled && (it.text == activity.getString(label) ||
                    it.contentDescription == activity.getString(label))
            }?.performClick() == true
        }
    }

    // Only the fixture exchanges the invite. It never appears in test output.
    private fun signal(name: String, value: String? = null): String {
        val http = URL("$fixture/sync/$key/$name").openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 5000
            http.readTimeout = 5000
            http.useCaches = false
            if (value != null) {
                http.doOutput = true
                http.outputStream.use { it.write(value.toByteArray()) }
            }
            return http.inputStream.bufferedReader().use { it.readText() }
        } finally { http.disconnect() }
    }

    private fun receive(name: String): String {
        step = "wait-$name"
        repeat(450) {
            val value = signal(name)
            if (value.isNotEmpty()) return value
            SystemClock.sleep(100)
        }
        error("Missing signal")
    }

    private fun source(label: String) {
        await("select-$label") {
            val row = panel()?.descendants?.firstOrNull {
                it.isShown && (it.tag as? WatchOption)?.label == label
            } ?: return@await false
            val list = row.parent as? ListView
            if (list == null) row.performClick()
            else {
                val index = list.getPositionForView(row)
                list.performItemClick(row, index, list.getItemIdAtPosition(index))
            }
        }
    }

    private fun create() {
        val film = requireNotNull(Cinemeta.parse(JSONObject(signal("work"))))
        ui {
            model.cinemaRoute = CinemaRoute(film = film)
            model.home()
        }
        await("title actions") {
            if (series) root.descendants.firstOrNull { it.isShown && it.tag == film.episodes.first().id }
                ?.performLongClick() == true
            else root.descendants.firstOrNull { it.isShown && it.contentDescription == "More actions" }
                ?.performClick() == true
        }
        click(R.string.party_start)
        click(R.string.party_beginning)
        source("Standard")
        await("prepared host") { room?.code != null && panel() != null && player?.playWhenReady == false }
        signal("invite", ui { requireNotNull(room?.code) })
        await("both ready") { room?.members?.count { it.state == "ready" } == 2 }
        click(R.string.party_play)
    }

    private fun join() {
        val code = receive("invite")
        click(R.string.party_join_title, main = true)
        await("enter invitation") {
            // The soft keyboard may temporarily own focus on a touch AVD.
            val field = panels().asSequence().flatMap { it.descendants }
                .filterIsInstance<EditText>().singleOrNull { it.isShown && it.isEnabled } ?: return@await false
            field.setText(code)
            true
        }
        click(R.string.party_check)
        click(R.string.party_confirm)
        if (!series) {
            source("Long cut")
            await("incompatible runtime rejected") {
                model.screen.value is Screen.Home && panel()?.descendants?.any {
                    (it.tag as? WatchOption)?.label == "Standard"
                } == true
            }
        }
        source("Standard")
    }

    private fun clockOffset(): Long {
        // Match both players to a third monotonic clock, independently of the
        // production synchronization algorithm. Discard high-latency samples.
        return List(8) {
            val before = SystemClock.elapsedRealtime()
            val remote = signal("time").toLong()
            val after = SystemClock.elapsedRealtime()
            (after - before) to (remote - (after + before) / 2)
        }.minBy { it.first }.second
    }

    private fun measure() {
        step = "clock samples"
        val offset = clockOffset()
        if (!host) signal("ready", "1") else {
            receive("ready")
            signal("sample", (SystemClock.elapsedRealtime() + offset + 500).toString())
        }
        val start = receive("sample").toLong()
        step = "playing samples"
        val values = List(40) { index ->
            val target = start + index * 125
            SystemClock.sleep((target - SystemClock.elapsedRealtime() - offset).coerceAtLeast(0L))
            ui {
                val p = requireNotNull(player)
                check(p.isPlaying)
                val time = SystemClock.elapsedRealtime() + offset
                check(time - target < 125)
                p.currentPosition - (time - target)
            }
        }
        signal(if (host) "host" else "guest", values.joinToString(","))
        if (host) receive("guest")
    }

    private fun guestBuffering() {
        if (host) {
            await("guest buffering visible") {
                room?.members?.any { !it.host && it.state == "buffering" } == true
            }
            val before = ui { requireNotNull(player).currentPosition }
            await("host continues") {
                val p = requireNotNull(player)
                check(p.isPlaying && room?.playing == true)
                p.currentPosition >= before + 1500
            }
            signal("release", "1")
            receive("caught-up")
        } else {
            await("stall") { player?.playbackState == Player.STATE_BUFFERING }
            receive("release")
            await("automatic catch-up") {
                val p = requireNotNull(player)
                val now = requireNotNull(ticket).clock.serverTime(SystemClock.elapsedRealtime())
                p.isPlaying && kotlin.math.abs(p.currentPosition - requireNotNull(room).target(now)) <= 500
            }
            signal("caught-up", "1")
        }
    }

    // Three additional decoders on each AVD. Every viewer has a distinct
    // session, reservation, party controller, socket and playback clock.
    private class Guest(val api: Connect, val slot: Int, val ticket: PartyTicket) {
        lateinit var engine: ExoPlayer
        lateinit var controller: PartyPlayer
        var active = true

        fun start(activity: MainActivity, url: String) {
            val surface = TextureView(activity)
            activity.addContentView(surface, ViewGroup.LayoutParams(96, 54))
            engine = ExoPlayer.Builder(activity).build().apply {
                volume = 0f
                setVideoTextureView(surface)
                setMediaItem(MediaItem.fromUri(url))
                prepare()
            }
            controller = PartyPlayer(Design(activity), slot, { active }, ticket, engine,
                surface, {}, {}, { active = false }, { active = false })
            controller.start()
        }

        fun stop() {
            active = false
            if (::controller.isInitialized) controller.release()
            if (::engine.isInitialized) engine.release()
        }
    }

    private fun endurance(seconds: Int) {
        step = "extra viewers"
        val guests = mutableListOf<Guest>()
        val role = if (host) "host" else "guest"
        val origin = "http://10.0.2.2:${args.getString("server")}"
        val invite = receive("invite")
        try {
            for (code in requireNotNull(args.getString("extras")).split(",")) {
                step = "extra guest ${guests.size + 1}"
                val api = Connect.pair(origin, code)
                api.me()
                val snapshot = PartySnapshot(api.party("/join", JSONObject().put("code", invite)))
                val guest = Guest(api, api.reserveFolder(), PartyTicket(api, "generated", snapshot.work, snapshot))
                guests.add(guest)
                ui { guest.start(activity, "$fixture/series/guest.mp4") }
            }
            await("eight active players") {
                room?.members?.count { it.state == "ready" } == 8 &&
                    guests.all { it.active && it.engine.isPlaying }
            }
            if (host) {
                receive("extra-ready")
                signal("epoch", (signal("time").toLong() + if (seconds == 60) 700 else 1500).toString())
            } else signal("extra-ready", "1")
            val epoch = receive("epoch").toLong()
            val samples = mutableListOf<Long>()
            repeat(seconds / 20) { round ->
                val offset = clockOffset()
                val target = epoch + 20000L * round
                fun now() = SystemClock.elapsedRealtime() + offset
                fun waitUntil(time: Long) = SystemClock.sleep((time - now()).coerceAtLeast(0L))
                val revision = ui { requireNotNull(room).revision }
                waitUntil(target)
                samples += ui {
                    val sent = now()
                    if (host) requireNotNull(player).seekTo(2000)
                    sent
                }
                await("command $round") {
                    requireNotNull(room).revision > revision &&
                        guests.all { requireNotNull(it.ticket.snapshot).revision > revision }
                }
                samples += now()
                step = "positions $round"
                for (i in 1..9) {
                    val at = target + 2000L * i
                    waitUntil(at)
                    samples += ui {
                        val late = now() - at
                        step = "round $round sample $i late ${late}ms"
                        check(late in 0..200)
                        step = "round $round sample $i members ${room?.members?.size} local active ${guests.count { it.active }}"
                        check(room?.members?.size == 8)
                        check(guests.all { it.active })
                        (listOf(requireNotNull(player)) + guests.map { it.engine }).map {
                            check(it.isPlaying)
                            it.currentPosition - late
                        }
                    }
                    if (i == 4 || i == 8) guests.forEach { it.api.renewPlayback(it.slot) }
                }
                if ((round + 1) % 15 == 0) signal("round-$role", (round + 1).toString())
            }
            waitForEnd(epoch + seconds * 1000)
            signal(role, samples.joinToString(","))
            receive(if (host) "guest" else "host")
        } finally {
            ui { guests.forEach { it.stop() } }
            guests.forEach { it.api.releasePlayback(it.slot) }
        }
        if (host) {
            ui { requireNotNull(video).showController() }
            click(R.string.party_title, main = true)
            click(R.string.party_end)
        }
        await("closed room") { model.screen.value is Screen.Home && video == null }
    }

    private fun waitForEnd(time: Long) {
        SystemClock.sleep((time - signal("time").toLong()).coerceAtLeast(0L))
    }

    private fun runParty() {
        await("welcome") { model.screen.value is Screen.Welcome }
        ui { model.previewPair("http://10.0.2.2:${args.getString("server")}", requireNotNull(args.getString("pair"))) }
        await("review") { model.screen.value is Screen.ConfirmPair }
        ui { model.confirmPair(model.screen.value as Screen.ConfirmPair) }
        // Initial synchronization can replace Home (and dismiss dialogs owned
        // by the previous view). Wait for that pass before opening an invite.
        await("connected") {
            model.screen.value is Screen.Home && model.partyApi != null &&
                model.syncStatus.value.startsWith("Connected")
        }
        val role = if (host) "host" else "guest"
        val addon = Addon("$fixture/$role/manifest.json", JSONObject("""
            {"id":"test.$role","name":"Test $role","version":"1.0.0",
             "types":["movie","series"],"resources":["stream"],"catalogs":[]}
        """))
        AddonStore(targetContext).save(requireNotNull(model.recordingScope()), listOf(Installation(addon)))
        if (host) create() else join()
        await("video advancing") { player?.isPlaying == true && (player?.currentPosition ?: 0) > 1200 }
        args.getString("duration")?.let { return endurance(it.toInt()) }
        if (!host) ui {
            val p = requireNotNull(player)
            check(!p.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
            check(!p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
            p.pause()
            p.seekTo(30000)
            check(p.playWhenReady && p.currentPosition < 30000)
        }
        measure()
        if (!series) guestBuffering()
        if (host) ui {
            val v = requireNotNull(video)
            v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        }
        await("shared pause") { room?.playing == false && player?.playWhenReady == false }
        signal("paused-$role", ui { requireNotNull(player).currentPosition.toString() })
        if (host) {
            receive("paused-guest")
            ui { requireNotNull(player).seekTo(22000) }
        }
        await("shared seek") { player?.currentPosition == 22000L && player?.playWhenReady == false }
        if (!host) signal("seek", "1") else {
            receive("seek")
            ui { requireNotNull(player).play() }
        }
        await("resume") { player?.isPlaying == true && (player?.currentPosition ?: 0) > 23100 }
        if (!host) signal("resumed", "1") else receive("resumed")
        if (series) {
            if (host) ui { requireNotNull(player).seekTo(37000) }
            await("episode end") { room?.ended == true && panel() != null }
            if (!host) {
                signal("finished", "1")
                // Only the host's addon provides a stable edition for continuation.
                source("Standard")
            } else {
                receive("finished")
                click(R.string.party_next)
            }
            await("next episode prepared") {
                if (room?.generation == 1L && room?.members?.count { it.state == "ready" } == 2) {
                    check(room?.work?.episode?.number == 2 && player?.playWhenReady == false)
                    true
                } else false
            }
            if (!host) signal("next", "1") else {
                receive("next")
                click(R.string.party_play)
            }
            await("second episode playing") { player?.isPlaying == true && (player?.currentPosition ?: 0) > 1200 }
            if (!host) signal("second", "1") else receive("second")
        }
        if (host) {
            ui { requireNotNull(video).showController() }
            click(R.string.party_title, main = true)
            click(R.string.party_end)
        }
        await("closed room") { model.screen.value is Screen.Home && video == null }
    }

    override fun onStart() {
        val result = runCatching {
            activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            model = ui { ViewModelProvider(activity)[LibraryModel::class.java] }
            runParty()
        }
        val status = if (result.isSuccess) "passed" else {
            val state = if (::model.isInitialized) model.screen.value.javaClass.simpleName else "none"
            val error = result.exceptionOrNull()
            val line = error?.stackTrace?.firstOrNull { it.fileName == "PartySmoke.kt" }?.lineNumber
            "failed at $step ($state) ${error?.javaClass?.simpleName} line $line"
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", "Party test $status\n") })
    }
}
