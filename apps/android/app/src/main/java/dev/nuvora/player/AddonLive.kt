package dev.nuvora.player

import android.content.Context
import android.text.TextUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.SecretKey
import kotlinx.coroutines.*
import org.json.JSONObject

internal val Addon.liveEnabled get()="live" !in hidden &&
    (catalogs.any { it.type=="tv" } || hasPlaylist && "playlist" !in hidden)

private fun utc(pattern:String)=SimpleDateFormat(pattern,Locale.US).apply {
    timeZone=TimeZone.getTimeZone("UTC")
    isLenient=false
}

internal fun JSONObject.programme():Programme? {
    val clock=utc("yyyy-MM-dd'T'HH:mm:ssZ")
    fun time(key:String):Long? {
        val value=optString(key)
        if(!value.matches(Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?(?:Z|[+-]\d\d:\d\d)""")))return null
        val normalized=value.take(19)+if(value.endsWith("Z"))"+0000" else value.takeLast(6).replace(":","")
        return runCatching { clock.parse(normalized)!!.time/1000 }.getOrNull()
    }
    val start=time("startTime") ?: return null
    val stop=time("endTime") ?: return null
    val title=optString("title").ifBlank { optString("name") }
    if(stop<=start || title.isBlank()) return null
    return Programme(start,stop,title.take(512),optString("description").take(2048))
}

private class Station(val id:String,val name:String,val group:String,val inline:List<AddonLink>,
                      val catalog:AddonCatalog?=null,val offset:Int=0) {
    // Events can occur in Live Now as well as a sport-specific group.
    val key=syncHash(if(catalog==null)id else catalog.key+"|"+id)
}

internal data class LivePage(val catalog:AddonCatalog,val offsets:List<Int> = listOf(0)) {
    val offset get()=offsets.last()
}

private suspend fun Addon.liveRows(c:AddonCatalog,day:String?,offset:Int,limit:Int):org.json.JSONArray {
    val params=buildMap {
        if(day!=null)put("date",day)
        if(c.pages && c.extra.any { it.name=="limit" && it.options.isEmpty() })put("limit",limit.toString())
    }
    val result=AddonTransport().resource(this,"catalog","tv",c.id,c.parameters(params,offset))
    return result.getJSONArray(if(day==null)"metas" else "metasDetailed")
}

private suspend fun Addon.stations(pages:List<LivePage>,next:MutableList<LivePage>):Map<String,Station> {
    val channels=linkedMapOf<String,Station>()
    fun add(row:JSONObject,group:String,c:AddonCatalog?=null,offset:Int=0) {
        val id=row.optString("id")
        if(id.length !in 1..256 || row.optString("name").isBlank() || row.optString("type")!="tv")return
        val station=Station(id,row.getString("name"),group,row.links(this,false),c,offset)
        channels.putIfAbsent(station.key,station)
    }
    // Read one bounded page per group. Waiting for every skip page can take
    // minutes and would exhaust the guide budget before showing a channel.
    val results=coroutineScope {
        pages.map { page -> async(addonWorkers) {
            val c=page.catalog
            val day=if(c.extra.any { it.name=="date" && it.required }) {
                if(!guide)return@async null
                utc("yyyy-MM-dd").format(Date())
            } else null
            try { liveRows(c,day,page.offset,1000) }
            catch(_:Exception){ ensureActive();null }
        } }.awaitAll()
    }
    for((index,page) in pages.withIndex()) {
        val rows=results[index]
        if(page.offset>0)require(rows!=null && rows.length()>0)
        if(rows==null)continue
        val c=page.catalog
        for(i in 0 until rows.length()) {
            val row=rows.optJSONObject(i) ?: continue
            add(row,c.name,c,page.offset+i)
        }
        if(c.pages && rows.length()>0 && (rows.length()>=1000 || c.extra.none { it.name=="limit" && it.options.isEmpty() }))
            next.add(page.copy(offsets=page.offsets+(page.offset+rows.length())))
    }
    if(hasPlaylist && "playlist" !in hidden) try {
        if(proxy!=null) {
            val rows=proxy.addonResource(requireNotNull(service),"playlist").getJSONArray("metas")
            for(i in 0 until rows.length()) {
                val row=rows.optJSONObject(i) ?: continue
                add(row,row.optString("group","M3U"))
            }
        } else {
            val job=currentCoroutineContext()
            val bytes=AddonTransport().bytes(requireNotNull(playlist),8*1024*1024)
            parseLocalPlaylist(bytes.inputStream(),{job.ensureActive()}) { entry->
                if(entry.kind=="live" && channels.size<20000) {
                    val id="m3u:"+positionDigest(entry.provider,entry.group,entry.title)
                    val link=AddonLink(this,entry.url,entry.title,emptyList())
                    val channel=Station(id,entry.title,entry.group,listOf(link))
                    channels[channel.key]=channel
                }
            }
        }
    } catch(_:Exception){ currentCoroutineContext().ensureActive() }
    require(channels.size in 1..20000)
    return channels
}

// Only stable, opaque channel keys enter the guide index. Resolve URLs on tune.
internal class AddonLive private constructor(val parent:LibrarySource,private val local:LocalLibrary,
    private val addon:Addon,private val stations:Map<String,Station>,private val member:Member,
    private val scope:String,val pages:List<LivePage>,val next:List<LivePage>):LibrarySource by local {
    val sourceAddon get()=addon
    override fun me()=member.copy(canImport=false,canEdit=false)
    override fun capture(id:Int,recording:String?):Stream=throw ServerError(403)
    private var updated=0L
    private var window=""
    suspend fun schedule(start:Long,request:GuideRequest=GuideRequest(start)) {
        val catalogs=addon.catalogs.filter { it.type=="tv" && it.extra.any { field->field.name=="date" } }
        if(!addon.guide || catalogs.isEmpty())return
        val date=utc("yyyy-MM-dd")
        val days=listOf(start,start+GUIDE_WINDOW).map { date.format(Date(it*1000)) }.distinct()
        val now=System.currentTimeMillis()
        // Resolve just the guide blocks surrounding the visible channel IDs.
        // Match returned station IDs again because the publisher can reorder a page.
        val blocks=local.addonChannels(request).mapNotNull { key ->
            val station=stations[key] ?: return@mapNotNull null
            val c=station.catalog?.takeIf { it in catalogs } ?: return@mapNotNull null
            c to if(c.pages)station.offset/40*40 else 0
        }.distinct()
        if(blocks.isEmpty())return
        val signature=days.joinToString()+blocks.joinToString { it.first.key+"@"+it.second }
        if(signature==window && now-updated<900000)return
        val format=utc("yyyyMMddHHmmss Z")
        val shows=linkedMapOf<Pair<String,Long>,Programme>()
        try {
            for(day in days) for((c,offset) in blocks) {
                val page=try { addon.liveRows(c,day,offset,40) }
                    catch(_:Exception) { currentCoroutineContext().ensureActive();continue }
                for(i in 0 until page.length()) {
                    val row=page.optJSONObject(i) ?: continue
                    val key=syncHash(c.key+"|"+row.optString("id"))
                    if(key !in stations)continue
                    val videos=row.optJSONArray("videos") ?: continue
                    for(j in 0 until videos.length()) {
                        val show=videos.optJSONObject(j)?.programme() ?: continue
                        shows[key to show.start]=show
                        require(shows.size<=50000)
                    }
                }
            }
            if(shows.isEmpty())return
            val job=currentCoroutineContext()
            // Stream the same escaped XML into the validating importer. Retain
            // only one encoded block alongside the deduplicated programmes.
            val xml=sequence<ByteArray> {
                val chunk=StringBuilder("<tv>")
                var emitted=0
                for((entry,show) in shows) with(chunk) {
                    job.ensureActive()
                    require(emitted+length<16*1024*1024)
                    append("<programme channel=\"").append(entry.first).append("\" start=\"")
                    append(format.format(Date(show.start*1000))).append("\" stop=\"")
                    append(format.format(Date(show.stop*1000))).append("\"><title>")
                    append(TextUtils.htmlEncode(show.title)).append("</title><desc>")
                    append(TextUtils.htmlEncode(show.description)).append("</desc></programme>")
                    if(length>=32768) {
                        yield(toString().toByteArray())
                        emitted+=length
                        setLength(0)
                    }
                }
                yield(chunk.append("</tv>").toString().toByteArray())
            }
            local.importGuide(local.playlists().single(),PlaylistStream(xml.iterator()),{},{job.ensureActive()})
            window=signature
            updated=now
        } catch(_:Exception) { currentCoroutineContext().ensureActive() }
    }

    override fun liveStream(id:Int,playlist:Int?,resolve:(String,String)->String)=stream(id,resolve)
    override fun stream(id:Int,resolve:(String,String)->String):Stream {
        val key=local.storedAddress(id).first.substringAfterLast('/')
        val station=stations[key] ?: throw ServerError(404)
        val links=runBlocking {
            val inline=if(station.id.startsWith("m3u:") && addon.proxy!=null)
                addon.stations(emptyList(),mutableListOf())[key]?.inline.orEmpty() else station.inline
            fun List<AddonLink>.playable()=filter { it.unsupported==null }
                .distinctBy { it.url }.take(3).takeIf { it.isNotEmpty() }
            inline.playable()?.let { return@runBlocking it }
            val transport=AddonTransport(20_000)
            if(addon.supports("stream","tv",station.id)) {
                val streams=try { transport.links(addon,"tv",station.id,"stream") }
                catch(e:ServerError) { if(e.status!=404)throw e else emptyList() }
                catch(e:AddonFailure) { if(e.messageId!=R.string.addon_network)throw e else emptyList() }
                streams.playable()?.let { return@runBlocking it }
            }
            if(addon.supports("meta","tv",station.id)) {
                val item=AddonItem(station.id,"tv",station.name,null,null,emptyList())
                val meta=transport.details(addon,item).raw
                meta.links(addon,false).playable()?.let { return@runBlocking it }
                val video=meta.optJSONObject("behaviorHints")?.optString("defaultVideoId").orEmpty()
                if(video.isNotBlank() && video!=station.id && addon.supports("stream","tv",video))
                    transport.links(addon,"tv",video,"stream").playable()?.let { return@runBlocking it }
            }
            throw AddonFailure(R.string.addon_no_streams)
        }
        return tune(links)
    }

    // Only the active link reserves a slot. Keep alternatives in memory for
    // startup failures and never send a ticket to a different assignment.
    fun tune(links:List<AddonLink>):Stream {
        val link=links.first()
        require(link.source === addon && link.unsupported==null)
        val api=parent as? Connect
        val pos=Position(0.0,0)
        val stream=if(link.selection!=null)requireNotNull(api).managedPlayback(link.selection,pos) else {
            val view=AddonBrowser(member,scope,source=addon)
            val slot=api?.let { addon.service?.let(api::reserveDirect) ?: api.reserveAddon(view,link) }
            Stream(link.url,pos,slot).also { it.addon=link }
        }
        stream.liveAlternatives=links.drop(1)
        return stream
    }

    companion object {
        suspend fun open(parent:LibrarySource,db:LocalLibrary,member:Member,scope:String,addon:Addon,
                         pages:List<LivePage> = addon.catalogs.filter { it.type=="tv" }.map { LivePage(it) }):AddonLive {
            require(addon.liveEnabled)
            require(pages.all { it.catalog in addon.catalogs && it.catalog.type=="tv" })
            val next=mutableListOf<LivePage>()
            val stations=addon.stations(pages,next)
            fun clean(text:String)=text.replace(Regex("[\\p{Cc}\"]")," ").take(256)
            val list=buildString {
                append("#EXTM3U\n")
                for((key,s) in stations) {
                    append("#EXTINF:-1 tvg-id=\"").append(key).append("\" group-title=\"")
                    append(clean(s.group)).append("\",").append(clean(s.name))
                    append("\nhttps://channel.invalid/live/").append(key).append('\n')
                }
            }
            val job=currentCoroutineContext()
            val name=addon.name.take(48).takeIf { playlistName.matches(it) } ?: "Addon TV"
            db.publish(PlaylistTarget(name,db.playlists().singleOrNull(),parts=1),list.byteInputStream(),{},{job.ensureActive()})
            return AddonLive(parent,db,addon,stations,member,scope,pages,next)
        }
    }
}

internal class AddonLiveIndexes(private val context:Context,private val key:()->SecretKey) {
    private val indexes=mutableMapOf<String,LocalLibrary>()
    @Synchronized fun index(scope:String,addon:Addon):LocalLibrary {
        val name="direct-tv-"+syncHash(scope+"|"+addon.identity)
        return indexes.getOrPut(name){LocalLibrary(context,name,key)}
    }
    @Synchronized fun close(){ indexes.values.forEach { it.close() };indexes.clear() }
}
