package dev.nuvora.player

import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.RangedUri
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import java.net.URI
import org.xmlpull.v1.XmlPullParser

internal class Part(val sequence: Long, val duration: Double, val url: String, val startUs: Long? = null) {
    // Live DASH timelines can slide without advancing startNumber. Use the
    // presentation timeline for continuity even when segment numbers restart.
    val cursor get() = startUs ?: sequence
    val after get() = if (startUs == null) sequence + 1 else startUs + kotlin.math.round(duration * 1e6).toLong()
}
internal class Broadcast(val parts: List<Part>, val ended: Boolean, val init: String?, val track: CaptureTrack)

internal fun supported(ok: Boolean) { if (!ok) failCapture(RecordingStatus.UNSUPPORTED) }

private fun reference(base: URI, link: String): String {
    val uri = base.resolve(link)
    supported(uri.scheme == base.scheme && uri.host.equals(base.host, true) &&
        uri.port == base.port && uri.rawUserInfo == null && uri.rawFragment == null)
    if (base.scheme == "http") {
        supported(lanGrant(base.toASCIIString()) != null && lanGrant(uri.toASCIIString()) != null)
        return uri.toASCIIString()
    }
    return playlistUrl(uri.toASCIIString())
}

private fun language(code: String?) = code?.takeIf { it.matches(Regex("[a-zA-Z0-9-]{1,24}")) } ?: "und"

// Prefer the highest advertised resolution under the cap, then bitrate.
// If every resolution exceeds it, use the lowest available one.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun <T> choose(rows: List<T>, quality: String, format: (T) -> Format): T {
    supported(rows.isNotEmpty())
    val max = quality.removeSuffix("p").toIntOrNull() ?: Int.MAX_VALUE
    val known = rows.filter { format(it).height > 0 }
    val within = known.filter { format(it).height <= max }
    if (known.isNotEmpty() && within.isEmpty()) return known.minBy { format(it).height }
    return within.ifEmpty { rows }.maxWith(compareBy({ format(it).height }, { format(it).bitrate }))
}

internal fun broadcast(base: URI, text: String, kind: String = "VIDEO", lang: String = "und"): Broadcast {
    val parts = mutableListOf<Part>()
    var number = 0L
    var ended = false
    var duration: Double? = null
    var sequence = false
    var init: String? = null
    var extension: String? = null
    for ((i, raw) in text.lineSequence().withIndex()) {
        val line = raw.trim()
        if (i == 0) { supported(line == "#EXTM3U"); continue }
        when {
            line.isEmpty() -> continue
            line.startsWith("#EXT-X-MAP:") -> {
                val path = Regex("#EXT-X-MAP:URI=\"([^\"]+)\"").matchEntire(line)?.groupValues?.get(1)
                    ?: failCapture(RecordingStatus.UNSUPPORTED)
                val resolved = reference(base, path)
                supported(init == resolved || init == null && parts.isEmpty())
                init = resolved
            }
            line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                supported(!sequence && parts.isEmpty())
                sequence = true
                number = line.substringAfter(':').toLongOrNull() ?: -1
                supported(number in 0..Long.MAX_VALUE - 10000)
            }
            line.startsWith("#EXTINF:") -> {
                supported(duration == null && !ended)
                duration = line.substringAfter(':').substringBefore(',').toDoubleOrNull()
                supported(duration != null && duration in 0.001..30.0)
            }
            line == "#EXT-X-ENDLIST" -> ended = true
            line.startsWith("#EXT-X-") -> supported(line.substringBefore(':') in setOf(
                "#EXT-X-TARGETDURATION", "#EXT-X-VERSION", "#EXT-X-INDEPENDENT-SEGMENTS",
                "#EXT-X-PROGRAM-DATE-TIME", "#EXT-X-PLAYLIST-TYPE"))
            line.startsWith("#") -> continue
            else -> {
                supported(!ended && duration != null && parts.size < 4096)
                val path = base.resolve(line).rawPath.lowercase()
                val ext = when {
                    init != null && !path.endsWith(".ts") -> "m4s"
                    init != null -> failCapture(RecordingStatus.UNSUPPORTED)
                    kind == "SUBTITLES" -> "vtt"
                    kind == "AUDIO" && path.endsWith(".aac") -> "aac"
                    path.endsWith(".mp4") || path.endsWith(".m4s") -> failCapture(RecordingStatus.UNSUPPORTED)
                    else -> "ts"
                }
                supported(extension == null || extension == ext)
                extension = ext
                parts.add(Part(number++, requireNotNull(duration), reference(base, line)))
                duration = null
            }
        }
    }
    supported(duration == null && parts.isNotEmpty())
    return Broadcast(parts, ended, init, CaptureTrack(requireNotNull(extension), kind, lang))
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun hlsTracks(base: URI, text: String, quality: String, load: (String) -> String): List<Broadcast> {
    if (!text.contains("#EXT-X-STREAM-INF:")) return listOf(broadcast(base, text))
    supported(!text.contains("#EXT-X-SESSION-KEY") && !text.contains("#EXT-X-KEY"))
    val master = HlsPlaylistParser().parse(base.toString().toUri(), text.byteInputStream())
        as? HlsMultivariantPlaylist ?: failCapture(RecordingStatus.UNSUPPORTED)
    val video = choose(master.variants.filter { it.format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0 }, quality) { it.format }
    fun media(url: Uri, kind: String, code: String?): Broadcast {
        val target = reference(base, url.toString())
        return broadcast(URI(target), load(target), kind, language(code))
    }
    val tracks = mutableListOf(media(video.url, "VIDEO", null))
    fun add(rows: List<HlsMultivariantPlaylist.Rendition>, group: String?, kind: String) {
        if (group == null) return
        rows.filter { it.groupId == group }.take(8).forEach { row ->
            row.url?.let { tracks.add(media(it, kind, row.format.language)) }
        }
    }
    add(master.audios, video.audioGroupId, "AUDIO")
    add(master.subtitles, video.subtitleGroupId, "SUBTITLES")
    return tracks
}

