package dev.nuvora.player

import android.content.Context
import androidx.core.content.edit
import java.util.concurrent.TimeUnit
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject

internal val homeRows=linkedMapOf("list" to "My list","movies" to "Popular movies","series" to "Popular series",
    "newMovies" to "New movies","newSeries" to "New series")
internal val navTabs=linkedMapOf("home" to "Home","movies" to "Movies","series" to "Series","live" to "Live TV")

internal val Segment.setting get()=when(this) {
    Segment.RECAP -> "skipRecap"
    Segment.INTRO -> "skipIntro"
    Segment.CREDITS -> "skipCredits"
    Segment.PREVIEW -> "skipPreview"
}
internal val segmentSettings=Segment.entries.map { it.setting }.toSet()

internal fun TrackDefaults.portable()=mapOf("subtitleTypeOrder" to JSONArray(subtitleOrder), "audio" to audio,"subtitles" to subtitles,
    "size" to appearance.size.name,"style" to appearance.style.name,"rewind" to rewindSeconds,
    "forward" to forwardSeconds,"autoplay" to autoplay,"buffer" to buffer.name,
    "audioDelay" to video.audioMs,"subtitleDelay" to video.subtitleMs,"ratio" to video.ratio.name,
    "crop" to video.crop,"zoom" to video.zoom,"matchDisplay" to output.match.name,
    "decoder" to output.decoder.name,"passthrough" to output.passthrough) +
    Segment.entries.associate { it.setting to (skips[it] ?: SkipMode.BUTTON).name }

internal fun TrackDefaults.overlay(read:(String)->Any?)=copy(
    subtitleOrder=priorityList(read("subtitleTypeOrder"),subtitleTypes) ?: subtitleOrder,
    skips=Segment.entries.associateWith { kind ->
        val mode=read(kind.setting)
        SkipMode.entries.find { it.name==mode } ?: skips[kind] ?: SkipMode.BUTTON
    }.filterValues { it!=SkipMode.BUTTON },
    audio=read("audio") as? String ?: audio, subtitles=read("subtitles") as? String ?: subtitles,
    appearance=SubtitleAppearance(SubtitleSize.entries.find { it.name==read("size") } ?: appearance.size,
        SubtitleStyle.entries.find { it.name==read("style") } ?: appearance.style),
    rewindSeconds=read("rewind") as? Int ?: rewindSeconds, forwardSeconds=read("forward") as? Int ?: forwardSeconds,
    autoplay=read("autoplay") as? Int ?: autoplay, buffer=LiveBuffer.entries.find { it.name==read("buffer") } ?: buffer,
    video=video.copy(audioMs=(read("audioDelay") as? Int)?.takeIf { it in VideoSettings.audioRange } ?: video.audioMs,
        subtitleMs=(read("subtitleDelay") as? Int)?.takeIf {it in VideoSettings.subtitleRange} ?: video.subtitleMs,
        ratio=VideoRatio.entries.find { it.name==read("ratio") } ?: video.ratio,crop=read("crop") as? Boolean ?: video.crop,
        zoom=(read("zoom") as? Int)?.takeIf {it in VideoSettings.zoomRange} ?: video.zoom),
    output=output.copy(match=DisplayMatch.entries.find {it.name==read("matchDisplay")} ?: output.match,
        decoder=Decoder.entries.find {it.name==read("decoder")} ?: output.decoder,
        passthrough=read("passthrough") as? Boolean ?: output.passthrough))

internal class LayoutSettings(context:Context) {
    private val prefs=context.getSharedPreferences("layout",Context.MODE_PRIVATE)
    fun order(scope:String,name:String):List<String> {
        val fields=if(name=="rows")homeRows else navTabs
        return prefs.getString("$scope.$name",null)?.split(",")?.takeIf {
            it.size==fields.size && it.toSet()==fields.keys
        } ?: fields.keys.toList()
    }
    fun customized(scope:String,name:String)=prefs.contains("$scope.$name")
    fun save(scope:String,name:String,order:List<String>)=prefs.edit { putString("$scope.$name",order.joinToString(",")) }
    fun reset(scope:String,name:String)=prefs.edit { remove("$scope.$name") }
    fun apply(scope:String,name:String,array:JSONArray?) {
        if(array!=null)save(scope,name,List(array.length()){ array.getString(it) }) else reset(scope,name)
    }
}

internal class SyncEvents(private val party: Boolean = false, private val wake:()->Unit) {
    private val http by lazy { OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .pingInterval(30,TimeUnit.SECONDS).build() }
    @Volatile private var socket:WebSocket?=null
    private var current:Session?=null
    @Volatile var live=false
        private set
    @Synchronized fun connect(session:Session?, retry: Boolean = true) {
        // Backoff applies to a failed attempt with the same credentials.
        // A newly renewed session can replace an expired socket immediately.
        if (session === current && (socket != null || !retry)) return
        socket?.cancel()
        live=false
        socket=null
        current=session ?: return
        val request=Request.Builder().url(session.origin + if (party) "/api/watch-parties/events" else "/api/sync/events")
            .header("X-Nuvora-Client", clientHeader)
            .apply { if (party) header("X-Nuvora-Profile",session.selected.toString()) }
            .header("Cookie","nuvora="+session.token).build()
        val transport = if (session.origin.startsWith("http://"))
            http.newBuilder().proxy(java.net.Proxy.NO_PROXY).build() else http
        socket=transport.newWebSocket(request,object:WebSocketListener(){
            override fun onMessage(webSocket:WebSocket,text:String) {
                if(socket===webSocket && text==(if (party) "party" else "sync")) { live=true;wake() }
            }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?)=closed(webSocket)
            override fun onClosing(webSocket:WebSocket,code:Int,reason:String) {
                webSocket.close(1000,null)
                closed(webSocket)
            }
        })
    }
    @Synchronized private fun closed(connection:WebSocket) {
        if (socket !== connection) return
        val missedChange = party && live
        socket = null
        live = false
        // A party event can close an expired socket before it delivers
        // the hint. Reconcile immediately, but never loop on failed opens.
        if (missedChange) wake()
    }
}

// A socket invalidation may cover playlist visibility outside the journal.
// Only suppress idle polling. Reconcile even if a notification was lost.
internal class HomeReads {
    private var last: Long? = null
    fun due(now: Long, changed: Boolean) = changed || last?.let { now - it >= 120_000L } != false
    fun completed(now: Long) { last = now }
}
