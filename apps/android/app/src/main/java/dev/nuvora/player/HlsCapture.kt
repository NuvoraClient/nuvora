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

internal class Part(val sequence: Long, val duration: Double, val url: String)
internal class Broadcast(val parts: List<Part>, val ended: Boolean)

// Only the clear, single-rendition MPEG-TS subset. Never follow keys, variants,
// external audio or arbitrary schemes from an untrusted playlist.
internal fun broadcast(base: URI, text: String): Broadcast {
    fun supported(ok: Boolean) { if (!ok) failCapture(RecordingStatus.UNSUPPORTED) }
    val parts = mutableListOf<Part>()
    var number = 0L
    var ended = false
    var duration: Double? = null
    var sequence = false
    for ((i, raw) in text.lineSequence().withIndex()) {
        val line = raw.trim()
        if (i == 0) { supported(line == "#EXTM3U"); continue }
        when {
            line.isEmpty() -> continue
            line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                supported(!sequence && parts.isEmpty())
                sequence = true
                number = line.substringAfter(':').toLongOrNull() ?: -1
                supported(number in 0..Long.MAX_VALUE - 10000)
            }
            line.startsWith("#EXTINF:") -> {
                supported(duration == null && !ended)
                duration = line.substringAfter(':').substringBefore(',').toDoubleOrNull()
                supported(duration != null && duration in 0.25..30.0)
            }
            line == "#EXT-X-ENDLIST" -> ended = true
            line.startsWith("#EXT-X-") -> supported(line.substringBefore(':') in setOf(
                "#EXT-X-TARGETDURATION", "#EXT-X-VERSION", "#EXT-X-INDEPENDENT-SEGMENTS",
                "#EXT-X-PROGRAM-DATE-TIME", "#EXT-X-PLAYLIST-TYPE"))
            line.startsWith("#") -> continue
            else -> {
                supported(!ended && duration != null && parts.size < 4096)
                val uri = base.resolve(line)
                supported(uri.scheme == base.scheme && uri.host.equals(base.host, true) &&
                    uri.port == base.port && uri.rawUserInfo == null && uri.rawFragment == null &&
                    uri.rawPath.endsWith(".ts"))
                parts.add(Part(number++, requireNotNull(duration), playlistUrl(uri.toASCIIString())))
                duration = null
            }
        }
    }
    supported(duration == null && parts.isNotEmpty())
    return Broadcast(parts, ended)
}

// Media3 reads only locally generated relative names. Publish a new playlist
// atomically after each complete segment, so an interrupted download is invisible.
internal class CaptureFiles(
    val dir: File, private val limit: Long, private val rolling: Boolean,
    private val free: () -> Long = { availableBytes(dir) }
) {
    private class Saved(val number: Long, val seconds: Double, val bytes: Long)
    private val parts = ArrayDeque<Saved>()
    var nextSource: Long? = null
        private set
    private var sequence = 0L
    private var used = 0L
    val index = File(dir, "index.m3u8")
    val count get() = parts.size
    private val journal = File(dir, "segments")

    fun recover() {
        if (!journal.exists()) return
        journal.forEachLine { row ->
            val seconds = row.substringBefore(' ').toDoubleOrNull() ?: return@forEachLine
            val next = row.substringAfter(' ').toLongOrNull() ?: return@forEachLine
            val file = File(dir, "$sequence.ts")
            if (file.length() > 0) {
                parts.add(Saved(sequence++, seconds, file.length()))
                nextSource = next
                used += file.length()
            }
        }
        finish()
    }

    private fun publish(end: Boolean) {
        if (parts.isEmpty()) return
        val temp = File(dir, "next")
        temp.bufferedWriter().use { out ->
            out.write("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:${kotlin.math.ceil(parts.maxOf { it.seconds }).toInt()}\n")
            out.write("#EXT-X-MEDIA-SEQUENCE:${parts.first().number}\n")
            for (p in parts) out.write("#EXTINF:${p.seconds},\n${p.number}.ts\n")
            if (end) out.write("#EXT-X-ENDLIST\n")
        }
        if (!temp.renameTo(index)) throw IOException()
    }

    fun finish() {
        File(dir, "pending").delete()
        publish(true)
    }

    fun append(input: InputStream, duration: Double, source: Long = sequence, check: () -> Unit) {
        dir.mkdirs()
        val pending = File(dir, "pending")
        val buffer = ByteArray(64 * 1024)
        var size = 0L
        var available = free() - RESERVE
        try {
            pending.outputStream().buffered().use { out ->
                while (true) {
                    check()
                    val n = input.read(buffer)
                    if (n == -1) break
                    if (size + n > 32 * MIB) failCapture(RecordingStatus.UNSUPPORTED)
                    // Check TS sync bytes across read boundaries, including short reads.
                    for (i in ((188 - size % 188) % 188).toInt() until n step 188)
                        if (buffer[i] != 0x47.toByte()) failCapture(RecordingStatus.UNSUPPORTED)
                    size += n
                    while (rolling && parts.isNotEmpty() && (used + size > limit || parts.size >= 720)) {
                        val old = parts.removeFirst()
                        if (!File(dir, "${old.number}.ts").delete()) throw IOException()
                        used -= old.bytes
                        available += old.bytes
                    }
                    if (size > available || used + size > limit || parts.size >= 86400)
                        failCapture(RecordingStatus.FULL)
                    out.write(buffer, 0, n)
                }
            }
            if (size == 0L || size % 188 != 0L) throw IOException()
            check()
            if (!pending.renameTo(File(dir, "$sequence.ts"))) throw IOException()
            if (!rolling) journal.appendText("$duration ${source + 1}\n")
            nextSource = source + 1
            parts.add(Saved(sequence++, duration, size))
            used += size
            if (rolling) publish(false)
        } finally {
            pending.delete()
        }
    }
}

internal class HlsCapture(
    private val files: CaptureFiles,
    private val fetch: (String, (InputStream) -> Unit) -> Unit = { url, read -> downloadPlaylist(url, read) }
) {
    private fun manifest(url: String, check: () -> Unit): Broadcast {
        val bytes = ByteArrayOutputStream()
        fetch(url) { input ->
            val chunk = ByteArray(8192)
            while (true) {
                check()
                val n = input.read(chunk)
                if (n < 0) break
                if (bytes.size() + n > 512 * 1024) failCapture(RecordingStatus.UNSUPPORTED)
                bytes.write(chunk, 0, n)
            }
        }
        return broadcast(URI(url), bytes.toString("UTF-8"))
    }

    suspend fun run(url: String, check: () -> Unit, ready: () -> Unit = {}) {
        var notified = false
        var next = files.nextSource
        var failures = 0
        var stale = 0
        while (true) {
            check()
            try {
                val list = manifest(url, check)
                val initial = if (list.ended) list.parts.first() else list.parts.takeLast(3).first()
                val start = next ?: initial.sequence
                if (list.parts.first().sequence > start) failCapture(RecordingStatus.INTERRUPTED)
                for (part in list.parts) {
                    if (part.sequence < start) continue
                    check()
                    fetch(part.url) { files.append(it, part.duration, part.sequence, check) }
                    next = part.sequence + 1
                    failures = 0
                    stale = 0
                    if (!notified) {
                        notified = true
                        ready()
                    }
                }
                if (list.ended) {
                    if (next != list.parts.last().sequence + 1) failCapture(RecordingStatus.INTERRUPTED)
                    return
                }
                if (++stale > 12) failCapture(RecordingStatus.INTERRUPTED)
                delay((list.parts.last().duration * 500).toLong().coerceIn(500, 5000))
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