// Bound repeated timeline entries before Media3 expands them, including values
// expressed as XML character references. No external resources or protected tracks.
private fun validateDash(text: String) {
    supported(!text.contains("<!DOCTYPE", ignoreCase = true))
    val xml = android.util.Xml.newPullParser()
    xml.setInput(text.reader())
    var entries = 0L
    while (xml.next() != XmlPullParser.END_DOCUMENT) {
        if (xml.eventType != XmlPullParser.START_TAG) continue
        supported(xml.depth < 48 && xml.name != "ContentProtection")
        for (i in 0 until xml.attributeCount) {
            val value = xml.getAttributeValue(i)
            supported(xml.getAttributeName(i) != "href")
            if (xml.name == "SegmentTemplate" && value.contains('%')) {
                for (width in Regex("%0?([0-9]+)[dDxX]").findAll(value))
                    supported(width.groupValues[1].toIntOrNull() in 1..24)
            }
        }
        if (xml.name == "S") {
            val r = xml.getAttributeValue(null, "r")?.toLong() ?: 0
            supported(r in 0..16383)
            entries += r + 1
            supported(entries <= 16384)
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun dashTracks(base: URI, text: String, quality: String): List<Broadcast> {
    validateDash(text)
    val manifest = DashManifestParser().parse(base.toString().toUri(), text.byteInputStream())
    supported(manifest.periodCount == 1)
    val period = manifest.getPeriod(0)
    val duration = manifest.getPeriodDurationUs(0)
    val now = System.currentTimeMillis() * 1000
    val sets = period.adaptationSets
    val video = sets.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { it.representations }
        .filter { it.format.containerMimeType == "video/mp4" && it.format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0 }
    val selected = mutableListOf(choose(video, quality) { it.format })
    sets.filter { it.type == C.TRACK_TYPE_AUDIO }.take(8).forEach { set ->
        selected.add(choose(set.representations.filter { it.format.containerMimeType == "audio/mp4" }, quality) { it.format })
    }
    return selected.mapIndexed { id, rep ->
        supported(rep.format.drmInitData == null)
        val index = rep.index ?: failCapture(RecordingStatus.UNSUPPORTED)
        fun resolve(range: RangedUri): String {
            supported(range.start == 0L && range.length == -1L)
            return reference(base, range.resolveUriString(rep.baseUrls.first().url))
        }
        val init = resolve(rep.initializationUri ?: failCapture(RecordingStatus.UNSUPPORTED))
        val first = index.getFirstAvailableSegmentNum(duration, now)
        val count = index.getAvailableSegmentCount(duration, now)
        supported(first >= 0 && count > 0 && first <= Long.MAX_VALUE - count)
        val last = first + count
        supported(manifest.dynamic || count <= 4096)
        // Avoid expanding hours of DVR history and large template URLs on each poll.
        val parts = (maxOf(first, last - (if (manifest.dynamic) 120 else 4096)) until last).map { n ->
            val seconds = index.getDurationUs(n, duration) / 1e6
            supported(seconds > 0.0 && seconds <= 30)
            val time = index.getTimeUs(n)
            supported(time in -30000000L..(Long.MAX_VALUE - 30000001L))
            Part(n, seconds, resolve(index.getSegmentUrl(n)), time)
        }
        Broadcast(parts, !manifest.dynamic, init, CaptureTrack("m4s",
            if (id == 0) "VIDEO" else "AUDIO", language(rep.format.language)))
    }
}
