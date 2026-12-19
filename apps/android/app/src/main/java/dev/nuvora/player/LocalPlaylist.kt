package dev.nuvora.player

import java.io.InputStream

// Keep provider links out of generated toString() output.
internal class LocalEntry(
    val url: String, val title: String, val group: String, val provider: String,
    val kind: String, val duration: Int?, val logo: String? = null,
    val archiveDays: Int? = null, val archiveZone: String? = null,
    val series: String? = null, val ordinal: Int? = null, val connections: Int? = null, val recordable: Boolean = false, val code: String = "n:$group", val show: String? = null, val groupOrder: Int? = null, val config: StreamConfig? = null
)

internal class InvalidPlaylist : Exception()
internal class PlaylistTooLarge : Exception()

private fun categoryId(value: String) = value.length in 1..18 && value.all { it in '0'..'9' }
private val attributes = Regex("""(?:^|\s)([\w-]+)="([^"]*)"""")
private val seconds = Regex("""\d+(?:\.\d+)?""")
private val seriesId = Regex("[a-zA-Z0-9._-]{1,128}")
private val seasonNumber = Regex("[0-9]{1,4}")
private val connectionCount = Regex("[1-9][0-9]{0,5}")
private val episodeNumber = Regex("[0-9]{1,5}")
private val mediaRoute = Regex("/(series|live|movie)/", RegexOption.IGNORE_CASE)
private val movie = Regex("""\.(mp4|mkv|webm|mov|avi)$""", RegexOption.IGNORE_CASE)
private class Metadata(val title: String, val tags: MutableMap<String, String>, val duration: Double)

private fun metadata(line: String): Metadata? {
    var quoted = false
    for (i in 8 until line.length) {
        if (line[i] == '"') quoted = !quoted
        if (quoted || line[i] != ',') continue
        val head = line.substring(8, i).trim()
        val tags = HashMap<String,String>()
        val matcher = attributes.toPattern().matcher(head)
        while (matcher.find()) tags[matcher.group(1)!!.lowercase()] = matcher.group(2)!!
        val name = line.substring(i + 1).trim().ifEmpty { tags["tvg-name"].orEmpty() }
        val duration = if (head.startsWith('-')) 0.0 else head.takeWhile { !it.isWhitespace() }
            .takeIf(seconds::matches)?.toDoubleOrNull() ?: 0.0
        return Metadata(name, tags, duration)
    }
    return null
}

private fun entry(line: String, info: Metadata?, group: String): LocalEntry? {
    val id = info?.tags?.get("nuvora-category")?.takeIf { categoryId(it) }
    val order = info?.tags?.get("nuvora-order")?.toIntOrNull()?.takeIf { it in 0..9999 }
    if (line.startsWith("nuvora-show:") && info != null && id != null) {
        val ref = line.removePrefix("nuvora-show:").takeIf { categoryId(it) } ?: return null
        return LocalEntry(line, info.title.take(512), info.tags["group-title"].orEmpty().take(256), "", "episode", null,
            logoLink(info.tags["tvg-logo"]), code="i:$id", show=ref, groupOrder=order)
    }
    val uri = try { https(line) } catch (_: Exception) { return null }
    val url = uri.toASCIIString()
    val path = uri.rawPath
    // Later segments may be a provider username or password.
    val route = when {
        path.startsWith("/movie/") -> "movie"
        path.startsWith("/live/") -> "live"
        path.startsWith("/series/") -> "series"
        else -> mediaRoute.find(path)?.groupValues?.get(1)?.lowercase()
    }
    val duration = info?.duration ?: 0.0
    val kind = when {
        info?.tags?.get("radio") == "true" -> "radio"
        route == "series" -> "episode"
        route == "live" -> "live"
        route == "movie" || duration > 0 || movie.containsMatchIn(path) -> "vod"
        else -> "live"
    }
    val runtime = duration.toInt().takeIf { it in 1..31536000 && kind in listOf("vod", "episode") }
    val title = info?.title.orEmpty().ifEmpty { uri.host }
    val category = info?.tags?.get("group-title").orEmpty().ifEmpty { group }
    val provider = info?.tags?.get("tvg-id").orEmpty().trim().ifBlank {
        if(kind=="live") info?.tags?.get("tvg-name").orEmpty().trim() else ""
    }
    if ('\u0000' in title || '\u0000' in category || '\u0000' in provider) return null
    val tags = info?.tags.orEmpty()
    val days = tags["catchup-days"]?.takeIf { it.length in 1..3 && it.all(Char::isDigit) }?.toIntOrNull()
    val zone = if (kind == "live" && tags["catchup"] == "xc" && days in 1..365 && archivePath(uri) != null)
        archiveZone(tags["nuvora-zone"] ?: "UTC") else null
    val season = tags["season"]?.takeIf(seasonNumber::matches)?.toInt()
    val episode = tags["episode"]?.takeIf(episodeNumber::matches)?.toInt()
    val series = tags["series-id"]?.takeIf {
        (kind == "episode" || kind == "vod") && season != null && episode != null && seriesId.matches(it)
    }?.let { uri.host.lowercase() + ":" + (if (uri.port < 0) 443 else uri.port) + "/" + it }
    val ordinal = if (series != null) requireNotNull(season) * 100000 + requireNotNull(episode) else null
    val config = try { StreamConfig.playlist(url, tags) } catch (_: IllegalArgumentException) { return null }
    catch (_: java.net.URISyntaxException) { return null }
    return LocalEntry(url, title.take(512), category.take(256), provider.take(256), if (series != null) "episode" else kind, runtime,
        logoLink(tags["tvg-logo"]), days.takeIf { zone != null }, zone, series, ordinal,
        tags["nuvora-connections"]?.takeIf { it.matches(connectionCount) }?.toInt(),
        kind == "live" && config?.dash != true && path.endsWith(".m3u8") && tags["nuvora-record"] == "true",
        id?.let { "i:$it" } ?: "n:${category.take(256)}", groupOrder=order, config=config)
}

// Bound lines before decoding so even a file without newlines stays bounded.
internal fun parseLocalPlaylist(
    input: InputStream, checkActive: () -> Unit, limit: Int = 512 * 1024 * 1024,
    portal: Boolean = false, accept: (LocalEntry) -> Unit
): ImportSummary {
    var pending: Metadata? = null
    var invalid = false
    var group = ""
    var processed = 0
    var skipped = 0
    fun consume(line: String) {
        if (line.isEmpty()) return
        when {
            line.startsWith("#EXT-X-") -> throw InvalidPlaylist()
            line.startsWith("#EXTINF:") -> {
                if (pending != null || invalid) skipped++
                pending = metadata(line)
                invalid = pending == null
                group = ""
            }
            line.startsWith("#KODIPROP:inputstream.adaptive.manifest_type=", true) ->
                pending?.tags?.set("manifest_type", line.substringAfter('=').trim())
            line.startsWith("#KODIPROP:mimetype=", true) ->
                pending?.tags?.set("mimetype", line.substringAfter('=').trim())
            line.startsWith("#EXTGRP:") -> group = line.substring(8).trim()
            line.startsWith("#") -> Unit
            else -> {
                val item = if (portal) {
                    val info = pending ?: throw InvalidPlaylist()
                    val channel = info.tags["tvg-id"] ?: throw InvalidPlaylist()
                    val category = info.tags["group-title"] ?: throw InvalidPlaylist()
                    if (!portalReference.matches(line) || info.title.isBlank() || category.isBlank() || channel.isBlank())
                        throw InvalidPlaylist()
                    LocalEntry(line, info.title.take(512), category.take(256), channel.take(256), "live", null,
                        logoLink(info.tags["tvg-logo"]), code=info.tags["nuvora-category"]?.let { "i:$it" } ?: "n:$category",
                        groupOrder=info.tags["nuvora-order"]?.toIntOrNull()?.takeIf { it in 0..9999 })
                } else if (invalid) null else entry(line, pending, group)
                pending = null
                group = ""
                invalid = false
                if (item == null) skipped++ else {
                    accept(item)
                    processed++
                }
            }
        }
    }

    val chunk = ByteArray(64 * 1024)
    val line = ByteArray(16 * 1024)
    var length = 0
    var remaining = limit
    fun flush() {
        consume(String(line, 0, length, Charsets.UTF_8).removePrefix("\uFEFF").trim())
        length = 0
    }
    while (true) {
        checkActive()
        val count = input.read(chunk)
        if (count < 0) break
        if (count > remaining) throw PlaylistTooLarge()
        remaining -= count
        for (i in 0 until count) {
            val byte = chunk[i]
            if (byte == 10.toByte()) flush()
            else {
                if (length == line.size) throw InvalidPlaylist()
                line[length++] = byte
            }
        }
    }
    if (length > 0) flush()
    if (pending != null || invalid) skipped++
    if (processed == 0 || (portal && skipped > 0)) throw InvalidPlaylist()
    return ImportSummary(processed, skipped)
}
