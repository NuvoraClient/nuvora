package dev.nuvora.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

internal data class CatalogSlice(
    val source: String,
    val films: List<Film>,
    val next: Int? = null,
    val entries: Map<String,Pair<AddonBrowser,AddonItem>> = emptyMap(),
    val failed: Boolean = false
)

// Each provider has its own cursor. A slow or unavailable addon must not hold
// up the built-in movie and series results, or repeat an exhausted source.
internal fun Cinema.gridPages(target: CinemaRoute, cursors: Map<String,Int>?) = channelFlow {
    val search = target.page == "Search"
    fun fetch(key: String, read: suspend (Int) -> CatalogSlice) {
        val start = if (cursors == null) 0 else cursors[key] ?: return
        launch {
            val part = try { read(start) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { CatalogSlice(key,emptyList(),failed=true) }
            send(part)
        }
    }
    if (target.feed == null) {
        val types = if (search) listOf(false,true) else listOf(target.page=="Series")
        for (series in types) {
            val key = "catalog:$series"
            fetch(key) { start ->
                val page = net.page(series,target.query,target.genre,target.year,start)
                CatalogSlice(key,page.films,(start+50).takeIf { page.more })
            }
        }
    }
    if (!search && target.feed == null) return@channelFlow
    val feeds = try { catalogs() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            send(CatalogSlice("addons",emptyList(),failed=true))
            return@channelFlow
        }
    val filters = if (search) mapOf("search" to target.query) else target.filters
    for (feed in feeds.distinctBy { it.key }) {
        if (search) {
            if ("search" in feed.source.hidden || !feed.catalog.searchable) continue
        } else if (feed.key != target.feed || !feed.catalog.standard ||
            (feed.catalog.type=="series") != (target.page=="Series")) continue
        fetch(feed.key) { start ->
            val page = feed.load(start,filters)
            val entries = mutableMapOf<String,Pair<AddonBrowser,AddonItem>>()
            val films = catalogTiles(feed,page,start,filters,entries)
            val next = (start+page.count).takeIf { page.count>0 && feed.catalog.pages }
            CatalogSlice(feed.key,films,next,entries)
        }
    }
}
