package dev.nuvora.player

import android.content.Context
import android.util.Base64
import java.util.UUID
import javax.crypto.SecretKey
import org.json.JSONArray
import org.json.JSONObject

internal enum class MediaSystem(val label: String) { JELLYFIN("Jellyfin"), PLEX("Plex"), EMBY("Emby") }
internal fun mediaId(value: String) = value.also { require(it.matches(Regex("[A-Za-z0-9_-]{1,128}"))) }
internal fun deviceId() = UUID.randomUUID().toString().replace("-", "")

internal class ServerAccount(
    val system: MediaSystem, address: String, val label: String, val user: String,
    val token: String, val device: String = deviceId(),val service:Pair<Int,Int>?=null,val positions:ServerPositions?=null,
    val providerProgress:Boolean=false
) {
    val origin = mediaOrigin(address)
    init {
        mediaId(device)
        mediaId(user)
        require(label.isNotBlank() && label.length <= 128)
        require(token.matches(Regex("[a-zA-Z0-9._~+=/-]{1,2048}")))
    }
    val api get() = MediaServer(this)
}

internal fun plexHeaders(device: String) = mapOf(
    "X-Plex-Client-Identifier" to device, "X-Plex-Product" to "Nuvora",
    "X-Plex-Platform" to "Android", "X-Plex-Version" to "1.0", "X-Plex-Device" to "Android"
)

internal fun browserHeaders(system: MediaSystem, device: String, token: String? = null): Map<String, String> {
    val jelly = system == MediaSystem.JELLYFIN
    val scheme = if (jelly) "MediaBrowser" else "Emby"
    val auth = """$scheme Client="Nuvora", Device="Android", DeviceId="$device", Version="1.0"""" +
        if (token == null) "" else """, Token="$token""""
    return if (jelly) mapOf("Authorization" to auth) else buildMap {
        put("X-Emby-Authorization", auth)
        if (token != null) put("X-Emby-Token", token)
    }
}

internal fun authenticateServer(system: MediaSystem, address: String, name: String, secret: String): ServerAccount {
    val origin = mediaOrigin(address)
    if (system == MediaSystem.PLEX) return ServerAccount(system, origin, name, "plex", secret)
    val device = deviceId()
    val base = if (system == MediaSystem.EMBY) "/emby" else ""
    val result = ServerTransport(origin, browserHeaders(system, device)).json("$base/Users/AuthenticateByName",
        JSONObject().put("Username", name).put("Pw", secret))
    val user = result.getJSONObject("User")
    return ServerAccount(system, origin, name, user.getString("Id"), result.getString("AccessToken"), device)
}

// AAD binds the entire registry, including display labels, to this library.
internal class ServerAccounts(context: Context, private val key: () -> SecretKey = { keystoreKey("nuvora.servers.v1") }) {
    private val preferences = context.getSharedPreferences("media-servers", Context.MODE_PRIVATE)
    fun read(scope: String): List<ServerAccount> {
        val data = preferences.getString(scope, null) ?: return emptyList()
        val rows = JSONArray(String(Envelope.decrypt(key(), Base64.decode(data, Base64.NO_WRAP), scope.toByteArray())))
        return List(rows.length()) {
            val row = rows.getJSONObject(it)
            ServerAccount(MediaSystem.valueOf(row.getString("system")), row.getString("origin"),
                row.getString("label"), row.getString("user"), row.getString("token"), row.getString("device"))
        }
    }

    // KTX edit discards the result. Confirm storage before showing a new connection.
    @android.annotation.SuppressLint("UseKtx")
    fun save(scope: String, accounts: List<ServerAccount>) {
        require(accounts.size <= 32)
        val rows = JSONArray()
        for (account in accounts) rows.put(JSONObject().put("system", account.system.name)
            .put("origin", account.origin).put("label", account.label).put("user", account.user)
            .put("token", account.token).put("device", account.device))
        val data = Envelope.encrypt(key(), rows.toString().toByteArray(), scope.toByteArray())
        val editor = preferences.edit()
        editor.putString(scope, Base64.encodeToString(data, Base64.NO_WRAP))
        check(editor.commit())
    }
}
