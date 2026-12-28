package dev.nuvora.player

import kotlinx.coroutines.*
import org.json.JSONObject

private val metadataWorkers=Dispatchers.Default.limitedParallelism(2)
internal val addonWorkers=Dispatchers.IO.limitedParallelism(4)
internal val String.imdb get()=matches(Regex("tt[0-9]{7,10}"))
internal val Film.resourceId get()=if(id.startsWith("addon:"))id.substringAfter(':').substringAfter(':') else id
internal val Addon.identity get()=service?.let { "server-"+it.first } ?: positionDigest(origin,id)
internal fun AddonItem.catalogId(source: Addon) = if (id.imdb) id else "addon:"+syncHash(source.identity)+":"+id
internal fun AddonItem.film(source:Addon):Film {
    val key=catalogId(source)
    fun art(field:String)=Cinemeta.art(raw.optString(field))
    return Film(key,name,type=="series",year?.trim()?.take(4)?.let(Discovery::year),poster=art("poster"),background=art("background"),
        description=description.orEmpty(),rating=raw.optString("imdbRating"),runtime=raw.optString("runtime"),
        genres=raw.strings("genres").joinToString(", "),credits=(raw.strings("director")+raw.strings("cast")).take(8).joinToString(", "),
        logo=art("logo"),trailer=raw.optJSONArray("trailers")?.optJSONObject(0)?.optString("source")?.takeIf { it.matches(Regex("[\\w-]{11}")) },
        episodes=raw.optJSONArray("videos")?.objectsList().orEmpty().mapNotNull { ep->
            val season=ep.optInt("season")
            val number=ep.optInt("episode",ep.optInt("number"))
            val video=ep.optString("id")
            if(season<=0 || number<=0 || video.isBlank())null else
                Installment("$key:$season:$number",season,number,ep.optString("title").ifBlank { ep.optString("name","Episode $number") },
                    Cinemeta.art(ep.optString("thumbnail")),ep.optString("description"),ep.optString("released").take(10),null)
        }.distinctBy { it.id }.sortedWith(compareBy({it.season},{it.number})))
}

internal data class AddonVideoRef(val id:String,val owner:Addon,val inline:List<AddonLink>?,val key:String)
internal data class CatalogFeed(val source:Addon,val catalog:AddonCatalog) {
    val label=source.name+" · "+catalog.name
    val key=syncHash(source.identity+"|"+catalog.key)
    suspend fun load(skip:Int,args:Map<String,String>):AddonPage=withContext(addonWorkers) {
        val params=if(catalog.pages && "limit" !in args && catalog.extra.any { it.name=="limit" && it.options.isEmpty() })
            args+("limit" to "50") else args
        AddonTransport().catalog(source,catalog,params,skip)
    }
}
internal suspend fun Cinema.catalogs()=directory.all().flatMap { addon ->
    addon.catalogs.map { CatalogFeed(addon,it) }
}

internal val AddonCatalog.standard get()=type=="movie" || type=="series"
internal val AddonCatalog.defaultRow get()=extra.none { it.required && it.name!="skip" }
internal val AddonCatalog.searchable get()=standard && extra.any { it.name=="search" } &&
    extra.none { it.required && it.name !in setOf("search","skip") }

// Non-title catalogs can contain folders, channels or unnumbered videos. Keep
// their original item, publisher and page for the addon browser on selection.
internal suspend fun Cinema.catalogTiles(feed:CatalogFeed,page:AddonPage,skip:Int,filters:Map<String,String>,
                                 entries:MutableMap<String,Pair<AddonBrowser,AddonItem>>):List<Film> {
    val source=feed.source
    val films=withContext(metadataWorkers) { page.rows.map { it.film(source) } }
    if(feed.catalog.standard)return films
    val view=AddonBrowser(member,index.scope,listOf(Installation(source)),source=source,
        service=source.service,fromShelf=true,catalog=feed.catalog,filters=filters,page=page,offsets=listOf(skip))
    return page.rows.mapIndexed { i,item ->
        val id="entry:"+feed.key+":"+item.id
        entries[id]=view to item
        films[i].copy(id=id)
    }
}

