package dev.nuvora.player

import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal class CachedDetails(val title: String, val description: String, val credit: String, val artwork: Bitmap?)

internal data class UnifiedBrowser(
    val member: Member, val scope: String, val page: List<Edition> = emptyList(), val offset: Int = 0,
    val focus: String? = null, val versions: List<Version> = emptyList(), val start: Int = 0,
    val links: AddonBrowser? = null, val linkPage: Int = 0, val selected: String? = null,
    val editing: Version? = null, val settings: Boolean = false, val configured: Set<String> = emptySet(),
    val small: Boolean = false, val details: CachedDetails? = null, val notice: Int? = null
) {
    fun back() = when {
        links != null -> copy(links = null, linkPage = 0)
        editing != null -> copy(editing = null, notice = null)
        settings -> copy(settings = false, notice = null)
        versions.isNotEmpty() -> copy(versions = emptyList(), selected = null, start = 0, details = null, notice = null)
        else -> null
    }
}

internal fun UnifiedStore.Index.list(view: UnifiedBrowser, offset: Int = view.offset): UnifiedBrowser {
    val settings = settings()
    val rows = page(offset)
    return UnifiedBrowser(view.member, scope, if (rows.isEmpty() && offset > 0) page(0) else rows,
        if (rows.isEmpty()) 0 else offset, view.focus, configured = settings.keys().asSequence().toSet(),
        small = settings.optBoolean("small"))
}

internal fun UnifiedStore.Index.open(view: UnifiedBrowser, row: Version, start: Int = 0): UnifiedBrowser {
    val versions = versions(row.group, start, view.small)
    require(versions.isNotEmpty())
    val details = cached(row.group)?.let { data ->
        val image = (data.opt("art") as? String)?.let {
            readImage(Base64.decode(it, Base64.NO_WRAP).inputStream(), 512)
        }
        CachedDetails(data.getString("title"), data.getString("description"), data.getString("credit"), image)
    }
    return view.copy(versions = versions, focus = row.group, selected = null, editing = null, start = start, details = details, notice = null)
}

internal fun UnifiedStore.Index.updateSettings(changes: Map<String, String>, clear: Boolean) {
    val data = if (clear) JSONObject() else settings()
    for ((key, input) in changes) {
        val value = input.trim()
        if (value.isEmpty()) continue
        if (value == "-") { data.remove(key); continue }
        require(value.length <= 2048 && value.all { it.code in 33..126 })
        data.put(key, when (key) {
            "language" -> value.also { require(it.matches(Regex("[a-z]{2}(-[A-Z]{2})?"))) }
            "imdbOrigin" -> mediaOrigin(value)
            else -> value
        })
    }
    if (changes["imdbOrigin"]?.isNotEmpty() == true && changes["imdb"].isNullOrBlank()) data.remove("imdb")
    require(data.has("imdbOrigin") == data.has("imdb"))
    configure(data)
}

private object MetadataLimit {
    private val last = mutableMapOf<String, Long>()
    @Synchronized fun check(scope: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - (last[scope] ?: -2000) < 2000) throw AddonFailure(R.string.throttled)
        last[scope] = now
    }
}

internal suspend fun UnifiedStore.Index.lookup(view: UnifiedBrowser,
    fetch: (MetadataRequest) -> JSONObject = {
        providerJson(ServerTransport(it.origin, it.headers).request(it.path, it.body)) as JSONObject
    }, image: suspend (String) -> Bitmap = ::downloadArtwork): UnifiedBrowser {
    val row = view.versions.first()
    val context = currentCoroutineContext()
    MetadataLimit.check(scope)
    val result = MetadataProviders(settings()) { context.ensureActive(); fetch(it) }.lookup(row.match, row.episode)
    val data = JSONObject().put("title", result.title).put("description", result.description).put("credit", result.credit)
    for (url in result.images) {
        try {
            val art = image(url)
            val bytes = ByteArrayOutputStream()
            require(art.compress(Bitmap.CompressFormat.JPEG, 82, bytes) && bytes.size() <= 350000)
            data.put("art", Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP))
            break
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { continue }
    }
    val missing = result.images.isNotEmpty() && !data.has("art")
    if (missing || result.partial) {
        val previous = cached(row.group)
        if (!data.has("art")) previous?.opt("art")?.let { data.put("art", it) }
        if (result.title.isBlank() && previous != null) {
            for (field in listOf("title", "description", "credit")) data.put(field, previous.getString(field))
        }
        require(result.title.isNotBlank() || data.has("art"))
    }
    context.ensureActive()
    cache(row.group, data)
    return open(view, row, view.start).copy(notice = if (missing || result.partial) R.string.metadata_partial else null)
}
