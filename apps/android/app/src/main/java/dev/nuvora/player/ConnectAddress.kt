package dev.nuvora.player

import java.net.URI
import java.net.URL
import java.net.HttpURLConnection
import java.net.Proxy

internal fun android.content.Context.confirmHttp(vararg addresses: String?, submit: () -> Unit) {
    if (addresses.none { it?.trim()?.startsWith("http://", true) == true }) return submit()
    android.app.AlertDialog.Builder(this)
        .setTitle(R.string.http_warning)
        .setMessage(R.string.provider_http_risk)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.http_continue) { _, _ -> submit() }
        .show()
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

internal fun connectPlayback(origin: String, value: String, directHttp: Boolean = false): String {
    val address = playbackUrl(value)
    if (address.startsWith("http:", true)) {
        val grant = lanGrant(address)
        if (grant != origin && (!directHttp || grant != null)) throw UnsupportedStream()
    }
    return address
}

internal fun connectArtwork(origin: String, value: String): String? =
    if (lanGrant(value, artwork = true) == origin) value else logoLink(value)

internal fun connectionFor(address: String): HttpURLConnection {
    val url = URL(address)
    return (if (url.protocol == "http") url.openConnection(Proxy.NO_PROXY)
        else url.openConnection()) as HttpURLConnection
}
