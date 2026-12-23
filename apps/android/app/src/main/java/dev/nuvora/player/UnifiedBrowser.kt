package dev.nuvora.player

import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal class CachedDetails(val title: String, val description: String, val credit: String, val artwork: Bitmap?,
                             val fields: JSONObject = JSONObject())

internal data class UnifiedBrowser(
    val member: Member, val scope: String, val page: List<Edition> = emptyList(), val offset: Int = 0,
    val focus: String? = null, val versions: List<Version> = emptyList(), val start: Int = 0,
    val links: AddonBrowser? = null, val linkPage: Int = 0, val selected: String? = null,
    val editing: Version? = null, val settings: Boolean = false, val configured: Set<String> = emptySet(),
    val small: Boolean = false, val details: CachedDetails? = null, val notice: Int? = null,
    val discovery: DiscoveryPage? = null, val fromCatalog:Boolean=false, val playing:CatalogPlay?=null,
    val locked:Set<String> = emptySet()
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
        small = settings.optBoolean("small"), locked=libraryLocks(view.member))
}

internal fun UnifiedStore.Index.open(view: UnifiedBrowser, row: Version, start: Int = 0): UnifiedBrowser {
    val versions = versions(row.group, start, view.small)
    require(versions.isNotEmpty())
    return view.copy(versions = versions, focus = row.group, selected = null, editing = null, start = start,
        details = details(row.group), notice = null)
}

internal fun UnifiedStore.Index.details(work: String): CachedDetails? =
    cached(work)?.let { data ->
        val image = (data.remove("art") as? String)?.let {
            readImage(Base64.decode(it, Base64.NO_WRAP).inputStream(), 512)
        }
        CachedDetails(data.optString("title"), data.optString("description"), data.optString("credit"), image, data)
    }


internal fun UnifiedStore.Index.libraryLocks(member:Member):Set<String> {
    val policy=journal.state().optJSONObject("locks")
    return setOf("language","small").filterTo(mutableSetOf()) { !member.canEdit || policy?.has(it)==true }
}

internal fun UnifiedStore.Index.updateSettings(changes: Map<String, String>, clear: Boolean) {
    val saved=settings()
    val data = if (clear) JSONObject() else saved
    val policy=journal.state().optJSONObject("locks")
    val locked=policy?.has("language")==true
    if(clear)for(key in listOf("small","language"))if(policy?.has(key)==true)data.put(key,saved.opt(key))
    for ((key, input) in changes) {
        if(locked && key=="language")continue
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
    if(!locked && (clear || !changes["language"].isNullOrBlank()))journal.edit("language",data.opt("language"))
}

internal object MetadataLimit {
    private val last = mutableMapOf<String, Long>()
    @Synchronized fun check(scope: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - (last[scope] ?: -2000) < 2000) throw AddonFailure(R.string.throttled)
        last[scope] = now
    }
}

internal suspend fun UnifiedStore.Index.lookup(view: UnifiedBrowser,
    fetch: (MetadataRequest) -> JSONObject = ::requestMetadata,
    image: suspend (String) -> Bitmap = ::downloadArtwork): UnifiedBrowser {
    val card = view.discovery?.title ?: view.versions.first().card()
    val context = currentCoroutineContext()
    MetadataLimit.check(scope)
    val providers = MetadataProviders(settings()) { context.ensureActive(); fetch(it) }
    val result = when (card.kind) {
        VideoKind.SHOW, VideoKind.SEASON -> providers.series(card.match,card.season)
        else -> providers.lookup(card.match,card.kind == VideoKind.EPISODE)
    }
    val data = result.fields.put("title", result.title).put("description", result.description).put("credit", result.credit)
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
        val previous = cached(card.id)
        if (!data.has("art")) previous?.opt("art")?.let { data.put("art", it) }
        if (result.title.isBlank() && previous != null) {
            for (field in previous.keys()) if (field != "art") data.put(field, previous.get(field))
        }
        require(result.title.isNotBlank() || data.has("art"))
    }
    context.ensureActive()
    cache(card.id, data)
    return view.copy(details = details(card.id), notice = if (missing || result.partial) R.string.metadata_partial else null)
}
