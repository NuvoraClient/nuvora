package dev.nuvora.player

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import java.io.File
import javax.crypto.SecretKey
import org.json.JSONObject

internal fun epochSeconds() = System.currentTimeMillis() / 1000

internal fun recordingScope(origin: String?, member: Member) =
    if (origin == null) member.localScope else "${libraryScope(origin, member)}-${member.profileId.takeIf { it>0 } ?: member.accountId}"

internal enum class RecordingStatus(val label: Int) {
    PLANNED(R.string.rec_planned), RUNNING(R.string.rec_running), COMPLETE(R.string.rec_complete),
    STOPPED(R.string.rec_stopped), INTERRUPTED(R.string.rec_interrupted), MISSED(R.string.rec_missed),
    DENIED(R.string.rec_denied), BUSY(R.string.playback_limit), CHANGED(R.string.rec_changed),
    UNSUPPORTED(R.string.rec_unsupported), FULL(R.string.rec_full), CONFLICT(R.string.rec_conflict)
}

// IDs in a Direct index are local to one connection. Never interpret them as server media IDs.
internal data class DirectRecording(val connection: Int, val revision: Int, val fingerprint: String) {
    fun encode(): JSONObject = JSONObject().put("connection", connection)
        .put("revision", revision).put("fingerprint", fingerprint)
}

internal data class Recording(
    val scope: String, val media: Int, val title: String, val start: Long, val stop: Long,
    val playlist: Int? = null, val programmeStart: Long? = null,
    val id: Int = 0, val status: RecordingStatus = RecordingStatus.PLANNED, val bytes: Long = 0,
    val direct: DirectRecording? = null
) {
    val pending get() = status == RecordingStatus.PLANNED || status == RecordingStatus.RUNNING

    fun encode(): String = JSONObject().put("scope", scope).put("id", id).put("media", media)
        .put("title", title).put("start", start).put("stop", stop).put("playlist", playlist)
        .put("programme", programmeStart).put("status", status.name).put("bytes", bytes)
        .put("direct", direct?.encode()).toString()

    companion object {
        fun decode(value: String) = JSONObject(value).run {
            Recording(getString("scope"), getInt("media"), getString("title"), getLong("start"),
                getLong("stop"), optInt("playlist").takeIf { it > 0 }, optLong("programme").takeIf { it > 0 },
                getInt("id"), RecordingStatus.valueOf(getString("status")), getLong("bytes"),
                optJSONObject("direct")?.run {
                    DirectRecording(getInt("connection"), getInt("revision"), getString("fingerprint"))
                })
        }
    }

    // Background jobs and saved-file playback start from the profile, even when
    // the guide that created this booking has been closed.
    fun openStream(context: Context, api: LibrarySource, file: String? = null,
                   key: () -> SecretKey = ::libraryKey): Stream {
        val link = direct
        if (link == null) {
            if (api is DirectLibrary) failCapture(RecordingStatus.CHANGED)
            if (file == null) verify(api)
            return api.capture(media, file)
        }
        val server = when (api) {
            is Connect -> api
            is DirectLibrary -> api.remote
            else -> failCapture(RecordingStatus.DENIED)
        }
        val member = server.me()
        if (recordingScope(server.origin, member) != scope) failCapture(RecordingStatus.DENIED)
        val route = server.directService(link.connection)
        if (route.getInt("revision") != link.revision || route.optInt("parts") and 1 == 0)
            failCapture(RecordingStatus.CHANGED)
        val database = directScope(server, member, route)
        if (!context.getDatabasePath("$database.db").exists()) failCapture(RecordingStatus.CHANGED)
        return LocalLibrary(context, database, key).use { local ->
            val source = DirectLibrary(server, local, link.connection to link.revision,
                member, null, route.optJSONObject("layout") ?: JSONObject())
            val playlist = local.playlists().singleOrNull() ?: failCapture(RecordingStatus.CHANGED)
            source.layout.apply(playlist)
            if (source.recordingSource(media) != link) failCapture(RecordingStatus.CHANGED)
            if (file == null) verify(source)
            source.capture(media, file)
        }
    }

    fun verify(api: LibrarySource) {
        if (recordingScope(api.origin, api.me()) != scope || !api.canCapture(media))
            failCapture(RecordingStatus.DENIED)
        if (programmeStart != null) {
            val channel = api.timeline(GuideRequest(programmeStart, playlist = playlist, anchor = media))
                .items.firstOrNull { it.id == media }
            val unchanged = channel?.guide.orEmpty().any {
                it.start == programmeStart && it.stop == stop && it.title == title
            }
            if (!unchanged) failCapture(RecordingStatus.CHANGED)
        }
    }
}

