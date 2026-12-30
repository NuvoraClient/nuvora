package dev.nuvora.player

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal enum class DebridService(val label: String, val origin: String) {
    REAL("Real-Debrid", "https://api.real-debrid.com"),
    ALL("AllDebrid", "https://api.alldebrid.com"),
    PREMIUMIZE("Premiumize", "https://www.premiumize.me"),
    TORBOX("TorBox", "https://api.torbox.app")
}

internal class CloudFailure(val notice: Int = R.string.cloud_unavailable) : IOException()

internal fun Exception.cloudNotice() = (this as? CloudFailure)?.notice ?: R.string.cloud_unavailable

internal fun String.credential() = apply { require(length in 1..2048 && all { it in '!'..'~' }) }

internal class CloudToken(val access: String, val client: String? = null, val secret: String? = null,
    val refresh: String? = null, val expires: Long = 0) {
    init { access.credential() }
}

internal class RealCode(val display: String, val device: String, val deadline: Long, val interval: Long) {
    var nextCheck = SystemClock.elapsedRealtime() + interval
}

private const val OPEN_CLIENT = "X245A4XAIBGVM"

internal class DebridTransport(private val endpoint: (DebridService) -> String = { it.origin }) {
    private val waits = mutableMapOf<String, Long>()

    @Synchronized private fun checkWait(key: String, now: Long) {
        waits.entries.removeAll { it.value <= now }
        if (key in waits) throw CloudFailure(R.string.cloud_limited)
    }

    @Synchronized private fun limited(key: String, seconds: Long? = null): Nothing {
        waits[key] = SystemClock.elapsedRealtime() + (seconds ?: 60).coerceIn(1, 86400) * 1000
        throw CloudFailure(R.string.cloud_limited)
    }

    suspend fun request(service: DebridService, path: String, access: String? = null,
                        form: Map<String, String>? = null): Any {
        currentCoroutineContext().ensureActive()
        val start = SystemClock.elapsedRealtime()
        val bucket = positionDigest(service.name, access.orEmpty())
        checkWait(bucket, start)
        val origin = endpoint(service)
        // TorBox expects the API key in the query only on its link-generation endpoints.
        val queryKey = service == DebridService.TORBOX && path.substringBefore('?').endsWith("/requestdl")
        val headers = if (access == null || queryKey) emptyMap()
            else mapOf("Authorization" to "Bearer ${access.credential()}")
        val address = origin + path + if (queryKey) "&token=${encoded(requireNotNull(access))}" else ""
        val http = ServerTransport(origin, headers).connection(address)
        try {
            if (!path.endsWith("/token")) PickerCalls.register(http)
            http.connectTimeout = 6000
            http.readTimeout = 6000
            http.setRequestProperty("Accept", "application/json")
            http.setRequestProperty("User-Agent", "Nuvora Android")
            if (form != null) {
                val data = form.entries.joinToString("&") { encoded(it.key) + "=" + encoded(it.value) }.toByteArray()
                http.requestMethod = "POST"
                http.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                http.doOutput = true
                http.setFixedLengthStreamingMode(data.size)
                http.outputStream.use { it.write(data) }
            }
            val status = http.responseCode
            if (status == 429 || status == 503 && service == DebridService.ALL)
                limited(bucket, http.getHeaderField("Retry-After")?.toLongOrNull())
            if (status == 401 || status == 403 || status == 400 && path.endsWith("/token"))
                throw CloudFailure(R.string.cloud_denied)
            if (status == 400 && path.startsWith("/oauth/v2/device/credentials?"))
                throw CloudFailure(R.string.cloud_pending)
            if (status == 204 && path.startsWith("/rest/1.0/torrents?")) return org.json.JSONArray()
            if (status != 200) throw CloudFailure()
            val bytes = http.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val block = ByteArray(16384)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (SystemClock.elapsedRealtime() - start > 12000) throw CloudFailure()
                    val n = input.read(block)
                    if (n < 0) break
                    if (out.size() + n > 4 * 1024 * 1024) throw CloudFailure()
                    out.write(block, 0, n)
                }
                out.toByteArray()
            }
            val response = providerJson(bytes.decodeToString(throwOnInvalidSequence = true))
            if (service == DebridService.REAL) return response
            val obj = response as JSONObject
            if (service == DebridService.TORBOX && obj.getBoolean("success")) return obj.get("data")
            if (obj.optString("status") == "success")
                return if (service == DebridService.ALL) obj.getJSONObject("data") else obj
            val code = obj.optJSONObject("error")?.optString("code") ?: obj.optString("code")
            if (code == "rate_limit_reached") limited(bucket)
            if (code.startsWith("AUTH_") || code in listOf("permission_denied", "authentication_failed"))
                throw CloudFailure(R.string.cloud_denied)
            throw CloudFailure()
        } finally { PickerCalls.close(http) }
    }

    suspend fun start(): RealCode {
        val row = request(DebridService.REAL, "/oauth/v2/device/code?client_id=$OPEN_CLIENT&new_credentials=yes") as JSONObject
        require(row.getString("verification_url") == "https://real-debrid.com/device")
        return RealCode(row.getString("user_code").credential(), row.getString("device_code").credential(),
            SystemClock.elapsedRealtime() + row.getLong("expires_in").coerceIn(1, 3600) * 1000,
            row.getLong("interval").coerceIn(5, 120) * 1000)
    }

    suspend fun exchange(code: RealCode): CloudToken {
        val now = SystemClock.elapsedRealtime()
        if (now >= code.deadline) throw CloudFailure(R.string.cloud_expired)
        if (now < code.nextCheck) throw CloudFailure(R.string.cloud_pending)
        code.nextCheck = now + code.interval
        val row = request(DebridService.REAL,
            "/oauth/v2/device/credentials?client_id=$OPEN_CLIENT&code=${encoded(code.device)}") as JSONObject
        return token(row.getString("client_id"), row.getString("client_secret"), code.device)
    }

    suspend fun token(client: String, secret: String, code: String): CloudToken {
        val row = request(DebridService.REAL, "/oauth/v2/token", form = mapOf(
            "client_id" to client.credential(), "client_secret" to secret.credential(), "code" to code.credential(),
            "grant_type" to "http://oauth.net/grant_type/device/1.0")) as JSONObject
        return CloudToken(row.getString("access_token"), client, secret, row.getString("refresh_token").credential(),
            epochSeconds() + row.getLong("expires_in").coerceIn(1, 31536000))
    }
}
