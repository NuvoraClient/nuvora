package dev.nuvora.player

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.UUID
import org.json.JSONObject

internal class PortalUnavailable : IOException()
internal val portalReference = Regex("nuvora-portal:([a-f0-9]{32}):([0-9]{1,18})")
private val numeric = Regex("[0-9]{1,18}")
private val device = Regex("([A-F0-9]{2}:){5}[A-F0-9]{2}")
private val bearer = Regex("[A-Za-z0-9._~+/-]{1,2048}={0,2}")
private val attributes = setOf("id", "status", "mac", "token", "name", "title", "cmd", "error",
    "tv_genre_id", "xmltv_id", "locked", "censored",
    "blocked", "expired", "not_subscribed", "end_date")

internal fun portalEndpoint(value: String): String {
    val endpoint = playlistUrl(value)
    val uri = URI(endpoint)
    require(uri.rawPath.split('/').none { it == "." || it == ".." })
    require(uri.rawQuery == null && uri.normalize() == uri && uri.rawPath.matches(
        Regex("""/(?:[A-Za-z0-9._~-]+/)*(?:portal\.php|server/load\.php)""")))
    return endpoint
}

private fun JsonReader.recordFields(): Map<String, String> {
    val row = mutableMapOf<String, String>()
    beginObject()
    while (hasNext()) {
        val key = nextName()
        if (key == "logo") {
            if (peek() == JsonToken.STRING) logoLink(nextString())?.let { row[key] = it } else skipValue()
            continue
        }
        if (key !in attributes || peek() == JsonToken.NULL) {
            skipValue()
            continue
        }
        if (key in row) throw InvalidPlaylist()
        row[key] = when (peek()) {
            JsonToken.BOOLEAN -> if (nextBoolean()) "1" else "0"
            JsonToken.STRING, JsonToken.NUMBER -> nextString().also {
                if (it.length > 8192) throw InvalidPlaylist()
            }
            else -> throw InvalidPlaylist()
        }
    }
    endObject()
    return row
}

private fun JsonReader.rows(check: () -> Unit): Sequence<Map<String, String>> = sequence {
    beginArray()
    while (hasNext()) {
        check()
        yield(recordFields())
    }
    endArray()
}

// Consume each response inside its connection. Catalogs may wrap the array in js.data.
private fun JsonReader.payload(check: () -> Unit): Sequence<Map<String, String>> = sequence {
    var found = false
    beginObject()
    while (hasNext()) {
        if (nextName() != "js") {
            skipValue()
            continue
        }
        if (found) throw InvalidPlaylist()
        if (peek() == JsonToken.BEGIN_ARRAY) {
            yieldAll(rows(check))
            found = true
        } else {
            beginObject()
            var total: Int? = null
            var received = 0
            while (hasNext()) {
                when (nextName()) {
                    "data" -> {
                        if (found) throw InvalidPlaylist()
                        for (row in rows(check)) {
                            received++
                            yield(row)
                        }
                        found = true
                    }
                    "total_items" -> total = nextInt()
                    "error" -> if (peek() == JsonToken.NULL) nextNull()
                        else if (nextString() !in listOf("", "0")) throw ProviderDenied()
                    else -> skipValue()
                }
            }
            endObject()
            if (total != null && received != total) throw InvalidPlaylist()
        }
    }
    endObject()
    if (!found || peek() != JsonToken.END_DOCUMENT) throw InvalidPlaylist()
}

private fun Map<String, String>.restricted() =
    listOf("locked", "censored", "blocked", "expired", "not_subscribed").any {
        this[it]?.let { value -> value != "0" && value != "false" } == true
    }

