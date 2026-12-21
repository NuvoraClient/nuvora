package dev.nuvora.player

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal const val MIB = 1048576L
internal const val RESERVE = 64 * MIB
// Do not budget cache that Android might be able to reclaim.
@android.annotation.SuppressLint("UsableSpace")
internal fun availableBytes(dir: File) = dir.usableSpace
internal class CaptureFailure(val reason: RecordingStatus) : Exception()
internal fun failCapture(reason: RecordingStatus): Nothing = throw CaptureFailure(reason)

internal class LiveCapture(
    private val files: CaptureFiles,
    private val fetch: (String, (InputStream) -> Unit) -> Unit = { url, read ->
        readResource(if (lanGrant(url) != null) url else playlistUrl(url), {}, Long.MAX_VALUE, read)
    }
) {
    private fun manifest(input: InputStream, check: () -> Unit): String {
        val bytes = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            check()
            val n = input.read(chunk)
            if (n < 0) break
            supported(bytes.size() + n <= 512 * 1024)
            bytes.write(chunk, 0, n)
        }
        return bytes.toString("UTF-8").removePrefix("\uFEFF").trimStart()
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun read(url: String, check: () -> Unit, ready: () -> Unit): List<Broadcast>? {
        var text: String? = null
        fetch(url) { stream ->
            val input = stream.buffered(64 * 1024)
            input.mark(1)
            val first = input.read()
            if (first < 0) throw IOException()
            input.reset()
            if (first == 0x47) captureTransport(input, files, check, ready)
            else text = manifest(input, check)
        }
        val root = text ?: return null
        val base = URI(url)
        try {
            if (root.startsWith('<')) return dashTracks(base, root, files.quality)
            return hlsTracks(base, root, files.quality) { target ->
                var child = ""
                fetch(target) { child = manifest(it, check) }
                child
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: androidx.media3.common.ParserException) {
            failCapture(RecordingStatus.UNSUPPORTED)
        } catch (e: IOException) {
            throw e
        } catch (e: CaptureFailure) {
            throw e
        } catch (_: Exception) {
            failCapture(RecordingStatus.UNSUPPORTED)
        }
    }

    suspend fun run(url: String, check: () -> Unit, ready: () -> Unit = {}) {
        var notified = false
        fun notifyReady() {
            if (!notified) {
                notified = true
                ready()
            }
        }
        var failures = 0
        var stale = 0
        var initialization: List<String?>? = null
        while (true) {
            check()
            try {
                val tracks = read(url, check, ::notifyReady) ?: return
                files.configure(tracks.map { it.track })
                val urls = tracks.map { it.init }
                if (initialization != null && initialization != urls) failCapture(RecordingStatus.INTERRUPTED)
                initialization = urls
                val primary = tracks.first()
                val window = if (primary.ended) primary.parts else primary.parts.takeLast(3)
                val startUs = window.first().startUs
                val length = window.sumOf { it.duration }
                val queues = tracks.mapIndexed { id, list ->
                    val init = list.init
                    if (init != null && !files.initialized(id)) {
                        check()
                        fetch(init) { files.append(it, 0.0, id = id, init = true, check = check) }
                    }
                    val next = files.next(id)
                    val tolerance = if (list.parts.first().startUs == null) 0L else 1L
                    val parts = when {
                        next != null -> list.parts.dropWhile { it.cursor < next - tolerance }
                        list.ended -> list.parts
                        id == 0 -> window
                        startUs != null -> list.parts.dropWhile {
                            requireNotNull(it.startUs) + (it.duration * 1e6).toLong() <= startUs
                        }
                        else -> {
                            var remaining = length
                            list.parts.takeLastWhile { part ->
                                val needed = remaining > 0.0
                                remaining -= part.duration
                                needed
                            }
                        }
                    }
                    var expected = next
                    for (part in parts) {
                        if (expected != null && part.cursor !in (expected - tolerance)..(expected + tolerance))
                            failCapture(RecordingStatus.INTERRUPTED)
                        expected = part.after
                    }
                    ArrayDeque(parts)
                }
                // Interleave downloads by media time, so stopping early still leaves
                // the alternate renditions close to the end of the video.
                val time = DoubleArray(tracks.size)
                while (true) {
                    val id = queues.indices.filter { queues[it].isNotEmpty() }.minByOrNull { time[it] } ?: break
                    val part = queues[id].removeFirst()
                    check()
                    fetch(part.url) { files.append(it, part.duration, part.after, id, check = check) }
                    time[id] += part.duration
                    failures = 0
                    if (id == 0) stale = 0
                    if (tracks.indices.all { files.next(it) != null }) notifyReady()
                }
                if (primary.ended) {
                    if (tracks.indices.any { files.next(it) != tracks[it].parts.last().after })
                        failCapture(RecordingStatus.INTERRUPTED)
                    return
                }
                if (++stale > 12) failCapture(RecordingStatus.INTERRUPTED)
                delay((primary.parts.last().duration * 500).toLong().coerceIn(500, 5000))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProviderDenied) {
                throw e
            } catch (e: ServerError) {
                throw e
            } catch (e: IOException) {
                if (++failures > 2) throw e
                delay(1000L * failures)
            }
        }
    }
}
