package dev.nuvora.player

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

internal data class CloudProfile(val service: DebridService, val binding: String,
    val plan: String, val until: Long?, val enabled: Boolean = true) {
    val label get() = service.label
    fun matches(other: CloudProfile) = service == other.service && binding == other.binding
}

internal data class CloudItem(val id: String, val name: String, val folder: Boolean = false,
    val parent: String = "", val size: Long = 0)

internal data class CloudPage(val items: List<CloudItem>, val more: Boolean)
internal const val CLOUD_PAGE = 20

private fun JSONObject.field(key: String) = (get(key) as String).also {
    require(it.isNotBlank() && it.length <= 2048 && it.none(Char::isISOControl))
}
private fun JSONObject.id(key: String = "id"): String {
    val value = get(key)
    require(value is String || value is Long || value is Int)
    return value.toString().also { require(it.matches(Regex("[a-zA-Z0-9_-]{1,256}"))) }
}
private fun JSONObject.date(key: String): Long? {
    if (isNull(key)) return null
    val date = field(key).replace(Regex("\\.\\d+"), "").replace(Regex("Z$"), "+0000")
        .replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")
    val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US)
    format.timeZone = TimeZone.getTimeZone("UTC")
    format.isLenient = false
    return format.parse(date)?.time?.div(1000)
}
private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

private fun List<CloudItem>.page(offset: Int) = CloudPage(drop(offset).take(CLOUD_PAGE), size > offset + CLOUD_PAGE)

private enum class Download(val route: String, val parameter: String) {
    torrent("torrents", "torrent_id"), usenet("usenet", "usenet_id"), webdl("webdl", "web_id")
}

