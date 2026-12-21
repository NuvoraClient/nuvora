package dev.nuvora.player

import android.app.job.JobScheduler
import java.io.File
import java.net.URI
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val secret = KeyGenerator.getInstance("AES").generateKey()
    private fun library() = LocalLibrary(app) { secret }
    private val url = "https://media.invalid/live/news.m3u8?secret=fixture"
    private val station = "#EXTINF:-1 tvg-id=\"one\" nuvora-connections=\"1\",News\n$url"
    private val packet = ByteArray(188).apply { this[0] = 0x47 }
    private val now = epochSeconds()
    private val plan = Recording("local", 1, "News", now, now + 60)
    private val data = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:44\n#EXTINF:2,\na.ts\n#EXTINF:2,\nb.ts\n#EXT-X-ENDLIST"
    private fun create() = library().use { db ->
        db.publish(PlaylistTarget("News"), station.byteInputStream(), {}, {})
        db.playlists().single()
    }

    private fun failure(status: RecordingStatus, block: () -> Unit) {
        assertEquals(status, assertThrows(CaptureFailure::class.java, block).reason)
    }

    @Test fun captureNeedsOnlyAnActiveChannelAndExactGuideTimes() {
        val playlist = create()
        library().use { db ->
            // An existing installation can still have the old, false-by-default column.
            db.writableDatabase.execSQL("ALTER TABLE playlist_items ADD COLUMN recordable INTEGER NOT NULL DEFAULT 0")
            db.importGuide(playlist, fixtureGuide("one", now).inputStream(), {}, {})
            val guide = plan.copy(title = "News & sport", playlist = playlist.id, programmeStart = now - 60)
            guide.verify(db)
            failure(RecordingStatus.CHANGED) { guide.copy(stop = now + 59).verify(db) }
            db.importPlaylist(url.byteInputStream(), {}, {})
            assertTrue(db.canCapture(1))
            assertEquals(url, db.capture(1).url)
            db.importPlaylist(station.byteInputStream(), {}, {})
            assertTrue(db.capture(1).recordable)
        }
    }

    @Test fun untaggedChannelCanRecordUsingItsListedHlsAlternative() {
        val playlist = "#EXTINF:-1 nuvora-m3u8=\"$url\",News\nhttps://media.invalid/live/news.ts"
        library().use { db ->
            db.importPlaylist(playlist.byteInputStream(), {}, {})
            assertEquals(url, db.capture(1).url)
        }
    }

    @Test fun encryptedVariantAndCrossOriginSegmentsAreRejectedBeforeFetch() {
        for (invalid in listOf("#EXT-X-KEY:METHOD=AES-128,URI=\"a\"", "#EXT-X-MAP:URI=\"init\"",
            "#EXT-X-STREAM-INF:BANDWIDTH=200", "#EXT-X-BYTERANGE:128", "#EXT-X-DISCONTINUITY")) {
            failure(RecordingStatus.UNSUPPORTED) {
                broadcast(URI(url), data.replace("#EXTINF", "$invalid\n#EXTINF"))
            }
        }
        for (invalid in listOf("https://other.invalid/a.ts", "file:///a.ts", "a.mp4", "//media.invalid:99/a.ts")) {
            failure(RecordingStatus.UNSUPPORTED) { broadcast(URI(url), data.replace("a.ts", invalid)) }
        }
        assertEquals("https://media.invalid/live/b.ts", broadcast(URI(url), data).parts.last().url)
    }

    @Test fun scheduledJobsSurviveReopenAndRejectOverlapsAcrossScopes() {
        val store = Recordings(app)
        store.configure("local", 64, 512)
        val a = store.schedule(plan.copy(start = now + 5))
        failure(RecordingStatus.CONFLICT) { store.schedule(plan.copy(scope = "remote")) }
        val b = store.schedule(plan.copy(scope = "remote", start = a.stop, stop = a.stop + 60))
        val scheduler = app.getSystemService(JobScheduler::class.java)
        scheduler.cancel(a.id)
        val restored = Recordings(app)
        restored.rearm()
        assertTrue(requireNotNull(scheduler.getPendingJob(a.id)).isPersisted)
        assertEquals(listOf(a), restored.list("local"))
        assertEquals(64, restored.buffer("local"))
        assertEquals(256, restored.buffer("remote"))
        restored.signOut()
        assertEquals(RecordingStatus.DENIED, restored.get(b.id)?.status)
        restored.delete(a)
        assertNull(scheduler.getPendingJob(a.id))
        assertTrue(restored.list("local").isEmpty())
    }

    @Test fun ringDropsOldSegmentsButFullRecordingKeepsPreviousVideo() {
        val dir = File(app.filesDir, "ring")
        val ring = CaptureFiles(dir, 376, true) { RESERVE + 1024 }
        repeat(3) { ring.append(packet.inputStream(), 2.0) {} }
        assertFalse(File(dir,"0.ts").exists())
        assertTrue(ring.index.readText().contains("#EXT-X-MEDIA-SEQUENCE:1"))
        assertEquals(2, ring.count)
        val saved = CaptureFiles(File(app.filesDir, "saved"), 188, false) { RESERVE + 1024 }
        saved.append(packet.inputStream(), 2.0) {}
        failure(RecordingStatus.FULL) { saved.append(packet.inputStream(), 2.0) {} }
        val restored = CaptureFiles(saved.dir, 188, false)
        restored.recover()
        assertTrue(restored.index.readText().endsWith("#EXT-X-ENDLIST\n"))
        assertEquals(1, restored.count)
        val low = CaptureFiles(dir, MIB, false) { RESERVE }
        failure(RecordingStatus.FULL) { low.append(packet.inputStream(), 2.0) {} }
        assertFalse(File(dir, "pending").exists())
    }

    @Test fun finishedRecordingAndInterruptedStreamKeepOnlyLocalCompleteSegments() = runBlocking {
        create()
        val store = Recordings(app)
        for (interrupted in listOf(true, false)) {
            val row = store.schedule(plan)
            RecordingWorker(app, { library() }) { files ->
                LiveCapture(files) { address, read ->
                    when {
                        address == url -> read(data.byteInputStream())
                        interrupted && address.endsWith("b.ts") -> throw ProviderDenied()
                        else -> read(packet.inputStream())
                    }
                }
            }.run(row.id)
            val item = requireNotNull(Recordings(app).get(row.id))
            assertEquals(if (interrupted) RecordingStatus.DENIED else RecordingStatus.COMPLETE, item.status)
            val index = File(store.folder(item), "index.m3u8").readText()
            assertFalse(index.contains("https"))
            assertTrue(index.contains("0.ts"))
            assertEquals(!interrupted, index.contains("1.ts"))
            assertTrue(index.contains("#EXT-X-ENDLIST"))
            store.delete(item)
            assertFalse(store.folder(item).exists())
        }
    }

    @Test fun longJobResumesAtNextSequenceAndNeverJoinsAcrossAGap() = runBlocking {
        create()
        val store = Recordings(app)
        for (gap in listOf(false, true)) {
            val row = store.schedule(plan)
            val urls = mutableListOf<String>()
            fun worker(slice: Long, manifest: String) = RecordingWorker(app, { library() }, slice) { files ->
                LiveCapture(files) { address, read ->
                    if (address == url) read(manifest.byteInputStream())
                    else {
                        urls.add(address.substringAfterLast('/'))
                        read(packet.inputStream())
                    }
                }
            }
            worker(0, data).run(row.id)
            assertEquals(RecordingStatus.PLANNED, store.get(row.id)?.status)
            store.continueJob(row.id)
            worker(10000, if (gap) data.replace("44", "46") else data).run(row.id)
            val result = requireNotNull(store.get(row.id))
            assertEquals(if (gap) RecordingStatus.INTERRUPTED else RecordingStatus.COMPLETE, result.status)
            assertEquals(if (gap) listOf("a.ts") else listOf("a.ts", "b.ts"), urls)
            assertTrue(File(store.folder(row), "index.m3u8").readText().contains("#EXT-X-ENDLIST"))
        }
    }

    @Test fun userStopSealsPartialVideoAndReleasesCapacity() = runBlocking {
        create()
        val store = Recordings(app)
        val row = store.schedule(plan)
        RecordingWorker(app, { library() }) { files ->
            LiveCapture(files) { address, read ->
                if (address == url) read(data.byteInputStream()) else {
                    read(packet.inputStream())
                    store.stop(requireNotNull(store.get(row.id)))
                }
            }
        }.run(row.id)
        assertEquals(RecordingStatus.STOPPED, store.get(row.id)?.status)
        val next = library().use { it.stream(1) }
        LocalStreams.acquire(next)
        LocalStreams.release(next)
    }

    @Test fun providerCapacityAndRevokedSourceStopCaptureBeforeReading() = runBlocking {
        val playlist = create()
        val store = Recordings(app)
        val worker = RecordingWorker(app, { library() }) { error("Unexpected download") }
        val active = library().use { it.stream(1) }
        LocalStreams.acquire(active)
        try {
            val busy = store.schedule(plan)
            worker.run(busy.id)
            assertEquals(RecordingStatus.BUSY, store.get(busy.id)?.status)
        } finally { LocalStreams.release(active) }
        val blocked = store.schedule(plan)
        library().use { it.changePlaylist(playlist, playlist.name, false) }
        worker.run(blocked.id)
        assertEquals(RecordingStatus.DENIED, store.get(blocked.id)?.status)
    }
}