internal fun recordingError(e: Exception) = when {
    e is CaptureFailure -> e.reason
    e is ServerError && e.status == 409 -> RecordingStatus.BUSY
    e is ServerError && e.status in listOf(401, 403, 404) || e is ProviderDenied -> RecordingStatus.DENIED
    else -> RecordingStatus.INTERRUPTED
}

// One physical recorder. All mutations share a process lock with JobService.
// Job extras never carry a URL, a title or a session.
internal class Recordings(private val context: Context) {
    // Metadata must be durable before enqueuing a job. KTX edit discards the commit result.
    @android.annotation.SuppressLint("UseKtx")
    private fun commit(change: android.content.SharedPreferences.Editor.() -> Unit) {
        val editor = prefs.edit()
        editor.change()
        check(editor.commit())
    }
    private val prefs = context.getSharedPreferences("recordings", Context.MODE_PRIVATE)
    private val scheduler get() = context.getSystemService(JobScheduler::class.java)
    private val root get() = File(context.noBackupFilesDir, "recordings")
    fun folder(row: Recording) = File(root, row.id.toString())
    fun quality(scope: String) = prefs.getString("quality:$scope", null) ?: "Best"
    fun buffer(scope: String) = prefs.getInt("buffer:$scope", 256)
    fun quota(scope: String) = prefs.getInt("quota:$scope", 2048)
    fun used(scope: String) = list(scope).sumOf { it.bytes }
    fun get(id: Int) = prefs.getString("row:$id", null)?.let(Recording::decode)
    private fun all() = prefs.all.keys.filter { it.startsWith("row:") }.mapNotNull { get(it.substring(4).toInt()) }
    fun list(scope: String) = synchronized(lock) {
        all().filter { it.scope == scope }.sortedByDescending { it.start }
    }

    // A lower managed limit prevents new recordings but never removes existing files.
    fun applyLimits(scope:String, buffer:Int, quota:Int, resolution:String=quality(scope))=synchronized(lock) {
        require(buffer in buffers && quota in quotas && resolution in qualities)
        commit { putString("quality:$scope", resolution).putInt("buffer:$scope",buffer).putInt("quota:$scope",quota) }
    }
    fun configure(scope: String, buffer: Int, quota: Int, resolution: String = quality(scope)) = synchronized(lock) {
        require(buffer in buffers && quota in quotas && resolution in qualities)
        if (used(scope) > quota * MIB || list(scope).any { it.status == RecordingStatus.RUNNING })
            failCapture(RecordingStatus.FULL)
        commit { putString("quality:$scope", resolution).putInt("buffer:$scope", buffer).putInt("quota:$scope", quota) }
    }

    private fun save(row: Recording) {
        commit { putString("row:${row.id}", row.encode()) }
    }

