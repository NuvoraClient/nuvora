package dev.nuvora.player

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Local libraries have no server counting starts. Include foreground players
// and the scheduled reader under the same lock, even with separate SQLite helpers.
internal object LocalStreams {
    private val active = mutableSetOf<Stream>()

    @Synchronized fun acquire(stream: Stream) {
        if (stream.url.startsWith("file:")) return
        val origin = stream.providerOrigin()
        val same = active.filter { it.providerOrigin() == origin }
        if (active.any { !it.canShareWith(stream) } ||
            same.size >= (same + stream).minOf { it.connections ?: 1 }) throw ServerError(409)
        active.add(stream)
    }

    @Synchronized fun release(stream: Stream) { active.remove(stream) }
}

class RecordingJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        jobs[params.jobId] = scope.launch {
            try {
                withContext(Dispatchers.IO) { RecordingWorker(applicationContext).run(params.jobId) }
                jobFinished(params, false)
                // Release the previous job ID before scheduling another bounded slice.
                withContext(Dispatchers.IO) { Recordings(applicationContext).continueJob(params.jobId) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                jobFinished(params, true)
            } finally {
                if (jobs[params.jobId] === currentCoroutineContext()[Job]) jobs.remove(params.jobId)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

internal class RecordingWorker(
    private val context: Context,
    private val open: (String) -> LibrarySource? = {
        if (it.offlineScope()) LocalLibrary(context,it) else SessionStore(context).client()
    },
    private val sliceMs: Long = 360000,
    private val key: () -> javax.crypto.SecretKey = ::libraryKey,
    private val reader: (CaptureFiles) -> LiveCapture = { LiveCapture(it) }
) {
    private val store = Recordings(context)

    suspend fun run(id: Int) {
        val row = store.begin(id) ?: return
        var status = RecordingStatus.INTERRUPTED
        try {
            val api = open(row.scope) ?: failCapture(RecordingStatus.DENIED)
            try {
                val limit = store.quota(row.scope) * MIB - store.used(row.scope) + row.bytes
                if (limit <= 0 || availableBytes(context.noBackupFilesDir) <= RESERVE)
                    failCapture(RecordingStatus.FULL)
                val files = CaptureFiles(store.folder(row), limit, false)
                files.quality = store.quality(row.scope)
                if (row.bytes > 0) {
                    files.recover()
                    if (files.nextSource == null) failCapture(RecordingStatus.INTERRUPTED)
                }
                val stream = row.openStream(context, api, key = key)
                try {
                    if (api is LocalLibrary) LocalStreams.acquire(stream)
                    val coroutine = currentCoroutineContext()
                    val started = SystemClock.elapsedRealtime()
                    var renewal = started + 8000
                    val previous = files.count
                    reader(files).run(stream.url, {
                        coroutine.ensureActive()
                        if (store.stopped(id)) failCapture(RecordingStatus.STOPPED)
                        if (epochSeconds() >= row.stop) failCapture(
                            if (files.count == 0) RecordingStatus.MISSED else RecordingStatus.COMPLETE)
                        val now = SystemClock.elapsedRealtime()
                        if (now - started >= sliceMs && files.count > previous)
                            failCapture(RecordingStatus.PLANNED)
                        if (now >= renewal) {
                            if (api is Connect) {
                                try { api.renewPlayback(requireNotNull(stream.playbackId)) }
                                catch (e: Exception) { failCapture(recordingError(e)) }
                            } else if (!api.canCapture(row.media)) failCapture(RecordingStatus.DENIED)
                            renewal = now + 8000
                        }
                    })
                    status = RecordingStatus.COMPLETE
                } finally {
                    if (api is Connect) runCatching { api.releasePlayback(requireNotNull(stream.playbackId)) }
                    else LocalStreams.release(stream)
                    files.finish()
                }
            } finally {
                if (api is LocalLibrary) api.close()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = recordingError(e)
        } finally {
            store.finish(row, status)
        }
    }
}
