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
    val limit = row.optInt("optionsLimit",1).coerceIn(1,500)
    val options = row.entries("options", 500, true).map { label(it) }
}
internal class AddonCatalog(row: JSONObject) {
    val id = row.field("id")
    val name = row.optional("name") ?: id
    val type = row.field("type")
    val extra = row.entries("extra", 32, true).map { AddonExtra(it as JSONObject) }
    val key get()="catalog:$type:$id"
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
                require(value.length <= 256 && (field.options.isEmpty() || value in field.options || value.split(",").let { it.size<=field.limit && field.options.containsAll(it) }))
                put(field.name, value)
            }
        }
    }
}

internal class Addon(val address: String, val raw: JSONObject, val hidden:Set<String> = emptySet(),
    val service:Pair<Int,Int>?=null, val proxy:Connect?=null, val playlist:String?=null) {
    val guide get()="guide" !in hidden && raw.optJSONObject("behaviorHints")?.optBoolean("epgProvider")==true
    val hasPlaylist get()=playlist!=null || raw.optBoolean("playlist")
    fun configured(disabled:Set<String>,m3u:String?=playlist)=Addon(address,raw,disabled,service,proxy,m3u)
    fun enabled(key:String,type:String) = (if(key=="stream") when(type){"tv"->"live";"movie"->"movie";else->"series"} else key) !in hidden && (type!="tv" || "live" !in hidden)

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
    val declared = raw.entries("catalogs", 500).map { AddonCatalog(it as JSONObject) }.filter { c ->
        // The SDK registers a catalog handler from the catalogs array alone.
        val declared = resources.filter { it.name == "catalog" }
        if (declared.isEmpty()) c.type in types else declared.any { c.type in it.types }
    }
    val catalogs get()=declared.filter { it.key !in hidden && enabled("catalog",it.type) }
    init {
        require(address == addonAddress(address) && id.matches(Regex("""[\w-]+(?:\.[\w-]+)+""")))
        require(version.length <= 80 && version.matches(Regex("""\d+\.\d+\.\d+(?:[-+][\w.+-]+)?""")))
        require(types.isNotEmpty() && resources.all { it.types.isNotEmpty() })
        require(declared.isNotEmpty() || resources.any { it.name in listOf("stream", "meta", "subtitles") })
        require(declared.distinctBy { it.type to it.id }.size == declared.size)
        if (raw.optJSONObject("behaviorHints")?.optBoolean("configurationRequired") == true)
            throw AddonFailure(R.string.addon_configure)
    }

    fun supports(key: String, type: String, video: String) = enabled(key,type) && resources.any { r ->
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
    val description: String?, val year: String?, val videos: List<AddonVideo>, val raw:JSONObject=JSONObject(),val publisher:Addon?=null)
internal class AddonVideo(val id: String, val name: String, val inline: List<AddonLink> = emptyList())
internal class AddonLink(val source: Addon, val url: String, val name: String, val captions: List<AddonLink>,
                         val detail: String? = null,val hints:JSONObject=JSONObject(),val selection:String?=null,
                         val unsupported:String?=null,val lang:String?=null,
                         info: SubtitleInfo? = null) {
    private var metadata = info
    var subtitle: SubtitleInfo
        get() = metadata ?: subtitleInfo(name,url).also { metadata = it }
        set(value) { metadata = value }
    var videoId:String?=null
    var videoType:String?=null
    val headers get()=hints.optJSONObject("proxyHeaders")?.let(::addonHeaders) ?: emptyMap()

    val origin = addonOrigin(url)
}
internal class AddonPage(val rows: List<AddonItem>, val count: Int)

private fun <T> List<Any>.valid(transform: (JSONObject) -> T): List<T> = mapNotNull {
    try { transform(it as JSONObject) } catch (_: Exception) { null }
}

internal fun JSONObject.links(source: Addon, captions: Boolean): List<AddonLink> {
    val key = if (captions) "subtitles" else "streams"
    return entries(key, 500, true).valid { link ->
        val token=if(source.proxy!=null)link.optional(if(captions)"ticket" else "selection",65536) else null
        val hints=link.optJSONObject("behaviorHints") ?: JSONObject()
        val unsupported=if(captions)null else when {
            link.has("unsupported")->link.optional("unsupported")
            link.has("infoHash") && !link.optString("url").let { it.startsWith("https://") || it.startsWith("http://") }->"Torrent"
            link.has("externalUrl")->"External link"
            link.has("ytId")->"YouTube"
            !link.has("url") && token==null ->"Unsupported format"
            hints.has("proxyHeaders") && runCatching { addonHeaders(hints.getJSONObject("proxyHeaders")) }.isFailure ->"Unsupported headers"
            else->null
        }
        val url = if(token!=null || unsupported!=null) source.origin+"/selection/"+syncHash(token?:link.toString()) else link.get("url") as String
        val origin = addonOrigin(url)
        require(origin == source.origin || origin.startsWith("https://"))
        require(URI(url).rawAuthority == URI(origin).rawAuthority)
        val name = if (captions) {
            val lang = link.field("lang")
            link.optional("label") ?: lang
        } else {
            link.optional("name") ?: link.optional("title") ?: link.optional("description") ?: source.name
        }
        val description = if (captions) null else listOfNotNull(link.optional("title",4096),
            link.optional("description",4096), link.optJSONObject("behaviorHints")?.optional("filename"))
            .filter { it != name && !it.contains("://") && !it.contains("?") }
            .distinct().joinToString("\n").take(4096).ifBlank { null }
        AddonLink(source, url, name, if (captions || "subtitles" in source.hidden) emptyList() else
            runCatching { link.links(source, true) }.getOrDefault(emptyList()), description,hints,token,unsupported,link.optional("lang"),
            if (captions) subtitleInfo(name, url, link) else null)
    }.distinctBy { it.url }.take(if (captions) 500 else 100)
}

internal fun JSONObject.item(source: Addon, type: String, details: Boolean): AddonItem {
    require(field("type") == type)
    val id = field("id")
    segment(id)
    val title = field("name")
    val videos = if (!details || type == "tv") emptyList() else entries("videos", 5000, true).valid { row ->
        val key = row.field("id")
        segment(key)
        val season = row.optInt("season", -1)
        val episode = row.optInt("episode", row.optInt("number",-1))
        val prefix = if (season >= 0 && episode >= 0) "S$season E$episode · " else ""
        AddonVideo(key, prefix + (row.optional("title") ?: row.optional("name") ?: title), if(source.enabled("stream",type))row.links(source,false) else emptyList())
    }.distinctBy { it.id }
    return AddonItem(id, type, title, optional("description", 2048), optional("releaseInfo") ?: optInt("year").takeIf { it in 1880..2099 }?.toString() ?: optional("released"), videos,this,source)
}

internal suspend fun AddonTransport.catalog(source: Addon, catalog: AddonCatalog,
    filters: Map<String, String>, skip: Int): AddonPage {
    require(catalog in source.catalogs && skip >= 0)
    require("search" !in filters || "search" !in source.hidden)
    require("date" !in filters || "guide" !in source.hidden)
    val rows = resource(source,"catalog", catalog.type, catalog.id, catalog.parameters(filters, skip))
        .entries("metas", 10000)
    val items = rows.valid { it.item(source, catalog.type, !catalog.standard) }.distinctBy { it.id }
    require(rows.isEmpty() || items.isNotEmpty())
    return AddonPage(items, rows.size)
}

internal suspend fun AddonTransport.details(source: Addon, item: AddonItem): AddonItem {
    val meta = resource(source,"meta", item.type, item.id).getJSONObject("meta")
    return meta.item(source, item.type, true).also { require(it.id == item.id) }
}

internal suspend fun AddonTransport.links(source: Addon, type: String, id: String, key: String,extra:Map<String,String> = emptyMap()): List<AddonLink> {
    val response = resource(source,key,type,id,extra)
    val captions = key == "subtitles"
    response.getJSONArray(if (captions) "subtitles" else "streams")
    return response.links(source, captions)
}