    private fun arm(row: Recording) {
        val wait = (row.start * 1000 - System.currentTimeMillis()).coerceAtLeast(0)
        val job = JobInfo.Builder(row.id, ComponentName(context, RecordingJob::class.java))
            .setPersisted(true).setMinimumLatency(wait).setOverrideDeadline(wait + 1000).build()
        check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS)
    }

    fun preflight(plan: Recording) = synchronized(lock) {
        require(plan.id == 0 && plan.stop > plan.start && plan.stop - plan.start <= 86400)
        if (plan.stop <= epochSeconds()) failCapture(RecordingStatus.MISSED)
        val existing = all()
        if (existing.any { it.pending && it.start < plan.stop && plan.start < it.stop })
            failCapture(RecordingStatus.CONFLICT)
        if (existing.size >= 64 || used(plan.scope) >= quota(plan.scope) * MIB ||
            availableBytes(context.noBackupFilesDir) <= RESERVE) failCapture(RecordingStatus.FULL)
    }

    fun schedule(plan: Recording): Recording = synchronized(lock) {
        preflight(plan)
        val row = plan.copy(id = prefs.getInt("next", 10000))
        commit { putInt("next", row.id + 1).putString("row:${row.id}", row.encode()) }
        try {
            arm(row)
        } catch (e: Exception) {
            remove(row)
            throw e
        }
        row
    }

    private fun remove(row: Recording) {
        check(folder(row).deleteRecursively())
        commit { remove("row:${row.id}") }
    }

    fun delete(row: Recording) = synchronized(lock) {
        check(get(row.id) == row && row.status != RecordingStatus.RUNNING)
        scheduler.cancel(row.id)
        remove(row)
    }

    fun stop(row: Recording) = synchronized(lock) {
        if (get(row.id) == row && row.status == RecordingStatus.RUNNING) stopping.add(row.id)
    }

    fun signOut() = synchronized(lock) {
        all().filter { !it.scope.offlineScope() && it.pending }.forEach {
            if (it.status == RecordingStatus.RUNNING) stopping.add(it.id)
            else {
                scheduler.cancel(it.id)
                save(it.copy(status = RecordingStatus.DENIED))
            }
        }
    }

    fun rearm() = synchronized(lock) {
        if (!cleaned) {
            File(context.noBackupFilesDir, "timeshift").deleteRecursively()
            cleaned = true
        }
        for (row in all().filter { it.pending && it.id !in running }) {
            when {
                row.status == RecordingStatus.RUNNING -> recover(row)
                row.stop <= epochSeconds() -> save(row.copy(status = RecordingStatus.MISSED))
                scheduler.getPendingJob(row.id) == null -> arm(row)
            }
        }
    }

    private fun recover(row: Recording) {
        val files = CaptureFiles(folder(row), quota(row.scope) * MIB, false)
        runCatching { files.recover() }
        finish(row, RecordingStatus.INTERRUPTED)
    }

    fun begin(id: Int): Recording? = synchronized(lock) {
        val row = get(id) ?: return null
        if (!row.pending || id in running) return null
        when {
            row.status == RecordingStatus.RUNNING -> recover(row)
            row.stop <= epochSeconds() -> save(row.copy(status = RecordingStatus.MISSED))
            row.start > epochSeconds() -> arm(row)
            running.isNotEmpty() -> save(row.copy(status = RecordingStatus.CONFLICT))
            else -> {
                val started = row.copy(status = RecordingStatus.RUNNING)
                save(started)
                running.add(id)
                return started
            }
        }
        null
    }

    fun finish(row: Recording, status: RecordingStatus) = synchronized(lock) {
        running.remove(row.id)
        stopping.remove(row.id)
        val bytes = folder(row).listFiles()?.sumOf { it.length() } ?: 0L
        save(row.copy(status = status, bytes = bytes))
    }

    fun continueJob(id: Int) = synchronized(lock) {
        val row = get(id) ?: return@synchronized
        if (row.status == RecordingStatus.PLANNED && row.bytes > 0) arm(row)
    }

    fun stopped(id: Int) = synchronized(lock) { id in stopping }

    companion object {
        val qualities = listOf("Best", "1080p", "720p", "480p")
        val buffers = listOf(64, 256, 512, 1024)
        val quotas = listOf(512, 2048, 4096, 8192, 16384)
        private var cleaned = false
        private val lock = Any()
        private val running = mutableSetOf<Int>()
        fun capturing() = synchronized(lock) { running.isNotEmpty() }
        private val stopping = mutableSetOf<Int>()
    }
}
