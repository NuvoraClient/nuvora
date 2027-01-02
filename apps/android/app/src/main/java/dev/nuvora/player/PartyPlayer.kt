package dev.nuvora.player

import android.app.AlertDialog
import android.os.SystemClock
import android.view.View
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

// PlayerView, double taps, time bar, shortcuts and media keys share this boundary.
// The coordinator applies server decisions directly to the underlying player.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PartyControls(engine: Player, private val host: Boolean,
                             private val send: (String, Long?) -> Unit) : ForwardingSimpleBasePlayer(engine) {
    override fun getState(): State {
        val value = super.getState()
        val commands = value.availableCommands.buildUpon().remove(Player.COMMAND_SET_SPEED_AND_PITCH)
        if (!host) commands.removeAll(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_TO_MEDIA_ITEM)
        return value.buildUpon().setAvailableCommands(commands.build()).build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) = Futures.immediateVoidFuture().also {
        if (host) send(if (playWhenReady) "play" else "pause", if (playWhenReady) null else player.currentPosition)
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) =
        Futures.immediateVoidFuture().also {
            if (host) send("seek", if (positionMs == C.TIME_UNSET) 0L else positionMs.coerceAtLeast(0L))
        }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PartyPlayer(
    private val d: Design, private val slot: Int?, private val current: () -> Boolean,
    private val ticket: PartyTicket, private val engine: Player, private val view: View,
    private val save: () -> Unit, private val park: (Boolean) -> Unit,
    private val onChange: (Boolean) -> Unit, private val onExit: () -> Unit,
    private val authorized: () -> Boolean = { true },
    private val finishPlayback: () -> Unit = {}
) {
    private val scope = MainScope()
    private val wake = AtomicBoolean()
    private val socket = SyncEvents(party = true) { wake.set(true) }
    private val generation = ticket.generation
    private val host = ticket.host
    private val clock = ticket.clock
    private val api = ticket.api
    private var handoff = false
    private var accepted = false
    private var latest: PartySnapshot? = null
    private var panel: AlertDialog? = null
    private var updatePanel: ((PartySnapshot) -> Unit)? = null
    private var lastContact = SystemClock.elapsedRealtime()
    private var lastStatus = ""
    private var nextReport = 0L
    private var nextSocket = 0L
    private var lastRevision = -1L
    private var lastPlay = -3000L
    private var lastBuffer = 0L
    private var force = true
    private var lost = false
    private var opening = true
    private var pending: Pair<String, JSONObject>? = null
    private var sending = false
    val controls = PartyControls(engine, host) { action, position -> command(action, position) }

    private fun message(label: String) = Toast.makeText(d.context, label, Toast.LENGTH_SHORT).show()

    fun start() {
        scope.launch {
            while (isActive && !handoff && current()) {
                val now = SystemClock.elapsedRealtime()
                if (engine.playerError != null || ticket.closed) {
                    if (ticket.closed) exit(d.context.getString(R.string.party_ended)) else choose(d.context.getString(R.string.party_failed_source))
                    return@launch
                }
                if (opening && (engine.playbackState == Player.STATE_ENDED || now - lastContact > 45_000)) {
                    choose(d.context.getString(R.string.party_prepare_failed))
                    return@launch
                }
                if (opening && engine.playbackState == Player.STATE_READY) {
                    if (slot == null || !engine.isCurrentMediaItemSeekable || engine.isCurrentMediaItemLive ||
                        engine.duration !in 1L..86_400_000L || !engine.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                        choose(d.context.getString(R.string.party_seekable))
                        return@launch
                    }
                    opening = false
                    ticket.prepared()
                    lastContact = now
                }
                if (!opening) {
                    if (now - lastContact >= 30_000) {
                        exit(d.context.getString(R.string.party_lost))
                        return@launch
                    }
                    if (now - lastContact >= 8000 && !lost) {
                        lost = true
                        engine.pause()
                        message(d.context.getString(R.string.party_reconnecting))
                    }
                    val presence = presence(now)
                    if (!sending && (pending != null || now >= nextReport || lastStatus != presence || wake.get()))
                        exchange(presence)
                    if (!lost && accepted) latest?.let { align(it, now) }
                }
                delay(80)
            }
        }
    }

    private fun presence(now: Long): String {
        if (engine.playbackState == Player.STATE_ENDED || latest?.ended == true) return "ended"
        if (engine.playbackState == Player.STATE_BUFFERING && accepted &&
            (engine.playWhenReady || latest?.buffering == true)) {
            if (lastBuffer == 0L) lastBuffer = now
            if (now - lastBuffer >= 350) return "buffering"
        } else lastBuffer = 0L
        return "ready"
    }

    private fun command(action: String, position: Long? = null, next: CatalogPlay? = null) {
        val room = latest ?: return
        if (!host || !accepted || lost || handoff) return
        pending = "/current/control" to ticket.body().put("revision", room.revision)
            .put("action", action).put("position", position).put("work", next?.partyWork())
    }

    private fun manage(id: String? = null) {
        pending = "/current/manage" to ticket.body().put("remove", id)
    }

    private fun exchange(presence: String) {
        // A socket change during the exchange must trigger a follow-up.
        wake.set(false)
        val action = pending
        pending = null
        val create = ticket.snapshot == null
        val status = action == null && !create && (!socket.live || presence != lastStatus ||
            SystemClock.elapsedRealtime() >= nextReport)
        val path = action?.first ?: if (create) "" else if (status) "/current/status" else "/current"
        val payload = when {
            action != null -> action.second
            create -> JSONObject().put("work", ticket.play.partyWork()).put("position", engine.currentPosition)
                .put("duration", engine.duration).put("playbackId", slot)
            status -> ticket.body().put("state", presence).put("generation", generation).apply {
                if (presence != "ended") {
                    put("duration", engine.duration)
                    put("position", engine.currentPosition)
                    put("playbackId", slot)
                }
            }
            else -> null
        }
        val method = if (status) "PUT" else if (payload == null) "GET" else "POST"
        sending = true
        scope.launch {
            try {
                val sent = SystemClock.elapsedRealtime()
                val data = withContext(Dispatchers.IO) { api.party(path, payload, method) }
                val received = SystemClock.elapsedRealtime()
                val room = PartySnapshot(data)
                if (handoff || !current()) return@launch
                if (ticket.snapshot?.room?.let { it != room.room } == true) return@launch exit(d.context.getString(R.string.party_ended))
                clock.observe(sent, received, data.getLong("now"))
                lastContact = received
                if (lost) {
                    lost = false
                    force = true
                    message(d.context.getString(R.string.party_reconnected))
                }
                val retry = received >= nextSocket
                socket.connect(api.session, retry)
                if (retry) nextSocket = received + 15_000
                if (room.generation != generation) return@launch advance(room)
                val first = latest == null
                val previous = latest
                ticket.snapshot = room
                latest = room
                if (status || create) {
                    accepted = true
                    lastStatus = presence
                    // Leave room for the host and guest round trips and
                    // session renewal within the one-second control budget.
                    nextReport = received + if (socket.live) 3000 else 400
                }
                if (previous != null) announce(previous, room)
                if (room.ended && previous?.ended != true) {
                    // Another cut can still have a few seconds left. Release its
                    // reservation too, while keeping the room available for Next.
                    engine.pause()
                    save()
                    finishPlayback()
                }
                if (first && host || room.ended && previous?.ended != true) {
                    if (view.isAttachedToWindow) show() else view.post { if (current()) show() }
                }
                updatePanel?.invoke(room)
            } catch (e: Exception) {
                ensureActive()
                when ((e as? ServerError)?.status) {
                    401, 403, 404 -> exit(d.context.getString(R.string.party_revoked))
                    410 -> exit(d.context.getString(R.string.party_expired))
                    503 -> if (create) exit(d.context.getString(R.string.party_capacity)) else delay(750)
                    422 -> choose(d.context.getString(R.string.party_mismatch))
                    409 -> if (create) exit(d.context.getString(R.string.party_duplicate)) else {
                        // A new episode may still be waiting for the host's duration.
                        val current = runCatching { withContext(Dispatchers.IO) { PartySnapshot(api.party("/current")) } }.getOrNull()
                        if (current != null && current.room == ticket.snapshot?.room && current.generation != generation)
                            advance(current)
                        else {
                            if (current?.room == ticket.snapshot?.room && current != null) {
                                lastContact = SystemClock.elapsedRealtime()
                                if (current.duration == 0L && latest == null) {
                                    latest = current
                                    message(d.context.getString(R.string.party_waiting))
                                }
                            }
                            delay(650)
                            wake.set(true)
                        }
                    }
                    400 -> exit(d.context.getString(R.string.party_unsupported))
                    else -> { delay(750); wake.set(true) }
                }
            } finally { sending = false }
        }
    }

    private fun announce(old: PartySnapshot, room: PartySnapshot) {
        if (panel?.isShowing == true) return
        for (m in room.members.filter { it.id != room.me }) {
            val before = old.members.find { it.id == m.id }
            if (before == null) message(d.context.getString(R.string.party_joined,m.name))
            else if (before.state != m.state && m.state == "buffering") message(d.context.getString(R.string.party_buffering,m.name))
        }
        old.members.filter { oldMember -> room.members.none { it.id == oldMember.id } }
            .forEach { message(d.context.getString(R.string.party_left,it.name)) }
    }

    private fun align(room: PartySnapshot, now: Long) {
        if (room.ended || engine.playbackState == Player.STATE_ENDED) {
            if (engine.playWhenReady) engine.pause()
            return
        }
        val time = clock.serverTime(now)
        val play = room.playing && time >= room.at
        val changed = room.revision != lastRevision || force
        if (!play && engine.playWhenReady) engine.pause()
        if (changed) {
            lastPlay = -3000L
            // Reacquire parked playback during the scheduled start window.
            if (room.playing || host && room.buffering) park(false)
        }
        val target = room.target(time).coerceAtMost((engine.duration - 1).coerceAtLeast(0))
        if ((changed || engine.playbackState == Player.STATE_READY) &&
            clock.correct(now, engine.currentPosition, target, changed)) engine.seekTo(target)
        if (changed && !room.playing && !room.buffering) park(true)
        if (play && !engine.playWhenReady && authorized() && (changed || now - lastPlay >= 3000)) {
            lastPlay = now
            engine.play()
        }
        lastRevision = room.revision
        force = false
    }

    fun resumeFailed(limit: Boolean) {
        choose(if (limit) d.context.getString(R.string.party_limit) else d.context.getString(R.string.party_resume_failed))
    }

    private fun advance(room: PartySnapshot) {
        val prior = ticket.play
        val ep = room.work.episode ?: return exit(d.context.getString(R.string.party_ended))
        val next = prior.film.episodes.firstOrNull { it.id == ep.id } ?: ep
        ticket.snapshot = room
        ticket.play = CatalogPlay(prior.film, next, prior.provider)
        choose(d.context.getString(R.string.party_episode, ep.season, ep.number), manual = prior.provider == null)
    }

    private fun choose(reason: String, manual: Boolean = true) {
        if (handoff || !current()) return
        handoff = true
        message(reason)
        save()
        engine.pause()
        panel?.dismiss()
        onChange(manual)
    }

    private fun exit(reason: String? = null) {
        if (handoff || !current()) return
        reason?.let(::message)
        save()
        ticket.close()
        panel?.dismiss()
        onExit()
    }

    fun release() {
        panel?.dismiss()
        socket.connect(null)
        scope.cancel()
        if (!handoff) ticket.close()
    }

    fun show() {
        if (panel?.isShowing == true || !current()) return
        val initial = latest ?: return message(d.context.getString(R.string.party_preparing))
        with(d) {
            val body = column()
            val title = text(d.context.getString(R.string.party_title), 22, true)
            body.stack(title, 0)
            body.stack(text(ticket.play.label, 14), 4)
            val invite = text("", 20, true).apply { setTextColor(focusInk) }
            if (host) body.stack(invite)
            val summary = text("", 15).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            body.stack(summary)
            val primary = button("", true) {
                val room = latest ?: return@button
                if (host) command(if (room.playing) "pause" else "play", if (room.playing) engine.currentPosition else null)
                else { force = true; wake.set(true) }
                panel?.dismiss()
            }
            body.stack(primary)
            val next = ticket.play.next(java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.US).format(java.util.Date()))
            val advance = button(d.context.getString(R.string.party_next)) {
                if (next != null) command("next", next = CatalogPlay(ticket.play.film,next))
            }
            if (host && next != null) body.stack(advance)
            val source = button(context.getString(R.string.choose_source)) { choose(context.getString(R.string.choose_source)) }
            if (host) body.stack(button(context.getString(R.string.party_rotate)) { manage() })
            else body.stack(source)
            val actions = column()
            body.stack(actions)
            body.stack(button(if (host) d.context.getString(R.string.party_end) else d.context.getString(R.string.party_leave)) { exit() })
            val close = button(d.context.getString(R.string.mini_close)) { panel?.dismiss() }
            body.stack(close)
            var guests = emptyList<PartyMember>()
            updatePanel = { room ->
                title.text = context.getString(R.string.party_count, room.members.size)
                invite.text = room.code?.chunked(4)?.joinToString(" ")?.let { context.getString(R.string.party_invite, it) } ?: d.context.getString(R.string.party_invitation_expired)
                summary.text = room.members.joinToString("\n") {
                    val label = when {
                        it.state == "ready" && room.playing -> d.context.getString(R.string.stats_playing)
                        it.state == "choosing" -> d.context.getString(R.string.party_choosing)
                        it.state == "ready" -> context.getString(R.string.party_ready)
                        it.state == "buffering" -> context.getString(R.string.party_stalled)
                        it.state == "reconnecting" -> context.getString(R.string.party_connecting)
                        it.state == "ended" -> context.getString(R.string.party_finished)
                        else -> context.getString(R.string.party_error)
                    }
                    (if (it.host) context.getString(R.string.party_host, it.name) else it.name) + "  ·  " + label
                }
                primary.visibility = if (room.ended) View.GONE else View.VISIBLE
                source.visibility = primary.visibility
                primary.text = when {
                    !host -> d.context.getString(R.string.party_resync)
                    room.playing -> d.context.getString(R.string.party_pause)
                    else -> d.context.getString(R.string.party_play)
                }
                advance.visibility = if (room.ended) View.VISIBLE else View.GONE
                val others = room.members.drop(1)
                if (host && guests.map { it.id } != others.map { it.id }) {
                    guests = others
                    actions.removeAllViews()
                    for (m in guests) actions.stack(button(context.getString(R.string.party_remove, m.name)) { manage(m.id) }, 5)
                }
            }
            updatePanel?.invoke(initial)
            panel = partyDialog(view, body).apply {
                setOnDismissListener { updatePanel = null }
            }
            if (tv) (if (!initial.ended) primary else if (host && next != null) advance else close).requestFocus()
        }
    }
}
