package dev.nuvora.player

import android.util.Xml
import java.io.FilterReader
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.GregorianCalendar
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

data class Programme(val start: Long, val stop: Long, val title: String, val description: String,
                     val hasArtwork: Boolean = false, val archiveDays: Int = 0) {
    fun json(channel: String) = JSONObject().put("channel", channel).put("start", start)
        .put("stop", stop).put("title", title).put("description", description)
}

internal class InvalidGuide : Exception()

// Strict calendar dates and explicit numeric offsets, independent of the TV time zone.
private class GuideClock {
    private val format = Regex("""([0-9]{12})([0-9]{2})?\s*(?:([+-])([0-9]{2})([0-9]{2})|UTC|GMT|Z)?""")
    private val utc = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply { isLenient = false }

    fun parse(value: String?): Long? {
        val fields = format.matchEntire(value?.trim() ?: return null)?.groupValues ?: return null
        val date = fields[1]
        val hours = fields[4].toIntOrNull() ?: 0
        val minutes = fields[5].toIntOrNull() ?: 0
        if (hours > 23 || minutes > 59) return null
        val offset = (hours * 60 + minutes) * if (fields[3] == "-") -60 else 60
        utc.clear()
        utc.set(date.substring(0, 4).toInt(), date.substring(4, 6).toInt() - 1, date.substring(6, 8).toInt(),
            date.substring(8, 10).toInt(), date.substring(10).toInt(), fields[2].toIntOrNull() ?: 0)
        return try {
            (utc.timeInMillis / 1000 - offset).takeIf { it in 0..253402300799L }
        } catch (_: IllegalArgumentException) { null }
    }
}

private fun String.compact(size: Int): String {
    val value = trim().take(size)
    return if (value.lastOrNull()?.isHighSurrogate() == true) value.dropLast(1) else value
}

internal fun readGuide(
    input: InputStream, checkActive: () -> Unit, report: (Int) -> Unit,
    limit: Long = 512L * 1024 * 1024, accept: (String, Programme, String?) -> Unit
): Int {
    val raw = input.buffered()
    raw.mark(2)
    val gzip = raw.read() == 0x1f && raw.read() == 0x8b
    raw.reset()
    val content = if (gzip) GZIPInputStream(raw, 32768) else raw
    val capped = object : java.io.FilterInputStream(content) {
        var remaining = limit
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            checkActive()
            val n = super.read(bytes, offset, length)
            if (n > 0) remaining -= n
            if (remaining < 0) throw PlaylistTooLarge()
            return n
        }
    }
    // Limit parser read-ahead between events, including oversized text and attributes.
    val reader = object : FilterReader(java.io.InputStreamReader(capped, StandardCharsets.UTF_8.newDecoder())) {
        var pending = 0
        override fun read(buffer: CharArray, offset: Int, length: Int): Int {
            val n = super.read(buffer, offset, length)
            if (n > 0) pending += n
            if (pending > 131072) throw InvalidGuide()
            return n
        }
    }
    val clock = GuideClock()
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    parser.setInput(reader)
    var root = false
    var closed = false
    var channel = ""
    var start = 0L
    var stop = 0L
    var field = ""
    var title = ""
    var description = ""
    var artwork: String? = null
    val text = StringBuilder()
    var count = 0
    reader.use {
        while (true) {
            reader.pending = 0
            val event = parser.nextToken()
            val depth = parser.depth
            if (depth > 32) throw InvalidGuide()
            when (event) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.DOCDECL -> {
                    // Accept the conventional inert XMLTV declaration. Never process a DTD.
                    if (root || !Regex("""tv\s+SYSTEM\s+["']xmltv\.dtd["']""").matches(parser.text.trim()))
                        throw InvalidGuide()
                }
                XmlPullParser.START_TAG -> when {
                    depth == 1 -> {
                        if (root || parser.name != "tv") throw InvalidGuide()
                        root = true
                    }
                    depth == 2 && parser.name == "programme" -> {
                        checkActive()
                        channel = parser.getAttributeValue(null, "channel")?.trim().orEmpty()
                        start = clock.parse(parser.getAttributeValue(null, "start")) ?: throw InvalidGuide()
                        stop = clock.parse(parser.getAttributeValue(null, "stop")) ?: throw InvalidGuide()
                        if (channel.isBlank() || channel.length > 256 || stop - start !in 1..604800L)
                            throw InvalidGuide()
                        title = ""
                        description = ""
                        artwork = null
                    }
                    depth == 3 && channel.isNotEmpty() && parser.name == "icon" && artwork == null -> {
                        artwork = artworkLink(parser.getAttributeValue(null, "src"))
                    }
                    depth == 3 && channel.isNotEmpty() && (parser.name == "title" || parser.name == "desc") -> {
                        field = parser.name
                        text.clear()
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                    if (event == XmlPullParser.ENTITY_REF && parser.text == null) throw InvalidGuide()
                    if (field.isNotEmpty() && text.length < 512) text.append(parser.text.take(512 - text.length))
                }
                XmlPullParser.END_TAG -> when {
                    depth == 3 -> {
                        if (field == "title" && title.isEmpty()) title = text.toString().compact(256)
                        if (field == "desc" && description.isEmpty()) description = text.toString().compact(512)
                        field = ""
                    }
                    depth == 2 && parser.name == "programme" -> {
                        if (title.isBlank()) throw InvalidGuide()
                        accept(channel, Programme(start, stop, title, description, artwork != null), artwork)
                        channel = ""
                        count++
                        if (count % 1000 == 0) report(count)
                    }
                    depth == 1 -> closed = true
                }
            }
        }
        checkActive()
        if (!closed || count == 0) throw InvalidGuide()
    }
    return count
}
