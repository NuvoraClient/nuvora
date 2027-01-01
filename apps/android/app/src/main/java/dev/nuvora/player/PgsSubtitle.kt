package dev.nuvora.player

import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.common.text.Cue
import java.io.DataInputStream
import java.io.InputStream
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

// SUP stores a 90 kHz PTS on every segment. Retain compact RLE objects and
// palette versions so a seek only needs to render the current display set.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PgsSubtitle(input: InputStream, job: CoroutineContext) {
    private class Image(val width: Int, val height: Int, val data: ByteArray) {
        var used = 0

        // Validate row boundaries before playback. The same pass produces pixels
        // on demand without expanding the entire document into bitmaps.
        fun unpack(colors: IntArray? = null): Bitmap? {
            val pixels = colors?.let { IntArray(width * height) }
            var offset = 0
            var row = 0
            var x = 0
            fun byte() = data[offset++].toInt() and 255
            while (offset < data.size) {
                var color = byte()
                var length = 1
                if (color == 0) {
                    val run = byte()
                    if (run == 0) {
                        require(++row <= height)
                        x = 0
                        continue
                    }
                    length = run and 63
                    if (run and 64 != 0) length = length * 256 + byte()
                    if (run and 128 != 0) color = byte()
                }
                require(row < height && length > 0 && x + length <= width)
                val pos = row * width + x
                if (pixels != null) pixels.fill(colors[color], pos, pos + length)
                x += length
            }
            require(row == height || row == height - 1 && x == width)
            return pixels?.let { Bitmap.createBitmap(it, width, height, Bitmap.Config.ARGB_8888) }
        }
    }

    private data class Placement(val id: Int, val x: Int, val y: Int)
    private class Display(val time: Long, val width: Int, val height: Int, val palette: Int,
                          val places: List<Placement>) {
        lateinit var colors: IntArray
        lateinit var images: List<Image>
        fun render() = places.mapIndexed { index, point ->
            val image = images[index]
            Cue.Builder().setBitmap(requireNotNull(image.unpack(colors)))
                .setPosition(point.x.toFloat() / width).setPositionAnchor(Cue.ANCHOR_TYPE_START)
                .setLine(point.y.toFloat() / height, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START)
                .setSize(image.width.toFloat() / width).setBitmapHeight(image.height.toFloat() / height).build()
        }
    }

    private val displays = mutableListOf<Display>()
    init {
        val data = DataInputStream(input)
        val palettes = mutableMapOf<Int, IntArray>()
        val objects = mutableMapOf<Int, Image>()
        var current: Display? = null
        var total = 0L
        var allocated = 0L
        var segments = 0
        var rollover = 0L
        while (true) {
            job.ensureActive()
            val magic = data.read()
            if (magic < 0) break
            require(magic == 0x50 && data.readUnsignedByte() == 0x47)
            val pts = data.readInt().toLong() and 0xffffffffL
            data.readInt() // decoding timestamp
            val type = data.readUnsignedByte()
            val size = data.readUnsignedShort()
            total += size + 13
            require(total <= 48L * 1024 * 1024 && ++segments <= 100000)
            val body = DataInputStream(ByteArray(size).also { data.readFully(it) }.inputStream())
            fun byte() = body.readUnsignedByte()
            fun word() = body.readUnsignedShort()
            when (type) {
                0x16 -> {
                    require(current == null && displays.size < 20000)
                    val width = word()
                    val height = word()
                    require(width in 1..4096 && height in 1..2160)
                    byte()
                    word()
                    if (byte() and 128 != 0) { objects.clear(); palettes.clear() }
                    byte()
                    val palette = byte()
                    val count = byte()
                    require(count <= 8)
                    val places = List(count) {
                        val id = word()
                        byte()
                        val flags = byte()
                        val place = Placement(id, word(), word())
                        if (flags and 128 != 0) body.readLong()
                        place
                    }
                    val last = displays.lastOrNull()?.time ?: 0L
                    if ((pts + rollover) * 100 / 9 + 23_860_000_000L < last) rollover += 1L shl 32
                    val time = (pts + rollover) * 100 / 9
                    require(time >= last)
                    current = Display(time, width, height, palette, places)
                }
                0x14 -> {
                    val id = byte()
                    byte()
                    val colors = palettes[id]?.clone() ?: IntArray(256)
                    while (body.available() > 0) {
                        val index = byte()
                        val y = byte()
                        val cr = byte() - 128
                        val cb = byte() - 128
                        fun channel(v: Double) = v.toInt().coerceIn(0, 255)
                        colors[index] = Color.argb(byte(), channel(y + 1.402 * cr),
                            channel(y - 0.34414 * cb - 0.71414 * cr), channel(y + 1.772 * cb))
                    }
                    palettes[id] = colors
                }
                0x15 -> {
                    val id = word()
                    byte()
                    val flags = byte()
                    if (flags and 128 != 0) {
                        val length = byte() * 65536 + word() - 4
                        val w = word()
                        val h = word()
                        allocated += length
                        require(length in 1..4194304 && allocated <= 48L * 1024 * 1024)
                        require(w in 1..4096 && h in 1..2160 && w * h <= 4194304)
                        objects[id] = Image(w, h, ByteArray(length))
                    }
                    val image = requireNotNull(objects[id])
                    val chunk = body.available()
                    require(chunk > 0 && image.used + chunk <= image.data.size)
                    body.readFully(image.data, image.used, chunk)
                    image.used += chunk
                    if (flags and 64 != 0) {
                        require(image.used == image.data.size)
                        image.unpack()
                    } else require(image.used < image.data.size)
                }
                0x17 -> Unit // window definition
                0x80 -> {
                    val frame = requireNotNull(current)
                    frame.images = frame.places.map { place ->
                        val image = requireNotNull(objects[place.id])
                        require(image.used == image.data.size && place.x + image.width <= frame.width &&
                            place.y + image.height <= frame.height)
                        image
                    }
                    require(frame.images.sumOf { it.width * it.height } <= 4194304)
                    frame.colors = if (frame.images.isEmpty()) IntArray(0) else requireNotNull(palettes[frame.palette])
                    displays.add(frame)
                    current = null
                }
                else -> throw IllegalArgumentException("Invalid PGS segment")
            }
        }
        require(current == null && displays.any { it.images.isNotEmpty() })
    }

    inner class Cursor {
        private var index = -1
        private var cues = emptyList<Cue>()
        fun at(now: Long): List<Cue> {
            val next = displays.binarySearch { if (it.time <= now) -1 else 1 }.inv() - 1
            if (next != index) {
                cues = displays.getOrNull(next)?.render().orEmpty()
                index = next
            }
            return cues
        }
    }
}
