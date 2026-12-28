package dev.nuvora.player

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal enum class Section { DISCOVER, SEARCH, RESULTS, SUGGESTIONS, COLLECTIONS, SAVED, CHART, DETAILS, ORGANIZE }

internal data class DiscoveryPage(
    val section: Section = Section.DISCOVER,
    val filter: Criteria = Criteria(),
    val list: CollectionName? = null,
    val chart: Chart? = null,
    val title: Card? = null,
    val offset: Int = 0,
    val items: List<Card> = emptyList(),
    val lists: List<CollectionName> = emptyList(),
    val saved: Set<String> = emptySet(),
    val parent: DiscoveryPage? = null,
    val focus: String? = null,
    val scroll: Int = 0
)

internal fun requestMetadata(request: MetadataRequest): JSONObject =
    providerJson(ServerTransport(request.origin, request.headers).request(request.path, request.body)) as JSONObject

internal suspend fun UnifiedStore.Index.discover(view: UnifiedBrowser, destination: DiscoveryPage,
    fetch: (MetadataRequest) -> JSONObject = ::requestMetadata): UnifiedBrowser {
    val card = destination.title
    val settings = settings()
    val small = settings.optBoolean("small")
    val offset = destination.offset
    val detail = destination.section == Section.DETAILS
    val folder = card?.kind == VideoKind.SHOW || card?.kind == VideoKind.SEASON
    val versions = if (detail && !folder) versions(requireNotNull(card).id,0,small) else emptyList()
    val restoring = destination.items.size > offset && offset > 0
    val items = if (restoring && destination.section == Section.SAVED)
        discover.picks(destination.list?.id ?: WATCHLIST,0,offset+UNIFIED_PAGE)
    else if (restoring) destination.items else when (destination.section) {
        Section.DISCOVER -> page(0).take(8).map { it.version.card() }
        Section.RESULTS -> browse(destination.filter,offset)
        Section.SUGGESTIONS -> browse(Criteria(),offset,recommend=true)
        Section.SAVED -> discover.picks(destination.list?.id ?: WATCHLIST,offset)
        Section.DETAILS -> if (folder) browse(Criteria(),offset,card) else emptyList()
        Section.CHART -> if (destination.items.isNotEmpty()) destination.items else {
            val chart = requireNotNull(destination.chart)
            val context = currentCoroutineContext()
            MetadataLimit.check(scope)
            MetadataProviders(settings) { context.ensureActive(); fetch(it) }.chart(chart).map {
                Card(if (chart.shows) VideoKind.SHOW else VideoKind.MOVIE,it.match,it.title,it.year,description=it.overview)
            }
        }
        else -> emptyList()
    }
    if (items.isEmpty() && offset > 0) return discover(view,destination.copy(offset=0),fetch)
    val page = destination.copy(items=items, saved=card?.let(discover::membership).orEmpty(),
        lists=if (destination.section in listOf(Section.COLLECTIONS,Section.ORGANIZE)) discover.collections() else emptyList())
    return UnifiedBrowser(view.member,scope,configured=settings.keys().asSequence().toSet(),small=small,locked=libraryLocks(view.member),
        versions=versions,discovery=page,details=when {
            detail && card != null -> details(card.id)
            destination.section == Section.DISCOVER -> items.firstOrNull()?.let { details(it.id) }
            else -> null
        })
}
