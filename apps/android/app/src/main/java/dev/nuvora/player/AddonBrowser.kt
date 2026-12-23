package dev.nuvora.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal data class AddonBrowser(
    val member: Member, val scope: String,
    val rows: List<Installation> = emptyList(),
    val form: Boolean = false, val preview: Addon? = null, val replacing: Addon? = null,
    val source: Addon? = null, val catalog: AddonCatalog? = null,
    val filters: Map<String, String> = emptyMap(), val offsets: List<Int> = listOf(0),
    val page: AddonPage? = null, val item: AddonItem? = null, val video: AddonVideo? = null,
    val streams: List<AddonLink> = emptyList(), val captions: List<AddonLink> = emptyList(),
    val caption: AddonLink? = null, val progress: Long = 0,
    val service:Pair<Int,Int>?=null, val fromShelf:Boolean=false,
    val focus: Int = 0, val notice: Int? = null, val issues: List<String> = emptyList()
) {
    val active get() = rows.filter { it.enabled }.map { it.addon }
    fun root() = AddonBrowser(member, scope, rows, focus = rows.indexOfFirst { it.addon == source }.coerceAtLeast(0))
    fun back(): AddonBrowser? = when {
        preview != null -> copy(preview = null, form = true, notice = null)
        form && replacing != null -> root().copy(source = replacing, focus = 0)
        video != null -> copy(video = null, streams = emptyList(), captions = emptyList(), caption = null,
            focus = item?.videos?.indexOf(video)?.coerceAtLeast(0) ?: 0, notice = null, issues = emptyList())
        item != null -> copy(item = null, focus = page?.rows?.indexOfFirst { it.id == item.id } ?: 0,
            notice = null, issues = emptyList())
        page != null && catalog?.extra?.any { it.name != "skip" } == true ->
            copy(page = null, offsets = listOf(0), notice = null, focus = 0)
        service!=null || fromShelf -> null
        catalog != null -> root().copy(source = source, focus = source?.catalogs?.indexOf(catalog) ?: 0)
        source != null || form -> root()
        else -> null
    }
    fun key(store: AddonStore) = store.progressKey(scope, requireNotNull(source),
        requireNotNull(item).type, requireNotNull(video).id)
    fun origins(stream: AddonLink) = listOfNotNull(source?.origin, stream.source.origin, caption?.source?.origin).distinct()
}

