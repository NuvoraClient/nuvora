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
            (name == "stream_icon" || name == "cover" || name == "movie_image") && peek() == JsonToken.STRING ->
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
    "episode_num", "season", "title", "container_extension", "duration_secs", "epg_channel_id",
    "tv_archive", "tv_archive_duration", "year","tmdb","tmdb_id")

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
    var found = false
    while (hasNext()) {
        check()
        if (nextName() != "episodes") {
            skipValue()
            continue
        }
        found = true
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
    if (!found) throw InvalidPlaylist()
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

    private fun <T> request(action: String, tuning: Boolean = false, read: (JsonReader) -> T): T {
        val endpoint = "$origin/player_api.php?username=$user&password=$secret$action"
        return providerRequest(endpoint, {
            if (tuning) {
                connectTimeout = 1500
                readTimeout = 1500
            }
        }) { input ->
            JsonReader(input.reader(Charsets.UTF_8)).use(read)
        }
    }

    override fun test() {
        checkAccount(false)
    }

    fun tracks(library: LocalLibrary, row: Version): TrackLines {
        val link = library.storedAddress(row.ref.toInt()).first
        val type = if (row.episode) "series" else "movie"
        val prefix = "$origin/$type/$user/$secret/"
        if (!link.startsWith(prefix)) return TrackLines()
        val ref = link.removePrefix(prefix).substringBefore('.').takeIf(number::matches) ?: return TrackLines()
        val season = row.extra.optInt("season")
        val action = if (!row.episode) "get_vod_info&vod_id=$ref" else {
            val name = row.title.substringBefore(" S${season}E")
            val show = library.shows(row.extra.optInt("playlist"), name, 0)
                .singleOrNull { it.title == name } ?: return TrackLines()
            if (!number.matches(show.ref)) return TrackLines()
            "get_series_info&series_id=${show.ref}"
        }
        val endpoint = "$origin/player_api.php?username=$user&password=$secret&action=$action"
        return providerRead(endpoint, { connectTimeout = 3500; readTimeout = 4500 }, 8L * MIB) { input ->
            val response = JSONObject(input.bufferedReader().readText())
            val entry = if (!row.episode) response else {
                fun org.json.JSONArray.findEpisode(): JSONObject? {
                    for(i in 0 until length()) optJSONObject(i)?.takeIf { it.optString("id")==ref }?.let { return it }
                    return null
                }
                when(val all=response.opt("episodes")) {
                    is JSONObject -> all.optJSONArray(season.toString())?.findEpisode()
                    is org.json.JSONArray -> all.findEpisode() ?: (0 until minOf(all.length(),1000))
                        .firstNotNullOfOrNull { all.optJSONArray(it)?.findEpisode() }
                    else -> null
                }
            }
            entry?.let(::xtreamTrackLines) ?: TrackLines()
        }
    }

    // Restrict substitution to the exact route generated for this account.
    fun liveBase(address: String): String? {
        val prefix = "$origin/live/$user/$secret/"
        if (!address.startsWith(prefix)) return null
        val path = address.removePrefix(prefix)
        val id = path.substringBefore('.')
        if (!number.matches(id) || Delivery.entries.none { path == "$id." + it.extension }) return null
        return "$prefix$id"
    }

    fun outputFormats() = checkAccount(true)

    private fun checkAccount(tuning: Boolean): Set<Delivery> {
        return request("", tuning) { json ->
            var auth = false
            var status = ""
            var expiry = 0L
            radioIds = null
            connections = null
            zone = "UTC"
            val formats = mutableSetOf<Delivery>()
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
                                if (json.peek() != JsonToken.STRING) { json.skipValue(); continue }
                                when (json.nextString().lowercase()) {
                                    "ts", "mpegts" -> formats.add(Delivery.TS)
                                    "m3u8", "hls" -> formats.add(Delivery.HLS)
                                    "mpd", "dash" -> formats.add(Delivery.DASH)
                                }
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
            liveFormat = when {
                Delivery.HLS in formats -> "m3u8"
                Delivery.TS in formats || formats.isEmpty() -> "ts"
                else -> "mpd"
            }
            formats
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

    val guideUrl get() = "$origin/xmltv.php?username=$user&password=$secret"

    private fun categories(type: String, check: () -> Unit) =
        request("&action=get_${type}_categories") { json ->
            val names = mutableMapOf<String,String>()
            for (record in json.records(check)) {
                val key = record["category_id"] ?: continue
                if (number.matches(key)) names[key] = label(record["category_name"].orEmpty()).replace('"','\'')
                if (names.size > 10000) throw PlaylistTooLarge()
            }
            if (json.peek()!=JsonToken.END_DOCUMENT) throw InvalidPlaylist()
            names
        }

    private fun writeCatalog(output: java.io.OutputStream, parts: Int, check: () -> Unit) {
        for (type in listOf("live","vod","series")) {
            if (type=="live" && parts and 9==0 || type=="vod" && parts and 2==0 || type=="series" && parts and 4==0) continue
            val groups = categories(type,check)
            val positions = groups.keys.withIndex().associate { it.value to it.index }
            val action = if (type=="series") "get_series" else "get_${type}_streams"
            request("&action=$action") { json ->
                for (item in json.records(check)) {
                    val radio = type=="live" && item.isStation()
                    if (type=="live" && !parts.includes(if (radio) "radio" else "live")) continue
                    val key = item["category_id"]?.takeIf(number::matches) ?: "0"
                    val group = groups[key].orEmpty().ifBlank { "Other" }
                    val id = item[if (type=="series") "series_id" else "stream_id"]?.takeIf(number::matches) ?: throw InvalidPlaylist()
                    val tmdb = (item["tmdb_id"] ?: item["tmdb"])?.takeIf(number::matches)
                    val provider = when {
                        type=="live" -> label(item["epg_channel_id"].orEmpty()).replace('"','\'').ifBlank { id }
                        tmdb!=null -> "tmdb:$tmdb"
                        else -> id
                    }
                    val name = label(item["name"].orEmpty()).ifBlank { "$type $id" }
                    val year = item["year"]?.toIntOrNull()?.takeIf { it in 1880..2099 && !name.contains(it.toString()) }
                    val title = if (type!="live" && year!=null) "$name ($year)" else name
                    val tags = buildString {
                        positions[key]?.let { append(" nuvora-order=\"$it\"") }
                        append(logoTag(item["stream_icon"] ?: item["cover"]))
                        if (radio) append(" radio=\"true\"")
                        connections?.let { append(" nuvora-connections=\"$it\"") }
                        val days = item["tv_archive_duration"]?.toIntOrNull()
                        if (type=="live" && !radio && item["tv_archive"]=="1" && days in 1..365 && zone!=null)
                            append(" catchup=\"xc\" catchup-days=\"$days\" nuvora-zone=\"$zone\"")
                    }
                    val path = when (type) {
                        "series" -> "nuvora-show:$id"
                        "live" -> "$origin/live/$user/$secret/$id.$liveFormat"
                        else -> {
                            val ext = item["container_extension"]?.takeIf(extension::matches) ?: throw InvalidPlaylist()
                            "$origin/movie/$user/$secret/$id.$ext"
                        }
                    }
                    output.write("#EXTINF:-1 tvg-id=\"$provider\" nuvora-category=\"$key\" group-title=\"$group\"$tags,$title\n$path\n".toByteArray())
                }
                if (json.peek()!=JsonToken.END_DOCUMENT) throw InvalidPlaylist()
            }
        }
    }

    fun episodes(show: ProviderShow, check: () -> Unit, consume: (InputStream) -> Unit): Boolean {
        require(number.matches(show.ref))
        val series = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$user/${show.ref}".toByteArray()).joinToString("") { "%02x".format(it) }
        return request("&action=get_series_info&series_id=${show.ref}") { json ->
            val entries = sequence {
                for (bucket in json.seasons(check)) while(json.hasNext()) {
                    check()
                    val item = json.record()
                    val season=item["season"]?.toIntOrNull()?.takeIf { it in 0..9999 } ?: bucket
                    val episode = item["episode_num"]?.toIntOrNull()?.takeIf { it in 0..99999 } ?: continue
                    val ext = item["container_extension"]?.takeIf(extension::matches) ?: throw InvalidPlaylist()
                    val id = item["id"]?.takeIf(number::matches) ?: throw InvalidPlaylist()
                    val key = show.code.removePrefix("i:")
                    require(number.matches(key))
                    val title = "${label(show.title)} S${season}E$episode ${label(item["title"].orEmpty())}"
                    val group = label(show.category).replace('"','\'')
                    val external=show.provider?.takeIf { it.matches(Regex("tmdb:[1-9][0-9]{0,8}")) }?.let { "tvg-id=\"$it:$season:$episode\" " }.orEmpty()
                    val meta = "#EXTINF:-1 ${external}nuvora-category=\"$key\" series-id=\"$series\" season=\"$season\" episode=\"$episode\" group-title=\"$group\",$title"
                    yield("$meta\n$origin/series/$user/$secret/$id.$ext\n".toByteArray())
                }
                if (json.peek()!=JsonToken.END_DOCUMENT) throw InvalidPlaylist()
            }
            // A valid empty response has nothing to import. Leave it eligible
            // for a later refresh, just like a managed playlist.
            val rows = entries.iterator()
            if (!rows.hasNext()) return@request false
            consume(PlaylistStream(rows))
            true
        }
    }

    override fun <T> playlist(choice: Choice, check: () -> Unit, consume: (InputStream) -> T): T {
        if (choice.id=="all") return pipeCatalog({ writeCatalog(it,choice.season,check) },consume)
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

// A bounded pipe lets a single atomic upload consume successive provider responses.
// EOF is successful only after the writer finished every catalog.
private fun <T> pipeCatalog(write: (java.io.OutputStream) -> Unit, consume: (InputStream) -> T): T {
    val input = java.io.PipedInputStream(65536)
    val output = java.io.PipedOutputStream(input)
    val failure = java.util.concurrent.atomic.AtomicReference<Exception>()
    val worker = kotlin.concurrent.thread(isDaemon=true,name="Nuvora playlist") {
        try { write(output) } catch(e: Exception) { failure.set(e) }
        finally { output.close() }
    }
    val stream = object : java.io.FilterInputStream(input) {
        private fun checked(n: Int): Int {
            if (n<0) failure.get()?.let { throw it }
            return n
        }
        override fun read() = checked(super.read())
        override fun read(b: ByteArray, off: Int, len: Int) = checked(super.read(b,off,len))
    }
    return try { stream.use(consume) } finally { worker.interrupt() }
}
