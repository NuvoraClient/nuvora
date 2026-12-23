package dev.nuvora.player

import kotlinx.coroutines.*
import org.json.JSONObject

internal val shelfSources=homeRows+linkedMapOf(
    "trendingMovies" to "Trending movies · TMDB","trendingSeries" to "Trending series · TMDB",
    "next" to "Next up","recommended" to "Recommended","history" to "History","favorites" to "Favorites",
    "liveHistory" to "Recent channels","liveFavorites" to "Favorite channels","now" to "On now","upcoming" to "Up next",
    "collection" to "Collection","addon" to "Addon catalog","server" to "Media server library",
    "vod" to "Playlist movies","shows" to "Playlist series","added" to "Recently added")
internal val selectableSources=setOf("collection","addon","server","vod","shows","now","upcoming","liveFavorites")
internal data class ShelfSource(val id:String,val name:String,val fields:List<AddonExtra> = emptyList(),
    val addon:AddonBrowser?=null,val server:ServerBrowser?=null,val playlist:Int?=null,val collection:String?=null,
    val parentRef:String?=null)
internal fun JSONObject.references()=optJSONArray("refs")?.let { values->List(values.length()){values.getString(it)} }.orEmpty()
internal suspend fun Cinema.sourcesFor(type:String,model:LibraryModel):List<ShelfSource> = withContext(Dispatchers.IO) {
    val scope=index.scope
    when(type) {
        "collection" -> index.discover.collections().map { ShelfSource(syncHash(it.id),it.name,collection=it.id) }
        "addon" -> {
            if(api is Connect)return@withContext api.services().filter {
                it.optBoolean("enabled") && it.optString("mode")=="direct" && it.optString("kind")=="addon"
            }.flatMap { row ->
                try {
                    val id=row.getInt("id")
                    val request=api.directService(id)
                    val addon=AddonTransport().manifest(request.getString("url"))
                    val parent=syncHash(row.getString("connectionRef"))
                    val view=AddonBrowser(member,scope,listOf(Installation(addon)),source=addon,service=id to request.getInt("revision"))
                    addon.catalogs.map { catalog ->
                        ShelfSource(syncHash(listOf(parent,catalog.type,catalog.id).joinToString("|")),
                            row.getString("label")+" · "+catalog.name,catalog.extra.filter { it.name!="skip" },
                            addon=view.copy(catalog=catalog),parentRef=parent)
                    }
                } catch(e:CancellationException){throw e}
                catch(_:Exception){emptyList()}
            }
            val view=AddonBrowser(member,scope,addons.read(scope))
            view.active.flatMap { addon -> addon.catalogs.map { catalog ->
                ShelfSource(syncHash(listOf(addon.origin,addon.id,catalog.type,catalog.id).joinToString("|")),
                    "${addon.name} · ${catalog.name} · ${catalog.type}",catalog.extra.filter { it.name!="skip" },
                    addon=view.copy(source=addon,catalog=catalog))
            } }
        }
        "server" -> {
            if(api is Connect) {
                val indexed=api.playlists().filter { it.enabled && it.connectionKind in setOf("plex","jellyfin","emby","webdav","smb") }.map {
                    ShelfSource(syncHash(it.connectionRef ?: it.handle),it.name,playlist=it.id)
                }
                val devices=api.services().filter {
                    it.optBoolean("enabled") && it.optString("mode")=="direct" && it.optString("kind") in setOf("plex","jellyfin","emby")
                }.flatMap { row ->
                    try {
                        val account=api.directAccount(row)
                        val parent=syncHash(row.getString("connectionRef"))
                        val libraries=account.api.libraries()
                        libraries.map { library ->
                            ShelfSource(syncHash(parent+"|"+library.id),account.label+" · "+library.name,
                                server=ServerBrowser(member,scope,account=account,libraries=libraries,library=library),parentRef=parent)
                        }
                    } catch(e:CancellationException){throw e}
                    catch(_:Exception){emptyList()}
                }
                return@withContext indexed+devices
            }
            val accounts=model.serverAccounts.read(scope)
            accounts.flatMap { account ->
                val libraries=runCatching { account.api.libraries() }.getOrDefault(emptyList())
                libraries.map { library ->
                    ShelfSource(syncHash("${account.system}|${account.origin}|${library.id}"),"${account.label} · ${library.name}",
                        server=ServerBrowser(member,scope,accounts,account,libraries,library))
                }
            }
        }
        else -> api.playlists().filter {
            it.enabled && !it.radioOnly && (type !in setOf("now", "upcoming", "liveFavorites") ||
                it.isPlaylist && it.parts.includes("live"))
        }.map {
            ShelfSource(syncHash(it.connectionRef ?: it.handle.ifBlank { it.id.toString() }),it.name,playlist=it.id)
        }
    }
}
internal data class ShelfTile(val id:String,val title:String,val film:Film?=null,val detail:String="",
    val station:Title?=null,val art:String?=null,val choices:List<ShelfTile> = emptyList(),val click:(()->Unit)?=null)
