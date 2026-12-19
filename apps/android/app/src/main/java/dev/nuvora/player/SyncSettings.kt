package dev.nuvora.player

import android.app.AlertDialog
import android.content.Context
import androidx.core.content.edit
import java.util.concurrent.TimeUnit
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject

internal val homeRows=linkedMapOf("list" to "My list","movies" to "Popular movies","series" to "Popular series",
    "newMovies" to "New movies","newSeries" to "New series")
internal val navTabs=linkedMapOf("home" to "Home","movies" to "Movies","series" to "Series","live" to "Live TV")

internal fun TrackDefaults.portable()=mapOf("audio" to audio,"subtitles" to subtitles,
    "size" to appearance.size.name,"style" to appearance.style.name,"rewind" to rewindSeconds,
    "forward" to forwardSeconds,"autoplay" to autoplay,"buffer" to buffer.name)

internal fun TrackDefaults.overlay(read:(String)->Any?)=copy(
    audio=read("audio") as? String ?: audio, subtitles=read("subtitles") as? String ?: subtitles,
    appearance=SubtitleAppearance(SubtitleSize.entries.find { it.name==read("size") } ?: appearance.size,
        SubtitleStyle.entries.find { it.name==read("style") } ?: appearance.style),
    rewindSeconds=read("rewind") as? Int ?: rewindSeconds, forwardSeconds=read("forward") as? Int ?: forwardSeconds,
    autoplay=read("autoplay") as? Int ?: autoplay, buffer=LiveBuffer.entries.find { it.name==read("buffer") } ?: buffer)

internal class LayoutSettings(context:Context) {
    private val prefs=context.getSharedPreferences("layout",Context.MODE_PRIVATE)
    fun order(scope:String,name:String):List<String> {
        val fields=if(name=="rows")homeRows else navTabs
        return prefs.getString("$scope.$name",null)?.split(",")?.takeIf {
            it.size==fields.size && it.toSet()==fields.keys
        } ?: fields.keys.toList()
    }
    fun save(scope:String,name:String,order:List<String>)=prefs.edit { putString("$scope.$name",order.joinToString(",")) }
    fun reset(scope:String,name:String)=prefs.edit { remove("$scope.$name") }
    fun apply(scope:String,name:String,array:JSONArray?) {
        if(array!=null)save(scope,name,List(array.length()){ array.getString(it) })
    }
}

internal fun layoutEditor(context:Context,model:LibraryModel,present:(AlertDialog.Builder)->AlertDialog) {
    val sections=arrayOf("Home rows","Navigation tabs")
    present(AlertDialog.Builder(context).setTitle("Layout").setItems(sections) { _,section ->
        val name=if(section==0)"rows" else "tabs"
        val labels=if(section==0)homeRows else navTabs
        val order=model.order(name).toMutableList()
        fun show(focus:Int) {
            val options=order.map { labels.getValue(it) }.toTypedArray()
            present(AlertDialog.Builder(context).setTitle(sections[section]).setItems(options) { _,from ->
                present(AlertDialog.Builder(context).setTitle("Move "+options[from]+" to")
                    .setItems(options.mapIndexed { i,title -> "${i+1} · $title" }.toTypedArray()) { _,to ->
                        order.add(to,order.removeAt(from))
                        show(to)
                    }.setOnCancelListener { show(from) })
            }.setNegativeButton("Cancel",null).setNeutralButton("Reset") { _,_ ->
                order.clear(); order.addAll(labels.keys);show(0)
            }.setPositiveButton("Save") { _,_ -> model.saveLayout(name,order) }).listView.setSelection(focus)
        }
        show(0)
    }.setNegativeButton("Close",null))
}

internal class SyncEvents(private val wake:()->Unit) {
    private val http by lazy { OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .pingInterval(30,TimeUnit.SECONDS).build() }
    @Volatile private var socket:WebSocket?=null
    private var current:Session?=null
    @Volatile var live=false
        private set
    @Synchronized fun connect(session:Session?) {
        if(session===current && socket!=null)return
        socket?.cancel()
        live=false
        socket=null
        current=session ?: return
        val request=Request.Builder().url(session.origin+"/api/sync/events")
            .header("Cookie","nuvora="+session.token).build()
        socket=http.newWebSocket(request,object:WebSocketListener(){
            override fun onMessage(webSocket:WebSocket,text:String) {
                if(socket===webSocket && text=="sync") { live=true;wake() }
            }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?)=closed(webSocket)
            override fun onClosing(webSocket:WebSocket,code:Int,reason:String) {
                webSocket.close(1000,null)
                closed(webSocket)
            }
        })
    }
    @Synchronized private fun closed(connection:WebSocket) {
        if(socket===connection) { socket=null;live=false }
    }
}
