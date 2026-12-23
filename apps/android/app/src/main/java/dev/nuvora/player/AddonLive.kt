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

private class Station(val id:String,val name:String,val group:String,val inline:List<AddonLink>) {
    val key=syncHash(id)
}

private suspend fun Addon.liveRows(c:AddonCatalog,day:String?):List<JSONObject> {
    val rows=linkedMapOf<String,JSONObject>()
    var offset=0
    val params=if(day==null)emptyMap() else mapOf("date" to day)
    do {
        val result=AddonTransport().resource(this,"catalog","tv",c.id,c.parameters(params,offset))
        val page=result.getJSONArray(if(day==null)"metas" else "metasDetailed")
        val previous=rows.size
        for(i in 0 until page.length()) {
            val row=page.optJSONObject(i) ?: continue
            val key=row.optString("id")
            if(row.optString("type")=="tv" && key.length in 1..256 && row.optString("name").isNotBlank())
                rows[key]=row
        }
        if(rows.size==previous)break
        offset+=page.length()
    } while(c.pages && offset<10000)
    return rows.values.toList()
}

private suspend fun Addon.stations():Map<String,Station> {
    val channels=linkedMapOf<String,Station>()
    fun add(row:JSONObject,group:String) {
        val id=row.getString("id")
        val station=Station(id,row.getString("name"),group,row.links(this,false))
        channels.putIfAbsent(station.key,station)
    }
    for(c in catalogs.filter { it.type=="tv" }) {
        try { for(row in liveRows(c,null))add(row,c.name) }
        catch(_:Exception){ currentCoroutineContext().ensureActive() }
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
                if(entry.kind=="live" && channels.size<10000) {
                    val id="m3u:"+positionDigest(entry.provider,entry.group,entry.title)
                    val link=AddonLink(this,entry.url,entry.title,emptyList())
                    val channel=Station(id,entry.title,entry.group,listOf(link))
                    channels[channel.key]=channel
                }
            }
        }
    } catch(_:Exception){ currentCoroutineContext().ensureActive() }
    require(channels.size in 1..10000)
    return channels
}

// Only stable, opaque channel keys enter the guide index. Resolve URLs on tune.
internal class AddonLive private constructor(val parent:LibrarySource,private val local:LocalLibrary,
    private val addon:Addon,private val stations:Map<String,Station>,private val member:Member,
    private val scope:String):LibrarySource by local {
    override fun me()=member.copy(canImport=false,canEdit=false)
    override fun capture(id:Int,recording:String?):Stream=throw ServerError(403)
    private var updated=0L
    private var window=""
    suspend fun schedule(start:Long) {
        val catalogs=addon.catalogs.filter { it.type=="tv" && it.extra.any { field->field.name=="date" } }
        if(!addon.guide || catalogs.isEmpty())return
        val date=utc("yyyy-MM-dd")
        val days=listOf(start,start+GUIDE_WINDOW).map { date.format(Date(it*1000)) }.distinct()
        val now=System.currentTimeMillis()
        if(days.joinToString()==window && now-updated<900000)return
        val format=utc("yyyyMMddHHmmss Z")
        val shows=linkedMapOf<Pair<String,Long>,Programme>()
        try {
            for(day in days) for(c in catalogs) for(row in addon.liveRows(c,day)) {
                val key=syncHash(row.getString("id"))
                if(key !in stations)continue
                val videos=row.optJSONArray("videos") ?: continue
                for(i in 0 until videos.length()) {
                    val show=videos.optJSONObject(i)?.programme() ?: continue
                    shows[key to show.start]=show
                    require(shows.size<=50000)
                }
            }
            if(shows.isEmpty())return
            val xml=buildString {
                append("<tv>")
                for((entry,show) in shows) {
                    require(length<16*1024*1024)
                    append("<programme channel=\"").append(entry.first).append("\" start=\"")
                    append(format.format(Date(show.start*1000))).append("\" stop=\"")
                    append(format.format(Date(show.stop*1000))).append("\"><title>")
                    append(TextUtils.htmlEncode(show.title)).append("</title><desc>")
                    append(TextUtils.htmlEncode(show.description)).append("</desc></programme>")
                }
                append("</tv>")
            }
            val job=currentCoroutineContext()
            local.importGuide(local.playlists().single(),xml.byteInputStream(),{},{job.ensureActive()})
            window=days.joinToString()
            updated=now
        } catch(_:Exception) { currentCoroutineContext().ensureActive() }
    }

    override fun stream(id:Int,resolve:(String,String)->String):Stream {
        val key=local.storedAddress(id).first.substringAfterLast('/')
        val station=stations[key] ?: throw ServerError(404)
        val link=runBlocking {
            val inline=if(station.id.startsWith("m3u:") && addon.proxy!=null)addon.stations()[key]?.inline.orEmpty()
                else station.inline
            val rows=when {
                inline.isNotEmpty()->inline
                addon.supports("stream","tv",station.id)->AddonTransport().links(addon,"tv",station.id,"stream")
                else->emptyList()
            }
            rows.firstOrNull { it.unsupported==null } ?: throw ServerError(404)
        }
        val api=parent as? Connect
        val pos=Position(0.0,0)
        if(link.selection!=null)return requireNotNull(api).managedPlayback(link.selection,pos)
        val view=AddonBrowser(member,scope,source=addon)
        val slot=api?.let { addon.service?.let(api::reserveDirect) ?: api.reserveAddon(view,link) }
        return Stream(link.url,pos,slot).also { it.addon=link }
    }

    companion object {
        suspend fun open(parent:LibrarySource,db:LocalLibrary,member:Member,scope:String,addon:Addon):AddonLive {
            require(addon.liveEnabled)
            val stations=addon.stations()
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
            return AddonLive(parent,db,addon,stations,member,scope)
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