internal fun Film.fillFrom(other:Film)=copy(
    year=year?:other.year,tmdb=tmdb?:other.tmdb,poster=poster.ifBlank { other.poster },
    background=background.ifBlank { other.background },logo=logo.ifBlank { other.logo },
    description=description.ifBlank { other.description },rating=rating.ifBlank { other.rating },
    runtime=runtime.ifBlank { other.runtime },genres=genres.ifBlank { other.genres },credits=credits.ifBlank { other.credits },
    trailer=trailer?:other.trailer,episodes=if(episodes.isEmpty())other.episodes else {
        val fallback=other.episodes.associateBy { it.season to it.number }
        episodes.map { ep->fallback[ep.season to ep.number]?.let { more->
            ep.copy(image=ep.image.ifBlank { more.image },description=ep.description.ifBlank { more.description },
                date=ep.date.ifBlank { more.date },tvdb=ep.tvdb?:more.tvdb)
        } ?: ep }
    })

internal suspend fun Cinema.details(seed:Film):Film = withContext(metadataWorkers) {
    mergeDetails(seed)
}

private suspend fun Cinema.mergeDetails(seed:Film):Film = supervisorScope {
    val preference=preferences.metadata
    val automatic=preference=="auto"
    val provider=preference.removePrefix("managed:").toIntOrNull()
    // Custom identifiers belong to the originating catalog. Never forward them
    // to unrelated metadata providers when a viewer has pinned a provider.
    val owner=seed.id.takeIf { it.startsWith("addon:") }?.substringAfter(':')?.substringBefore(':')
    val useAddon=owner!=null || automatic || preference.startsWith("addon:")
    val fallback=async(start=CoroutineStart.LAZY) {
        if(!seed.id.imdb)null else runCatching { net.details(seed,automatic || provider!=null,provider) }
            .getOrElse { ensureActive();null }
    }
    if(automatic)fallback.start()
    val raw=seed.resourceId
    val stub=AddonItem(raw,seed.type,seed.title,null,null,emptyList())
    val choices=(if(useAddon)directory.all() else emptyList()).filter {
        (automatic || if(owner!=null)syncHash(it.identity)==owner else preference=="addon:"+it.identity) &&
            it.supports("meta",seed.type,raw)
    }.map { addon->
        async(addonWorkers) {
            runCatching { AddonTransport().details(addon,stub) }.getOrElse { ensureActive();null }?.let { addon to it }
        }
    }.awaitAll().filterNotNull()
    val from=choices.mapNotNull { (addon,item)->
        runCatching {
            val parsed=item.film(addon)
            val root=item.raw
            val default=root.optJSONObject("behaviorHints")?.optString("defaultVideoId").orEmpty()
            val videos=root.optJSONArray("videos")?.objectsList().orEmpty()
            for(v in videos){
                val key=if(seed.series)seed.id+":"+v.optInt("season")+":"+v.optInt("episode",v.optInt("number"))
                    else if(default.ifBlank { raw }==v.optString("id") || videos.size==1)seed.id else continue
                val id=v.getString("id")
                val inline=if(addon.enabled("stream",seed.type))v.links(addon,false).ifEmpty { null } else null
                videoIds.putIfAbsent(key,AddonVideoRef(id,addon,inline,key))
            }
            if(!seed.series) {
                val inline=if(addon.enabled("stream",seed.type))root.links(addon,false).ifEmpty { null } else null
                if(default.isNotBlank() || inline!=null)videoIds.putIfAbsent(seed.id,AddonVideoRef(default.ifBlank { raw },addon,inline,seed.id))
            }
            parsed.copy(id=seed.id,episodes=parsed.episodes.map { it.copy(id=seed.id+":"+it.season+":"+it.number) })
        }.getOrNull()
    }
    val film=if(automatic || from.isEmpty() || (seed.series && from.all { it.episodes.isEmpty() }))fallback.await() else {
        fallback.cancel()
        null
    }
    if(from.isEmpty()&&film==null&&seed.id.imdb&&seed.episodes.isEmpty()&&seed.series)error("Missing series")
    (from+listOfNotNull(film)+seed).reduce { a,b->a.fillFrom(b) }
}
