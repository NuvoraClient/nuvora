package dev.nuvora.player

import android.net.Uri
import java.net.URI
import org.json.JSONObject

private val forbidden = Regex("[\\p{Cc}\\p{Cf}]")
private fun label(value: Any?, max: Int = 256) = (value as String).trim().also {
    require(it.length in 1..max && !forbidden.containsMatchIn(it))
}
private fun JSONObject.field(key: String) = label(get(key))
private fun JSONObject.optional(key: String, max: Int = 256) =
    (opt(key) as? String)?.trim()?.take(max)?.replace(forbidden, " ")?.takeIf { it.isNotBlank() }
private fun JSONObject.entries(key: String, max: Int, optional: Boolean = false): List<Any> {
    if (optional && !has(key)) return emptyList()
    val array = getJSONArray(key)
    require(array.length() <= max)
    return List(array.length()) { array.get(it) }
}

private fun JSONObject.labels(key: String) = entries(key, 128).map { label(it) }
private fun JSONObject.prefixes() = if (has("idPrefixes")) labels("idPrefixes") else null
private fun segment(value: String): String {
    require(value !in listOf(".", "..") && value.none { it in "/\\%" })
    return Uri.encode(value)
}

internal class AddonResource(val name: String, val types: List<String>, val prefixes: List<String>?)
internal class AddonExtra(row: JSONObject) {
    val name = row.field("name")
    val required = if (row.has("isRequired")) row.get("isRequired") as Boolean else false
    val options = row.entries("options", 500, true).map { label(it) }
}
internal class AddonCatalog(row: JSONObject) {
    val id = row.field("id")
    val name = row.optional("name") ?: id
    val type = row.field("type")
    val extra = row.entries("extra", 32, true).map { AddonExtra(it as JSONObject) }
    val pages = extra.any { it.name == "skip" }
    init {
        segment(id)
        segment(type)
        require(extra.distinctBy { it.name }.size == extra.size)
    }

    fun parameters(filters: Map<String, String>, offset: Int) = buildMap {
        for (field in extra) {
            val value = if (field.name == "skip") {
                if (offset > 0 || field.required) offset.toString() else null
            } else filters[field.name]?.trim()?.ifEmpty { null }
            if (value == null) require(!field.required)
            else {
                require(value.length <= 256 && (field.options.isEmpty() || value in field.options))
                put(field.name, value)
            }
        }
    }
}

internal class Addon(val address: String, val raw: JSONObject) {
    val origin = addonOrigin(address)
    val id = raw.field("id")
    val name = raw.field("name")
    val version = raw.field("version")
    val description = raw.optional("description", 1024)
    val logo = artworkLink(raw.opt("logo") as? String)?.takeIf {
        runCatching { addonOrigin(it) == origin }.getOrDefault(false)
    }
    val author = raw.optional("author") ?: raw.optJSONObject("author")?.optional("name")
    val types = raw.labels("types")
    private val prefixes = raw.prefixes()
    val resources = raw.entries("resources", 128).map {
        if (it is String) AddonResource(label(it), types, prefixes)
        else (it as JSONObject).let { r -> AddonResource(r.field("name"), r.labels("types"), r.prefixes()) }
    }
    val catalogs = raw.entries("catalogs", 500).map { AddonCatalog(it as JSONObject) }.filter { c ->
        // The SDK registers a catalog handler from the catalogs array alone.
        val declared = resources.filter { it.name == "catalog" }
        if (declared.isEmpty()) c.type in types else declared.any { c.type in it.types }
    }
    init {
        require(address == addonAddress(address) && id.matches(Regex("""[\w-]+(?:\.[\w-]+)+""")))
        require(version.length <= 80 && version.matches(Regex("""\d+\.\d+\.\d+(?:[-+][\w.+-]+)?""")))
        require(types.isNotEmpty() && resources.all { it.types.isNotEmpty() })
        require(catalogs.isNotEmpty() || resources.any { it.name in listOf("stream", "meta", "subtitles") })
        require(catalogs.distinctBy { it.type to it.id }.size == catalogs.size)
        if (raw.optJSONObject("behaviorHints")?.optBoolean("configurationRequired") == true)
            throw AddonFailure(R.string.addon_configure)
    }

