package dev.nuvora.player

import org.json.JSONObject

internal data class ManagedField(val name: String, val label: String, val secret: Boolean = true, val optional: Boolean = false)
internal data class ManagedSetup(
    val label: String, val fields: List<ManagedField>, val origin: String? = null,
    val linkPlex: Boolean = false
)
internal data class ManagedProvider(
    val kind: String, val label: String, val category: String,
    val setups: List<ManagedSetup>, val note: String = ""
) {
    val metadata get() = category == "Metadata"
    val live get() = category == "Live TV"
    val indexed get() = !metadata && kind != "addon"
}

// The server owns network policy. A profile can supply credentials, never LAN approval or an exposure override.
internal val managedProviders = buildList {
    fun address(label: String, secret: Boolean = true) = ManagedField("url", label, secret)
    fun key(label: String) = ManagedField("key", label)
    val guide = ManagedField("guide", "XMLTV guide URL (optional)", optional = true)
    val login = listOf(ManagedField("username", "Username", false), ManagedField("password", "Password"))
    fun single(kind: String, name: String, group: String, fields: List<ManagedField>, origin: String? = null, note: String = "") {
        add(ManagedProvider(kind, name, group, listOf(ManagedSetup(name, fields, origin)), note))
    }
    single("m3u", "M3U playlist", "Live TV", listOf(address("Playlist URL"), guide))
    single("xtream", "Xtream Codes", "Live TV", listOf(address("Xtream server URL", false)) + login +
        guide.copy(label = "XMLTV guide override (optional)"), note = "Use the server address and port without a path. The provider guide is automatic.")
    single("stalker", "Stalker Portal (MAG)", "Live TV", listOf(address("Portal URL", false),
        ManagedField("mac", "Registered MAC address"), guide),
        note = "Live channels only, one stream. Use /portal.php or /server/load.php and a registration authorized for Nuvora Server.")
    for (name in listOf("Jellyfin", "Emby")) {
        val url = address("$name server URL", false)
        add(ManagedProvider(name.lowercase(), name, "Media servers and folders", listOf(
            ManagedSetup("Username and password", listOf(url) + login),
            ManagedSetup("Advanced · use an existing token", listOf(url,
                ManagedField("username", "Media user ID", false), key("$name access token")))
        ), "Enter the server address without a path. Nuvora exchanges your password for an access token."))
    }
    add(ManagedProvider("plex", "Plex", "Media servers and folders", listOf(
        ManagedSetup("Sign in with Plex", emptyList(), linkPlex = true),
        ManagedSetup("Advanced · use an existing token", listOf(address("Plex server URL", false), key("Plex token")))
    )))
    single("webdav", "WebDAV", "Media servers and folders", listOf(address("WebDAV directory URL")) +
        login.map { it.copy(optional = true, label = it.label + " (optional)") }, note = "Leave both credentials empty for guest access.")
    single("addon", "Streaming addon", "Streaming", listOf(address("Configured manifest URL"),
        key("Addon bearer token (optional)").copy(optional = true)), note = "Enter the full URL ending in /manifest.json.")
    add(ManagedProvider("debrid", "Real-Debrid or custom feed", "Debrid downloads", listOf(
        ManagedSetup("Real-Debrid", listOf(key("Real-Debrid API token")), DebridService.REAL.origin),
        ManagedSetup("Custom downloads feed", listOf(address("Downloads feed URL"),key("Bearer token (optional)").copy(optional = true)))
    )))
    for ((id, service) in listOf("alldebrid" to DebridService.ALL, "premiumize" to DebridService.PREMIUMIZE, "torbox" to DebridService.TORBOX))
        single(id, service.label, "Debrid downloads", listOf(key(service.label + " API key")), service.origin, "Indexes videos in your existing cloud library.")
    val tmdb = key("TMDB API read access token")
    add(ManagedProvider("metadata", "TMDB", "Metadata", listOf(
        ManagedSetup("TMDB", listOf(tmdb), "https://api.themoviedb.org"),
        ManagedSetup("Custom API origin", listOf(address("TMDB API origin", false),tmdb))
    )))
    single("tvdb", "TheTVDB", "Metadata", listOf(key("TheTVDB v4 API key"),
        ManagedField("pin", "Subscriber PIN (optional)", optional = true)), "https://api4.thetvdb.com")
    single("imdb", "IMDb gateway", "Metadata", listOf(address("Licensed IMDb gateway URL", false),key("Gateway bearer token")),
        note = "Use your licensed gateway address without /graphql.")
    single("omdb", "OMDb", "Metadata", listOf(key("OMDb API key")), "https://www.omdbapi.com")
    single("fanart", "Fanart.tv", "Metadata", listOf(key("Fanart.tv project API key")), "https://webservice.fanart.tv")
}

internal fun ManagedSetup.endpoint(values: Map<String, String>): JSONObject {
    require(!linkPlex)
    val data = JSONObject().put("url", origin)
    for (field in fields) {
        val value = values[field.name].orEmpty().let { if (field.name == "password") it else it.trim() }
        require(field.optional || value.isNotEmpty())
        if (value.isNotEmpty()) data.put(field.name, value)
    }
    playlistUrl(data.getString("url"))
    if (data.has("guide")) playlistUrl(data.getString("guide"))
    return data
}

internal fun Film.withManagedDetails(data: JSONObject): Film {
    fun image(field: String, previous: String, path: String? = null): String {
        val remote = if (data.isNull(field)) "" else Cinemeta.art(data.getString(field))
        if (remote.isNotBlank()) return remote
        if (path == null || data.isNull(path)) return previous
        return Cinemeta.art("https://image.tmdb.org/t/p/w780" + data.getString(path)).ifBlank { previous }
    }
    fun value(field: String, fallback: String) = if (data.isNull(field)) fallback else data.getString(field).ifBlank { fallback }
    return copy(tmdb = data.optInt("id").takeIf { it > 0 } ?: tmdb,
        title = value("title",title), year = data.optInt("year").takeIf { it in 1880..2100 } ?: year,
        poster = image("poster", poster, "poster_path"), background = image("background", background, "backdrop_path"),
        logo = image("logo", logo), description = value("overview",description), rating = value("rating",rating))
}
