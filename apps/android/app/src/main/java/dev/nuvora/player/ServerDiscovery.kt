package dev.nuvora.player

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

internal class NearbyServer(val name: String, val address: String)

// Broadcast replies are untrusted suggestions. Never send credentials until
// the viewer has supplied or reviewed the HTTPS origin.
internal fun nearbyServer(response: String): NearbyServer {
    val reply = JSONObject(response)
    val uri = URI(reply.getString("Address"))
    require(uri.scheme in listOf("https", "http") && uri.host != null && uri.userInfo == null)
    val name = reply.getString("Name").take(100)
    return NearbyServer(name, if (uri.scheme == "https") mediaOrigin(uri.toString()) else "https://${uri.host}:8920")
}

internal fun discoverLocal(system: MediaSystem): List<NearbyServer> {
    require(system != MediaSystem.PLEX)
    val request = if (system == MediaSystem.EMBY) "who is EmbyServer?" else "who is JellyfinServer?"
    val data = request.toByteArray()
    val found = linkedMapOf<String, NearbyServer>()
    DatagramSocket().use { socket ->
        socket.broadcast = true
        socket.send(DatagramPacket(data, data.size, InetAddress.getByName("255.255.255.255"), 7359))
        val deadline = System.nanoTime() + 2000000000L
        val packet = DatagramPacket(ByteArray(4096), 4096)
        while (found.size < 32 && System.nanoTime() < deadline) {
            socket.soTimeout = ((deadline - System.nanoTime()) / 1000000).toInt().coerceAtLeast(1)
            packet.length = packet.data.size
            try { socket.receive(packet) } catch (_: SocketTimeoutException) { break }
            runCatching { nearbyServer(String(packet.data, 0, packet.length)) }.getOrNull()?.let {
                found[it.address] = it
            }
        }
    }
    return found.values.toList()
}

internal class PlexPin private constructor(val id: String, val code: String, val device: String, private val service: String) {
    companion object {
        fun create(service: String = "https://plex.tv"): PlexPin {
            val device = deviceId()
            val response = ServerTransport(service, plexHeaders(device))
                .json("/api/v2/pins", JSONObject().put("strong", false))
            return PlexPin(mediaId(response.optString("id")), mediaId(response.getString("code")), device, service)
        }
    }

    fun servers(): List<ServerAccount> {
        val headers = plexHeaders(device)
        val pin = ServerTransport(service, headers).json("/api/v2/pins/$id")
        if (pin.isNull("authToken")) return emptyList()
        val accountToken = pin.getString("authToken")
        val response = ServerTransport(service, headers + ("X-Plex-Token" to accountToken))
            .request("/api/v2/resources?includeHttps=1&includeRelay=0")
        return plexServers(JSONArray(response), device)
    }
}

internal fun plexServers(rows: JSONArray, device: String): List<ServerAccount> = buildList {
    for (i in 0 until rows.length()) {
        val server = rows.getJSONObject(i)
        if ("server" !in server.optString("provides").split(",") || server.isNull("accessToken")) continue
        val addresses = server.optJSONArray("connections") ?: continue
        for (j in 0 until addresses.length()) {
            val address = addresses.getJSONObject(j)
            if (address.optBoolean("relay")) continue
            val account = runCatching {
                ServerAccount(MediaSystem.PLEX, address.getString("uri"), server.getString("name"),
                    "plex", server.getString("accessToken"), device)
            }.getOrNull() ?: continue
            add(account)
            if (size >= 64) return@buildList
        }
    }
}