    fun supports(key: String, type: String, video: String) = resources.any { r ->
        key == r.name && type in r.types && r.prefixes?.any { video.startsWith(it) } != false
    }

    fun url(key: String, type: String, item: String, args: Map<String, String> = emptyMap()): String {
        val base = address.removeSuffix("manifest.json")
        val extra = if (args.isEmpty()) "" else args.entries.joinToString("&", "/") {
            Uri.encode(it.key) + "=" + Uri.encode(it.value)
        }
        return "$base$key/${segment(type)}/${segment(item)}$extra.json"
    }
}

internal class AddonItem(val id: String, val type: String, val name: String,
    val description: String?, val year: String?, val videos: List<AddonVideo>)
internal class AddonVideo(val id: String, val name: String, val inline: List<AddonLink> = emptyList())
internal class AddonLink(val source: Addon, val url: String, val name: String, val captions: List<AddonLink>,
                         val detail: String? = null) {
    val origin = addonOrigin(url)
}
internal class AddonPage(val rows: List<AddonItem>, val count: Int)

private fun <T> List<Any>.valid(transform: (JSONObject) -> T): List<T> = mapNotNull {
    try { transform(it as JSONObject) } catch (_: Exception) { null }
}

private fun JSONObject.links(source: Addon, captions: Boolean): List<AddonLink> {
    val key = if (captions) "subtitles" else "streams"
    return entries(key, 500, true).valid { link ->
        val url = link.get("url") as String
        val origin = addonOrigin(url)
        require(origin == source.origin || origin.startsWith("https://"))
        require(URI(url).rawAuthority == URI(origin).rawAuthority)
        val name = if (captions) {
            link.field("id")
            val lang = link.field("lang")
            link.optional("label") ?: lang
        } else {
            require(link.optJSONObject("behaviorHints")?.has("proxyHeaders") != true)
            link.optional("name") ?: link.optional("title") ?: link.optional("description") ?: source.name
        }
        val description = if (captions) null else listOfNotNull(link.optional("title",4096),
            link.optional("description",4096), link.optJSONObject("behaviorHints")?.optional("filename"))
            .filter { it != name && !it.contains("://") && !it.contains("?") }
            .distinct().joinToString("\n").take(4096).ifBlank { null }
        AddonLink(source, url, name, if (captions) emptyList() else
            runCatching { link.links(source, true).take(32) }.getOrDefault(emptyList()), description)
    }.distinctBy { it.url }.take(100)
}

private fun JSONObject.item(source: Addon, type: String, details: Boolean): AddonItem {
    require(field("type") == type)
    val id = field("id")
    segment(id)
    val title = field("name")
    val videos = if (!details || type == "tv") emptyList() else entries("videos", 5000, true).valid { row ->
        val key = row.field("id")
        segment(key)
        val season = row.optInt("season", -1)
        val episode = row.optInt("episode", -1)
        val prefix = if (season >= 0 && episode >= 0) "S$season E$episode · " else ""
        AddonVideo(key, prefix + (row.optional("title") ?: row.optional("name") ?: title), row.links(source, false))
    }.distinctBy { it.id }
    return AddonItem(id, type, title, optional("description", 2048), optional("releaseInfo"), videos)
}

internal suspend fun AddonTransport.catalog(source: Addon, catalog: AddonCatalog,
    filters: Map<String, String>, skip: Int): AddonPage {
    require(catalog in source.catalogs && skip >= 0)
    val rows = json(source.url("catalog", catalog.type, catalog.id, catalog.parameters(filters, skip)))
        .entries("metas", 10000)
    val items = rows.valid { it.item(source, catalog.type, false) }.distinctBy { it.id }
    require(rows.isEmpty() || items.isNotEmpty())
    return AddonPage(items, rows.size)
}

internal suspend fun AddonTransport.details(source: Addon, item: AddonItem): AddonItem {
    val meta = json(source.url("meta", item.type, item.id)).getJSONObject("meta")
    return meta.item(source, item.type, true).also { require(it.id == item.id) }
}

internal suspend fun AddonTransport.links(source: Addon, type: String, id: String, key: String): List<AddonLink> {
    val response = json(source.url(key, type, id))
    val captions = key == "subtitles"
    response.getJSONArray(if (captions) "subtitles" else "streams")
    return response.links(source, captions)
}
