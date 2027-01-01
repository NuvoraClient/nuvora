package dev.nuvora.player

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import javax.crypto.SecretKey
import org.json.JSONObject

internal fun refreshTime() = System.currentTimeMillis() / 1000

enum class RefreshResult { WAITING, UPDATED, RETRY, FAILED, DENIED, CHANGED }

data class RefreshStatus(
    val hours: Int = 0, val next: Long = 0, val attempted: Long = 0,
    val result: RefreshResult = RefreshResult.WAITING, val updated: Long = 0, val schedule:ClockSchedule?=null
) {
    internal fun due(now: Long) = hours > 0 && next <= now

    internal fun finished(time: Long, outcome: RefreshResult): RefreshStatus {
        val due = if (outcome == RefreshResult.RETRY) time + 3600
            else schedule?.next(time*1000)?.div(1000) ?: (time + hours * 3600)
        return copy(next = due, attempted = time, result = outcome,
            updated = if (outcome == RefreshResult.UPDATED) time else updated)
    }

    internal fun json() = JSONObject().put("hours", hours).put("next", next)
        .put("updated", updated).put("attempted", attempted).put("result", result.name).put("schedule",schedule?.json())

    internal companion object {
        fun read(data: JSONObject) = RefreshStatus(data.getInt("hours"), data.getLong("next"),
            data.getLong("attempted"), RefreshResult.valueOf(data.getString("result")),
            data.optLong("updated", if (data.getString("result") == "UPDATED") data.getLong("attempted") else 0L),data.clockSchedule("schedule"))
    }
}

// Store the guide URL separately from the M3U handle, which rotates on each publication.
// One revision covers both sources. Advance it only for writes made by this installation.
internal data class RefreshPlan(
    val scope: String, val id: Int, val revision: Int, val handle: String, val enabled: Boolean,
    val playlist: RefreshStatus = RefreshStatus(), val guide: RefreshStatus = RefreshStatus(),
    val encrypted: String? = null, val keep: Boolean = false, val discovered: Boolean = false
) {
    val key get() = "$scope:$id"
    val active get() = enabled && (playlist.hours > 0 || guide.hours > 0)
    fun due(now: Long) = enabled && (playlist.due(now) || guide.due(now))
    fun matches(row: Playlist) = row.id == id && row.handle == handle && row.revision == revision
    fun status(xml: Boolean) = if (xml) guide else playlist
    fun status(xml: Boolean, value: RefreshStatus) =
        if (xml) copy(guide = value) else copy(playlist = value)

    fun encode(): String = JSONObject().put("scope", scope).put("id", id).put("revision", revision)
        .put("handle", handle).put("enabled", enabled).put("playlist", playlist.json())
        .put("guide", guide.json()).put("encrypted", encrypted).put("keep", keep).put("discovered",discovered).toString()

    companion object {
        fun decode(json: JSONObject) = RefreshPlan(json.getString("scope"), json.getInt("id"),
            json.getInt("revision"), json.getString("handle"), json.getBoolean("enabled"),
            RefreshStatus.read(json.getJSONObject("playlist")), RefreshStatus.read(json.getJSONObject("guide")),
            if (json.isNull("encrypted")) null else json.getString("encrypted"), json.getBoolean("keep"), json.optBoolean("discovered"))
    }
}

internal fun playlistKey() = keystoreKey("nuvora.playlists.v1")

internal class RefreshStore(private val context: Context, private val secret: () -> SecretKey = ::playlistKey) {
    companion object {
        const val JOB = 4198
        @Volatile var version = 0L
            private set
    }

    private val prefs = context.getSharedPreferences("scheduled-imports", Context.MODE_PRIVATE)
    private val scheduler get() = context.getSystemService(JobScheduler::class.java)

    fun read(key: String) = prefs.getString(key, null)?.let { RefreshPlan.decode(JSONObject(it)) }
    fun plans() = prefs.all.keys.mapNotNull(::read)

    // One network-gated wakeup for all accounts. Job extras never contain credentials.
    fun rearm() = synchronized(Companion) { schedule() }

