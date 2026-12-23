package dev.nuvora.player

import kotlinx.coroutines.*
import org.json.JSONObject

internal val addonWorkers=Dispatchers.IO.limitedParallelism(4)
internal val String.imdb get()=matches(Regex("tt[0-9]{7,10}"))
internal val Film.resourceId get()=if(id.startsWith("addon:"))id.substringAfter(':').substringAfter(':') else id
internal val Addon.identity get()=service?.let { "server-"+it.first } ?: positionDigest(origin,id)
internal fun AddonItem.film(source:Addon):Film {
    val key=if(id.imdb) id else "addon:"+syncHash(source.identity)+":"+id
    fun art(field:String)=Cinemeta.art(raw.optString(field))
    return Film(key,name,type=="series",year?.let(Discovery::year),poster=art("poster"),background=art("background"),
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
        AddonTransport().catalog(source,catalog,args,skip)
    }
}
internal suspend fun Cinema.catalogs()=directory.all().flatMap { addon ->
    addon.catalogs.filter { it.type=="movie" || it.type=="series" }.map { CatalogFeed(addon,it) }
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

internal suspend fun Cinema.details(seed:Film):Film = supervisorScope {
    val fallback=async { if(seed.id.imdb)runCatching { net.details(seed) }.getOrNull() else null }
    val raw=seed.resourceId
    val stub=AddonItem(raw,seed.type,seed.title,null,null,emptyList())
    val choices=directory.all().filter { it.supports("meta",seed.type,raw) }.map { addon->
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
    val film=fallback.await()
    if(from.isEmpty()&&film==null&&seed.id.imdb&&seed.episodes.isEmpty()&&seed.series)error("Missing series")
    (from+listOfNotNull(film)+seed).reduce { a,b->a.fillFrom(b) }
}