internal data class ShelfBatch(val tiles:List<ShelfTile>,val more:Boolean=false)
private val feedWorkers=Dispatchers.IO.limitedParallelism(3)

internal suspend fun Cinema.nextUp(): List<CatalogPlay> = withContext(feedWorkers) {
    val today=java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.US).format(java.util.Date())
    index.completedSeries().map { point ->
        async {
            val film=runCatching { net.details(point.film) }.getOrNull() ?: return@async null
            val completed=index.episodeProgress(film).filterValues { it==1f }.keys
            val next=point.copy(film=film).next(today,completed) ?: return@async null
            val play=CatalogPlay(film,next)
            val position=index.position(play)
            play.takeUnless { position?.watched==true || (position?.seconds ?: 0.0)>0 }
        }
    }.awaitAll().filterNotNull()
}

// Each provider owns its cursor. Save opaque references in the layout, never links or login fields.
internal class ShelfFeed(private val definition:JSONObject,private val cinema:Cinema,
    private val model:LibraryModel,private val home:Screen.Home) {
    private val type=definition.getString("source")
    private val query=definition.optString("filter")
    private val index=cinema.index
    private val api=cinema.api
    private val cursors=mutableMapOf<String,Int>()
    private var sources:List<ShelfSource>?=null
    private val seen=mutableSetOf<String>()
    private val lastPage=mutableMapOf<String,List<String>>()
    private val showQuality=model.style.optBoolean("quality",true)
    private val finished=mutableSetOf<String>()
    private val now=System.currentTimeMillis()/1000
    private fun tile(f:Film)=ShelfTile(f.id,f.title,f)
    private suspend fun saved(card:Card):ShelfTile {
        if(card.match.matches(Regex("tt[0-9]{7,10}")) && card.kind in listOf(VideoKind.MOVIE,VideoKind.SHOW)) {
            val film=Film(card.match,card.title,card.kind==VideoKind.SHOW,card.year)
            return tile(runCatching { cinema.net.details(film) }.getOrDefault(film))
        }
        return ShelfTile(card.id,card.title,detail=card.year?.toString().orEmpty()) { model.openCard(card) }
    }
    private fun station(item:Title,show:Programme?=null,playlist:Int?=null):ShelfTile {
        return ShelfTile("station-${item.id}",show?.title ?: item.title,detail=if(show!=null)item.title else item.group,station=item) {
            if(type=="upcoming" && show!=null)model.enterLive(GuidePosition(playlist=playlist,anchor=item.id,time=show.start))
            else model.play(item)
        }
    }
    private suspend fun fetch(source:ShelfSource):List<ShelfTile> {
        val id=source.id
        val offset=cursors[id] ?: 0
        fun advance(next:Int?) {
            if(next==null || next<=offset)finished.add(id) else cursors[id]=next
        }
        return when(type) {
            "movies","series","newMovies","newSeries" -> {
                val year=definition.optInt("year").takeIf { it>0 } ?: if(type.startsWith("new"))
                    java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) else null
                val genre=definition.optString("genre")
                val page=cinema.net.page(type.endsWith("eries"),query,genre,year,offset)
                advance((offset+50).takeIf { page.more })
                // Cinemeta accepts one remote filter, in search, year, genre order.
                page.films.filter {
                    (query.isBlank() || year==null || it.year==year) &&
                        (genre.isBlank() || (query.isBlank() && year==null) || it.genres.contains(genre,true))
                }.map(::tile)
            }
            "list","collection","recommended" -> {
                val cards=if(type=="recommended")index.browse(Criteria(),offset,recommend=true)
                    else index.discover.picks(source.collection ?: WATCHLIST,offset)
                advance((offset+UNIFIED_PAGE).takeIf { cards.size>UNIFIED_PAGE })
                cards.take(UNIFIED_PAGE).map { saved(it) }
            }
            "trendingMovies","trendingSeries" -> {
                val chart=if(type=="trendingMovies")Chart.TRENDING_MOVIES else Chart.TRENDING_SHOWS
                val request=DiscoveryPage(Section.CHART,chart=chart)
                val page=index.discover(UnifiedBrowser(home.member,index.scope),request)
                advance(null)
                page.discovery?.items.orEmpty().map { saved(it) }
            }
            "next" -> {
                advance(null)
                val episodes=cinema.nextUp().map { play ->
                    val next=requireNotNull(play.episode)
                    ShelfTile(next.id,play.film.title,play.film,"S${next.season}E${next.number} · ${next.title}",art=next.image) {
                        model.openNext(play.film,next)
                    }
                }
                episodes+home.shelves.history.filter { it.kind=="episode" && it.watched && index.linked(it.id)==null }
                    .mapNotNull { index.nextEpisode(it.id) }.map { saved(it) }
            }
            "addon" -> {
                val view=requireNotNull(source.addon)
                val catalog=requireNotNull(view.catalog)
                val fields=definition.optJSONObject("filters")?.optJSONObject(id) ?: JSONObject()
                val filters=fields.keys().asSequence().associateWith { fields.getString(it) }
                val page=AddonTransport().catalog(requireNotNull(view.source),catalog,filters,offset)
                advance((offset+page.count).takeIf { catalog.pages })
                val browser=view.copy(filters=filters,page=page,offsets=listOf(offset))
                page.rows.map { entry ->
                    if(entry.id.matches(Regex("tt[0-9]{7,10}")) && entry.type in listOf("movie","series"))
                        tile(Film(entry.id,entry.name,entry.type=="series",entry.year?.let(Discovery::year),description=entry.description.orEmpty()))
                    else ShelfTile("${entry.type}:${entry.id}",entry.name,detail=source.name) { model.openAddonShelf(browser,entry) }
                }
            }
            "server" -> {
                if(source.playlist!=null){
                    val page=api.library(Filter(query=query,after=offset,playlist=source.playlist))
                    advance(page.next)
                    return page.items.map { station(it) }
                }
                val view=requireNotNull(source.server)
                val page=requireNotNull(view.account).api.page(requireNotNull(view.library),offset)
                advance((offset+1).takeIf { page.more })
                page.videos.map { video ->
                    val quality=video.cuts.maxOfOrNull { it.height }?.takeIf { it>0 && showQuality }
                    ShelfTile(video.match ?: "$id:${video.id}",video.name,detail=listOfNotNull(source.name,quality?.let { "${it}p" }).joinToString(" · "),
                        station=video.title()) { model.openServerShelf(view.copy(page=offset,rows=page,selected=video.id)) }
                }
            }
            "now","upcoming","liveFavorites" -> {
                val page=api.timeline(GuideRequest(now,offset,type=="liveFavorites",source.playlist,nowNext=true))
                advance(page.next)
                page.items.mapNotNull { item ->
                    val show=if(type=="upcoming")item.guide.firstOrNull { it.start>now } else item.programmeAt(now)
                    if(type=="upcoming" && show==null)null else station(item,show,source.playlist)
                }
            }
            "shows","vod" -> {
                if(type=="shows" && offset==0 && source.playlist!=null) {
                    val shows=api.shows(source.playlist,query,0)
                    if(shows.isNotEmpty()){
                        seriesFeeds.add(id)
                        advance(50.takeIf { shows.size>=50 })
                        return shows.map { showTile(it) }
                    }
                }
                if(type=="shows" && offset>0 && id in seriesFeeds){
                    val shows=api.shows(requireNotNull(source.playlist),query,offset)
                    advance((offset+50).takeIf { shows.size>=50 })
                    return shows.map { showTile(it) }
                }
                val page=api.library(Filter(if(type=="vod")"vod" else "episode",query,offset,source.playlist))
                advance(page.next)
                page.items.map { station(it) }
            }
            else -> {
                advance(null)
                val rows=home.shelves
                when(type) {
                    "history" -> rows.history
                    "favorites" -> rows.favorites
                    "liveHistory" -> rows.liveHistory
                    else -> rows.recent.filter { it.canResume }
                }.map { station(it) }
            }
        }
    }
    private val seriesFeeds=mutableSetOf<String>()
    private fun showTile(show:ProviderShow)=ShelfTile("${show.playlist}:${show.ref}",show.title,detail=show.category,art=show.poster) {
        model.openShow(cinema,show)
    }
    suspend fun next():ShelfBatch=withContext(feedWorkers) {
        val refs=definition.references()
        val inputs=sources ?: (if(refs.isNotEmpty() || type in setOf("addon","collection","server","shows"))
            cinema.sourcesFor(type,model).filter { refs.isEmpty() || it.id in refs || it.parentRef in refs }
            else listOf(ShelfSource("all","All"))).also { sources=it }
        require(inputs.isNotEmpty())
        val tiles=mutableListOf<ShelfTile>()
        var succeeded=false
        for(input in inputs.filter { it.id !in finished }){
            ensureActive()
            try {
                val page=fetch(input)
                val ids=page.map { it.id }
                if(page.isNotEmpty() && lastPage.put(input.id,ids)==ids)finished.add(input.id)
                else tiles+=page
                succeeded=true
            } catch(e:CancellationException){ throw e }
            catch(_:Exception){ finished.add(input.id) }
        }
        check(succeeded)
        val filtered=if(query.isBlank() || type in listOf("movies","series","newMovies","newSeries","shows","vod"))tiles else
            tiles.filter { it.title.contains(query,true)||it.detail.contains(query,true) }
        val rows=filtered.groupBy { it.id }.mapNotNull { (id,matches) ->
            if(!seen.add(id))return@mapNotNull null
            val first=matches.first()
            if(type in listOf("server","addon") && matches.size>1 && matches.all { it.click!=null })
                first.copy(choices=matches,detail="${matches.size} sources")
            else first
        }
        val ordered=when(definition.optString("sort")) {
            "Title" -> rows.sortedBy { it.title.lowercase() }
            "Newest" -> rows.sortedByDescending { it.film?.year ?: Discovery.year(it.title) }
            "Oldest" -> rows.sortedBy { it.film?.year ?: Discovery.year(it.title) }
            else -> rows
        }
        ShelfBatch(ordered,inputs.any { it.id !in finished })
    }
}