    private fun schedule() {
        val active = plans().filter { it.active }
        val period = if (active.any { it.playlist.schedule!=null || it.guide.schedule!=null }) 900000L else 3600000L
        val pending = scheduler.getPendingJob(JOB)
        if (active.isEmpty() && pending != null) scheduler.cancel(JOB)
        if (active.isNotEmpty() && pending?.intervalMillis != period) {
            val job = JobInfo.Builder(JOB, ComponentName(context, RefreshJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(period).setPersisted(true).build()
            check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS)
        }
    }

    private fun put(key: String, plan: RefreshPlan?) {
        val before = prefs.getString(key, null)
        val after = plan?.takeIf { it.encrypted != null || it.playlist != RefreshStatus() }?.encode()
        if (before == after) return
        fun cadence(value:RefreshPlan?) = when {
            value?.active != true -> 0
            value.playlist.schedule!=null || value.guide.schedule!=null -> 15
            else -> 60
        }
        val previous = before?.let { RefreshPlan.decode(JSONObject(it)) }
        prefs.edit { putString(key, after) }
        version++
        if (cadence(previous) == cadence(plan)) return
        try {
            schedule()
        } catch (e: Exception) {
            prefs.edit { putString(key, before) }
            version++
            throw e
        }
    }

    fun removeProfile(scope:String) = synchronized(Companion) {
        plans().filter { it.scope==scope }.forEach { put(it.key,null) }
    }

    fun signOut() = synchronized(Companion) {
        prefs.edit { prefs.all.keys.filterNot { it.substringBefore(":").offlineScope() }.forEach { remove(it) } }
        version++
        runCatching { schedule() }
        Unit
    }

    fun decorate(scope: String, rows: List<Playlist>): List<Playlist> = synchronized(Companion) {
        rows.map { row ->
            val saved = read("$scope:${row.id}") ?: return@map row.copy(refresh = RefreshStatus(), guideRefresh = null)
            if (saved.matches(row)) row.copy(refresh = saved.playlist,
                guideRefresh = saved.guide.takeIf { saved.encrypted != null })
            else row.copy(refresh = RefreshStatus(result = RefreshResult.CHANGED))
        }
    }

    private fun plan(scope: String, row: Playlist) =
        read("$scope:${row.id}")?.takeIf { it.matches(row) }
            ?: RefreshPlan(scope, row.id, row.revision, row.handle, row.enabled)

    fun configure(scope: String, row: Playlist, xml: Boolean, hours: Int, now: Long = refreshTime(), clock: ClockSchedule? = null) =
        synchronized(Companion) {
            require(hours in 0..24 && (hours == 0 || row.enabled))
            if (hours == 0) {
                val current = read("$scope:${row.id}") ?: return@synchronized
                put(current.key, current.status(xml, RefreshStatus(updated = current.status(xml).updated)))
                return@synchronized
            }
            val current = plan(scope, row)
            require(if (xml) current.encrypted != null else row.linked)
            val last = current.status(xml).updated
            val base = last.takeIf { it in 1..now } ?: now
            val next = clock?.next((if(clock.intervalMinutes!=null)base else now)*1000)?.div(1000) ?: (base + hours * 3600)
            val status = RefreshStatus(hours, next, updated = last,schedule=clock)
            put(current.key, current.status(xml, status))
        }

    private fun binding(key: String, keep: Boolean) = "xmltv:$key:$keep".toByteArray()

    fun guideUrl(plan: RefreshPlan): String {
        val data = Base64.decode(requireNotNull(plan.encrypted), Base64.NO_WRAP)
        return playlistUrl(String(Envelope.decrypt(secret(), data, binding(plan.key, plan.keep)), Charsets.UTF_8))
    }

    // Save before the first network request, including when a provider is temporarily offline.
    fun queueGuide(scope:String, row:Playlist, url:String) = synchronized(Companion) {
        val current=plan(scope,row)
        if(current.encrypted!=null && !current.discovered) return@synchronized
        val bytes=Envelope.encrypt(secret(),playlistUrl(url).toByteArray(),binding(current.key,false))
        put(current.key,current.copy(encrypted=Base64.encodeToString(bytes,Base64.NO_WRAP),
            keep=false,discovered=true,guide=RefreshStatus(hours=12)))
    }

    fun importedGuide(scope: String, row: Playlist, url: String?, keep: Boolean, now: Long = refreshTime()) = synchronized(Companion) {
        val current = plan(scope, row)
        val encrypted = url?.let {
            val bytes = Envelope.encrypt(secret(), playlistUrl(it).toByteArray(), binding(current.key, keep))
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
        put(current.key, current.copy(revision = row.revision + 1, encrypted = encrypted,
            keep = keep, guide = RefreshStatus(updated = now), discovered = false))
    }

    fun published(scope: String, row: Playlist, now: Long = refreshTime()) = synchronized(Companion) {
        val current = plan(scope, row)
        put(current.key, current.copy(playlist = current.playlist.finished(now, RefreshResult.UPDATED)))
    }

    fun advance(scope: String, id: Int, revision: Int, handle: String? = null,
                enabled: Boolean? = null, remove: Boolean = false) = synchronized(Companion) {
        val key = "$scope:$id"
        val current = read(key) ?: return@synchronized
        if (remove) put(key, null)
        else if (current.revision == revision) put(key, current.copy(revision = revision + 1,
            handle = handle ?: current.handle, enabled = enabled ?: current.enabled))
    }

    fun observed(plan:RefreshPlan,xml:Boolean,time:Long)=synchronized(Companion) {
        if(read(plan.key)==plan && time>plan.status(xml).updated)
            put(plan.key,plan.status(xml,plan.status(xml).finished(time,RefreshResult.UPDATED)))
    }

    fun finish(plan: RefreshPlan, xml: Boolean, result: RefreshResult, now: Long, handle: String? = null) =
        synchronized(Companion) {
            val current = read(plan.key) ?: return@synchronized
            if (current.revision != plan.revision || current.handle != plan.handle) return@synchronized
            if (result == RefreshResult.CHANGED) {
                put(plan.key, null)
                return@synchronized
            }
            val updated = if (result == RefreshResult.UPDATED)
                current.copy(revision = current.revision + 1, handle = handle ?: current.handle) else current
            put(plan.key, if (current.status(xml) == plan.status(xml))
                updated.status(xml, plan.status(xml).finished(now, result)) else updated)
        }
}
