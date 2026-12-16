package dev.nuvora.player

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

class ServerError(val status: Int) : IOException()
class UnsupportedStream : IOException()

private fun https(value: String): URI {
    val uri = URI(value.trim())
    require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank())
    require(uri.rawUserInfo == null && uri.port in -1..65535 && uri.port != 0)
    return uri
}

fun serverOrigin(address: String): String {
    val uri = https(address)
    require(uri.rawPath in listOf("", "/") && uri.rawQuery == null && uri.rawFragment == null)
    return "https://${uri.rawAuthority}"
}

fun playbackUrl(value: String): String = try {
    https(value).toASCIIString()
} catch (_: Exception) {
    throw UnsupportedStream()
}

// Avoid generated toString methods for secrets and playable URLs.
class Session(address: String, val token: String) {
    val origin = serverOrigin(address)
    init { require(token.matches(Regex("[a-f0-9]{64}"))) }
}

data class Member(val name: String, val theme: String, val managed: Boolean, val canImport: Boolean)
data class ImportSummary(val processed: Int, val skipped: Int)
data class Title(val id: Int, val title: String, val group: String, val kind: String,
                 val seconds: Double, val favorite: Boolean) {
    val canResume get() = kind == "vod" || kind == "episode"
}
data class Page(val items: List<Title>, val next: Int?)
data class Filter(val kind: String = "", val query: String = "", val after: Int = 0)
data class Position(val seconds: Double, val revision: Int)
class Stream(val url: String, val position: Position)

private fun JSONObject.position() = Position(getDouble("seconds"), getInt("revision"))
private fun JSONObject.member() = Member(getString("username"), getString("theme"), !isNull("lockedTheme"), getBoolean("canImport"))

private class Response(val json: JSONObject, val cookie: String?)

// Only relative, application-defined API paths enter this transport. Provider traffic
// belongs to Media3 and must never carry an account cookie.
private fun request(
    origin: String, path: String, method: String, payload: JSONObject?, token: String?,
    upload: ((OutputStream) -> Unit)? = null
): Response {
    val connection = URL("$origin/api/$path").openConnection() as HttpsURLConnection
    try {
        connection.apply {
            instanceFollowRedirects = false
            connectTimeout = 8000
            readTimeout = 12000
            useCaches = false
            requestMethod = method
            setRequestProperty("User-Agent", "Nuvora Android/0.1")
            setRequestProperty("X-Nuvora", "1")
            setRequestProperty("Accept", "application/json")
            if (token != null) setRequestProperty("Cookie", "nuvora=$token")
            if (upload != null) {
                doOutput = true
                setChunkedStreamingMode(64 * 1024)
                setRequestProperty("Content-Type", "text/plain")
                outputStream.use(upload)
            } else if (payload != null) {
                val bytes = payload.toString().toByteArray()
                doOutput = true
                setFixedLengthStreamingMode(bytes.size)
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(bytes) }
            }
        }
        val status = connection.responseCode
        if (status !in 200..299) throw ServerError(status)
        if (status == 204) return Response(JSONObject(), null)
        val buffer = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val bytes = ByteArray(8192)
            while (true) {
                val size = input.read(bytes)
                if (size == -1) break
                if (buffer.size() + size > 1_048_576) throw IOException("Oversized API response")
                buffer.write(bytes, 0, size)
            }
        }
        return Response(JSONObject(buffer.toString("UTF-8")), connection.getHeaderField("Set-Cookie"))
    } finally {
        connection.disconnect()
    }
}

internal fun copyPlaylist(input: InputStream, output: OutputStream, limit: Int = 512 * 1024 * 1024,
                          checkActive: () -> Unit) {
    val buffer = ByteArray(64 * 1024)
    var remaining = limit
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) break
        if (count > remaining) throw ServerError(413)
        remaining -= count
        checkActive()
        output.write(buffer, 0, count)
    }
}

class Connect(val session: Session) {
    companion object {
        private fun authenticate(address: String, path: String, body: JSONObject): Connect {
            val origin = serverOrigin(address)
            val response = request(origin, path, "POST", body, null)
            val cookie = response.cookie?.substringBefore(';') ?: throw IOException("Missing session")
            if (!cookie.startsWith("nuvora=")) throw IOException("Invalid session")
            return Connect(Session(origin, cookie.substringAfter('=')))
        }

        fun pair(address: String, code: String): Connect {
            require(code.matches(Regex("[0-9a-fA-F]{12}")))
            return authenticate(address, "pairing/redeem", JSONObject().put("code", code))
        }

        fun login(address: String, username: String, password: String): Connect =
            authenticate(address, "login", JSONObject().put("username", username).put("password", password))
    }

    private fun call(path: String, method: String = "GET", data: JSONObject? = null) =
        request(session.origin, path, method, data, session.token).json

    fun me(): Member = call("me").member()
    fun logout() { call("logout", "POST") }
    fun setTheme(theme: String) = call("settings/appearance", "PUT", JSONObject().put("theme", theme)).member()

    fun importPlaylist(input: InputStream, checkActive: () -> Unit): ImportSummary {
        val json = request(session.origin, "playlist", "POST", null, session.token) { output ->
            copyPlaylist(input, output, checkActive = checkActive)
        }.json
        return ImportSummary(json.getInt("processed"), json.getInt("skipped"))
    }

    fun library(filter: Filter): Page {
        require(filter.query.length <= 120 && filter.after >= 0)
        val query = URLEncoder.encode(filter.query, "UTF-8")
        val category = if (filter.kind.isEmpty()) "" else "&kind=" + URLEncoder.encode(filter.kind, "UTF-8")
        val json = call("library?after=${filter.after}&q=$query$category")
        val rows = json.getJSONArray("items")
        require(rows.length() <= 50)
        val items = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            Title(row.getInt("id"), row.getString("title"), row.getString("group"),
                row.getString("kind"), row.getDouble("seconds"), row.getBoolean("favorite"))
        }
        val next = if (json.isNull("next")) null else json.getInt("next")
        require(next == null || next > filter.after)
        return Page(items, next)
    }

    fun stream(id: Int): Stream {
        val json = call("media/$id")
        return Stream(playbackUrl(json.getString("url")), json.position())
    }

    fun favorite(id: Int, enabled: Boolean) {
        call("media/$id/favorite", "PUT", JSONObject().put("favorite", enabled))
    }

    fun save(id: Int, position: Position): Position =
        call("media/$id/progress", "PUT", JSONObject()
            .put("seconds", position.seconds).put("revision", position.revision)).position()
}