internal class AddonActions(
    private val store: AddonStore, private val current: () -> AddonBrowser?,
    private val show: (AddonBrowser) -> Unit,
    private val transport: AddonTransport = AddonTransport(),
    private val preference: (String)->String = { "auto" },
    private val run: (AddonBrowser, suspend () -> AddonBrowser) -> Unit,
) {
    private val workers = Dispatchers.IO.limitedParallelism(4)

    fun open(root: AddonBrowser) {
        run(root) { root.root().copy(rows = store.read(root.scope)) }
    }

    private fun change(view: AddonBrowser, op: suspend () -> AddonBrowser) {
        run(view) {
            val result = op()
            currentCoroutineContext().ensureActive()
            if (view.service==null && view.rows != result.rows) store.save(view.scope, result.rows)
            result
        }
    }

    fun clear() {
        val view = current() ?: return
        change(view) {
            store.clearPositions(view.scope)
            view.root().copy(notice = R.string.addon_cleared)
        }
    }

    fun form() {
        val view = current() ?: return
        if (view.source != null && view.rows.none { it.addon == view.source }) return
        show(view.root().copy(form = true, replacing = view.source))
    }
    fun review(url: String) {
        val view = current() ?: return
        change(view) {
            val address = addonAddress(url.trim())
            val addon = transport.manifest(address)
            view.replacing?.let { require(it.id == addon.id && it.origin == addon.origin) }
            if (view.rows.any { it.addon != view.replacing && (it.addon.id == addon.id || it.addon.address == address) })
                throw AddonFailure(R.string.addon_duplicate)
            view.root().copy(preview = view.replacing?.let { addon.configured(it.hidden,it.playlist) } ?: addon, replacing = view.replacing)
        }
    }

    fun configure(source:Addon,disabled:Set<String>,playlist:String?) {
        val view=current() ?: return
        val fresh=source.configured(disabled,playlist)
        if(view.preview===source)show(view.copy(preview=fresh))
        else if(view.rows.any { it.addon===source }) change(view){
            view.copy(source=fresh, rows=view.rows.map { if(it.addon===source)it.copy(addon=fresh) else it })
        }
    }

    fun install() {
        val view = current() ?: return
        val addon = view.preview ?: return
        change(view) {
            val rows = if (view.replacing == null) view.rows + Installation(addon) else view.rows.map {
                if (it.addon == view.replacing) Installation(addon, it.enabled) else it
            }
            view.root().copy(rows = rows, source = addon, focus = 0)
        }
    }

    fun manage(source: Addon) {
        val view = current() ?: return
        if (view.rows.any { it.addon === source }) show(view.root().copy(source = source, focus = 0))
    }

    enum class Edit { UPDATE, TOGGLE, UP, DOWN, REMOVE }
    fun edit(action: Edit) {
        val view = current() ?: return
        val row = view.rows.firstOrNull { it.addon == view.source } ?: return
        change(view) {
            val rows = view.rows.toMutableList()
            val index = rows.indexOf(row)
            var source = row.addon
            var notice: Int? = null
            when (action) {
                Edit.REMOVE -> rows.removeAt(index)
                Edit.TOGGLE -> rows[index] = row.copy(enabled = !row.enabled)
                Edit.UP, Edit.DOWN -> {
                    val target = index + if (action == Edit.UP) -1 else 1
                    require(target in rows.indices)
                    rows.add(target, rows.removeAt(index))
                }
                Edit.UPDATE -> {
                    try {
                        val fresh = transport.manifest(source.address).configured(source.hidden,source.playlist)
                        require(fresh.id == source.id)
                        source = fresh
                        rows[index] = Installation(source, row.enabled)
                        notice = R.string.addon_updated
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        rows[index] = row.copy(failed = true)
                        notice = (e as? AddonFailure)?.messageId ?: R.string.addon_invalid
                    }
                }
            }
            view.root().copy(rows = rows, source = source.takeUnless { action == Edit.REMOVE },
                notice = notice, focus = 0)
        }
    }

    fun choose(catalog: AddonCatalog) {
        val view = current() ?: return
        if (view.source !in view.active || catalog !in view.source?.catalogs.orEmpty()) return
        val next = view.copy(catalog = catalog, focus = 0, notice = null)
        if (catalog.extra.any { it.name != "skip" }) show(next)
        else browse(next)
    }

    fun browse(view: AddonBrowser, filters: Map<String, String> = view.filters, step: Int = 0) {
        val catalog = view.catalog ?: return
        val source = view.source ?: return
        if (source !in view.active || current()?.source !== source) return
        val offsets = when {
            step > 0 -> view.offsets + (view.offsets.last() + requireNotNull(view.page).count)
            step < 0 -> view.offsets.dropLast(1)
            else -> listOf(0)
        }
        change(view) {
            val page = try { transport.catalog(source, catalog, filters, offsets.last()) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                return@change view.copy(filters = filters, rows = view.rows.map {
                    if (it.addon == source) it.copy(failed = true) else it
                }, notice = (e as? AddonFailure)?.messageId ?: R.string.addon_invalid)
            }
            view.copy(page = page, filters = filters, offsets = offsets, focus = 0, notice = null,
                rows = view.rows.map { if (it.addon == source) it.copy(failed = false, success = System.currentTimeMillis()) else it })
        }
    }

    // Tasks run independently. awaitAll retains the configured order regardless of response time.
    private suspend fun <T> collect(sources: List<Addon>, issues: MutableSet<Addon>,
                                    read: suspend (Addon) -> T): List<T> = coroutineScope {
        sources.map { source -> async(workers) {
            val result = try { withTimeoutOrNull(6000) { read(source) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            if (result == null) synchronized(issues) { issues.add(source) }
            result
        } }.awaitAll().filterNotNull()
    }

    private fun AddonBrowser.checked(attempted: List<Addon>, failures: Set<Addon>) = copy(
        issues = attempted.filter { it in failures }.map { it.name },
        rows = rows.map {
            when (it.addon) {
                in failures -> it.copy(failed = true)
                in attempted -> it.copy(failed = false, success = System.currentTimeMillis())
                else -> it
            }
        }
    )

    fun details(item: AddonItem) {
        val view = current() ?: return
        if (item !in view.page?.rows.orEmpty()) return
        change(view) {
            val issues = mutableSetOf<Addon>()
            val selected=preference(view.scope)
            val sources = view.active.filter {
                it.supports("meta",item.type,item.id) && when {
                    selected=="auto" -> true
                    !item.id.imdb -> it===view.source
                    else -> selected=="addon:"+it.identity
                }
            }
            val matches = collect(sources, issues) {
                transport.details(it, item)
            }
            val meta = matches.firstOrNull() ?: item
            val source=matches.firstOrNull()?.let { result ->
                // Keep sealed inline streams bound to the publisher that supplied them.
                result.publisher
            } ?: view.source
            val videos=matches.firstOrNull { it.videos.isNotEmpty() }?.videos ?: item.videos
            val fallback=if(videos.isNotEmpty() || source==null)videos else {
                val default=meta.raw.optJSONObject("behaviorHints")?.optString("defaultVideoId").orEmpty()
                val inline=if(source.enabled("stream",item.type))meta.raw.links(source,false) else emptyList()
                if(default.isBlank() && inline.isEmpty())emptyList()
                else listOf(AddonVideo(default.ifBlank { item.id },meta.name,inline))
            }
            view.checked(sources, issues).copy(item = AddonItem(item.id, item.type, meta.name, meta.description ?: item.description,
                meta.year ?: item.year, fallback,meta.raw),
                focus = 0, notice = null)
        }
    }

    fun resolve(video: AddonVideo) {
        val view = current() ?: return
        val item = view.item ?: return
        if (video !in item.videos && (item.videos.isNotEmpty() || video.id != item.id)) return
        change(view) {
            val issues = mutableSetOf<Addon>()
            suspend fun resources(key: String) = collect(view.active.filter {
                it.supports(key, item.type, video.id)
            }, issues) { transport.links(it, item.type, video.id, key) }.flatten()
            val (streams, captions) = coroutineScope {
                val text = async { resources("subtitles") }
                if(video.inline.isNotEmpty()) emptyList<AddonLink>() to text.await() else resources("stream") to text.await()
            }
            val sources = view.active.filter {
                it.supports("stream", item.type, video.id) || it.supports("subtitles", item.type, video.id)
            }
            val order = view.active
            val links = (streams + video.inline).sortedBy { order.indexOf(it.source) }.distinctBy { it.source to it.url }
            val next = view.checked(sources, issues).copy(video = video, streams = links,
                captions = (captions + links.flatMap { it.captions }).distinctBy { it.url }.take(500),
                caption = null, focus = 0, notice = null)
            next.copy(progress = if (item.type == "tv") 0 else store.position(next.key(store)))
        }
    }

    fun select(caption: AddonLink?) {
        val view = current() ?: return
        if (caption == null || caption in view.captions) show(view.copy(caption = caption, notice = null))
    }
}
