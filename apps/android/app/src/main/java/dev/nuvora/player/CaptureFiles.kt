package dev.nuvora.player

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import kotlin.math.ceil

internal data class CaptureTrack(val extension: String, val kind: String = "VIDEO", val language: String = "und") {
    init {
        require(extension in listOf("ts", "m4s", "vtt", "aac"))
        require(kind in listOf("VIDEO", "AUDIO", "SUBTITLES"))
        require(language.matches(Regex("[a-zA-Z0-9-]{1,24}")))
    }
}

// One quota and one directory for all renditions. Only generated file names,
// language codes and timeline positions survive a job handoff.
internal class CaptureFiles(
    val dir: File, private val limit: Long, private val rolling: Boolean,
    private val free: () -> Long = { availableBytes(dir) }
) {
    private class Saved(val number: Long, val seconds: Double, val bytes: Long, val end: Double, val cut: Boolean)
    private inner class Lane(val id: Int, val track: CaptureTrack) {
        val prefix = if (id == 0) "" else "t$id-"
        val parts = ArrayDeque<Saved>()
        var next: Long? = null
        var sequence = 0L
        var elapsed = 0.0
        val journal = File(dir, prefix + "segments")
        val init = File(dir, prefix + "init.mp4")
        val playlist get() = if (lanes.size == 1) index else File(dir, "track$id.m3u8")
        fun media(n: Long) = File(dir, "$prefix$n.${track.extension}")

        fun add(duration: Double, bytes: Long, after: Long, cut: Boolean) {
            elapsed += duration
            parts.add(Saved(sequence++, duration, bytes, elapsed, cut))
            used += bytes
            next = after
        }

        fun publish(end: Boolean) {
            if (parts.isEmpty()) return
            val temp = File(dir, "next")
            temp.bufferedWriter().use { out ->
                out.write("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:${ceil(parts.maxOf { it.seconds }).toInt()}\n")
                out.write("#EXT-X-MEDIA-SEQUENCE:${parts.first().number}\n")
                if (track.extension == "m4s") out.write("#EXT-X-MAP:URI=\"${init.name}\"\n")
                for (p in parts) {
                    if (p.cut) out.write("#EXT-X-DISCONTINUITY\n")
                    out.write("#EXTINF:${p.seconds},\n${media(p.number).name}\n")
                }
                if (end) out.write("#EXT-X-ENDLIST\n")
            }
            if (!temp.renameTo(playlist)) throw IOException()
        }
    }

    private val lanes = mutableListOf<Lane>()
    private var used = 0L
    private val layout = File(dir, "layout")
    private val pending = File(dir, "pending")
    val index = File(dir, "index.m3u8")
    var quality = "Best"
    val count get() = lanes.firstOrNull()?.parts?.size ?: 0
    val nextSource get() = next(0)
    fun next(id: Int) = lanes.getOrNull(id)?.next
    fun initialized(id: Int) = lanes[id].init.exists()

    fun configure(tracks: List<CaptureTrack>) {
        if (lanes.isNotEmpty()) {
            if (lanes.map { it.track } != tracks) failCapture(RecordingStatus.INTERRUPTED)
            return
        }
        dir.mkdirs()
        tracks.forEachIndexed { id, track -> lanes.add(Lane(id, track)) }
        if (!rolling && !layout.exists()) {
            pending.writeText(quality + "\n" + tracks.joinToString("\n") { "${it.extension} ${it.kind} ${it.language}" })
            if (!pending.renameTo(layout)) throw IOException()
        }
    }

    fun recover() {
        if (layout.exists()) {
            val lines = layout.readLines()
            quality = lines.first()
            configure(lines.drop(1).map {
                val (extension, kind, language) = it.split(' ')
                CaptureTrack(extension, kind, language)
            })
        } else if (File(dir, "segments").exists()) configure(listOf(CaptureTrack("ts")))
        for (lane in lanes) {
            used += lane.init.length()
            if (!lane.journal.exists()) continue
            lane.journal.forEachLine { row ->
                val fields = row.split(' ')
                val duration = fields[0].toDoubleOrNull() ?: return@forEachLine
                val next = fields.getOrNull(1)?.toLongOrNull() ?: return@forEachLine
                val bytes = lane.media(lane.sequence).length()
                if (bytes > 0) lane.add(duration, bytes, next, fields.getOrNull(2) == "1")
            }
        }
        finish()
    }

    private fun master() {
        if (lanes.size < 2 || lanes.any { it.parts.isEmpty() }) return
        val temp = File(dir, "next")
        temp.bufferedWriter().use { out ->
            out.write("#EXTM3U\n#EXT-X-VERSION:7\n")
            val groups = mutableSetOf<String>()
            for (lane in lanes.drop(1)) {
                val type = lane.track.kind
                val lang = lane.track.language
                val default = if (groups.add(type) && type == "AUDIO") "YES" else "NO"
                out.write("#EXT-X-MEDIA:TYPE=$type,GROUP-ID=\"$type\",NAME=\"$lang ${lane.id}\",LANGUAGE=\"$lang\",DEFAULT=$default,AUTOSELECT=YES,URI=\"${lane.playlist.name}\"\n")
            }
            out.write("#EXT-X-STREAM-INF:BANDWIDTH=${lanes.sumOf { it.parts.maxOf { p -> (p.bytes * 8 / p.seconds).toLong() } }}")
            for (group in groups) out.write(",$group=\"$group\"")
            out.write("\ntrack0.m3u8\n")
        }
        if (!temp.renameTo(index)) throw IOException()
    }

    fun finish() {
        pending.delete()
        lanes.forEach { it.publish(true) }
        master()
    }

    private fun space(lane: Lane, size: Long) {
        if (size > 32 * MIB) failCapture(RecordingStatus.UNSUPPORTED)
        while (rolling && (used + size > limit || lane.parts.size >= 720)) {
            val oldest = if (lane.parts.size >= 720) lane else lanes
                .filter { it.parts.size > 1 || (it == lane && it.parts.isNotEmpty()) }
                .minByOrNull { it.parts.first().end } ?: break
            val old = oldest.parts.removeFirst()
            if (!oldest.media(old.number).delete()) throw IOException()
            used -= old.bytes
            if (oldest != lane) oldest.publish(false)
        }
        if (used + size > limit || lane.parts.size >= 86400)
            failCapture(RecordingStatus.FULL)
    }

    fun append(input: InputStream, duration: Double, after: Long = (nextSource ?: 0) + 1,
               id: Int = 0, init: Boolean = false, check: () -> Unit) {
        if (lanes.isEmpty()) configure(listOf(CaptureTrack("ts")))
        write(id, after, init, false, check) { out ->
            val buffer = ByteArray(64 * 1024)
            var size = 0L
            while (true) {
                check()
                val n = input.read(buffer)
                if (n == -1) break
                if (lanes[id].track.extension == "ts") {
                    for (i in ((188 - size % 188) % 188).toInt() until n step 188)
                        supported(buffer[i] == 0x47.toByte())
                }
                out.write(buffer, 0, n)
                size += n
            }
            if (lanes[id].track.extension == "ts" && size % 188 != 0L) throw IOException()
            duration
        }
    }

    fun raw(cut: Boolean, check: () -> Unit, produce: (OutputStream) -> Double) =
        write(0, (nextSource ?: 0) + 1, false, cut, check, produce)

    private fun write(id: Int, after: Long, init: Boolean, cut: Boolean, check: () -> Unit,
                      produce: (OutputStream) -> Double) {
        val lane = lanes[id]
        val available = free() - RESERVE
        val startingSize = used
        var size = 0L
        try {
            val duration = pending.outputStream().use { file ->
                val bounded = object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        size += len
                        space(lane, size)
                        if (size > available + (startingSize - used)) failCapture(RecordingStatus.FULL)
                        file.write(b, off, len)
                    }
                }
                bounded.buffered(64 * 1024).use(produce)
            }
            if (size == 0L) throw IOException()
            when (lane.track.extension) {
                "m4s" -> checkFragment(pending, init)
                "vtt" -> supported(pending.inputStream().use { it.readNBytesCompat(9) }.decodeToString().removePrefix("\uFEFF").startsWith("WEBVTT"))
                "aac" -> supported(pending.inputStream().use { it.read() } == 0xff)
            }
            check()
            if (!pending.renameTo(if (init) lane.init else lane.media(lane.sequence))) throw IOException()
            if (init) {
                used += size
                return
            }
            if (!rolling) lane.journal.appendText("$duration $after ${if (cut) 1 else 0}\n")
            lane.add(duration, size, after, cut)
            if (rolling) {
                lane.publish(false)
                if (!index.exists()) master()
            }
        } finally {
            pending.delete()
        }
    }
}

// Accept complete top-level ISO BMFF boxes only. Never copy a protected sample description.
private fun checkFragment(file: File, init: Boolean) = RandomAccessFile(file, "r").use { input ->
    var header = false
    var data = false
    while (input.filePointer < input.length()) {
        val start = input.filePointer
        var size = input.readInt().toLong() and 0xffffffffL
        val type = input.readInt()
        if (size == 1L) size = input.readLong()
        supported(size in (input.filePointer - start)..(input.length() - start))
        if (type == 0x70737368) failCapture(RecordingStatus.UNSUPPORTED) // pssh
        if (init && type == 0x6d6f6f76) { // moov
            supported(size <= 4 * MIB)
            val bytes = ByteArray((start + size - input.filePointer).toInt())
            input.readFully(bytes)
            val boxes = bytes.toString(Charsets.ISO_8859_1)
            supported(listOf("encv","enca","pssh").none { boxes.contains(it) })
            header = true
        }
        if (!init && type == 0x6d6f6f66) header = true // moof
        if (!init && type == 0x6d646174 && size > 8) data = true // mdat
        input.seek(start + size)
    }
    supported(header && (init || data))
}
