package dev.nuvora.player

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray

// These references only rank existing sources. They never assign a connection.
internal class SourcePreferences(context:Context, private val scope:String,
    private val editable:Boolean=true,private val publish:(String,Any?)->Unit={_,_->}) {
    private val prefs=context.getSharedPreferences("source_preferences",Context.MODE_PRIVATE)
    val metadataLocked get()=!editable || prefs.getBoolean("$scope.metadataLocked",false)
    val orderLocked get()=!editable || prefs.getBoolean("$scope.orderLocked",false)

    fun seed(journal:SyncJournal) {
        if(prefs.contains("$scope.metadata"))journal.edit("metadataProvider",metadata,true)
        if(prefs.contains("$scope.order"))journal.edit("sourceOrder",JSONArray(saved()),true)
    }

    fun sync(locks:org.json.JSONObject,defaults:org.json.JSONObject?,value:(String)->Any?) {
        val provider=value("metadataProvider") as? String ?: "auto"
        val changed=provider!=metadata
        prefs.edit {
            putBoolean("$scope.metadataLocked",locks.has("metadataProvider"))
            putBoolean("$scope.orderLocked",locks.has("sourceOrder"))
            putString("$scope.metadata",provider)
            putString("$scope.order",(value("sourceOrder") as? JSONArray)?.toString())
            putString("$scope.defaultOrder",defaults?.optJSONArray("sourceOrder")?.toString())
        }
        if(changed)CinemaNetwork.clearDetails()
    }

    var metadata:String
        get()=prefs.getString("$scope.metadata","auto") ?: "auto"
        set(value) {
            if(metadataLocked)return
            prefs.edit { putString("$scope.metadata",value) }
            publish("metadataProvider",value)
            CinemaNetwork.clearDetails()
        }

    private val WatchTab.key get()=origin.name+":"+addon
    private fun saved():List<String> {
        val list=JSONArray(prefs.getString("$scope.order","[]"))
        return List(list.length()) { list.getString(it) }
    }
    fun ordered(tabs:List<WatchTab>):List<WatchTab> {
        val rank=saved().withIndex().associate { it.value to it.index }
        return tabs.sortedBy { rank[it.key] ?: Int.MAX_VALUE }
    }
    fun save(tabs:List<WatchTab>) {
        if(orderLocked)return
        // Keep any providers absent for this title in their previous slots.
        val keys=tabs.map { it.key }.distinct()
        val previous=saved()
        val remaining=keys.iterator()
        val merged=previous.map { if(it in keys)remaining.next() else it } + remaining.asSequence().toList()
        val order=JSONArray(merged)
        prefs.edit { putString("$scope.order",order.toString()) }
        publish("sourceOrder",order)
    }
    fun reset() {
        if(orderLocked)return
        prefs.edit { putString("$scope.order",prefs.getString("$scope.defaultOrder",null)) }
        publish("sourceOrder",null)
    }
}