// Only list and resolve files already present in this account. No uploads or external link input.
internal class DebridApi(private val service: DebridService, private val token: CloudToken,
                         private val transport: DebridTransport) {
    private suspend fun json(path: String, form: Map<String, String>? = null) =
        transport.request(service, path, token.access, form) as JSONObject

    suspend fun profile(): CloudProfile = when (service) {
        DebridService.REAL -> json("/rest/1.0/user").run {
            CloudProfile(service, positionDigest(service.name, id()), field("type").replaceFirstChar { it.uppercase() }, date("expiration"))
        }
        DebridService.ALL -> json("/v4/user").getJSONObject("user").run {
            val plan = when {
                getBoolean("isTrial") -> "Trial"
                getBoolean("isPremium") -> "Premium"
                else -> "Free"
            }
            CloudProfile(service, positionDigest(service.name, field("username")), plan, getLong("premiumUntil").takeIf { it > 0 })
        }
        DebridService.PREMIUMIZE -> json("/api/account/info").run {
            val until = if (isNull("premium_until")) null else getLong("premium_until")
            val plan = if ((until ?: 0) > epochSeconds()) "Premium" else "Free"
            CloudProfile(service, positionDigest(service.name, id("customer_id")), plan, until)
        }
        DebridService.TORBOX -> json("/v1/api/user/me").run {
            val plan = listOf("Free", "Essential", "Pro", "Standard").getOrNull(getInt("plan")) ?: "Unknown"
            CloudProfile(service, positionDigest(service.name, id()), plan, date("premium_expires_at"))
        }
    }

    suspend fun page(folder: String?, offset: Int): CloudPage {
        require(offset in 0..1000000)
        if (folder != null && service != DebridService.PREMIUMIZE)
            return files(folder).map { it.first }.page(offset)
        return when (service) {
            DebridService.REAL -> {
                val rows = (transport.request(service, "/rest/1.0/torrents?offset=$offset&limit=$CLOUD_PAGE",
                    token.access) as JSONArray).objects()
                CloudPage(rows.filter { it.optString("status") == "downloaded" }.map {
                    CloudItem(it.id(), it.field("filename"), true)
                }, rows.size == CLOUD_PAGE)
            }
            DebridService.ALL -> json("/v4.1/magnet/status", mapOf("status" to "ready"))
                .getJSONArray("magnets").objects().filter { it.optInt("statusCode") == 4 }
                .map { CloudItem(it.id(), it.field("filename"), true) }.page(offset)
            DebridService.PREMIUMIZE -> {
                val query = folder?.let { "?id=${encoded(it)}" }.orEmpty()
                json("/api/folder/list$query").getJSONArray("content").objects().map {
                    val type = it.field("type")
                    require(type == "folder" || type == "file")
                    CloudItem(it.id(), it.field("name"), type == "folder", folder.orEmpty(), it.optLong("size"))
                }.page(offset)
            }
            DebridService.TORBOX -> {
                val rows = (transport.request(service,
                    "/v1/api/downloads/mylist?offset=$offset&limit=$CLOUD_PAGE&cached=true", token.access) as JSONArray).objects()
                CloudPage(rows.filter { it.optBoolean("cached") && !it.optBoolean("airlocked") }.map {
                    val type = Download.valueOf(it.field("download_type"))
                    CloudItem("$type/${it.id()}", it.field("name"), true)
                }, rows.size == CLOUD_PAGE)
            }
        }
    }

    // Link references never enter navigation state, progress keys or the credential registry.
    private suspend fun files(folder: String): List<Pair<CloudItem, String>> = when (service) {
        DebridService.REAL -> {
            val row = json("/rest/1.0/torrents/info/${encoded(folder)}")
            require(row.id() == folder && row.field("status") == "downloaded")
            val selected = row.getJSONArray("files").objects().filter { it.getInt("selected") == 1 }
            val links = row.getJSONArray("links")
            require(links.length() == selected.size)
            selected.mapIndexed { i, file ->
                CloudItem(file.id(), file.field("path").trimStart('/'), parent = folder,
                    size = file.getLong("bytes")) to (links.get(i) as String)
            }
        }
        DebridService.ALL -> {
            val row = json("/v4/magnet/files", mapOf("id[]" to folder))
                .getJSONArray("magnets").objects().single { it.id() == folder }
            val result = mutableListOf<Pair<CloudItem, String>>()
            fun flatten(nodes: JSONArray, prefix: String) {
                for (file in nodes.objects()) {
                    val name = prefix + file.field("n")
                    require(name.length <= 2048)
                    if (file.has("e")) flatten(file.getJSONArray("e"), "$name/")
                    else result.add(CloudItem(name, name, parent = folder, size = file.getLong("s")) to file.field("l"))
                }
            }
            flatten(row.getJSONArray("files"), "")
            result
        }
        DebridService.TORBOX -> {
            val type = Download.valueOf(folder.substringBefore('/'))
            val id = folder.substringAfter('/')
            val row = json("/v1/api/${type.route}/myitem?id=${encoded(id)}&files=true&bypass_cache=true")
            require(row.id() == id && row.getBoolean("download_present") && !row.optBoolean("airlocked"))
            row.getJSONArray("files").objects().filterNot { it.optBoolean("infected") || it.optBoolean("zipped") }.map {
                CloudItem(it.id(), it.field("name"), parent = folder, size = it.getLong("size")) to ""
            }
        }
        DebridService.PREMIUMIZE -> error("Use folder/list")
    }

    suspend fun resolve(item: CloudItem): String {
        require(!item.folder)
        val link = if (service == DebridService.PREMIUMIZE) {
            val fresh = json("/api/item/details?id=${encoded(item.id)}")
            require(fresh.id() == item.id && fresh.field("name") == item.name && fresh.getLong("size") == item.size)
            fresh.get("link") as String
        } else {
            val reference = files(item.parent).single { it.first == item }.second
            when (service) {
                DebridService.REAL -> json("/rest/1.0/unrestrict/link", mapOf("link" to reference)).get("download") as String
                DebridService.ALL -> json("/v4/link/unlock", mapOf("link" to reference)).get("link") as String
                DebridService.TORBOX -> {
                    val type = Download.valueOf(item.parent.substringBefore('/'))
                    val id = item.parent.substringAfter('/')
                    transport.request(service, "/v1/api/${type.route}/requestdl?" +
                        "${type.parameter}=${encoded(id)}&file_id=${encoded(item.id)}&redirect=false", token.access) as String
                }
                else -> error("Invalid service")
            }
        }
        require(providerOrigin(link).startsWith("https://"))
        return link
    }
}