// Only the registered device identifier supplied by the viewer is used. No simulated
// hardware identity, alternate endpoints, login attempts or stored session tokens.
internal class Portal(address: String, mac: String,
                      private val scope: String = UUID.randomUUID().toString().replace("-", "")) : CatalogAccount {
    private val endpoint = portalEndpoint(address)
    private val registration = mac.trim().uppercase()
    private var token: String? = null

    init {
        require(device.matches(registration) && registration != "00:00:00:00:00:00" &&
            (registration.take(2).toInt(16) and 1) == 0)
        require(scope.matches(Regex("[a-f0-9]{32}")))
    }

    private fun <T> request(action: String, read: (JsonReader) -> T): T {
        val path = "$endpoint?$action&JsHttpRequest=1-xml"
        return providerRequest(path, {
            setRequestProperty("User-Agent", "Nuvora Android/0.1")
            setRequestProperty("Cookie", "mac=$registration")
            token?.let { setRequestProperty("Authorization", "Bearer $it") }
        }) { input -> JsonReader(input.reader(Charsets.UTF_8)).use(read) }
    }

    private fun single(action: String) = request(action) { json ->
        var result: Map<String, String>? = null
        json.beginObject()
        while (json.hasNext()) {
            if (json.nextName() != "js") json.skipValue()
            else {
                if (result != null || json.peek() != JsonToken.BEGIN_OBJECT) throw ProviderDenied()
                result = json.recordFields()
            }
        }
        json.endObject()
        if (json.peek() != JsonToken.END_DOCUMENT || result?.get("error") !in listOf(null, "", "0"))
            throw ProviderDenied()
        result ?: throw ProviderDenied()
    }

    override fun test() {
        token = null
        token = single("type=stb&action=handshake")["token"]?.takeIf(bearer::matches) ?: throw ProviderDenied()
        try {
            verifyProfile(single("type=stb&action=get_profile"))
        } catch (e: Exception) {
            token = null
            throw e
        }
    }

    private fun verifyProfile(profile: Map<String, String>) {
        val end = profile["end_date"]?.toLongOrNull() ?: 0
        if (end in 1..System.currentTimeMillis() / 1000 || profile["expired"] == "1") throw ProviderExpired()
        if (profile["status"] != "0" || profile["mac"]?.uppercase() != registration ||
            (profile["id"]?.toLongOrNull() ?: 0) <= 0 || profile.restricted()) throw ProviderDenied()
    }

    override fun browse(parent: Choice, page: Int, check: () -> Unit): Choices {
        require(token != null && parent.kind == Catalog.LIVE && parent.id.isEmpty())
        return request("type=itv&action=get_genres") { json ->
            json.payload(check).mapNotNull { item ->
                val id = item["id"]?.takeIf(numeric::matches) ?: return@mapNotNull null
                val name = label(item["title"].orEmpty())
                if (item.restricted() || name.isEmpty()) null else Choice(Catalog.LIVE, name, id)
            }.page(page)
        }
    }

    private fun <T> channels(category: Choice, check: () -> Unit,
                             use: (Sequence<Map<String, String>>) -> T): T {
        require(token != null && category.kind == Catalog.LIVE && (numeric.matches(category.id) || category.id=="all"))
        return request("type=itv&action=get_all_channels") { json ->
            use(json.payload(check).filter { row ->
                (category.id=="all" || row["tv_genre_id"] == category.id) && !row.restricted()
            })
        }
    }

    override fun <T> playlist(choice: Choice, check: () -> Unit, consume: (InputStream) -> T): T {
        val groups = if (choice.id=="all") request("type=itv&action=get_genres") { json ->
            json.payload(check).filterNot { it.restricted() }.take(10001).associate {
                it.getValue("id") to label(it.getValue("title"))
            }.also { require(it.size<=10000) }
        } else mapOf(choice.id to choice.name)
        val positions = groups.keys.withIndex().associate { it.value to it.index }
        return channels(choice, check) { rows ->
            val entries = rows.mapNotNull { row ->
                val key = row["tv_genre_id"]?.takeIf(numeric::matches) ?: return@mapNotNull null
                val category = groups[key]?.replace('"','\'') ?: return@mapNotNull null
                val id = row["id"]?.takeIf(numeric::matches) ?: throw InvalidPlaylist()
                val name = label(row["name"].orEmpty())
                if (name.isEmpty() || row["cmd"].isNullOrBlank() || row.getValue("cmd").length > 2048)
                    throw InvalidPlaylist()
                val guide = label(row["xmltv_id"].orEmpty()).replace('"', '\'').ifBlank { id }
                val meta = "#EXTINF:-1 nuvora-category=\"$key\" nuvora-order=\"${positions.getValue(key)}\" tvg-id=\"$guide\" group-title=\"$category\"${logoTag(row["logo"])},$name"
                "$meta\nnuvora-portal:$scope:$id\n".toByteArray()
            }
            consume(PlaylistStream(entries.iterator()))
        }

    }

    fun resolve(reference: String, category: Choice): String {
        val ref = portalReference.matchEntire(reference) ?: throw PortalUnavailable()
        if (ref.groupValues[1] != scope) throw PortalUnavailable()
        test()
        // Only a command returned by this portal for the selected channel can be
        // exchanged. Never run commands, forward credentials, or cache signed URLs.
        val command = channels(category, {}) { rows ->
            rows.firstOrNull { it["id"] == ref.groupValues[2] }?.get("cmd")
        }?.takeIf { it.isNotBlank() && it.length <= 2048 } ?: throw PortalUnavailable()
        val result = single("type=itv&action=create_link&cmd=" + encoded(command))
        if (result.restricted()) throw ProviderDenied()
        val link = result["cmd"]?.removePrefix("ffmpeg ")?.trim() ?: throw PortalUnavailable()
        val stream = playlistUrl(link)
        if (!stream.startsWith("https://", true) && providerOrigin(stream) != providerOrigin(endpoint))
            throw PortalUnavailable()
        return stream
    }

    override fun serialized(choice: Choice): String = JSONObject()
        .put("endpoint", endpoint).put("mac", registration).put("scope", scope)
        .put("category", choice.id).put("name", choice.name).toString()

    companion object {
        fun restore(data: String, fresh: Boolean = false): Pair<Portal, Choice> {
            val obj = JSONObject(data)
            val endpoint = obj.getString("endpoint")
            val mac = obj.getString("mac")
            val portal = if (fresh) Portal(endpoint, mac) else Portal(endpoint, mac, obj.getString("scope"))
            return portal to Choice(Catalog.LIVE, obj.getString("name"), obj.getString("category"))
        }
    }
}
