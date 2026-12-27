package dev.nuvora.player

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.TimeUnit

internal data class ClientRules(val minimum: Int, val protocols: Set<Int>) {
    fun accepts(build: Int, protocol: Int) = build >= minimum && protocol in protocols
    companion object {
        fun read(status: JSONObject): ClientRules? {
            val android = status.optJSONObject("clients")?.optJSONObject("android") ?: return null
            val protocols = android.getJSONArray("supportedProtocols")
            return ClientRules(android.getInt("minimumBuild"), (0 until protocols.length()).map { protocols.getInt(it) }.toSet())
                .also { require(it.minimum > 0 && it.protocols.isNotEmpty()) }
        }
    }
}

internal data class AndroidRelease(
    val version: String, val build: Int, val protocol: Int, val minSdk: Int,
    val sha256: String, val size: Long, val notes: String
) {
    val url get() = "https://github.com/NuvoraClient/nuvora/releases/download/android-v$version/Nuvora-$version.apk"
}

internal data class UpdateCatalog(val revision: Long, val releases: List<AndroidRelease>) {
    fun latest(rules: ClientRules?, sdk: Int, beta: Boolean) = releases.filter {
        (beta || "-beta." !in it.version) && it.minSdk <= sdk && rules?.accepts(it.build, it.protocol) != false
    }.maxByOrNull { it.build }

    companion object {
        // Verify the exact publisher bytes before parsing. No URL supplied by
        // a Connect server is ever used to fetch code or trust a new signer.
        fun verify(envelope: String, publicKey: String, minimumRevision: Long): UpdateCatalog {
            fun decode(value: String) = Base64.decode(value, Base64.DEFAULT)
            val signed = JSONObject(envelope)
            val bytes = decode(signed.getString("payload"))
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decode(publicKey)))
            require(Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(bytes)
                verify(decode(signed.getString("signature")))
            })
            val catalog = JSONObject(String(bytes, Charsets.UTF_8))
            val revision = catalog.getLong("revision")
            require(revision > 0 && revision >= minimumRevision && catalog.getInt("schema") == 1)
            val rows = catalog.getJSONArray("releases")
            val releases = (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                val version = row.getString("version")
                require(version.matches(Regex("""\d+\.\d+\.\d+(-beta\.\d+)?""")))
                val release = AndroidRelease(version, row.getInt("build"), row.getInt("requiredProtocol"),
                    row.getInt("minimumAndroidApi"), row.getString("sha256"), row.getLong("size"), row.getString("notes"))
                require(release.url == row.getString("url") && release.build > 0 && release.protocol > 0 &&
                    release.minSdk >= 24 && release.sha256.matches(Regex("[a-f0-9]{64}")) &&
                    release.size in 1L..268435456L && release.notes.length <= 2048)
                release
            }
            require(releases.distinctBy { it.build }.size == releases.size)
            return UpdateCatalog(revision, releases)
        }
    }
}

internal const val CHECK_INTERVAL = 6 * 60 * 60 * 1000L
internal const val RELEASE_ID = "io.github.nuvoraclient.nuvora"
internal const val UPDATE_PREFS = "nuvora-updates"

internal class ReleaseSource(context: Context) {
    private val prefs = context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE)
    private val key = BuildConfig.CATALOG_PUBLIC_KEY
    private val http by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(10, TimeUnit.MINUTES).readTimeout(25, TimeUnit.SECONDS).build()
    }
    private fun get(url: String): Response = http.newCall(Request.Builder().url(url).build()).execute()

    val checkedAt get() = prefs.getLong("checked", 0)
    fun cached(): UpdateCatalog? = runCatching {
        UpdateCatalog.verify(requireNotNull(prefs.getString("signed", null)), key, prefs.getLong("revision", 0))
    }.getOrNull()

    @Suppress("UseKtx") // The anti-rollback revision must be persisted before offering the release.
    fun refresh(): UpdateCatalog {
        val url = "https://raw.githubusercontent.com/NuvoraClient/nuvora/updates/android.json"
        val signed = get(url).use { response ->
            require(response.isSuccessful)
            val output = ByteArrayOutputStream()
            val input = response.body.byteStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                require(output.size() + count <= 1_048_576)
                output.write(buffer, 0, count)
            }
            output.toString("UTF-8")
        }
        val catalog = UpdateCatalog.verify(signed, key, prefs.getLong("revision", 0))
        check(prefs.edit().putString("signed", signed).putLong("revision", catalog.revision)
            .putLong("checked", System.currentTimeMillis()).commit())
        return catalog
    }

    suspend fun download(release: AndroidRelease, file: File, progress: (Int) -> Unit) {
        val redirected = get(release.url).use { response ->
            require(response.isRedirect)
            requireNotNull(response.request.url.resolve(requireNotNull(response.header("Location")))).also {
                require(it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
                    it.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com"))
            }
        }
        get(redirected.toString()).use { response ->
            require(response.isSuccessful)
            file.outputStream().use { output ->
                copyVerifiedApk(release, response.body.byteStream(), output, progress)
            }
        }
    }
}

internal suspend fun copyVerifiedApk(
    release: AndroidRelease, input: InputStream, output: OutputStream, progress: (Int) -> Unit
) {
    val hash = MessageDigest.getInstance("SHA-256")
    val bytes = ByteArray(65536)
    var total = 0L
    var percent = -1
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(bytes)
        if (count == -1) break
        total += count
        require(total <= release.size)
        output.write(bytes, 0, count)
        hash.update(bytes, 0, count)
        val next = (100 * total / release.size).toInt()
        if (next != percent) {
            percent = next
            progress(next)
        }
    }
    require(total == release.size)
    require(hash.digest().joinToString("") { "%02x".format(it) } == release.sha256)
}
