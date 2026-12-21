package dev.nuvora.player

import java.net.URI
import java.net.URL
import java.net.HttpURLConnection
import java.net.Proxy

// Never resolve names to decide whether to transmit credentials over HTTP.
// Require an unambiguous decimal RFC 1918 address, with no user info or path.
fun serverOrigin(address: String): String {
    val input = address.trim()
    if (!input.startsWith("http://", true)) return httpsOrigin(input)
    val uri = URI(input)
    val host = requireNotNull(uri.host)
    val parts = host.split('.').map {
        val n = it.toInt()
        require(n in 0..255 && it == n.toString())
        n
    }
    require(parts.size == 4 && (parts[0] == 10 ||
        parts[0] == 172 && parts[1] in 16..31 || parts[0] == 192 && parts[1] == 168))
    val port = if (uri.port == -1) "" else ":" + uri.port.also { require(it in 1..65535) }
    require(uri.rawAuthority == host + port && uri.rawPath in listOf("", "/") &&
        uri.rawQuery == null && uri.rawFragment == null)
    return "http://$host$port"
}

private val relayPath = Regex("""/api/relay/[0-9a-f]{64}/stream\.[a-zA-Z0-9]{1,6}""")
private val artPath = Regex("""/api/provider-art/[0-9a-f]{64}""")

// A plaintext Connect session can use opaque grants only on its own server.
// A provider, playlist, or an HTTPS server cannot opt into this exception.
internal fun lanGrant(address: String, artwork: Boolean = false): String? {
    if (!address.startsWith("http://") || address.length > 8192) return null
    return runCatching {
        val uri = URI(address)
        require(uri.rawFragment == null && (if (artwork) artPath else relayPath).matches(uri.rawPath))
        serverOrigin("http://" + uri.rawAuthority)
    }.getOrNull()
}

internal fun connectPlayback(origin: String, value: String): String =
    if (lanGrant(value) == origin) value else playbackUrl(value)

internal fun connectArtwork(origin: String, value: String): String? =
    if (lanGrant(value, artwork = true) == origin) value else logoLink(value)

internal fun connectionFor(address: String): HttpURLConnection {
    val url = URL(address)
    return (if (url.protocol == "http") url.openConnection(Proxy.NO_PROXY)
        else url.openConnection()) as HttpURLConnection
}
