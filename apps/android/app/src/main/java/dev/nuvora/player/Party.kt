package dev.nuvora.player

import android.os.SystemClock
import kotlinx.coroutines.*
import org.json.JSONObject

// Deliberately exclude provider video identifiers, episode release hints, artwork,
// source labels and playback credentials from the party's shared descriptor.
internal fun CatalogPlay.partyWork(): JSONObject {
    require(film.id.imdb && film.series == (episode != null))
    return JSONObject().put("imdb", film.id).put("title", film.title.take(300))
        .put("year", film.year).put("tmdb", film.tmdb)
        .put("season", episode?.season).put("episode", episode?.number)
}

internal fun JSONObject.partyTitle(): CatalogPlay {
    val id = getString("imdb").also { require(it.imdb) }
    val ep = if (isNull("episode")) null else {
        val season = getInt("season")
        val episode = getInt("episode")
        Installment("$id:$season:$episode", season, episode, "", "", "", "", null)
    }
    return CatalogPlay(Film(id, getString("title"), ep != null, optInt("year").takeIf { it > 0 },
        optInt("tmdb").takeIf { it > 0 }, episodes = listOfNotNull(ep)), ep)
}

internal data class PartyMember(val id: String, val name: String, val state: String, val host: Boolean)

internal class PartySnapshot(data: JSONObject) {
    val serverNow = data.getLong("now")
    val room = data.getString("room")
    val host = data.getBoolean("host")
    val me = data.getString("me")
    val code = if (data.isNull("code")) null else data.getString("code")
    val work = data.getJSONObject("work").partyTitle()
    val generation = data.getLong("generation")
    val revision = data.getLong("revision")
    val duration = data.getLong("duration")
    val position = data.getLong("position")
    val at = data.getLong("at")
    val playing = data.getBoolean("playing")
    val ended = data.getBoolean("ended")
    val buffering = data.getBoolean("buffering")
    val members = data.getJSONArray("members").let { rows ->
        List(rows.length()) { rows.getJSONObject(it).run {
            PartyMember(getString("id"), getString("name"), getString("state"), getBoolean("host"))
        } }
    }
    fun target(now: Long) = (position + if (playing) (now - at).coerceAtLeast(0L) else 0L).coerceAtMost(duration)
}

// Kept only in memory between the picker, the player and the following episode.
// A room never grants playback. Every selection still goes through LibraryModel.
internal class PartyTicket(val api: Connect, val scope: String, var play: CatalogPlay,
                           var snapshot: PartySnapshot? = null, var resume: Boolean = false) {
    val host get() = snapshot?.host != false
    val generation get() = snapshot?.generation ?: 0L
    val clock = PartyClock()
    var closed = false
        private set
    private var waiting: Job? = null
    var pickerExpired: (() -> Unit)? = null

    fun body() = JSONObject().put("room", snapshot?.room)
    fun initialPosition(saved: Long) = snapshot?.let { it.target(it.serverNow).coerceAtMost((it.duration - 5001).coerceAtLeast(0L)) }
        ?: if (resume) saved else 0L

    fun waitForPicker(owner: CoroutineScope) {
        if (snapshot == null || closed || waiting?.isActive == true) return
        waiting = owner.launch {
            var lastSeen = SystemClock.elapsedRealtime()
            while (isActive && !closed) {
                val report = body().put("generation", generation).put("state", "choosing")
                try {
                    val data = withContext(Dispatchers.IO) {
                        api.party("/current/status", report, "PUT")
                    }
                    snapshot = PartySnapshot(data)
                    lastSeen = SystemClock.elapsedRealtime()
                } catch (e: Exception) {
                    ensureActive()
                    val status = (e as? ServerError)?.status
                    if (status == 409) {
                        // The host advanced while this picker was open. The player
                        // will resolve the new generation before it can start.
                        val room = runCatching { withContext(Dispatchers.IO) { api.party("/current") } }.getOrNull()
                        if (room?.optString("room") == snapshot?.room) lastSeen = SystemClock.elapsedRealtime()
                    }
                    if (status in listOf(401, 403, 404) || SystemClock.elapsedRealtime() - lastSeen >= 30_000) {
                        pickerExpired?.invoke()
                        close()
                        return@launch
                    }
                }
                delay(3500)
            }
        }
    }
    suspend fun prepared() {
        // Finish any in-flight choosing report before publishing readiness.
        waiting?.cancelAndJoin()
        waiting = null
    }
    fun close() {
        if (closed) return
        closed = true
        waiting?.cancel()
        waiting = null
        pickerExpired = null
        val request = snapshot?.let { body() } ?: return
        CoroutineScope(Dispatchers.IO).launch { runCatching { api.party("/current", request, "DELETE") } }
    }
}
