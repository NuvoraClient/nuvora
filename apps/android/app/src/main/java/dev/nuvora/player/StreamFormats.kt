package dev.nuvora.player

import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import java.net.URI
import org.json.JSONObject

internal enum class Delivery(val extension: String, val label: String) {
    TS("ts", "MPEG-TS"), HLS("m3u8", "HLS"), DASH("mpd", "MPEG-DASH");

    companion object {
        fun from(url: String): Delivery? {
            val path = runCatching { URI(url).path }.getOrNull() ?: return null
            return entries.firstOrNull { path.endsWith("." + it.extension, true) }
        }
    }
}

// A descriptor lives inside the existing encrypted address. Plain entries retain their original identity.
internal class StreamConfig(val dash: Boolean, val alternatives: Map<Delivery, String>) {
    fun encode(url: String): String {
        val json = JSONObject().put("url", url).put("dash", dash)
        for ((type, link) in alternatives) json.put(type.extension, link)
        return json.toString()
    }

    companion object {
        fun read(url: String, json: JSONObject): StreamConfig {
            val grant = lanGrant(url)
            val main = if (grant != null) URI(url) else https(url)
            val variants = buildMap {
                for (type in Delivery.entries) if (json.has(type.extension)) {
                    val link = json.getString(type.extension)
                    val other = if (grant != null) URI(connectPlayback(grant, link)).also { require(it.scheme == main.scheme) } else https(link)
                    require(link.length <= 8192 && main.host.equals(other.host, true) &&
                        (main.port.takeIf { it > 0 } ?: 443) == (other.port.takeIf { it > 0 } ?: 443))
                    put(type, other.toASCIIString())
                }
            }
            return StreamConfig(json.optBoolean("dash"), variants)
        }

        fun playlist(url: String, tags: Map<String, String>): StreamConfig? {
            val dash = tags["manifest_type"].equals("mpd", true) || tags["manifest_type"].equals("dash", true) ||
                tags["mimetype"].equals("application/dash+xml", true)
            if (!dash && "nuvora-ts" !in tags && "nuvora-m3u8" !in tags && "nuvora-mpd" !in tags) return null
            val json = JSONObject().put("dash", dash)
            for (type in Delivery.entries) tags["nuvora-" + type.extension]?.let { json.put(type.extension, it) }
            return read(url, json)
        }
    }
}

internal class StreamFormats(val original: String, config: StreamConfig?) {
    val primary = if (config?.dash == true) Delivery.DASH else Delivery.from(original)
    val choices = linkedMapOf<Delivery, String>().apply {
        if (primary != null) put(primary, original)
        config?.alternatives?.forEach { (type, url) -> putIfAbsent(type, url) }
    }
    var preferred: Delivery? = null
    var autoTs = false
    val selected get() = preferred?.takeIf { it in choices } ?:
        if (autoTs && Delivery.TS in choices) Delivery.TS else primary

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun item(type: Delivery? = selected): MediaItem {
        val builder = MediaItem.Builder().setUri(choices[type] ?: original)
        when (type) {
            Delivery.HLS -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            Delivery.DASH -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
            else -> Unit
        }
        return builder.build()
    }
}
