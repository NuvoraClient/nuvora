package dev.nuvora.player

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray

// Preferences are local to one profile and do not modify assignments or credentials.
internal class SourcePreferences(context:Context, private val scope:String) {
    private val prefs=context.getSharedPreferences("source_preferences",Context.MODE_PRIVATE)
    var metadata:String
        get()=prefs.getString("$scope.metadata","auto") ?: "auto"
        set(value) {
            prefs.edit { putString("$scope.metadata",value) }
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
        // Keep any providers absent for this title in their previous slots.
        val keys=tabs.map { it.key }.distinct()
        val previous=saved()
        val remaining=keys.iterator()
        val merged=previous.map { if(it in keys)remaining.next() else it } + remaining.asSequence().toList()
        prefs.edit { putString("$scope.order",JSONArray(merged).toString()) }
    }
    fun reset()=prefs.edit { remove("$scope.order") }
}
