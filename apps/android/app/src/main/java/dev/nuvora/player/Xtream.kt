package dev.nuvora.player

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import org.json.JSONObject

enum class Catalog { LIVE, MOVIES, SERIES, SHOW, SEASON, RADIO }
data class Choice(val kind: Catalog, val name: String, val id: String = "", val season: Int = -1) {
    val importable get() = id.isNotEmpty() && kind in listOf(Catalog.LIVE, Catalog.RADIO, Catalog.MOVIES, Catalog.SEASON)
}
data class Choices(val rows: List<Choice>, val more: Boolean = false)
internal class ProviderDenied : IOException()
internal class ProviderExpired : IOException()

private val number = Regex("[0-9]{1,18}")
private val extension = Regex("[a-zA-Z0-9]{1,8}")
private val controls = Regex("""[\p{Cc}\u2028\u2029]""")
internal fun encoded(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
internal fun label(value: String) = value.replace(controls, " ").trim().take(200)

private inline fun JsonReader.fields(field: (String) -> Unit) {
    beginObject()
    while (hasNext()) field(nextName())
    endObject()
}

// Retain only the fields needed for one row. Never accept a provider-supplied
// redirect, playback address, server_info origin or arbitrary query parameter.
private fun JsonReader.record(stationsOnly: Boolean = false): Map<String, String> {
    val result = mutableMapOf<String, String>()
    fields { name ->
        when {
            stationsOnly && name !in stationKeys -> skipValue()
            name == "info" && peek() == JsonToken.BEGIN_OBJECT -> fields { nested ->
                if (nested == "duration_secs" && peek() in listOf(JsonToken.STRING, JsonToken.NUMBER))
                    result[nested] = nextString()
                else skipValue()
            }
            name == "stream_icon" && peek() == JsonToken.STRING ->
                logoLink(nextString())?.let { result[name] = it }
            (name == "tv_archive" || name == "radio" || name == "is_radio") && peek() == JsonToken.BOOLEAN ->
                result[name] = if (nextBoolean()) "1" else "0"
            name in keys && (peek() == JsonToken.STRING || peek() == JsonToken.NUMBER) ->
                result[name] = nextString().take(512)
            else -> skipValue()
        }
    }
    return result
}

private val stationKeys = setOf("category_id", "stream_id", "stream_type", "radio", "is_radio")
private val keys = stationKeys + setOf("category_name", "series_id", "name", "id",
    "episode_num", "title", "container_extension", "duration_secs", "epg_channel_id",
    "tv_archive", "tv_archive_duration")

private fun String?.enabled() = this == "1" || equals("true", ignoreCase = true)

private fun Map<String, String>.isStation(): Boolean {
    val type = get("stream_type")
    return type.equals("radio_streams", true) || type.equals("radio", true) ||
        get("radio").enabled() || get("is_radio").enabled()
}

private fun JsonReader.records(check: () -> Unit, stationsOnly: Boolean = false): Sequence<Map<String, String>> = sequence {
    beginArray()
    while (hasNext()) {
        check()
        if (peek() != JsonToken.BEGIN_OBJECT) throw InvalidPlaylist()
        yield(record(stationsOnly))
    }
    endArray()
}

// Live categories do not identify their content. Scan only on demand and keep
// category identifiers, never the station records or provider URLs.
internal fun radioCategories(json: JsonReader, check: () -> Unit): Set<String> {
    val ids = mutableSetOf<String>()
    for (row in json.records(check, stationsOnly = true)) {
        if (!row.isStation()) continue
        val category = row["category_id"] ?: continue
        if (number.matches(category) && number.matches(row["stream_id"].orEmpty())) ids.add(category)
        if (ids.size > 10_000) throw PlaylistTooLarge()
    }
    if (json.peek() != JsonToken.END_DOCUMENT) throw InvalidPlaylist()
    return ids
}

// Yield each nonempty season with the reader positioned at its first episode.
// On resumption, skip unselected records without allocating maps for their fields.
private fun JsonReader.seasons(check: () -> Unit) = sequence {
    beginObject()
    while (hasNext()) {
        check()
        if (nextName() != "episodes") {
            skipValue()
            continue
        }
        val indexed = peek() == JsonToken.BEGIN_ARRAY
        if (indexed) beginArray() else beginObject()
        var index = 0
        while (hasNext()) {
            val season = if (indexed) index++ else nextName().toIntOrNull()
            if (season == null || season !in 0..9999 || peek() != JsonToken.BEGIN_ARRAY) {
                skipValue()
                continue
            }
            beginArray()
            if (hasNext()) yield(season)
            while (hasNext()) {
                check()
                if (peek() != JsonToken.BEGIN_OBJECT) throw InvalidPlaylist()
                skipValue()
            }
            endArray()
        }
        if (indexed) endArray() else endObject()
    }
    endObject()
}

private const val PAGE_SIZE = 50
internal fun Sequence<Choice>.page(page: Int): Choices {
    val rows = drop(page * PAGE_SIZE).take(PAGE_SIZE + 1).toList()
    return Choices(rows.take(PAGE_SIZE), rows.size > PAGE_SIZE)
}

// Emit directly to the existing incremental importers. A parse failure, including
// one after many valid rows, propagates before either importer can publish.
internal class PlaylistStream(private val entries: Iterator<ByteArray>) : InputStream() {
    private var line = ByteArray(0)
    private var offset = 0
    override fun read(): Int {
        val byte = ByteArray(1)
        return if (read(byte) == -1) -1 else byte[0].toInt() and 255
    }
    override fun read(target: ByteArray, start: Int, length: Int): Int {
        var count = 0
        while (count < length) {
            if (offset == line.size) {
                if (!entries.hasNext()) return if (count == 0) -1 else count
                line = entries.next()
                offset = 0
            }
            val n = minOf(length - count, line.size - offset)
            line.copyInto(target, start + count, offset, offset + n)
            count += n
            offset += n
        }
        return count
    }
}

internal interface CatalogAccount {
    fun test()
    fun browse(parent: Choice, page: Int, check: () -> Unit): Choices
    fun <T> playlist(choice: Choice, check: () -> Unit, consume: (InputStream) -> T): T
    fun serialized(choice: Choice): String
}

// This class intentionally has no generated toString or saved UI representation.
internal class Xtream(address: String, private val username: String, private val password: String) : CatalogAccount {
    private val origin = serverOrigin(address)
    private val user = encoded(username)
    private val secret = encoded(password)
    private var connections: Int? = null
    private var liveFormat = "ts"
    private var zone: String? = "UTC"
    private var radioIds: Set<String>? = null

    init {
        require(listOf(username, password).all {
            it.isNotBlank() && it.length <= 256 && it !in listOf(".", "..") && !controls.containsMatchIn(it)
        })
    }

    private fun <T> request(action: String, read: (JsonReader) -> T): T {
        val endpoint = "$origin/player_api.php?username=$user&password=$secret$action"
        return downloadPlaylist(endpoint) { input ->
            JsonReader(input.reader(Charsets.UTF_8)).use(read)
        }
    }

    override fun test() {
        request("") { json ->
            var auth = false
            var status = ""
            var expiry = 0L
            radioIds = null
            connections = null
            zone = "UTC"
            val formats = mutableSetOf<String>()
            json.fields { key ->
                if (key == "server_info" && json.peek() == JsonToken.BEGIN_OBJECT) json.fields { field ->
                    if (field == "timezone" && json.peek() == JsonToken.STRING) zone = archiveZone(json.nextString())
                    else json.skipValue()
                }
                else if (key != "user_info" || json.peek() != JsonToken.BEGIN_OBJECT) json.skipValue()
                else json.fields { field ->
                    when {
                        json.peek() == JsonToken.NULL -> json.nextNull()
                        field == "auth" -> auth = if (json.peek() == JsonToken.BOOLEAN) json.nextBoolean()
                            else json.nextString() == "1"
                        field == "status" -> status = json.nextString()
                        field == "max_connections" && json.peek() in listOf(JsonToken.STRING, JsonToken.NUMBER) ->
                            connections = json.nextString().toIntOrNull()?.takeIf { it in 1..999999 }
                        field == "exp_date" -> expiry = json.nextString().toLongOrNull() ?: 0L
                        field == "allowed_output_formats" && json.peek() == JsonToken.BEGIN_ARRAY -> {
                            json.beginArray()
                            while (json.hasNext()) {
                                val format = json.nextString()
                                if (format == "ts" || format == "m3u8") formats.add(format)
                            }
                            json.endArray()
                        }
                        else -> json.skipValue()
                    }
                }
            }
            if (status.equals("Expired", true) || expiry in 1..System.currentTimeMillis() / 1000)
                throw ProviderExpired()
            if (!auth || (status.isNotBlank() && !status.equals("Active", true))) throw ProviderDenied()
            liveFormat = if ("m3u8" in formats) "m3u8" else "ts"
        }
    }

    override fun browse(parent: Choice, page: Int, check: () -> Unit): Choices {
        require(parent.id.isEmpty() || number.matches(parent.id))
        val action = when (parent.kind) {
            Catalog.LIVE, Catalog.RADIO -> "get_live_categories"
            Catalog.MOVIES -> "get_vod_categories"
            Catalog.SERIES -> if (parent.id.isEmpty()) "get_series_categories"
                else "get_series&category_id=" + parent.id
            Catalog.SHOW -> "get_series_info&series_id=" + parent.id
            Catalog.SEASON -> error("Choose a series")
        }
        val stations = if (parent.kind == Catalog.RADIO) {
            radioIds ?: request("&action=get_live_streams") { radioCategories(it, check) }.also {
                check()
                radioIds = it
            }
        } else null
        if (stations?.isEmpty() == true) return Choices(emptyList())
        check()
        return request("&action=$action") { json ->
            if (parent.kind == Catalog.SHOW) {
                val seasons = json.seasons(check).toSortedSet()
                seasons.asSequence().map { Choice(Catalog.SEASON, parent.name, parent.id, it) }.page(page)
            } else {
                val show = parent.id.isNotEmpty()
                json.records(check).mapNotNull { item ->
                    if (show && item["category_id"]?.let { it != parent.id } == true) return@mapNotNull null
                    val id = item[if (show) "series_id" else "category_id"] ?: return@mapNotNull null
                    if (stations != null && id !in stations) return@mapNotNull null
                    val title = label(item[if (show) "name" else "category_name"].orEmpty())
                    if (!number.matches(id) || title.isBlank()) null
                    else Choice(if (show) Catalog.SHOW else parent.kind, title, id)
                }.page(page)
            }
        }
    }

    override fun <T> playlist(choice: Choice, check: () -> Unit, consume: (InputStream) -> T): T {
        require(choice.importable && number.matches(choice.id))
        val radioOnly = choice.kind == Catalog.RADIO
        val live = choice.kind == Catalog.LIVE || radioOnly
        val series = choice.kind == Catalog.SEASON
        // Keep different subscriptions on a shared provider origin independent.
        val seriesId = if (series) java.security.MessageDigest.getInstance("SHA-256")
            .digest("$user/${choice.id}".toByteArray()).joinToString("") { "%02x".format(it) } else ""
        val path = if (live) "live" else if (series) "series" else "movie"
        val action = when {
            live -> "get_live_streams&category_id="
            series -> "get_series_info&series_id="
            else -> "get_vod_streams&category_id="
        }
        return request("&action=$action" + choice.id) { json ->
            val rows = if (series) sequence {
                for (season in json.seasons(check)) {
                    if (season != choice.season) continue
                    while (json.hasNext()) {
                        check()
                        if (json.peek() != JsonToken.BEGIN_OBJECT) throw InvalidPlaylist()
                        yield(json.record())
                    }
                }
            } else json.records(check).filter { it["category_id"]?.let { id -> id == choice.id } != false }
            val entries = sequence {
                for (item in rows) {
                    val radio = live && item.isStation()
                    if (radioOnly && !radio) continue
                    val id = item[if (series) "id" else "stream_id"] ?: throw InvalidPlaylist()
                    val ext = if (live) liveFormat else item["container_extension"].orEmpty()
                    if (!number.matches(id) || !extension.matches(ext)) throw InvalidPlaylist()
                    val episode = item["episode_num"]?.toIntOrNull()?.takeIf { it in 0..99999 }
                    val name = if (series) {
                        val code = "S" + choice.season.toString().padStart(2, '0') +
                            (episode?.let { "E" + it.toString().padStart(2, '0') } ?: "")
                        choice.name + " " + code + " " + label(item["title"].orEmpty())
                    } else label(item["name"].orEmpty()).ifBlank { "$path $id" }
                    val group = label(choice.name).replace('"', '\'')
                    val duration = item["duration_secs"]?.toIntOrNull()?.takeIf { !live && it in 1..31536000 } ?: -1
                    val provider = if (live && !radio) label(item["epg_channel_id"].orEmpty()).replace('"', '\'').ifEmpty { id } else id
                    val days = item["tv_archive_duration"]?.toIntOrNull()
                    val archive = if (live && !radio && item["tv_archive"] == "1" && days in 1..365 && zone != null)
                        " catchup=\"xc\" catchup-days=\"$days\" nuvora-zone=\"$zone\"" else ""
                    val tags = when {
                        radio -> " radio=\"true\""
                        live -> logoTag(item["stream_icon"]) + archive
                        series && episode != null -> " series-id=\"$seriesId\" season=\"${choice.season}\" episode=\"$episode\""
                        else -> ""
                    }
                    val limit = connections?.let { " nuvora-connections=\"$it\"" }.orEmpty()
                    val meta = "#EXTINF:$duration tvg-id=\"$provider\" group-title=\"$group\"$limit$tags,$name"
                    yield("$meta\n$origin/$path/$user/$secret/$id.$ext\n".toByteArray())
                }
                if (json.peek() != JsonToken.END_DOCUMENT) throw InvalidPlaylist()
            }
            consume(PlaylistStream(entries.iterator()))
        }
    }

    override fun serialized(choice: Choice): String = JSONObject()
        .put("origin", origin).put("user", username).put("password", password)
        .put("kind", choice.kind.name).put("id", choice.id).put("name", choice.name)
        .put("season", choice.season).toString()

    companion object {
        fun restore(data: String): Pair<Xtream, Choice> {
            val obj = JSONObject(data)
            return Xtream(obj.getString("origin"), obj.getString("user"), obj.getString("password")) to
                Choice(Catalog.valueOf(obj.getString("kind")), obj.getString("name"), obj.getString("id"),
                    obj.getInt("season"))
        }
    }
}
