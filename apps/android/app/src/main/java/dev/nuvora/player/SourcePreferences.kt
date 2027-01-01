package dev.nuvora.player

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

internal val priorityKeys = listOf("sourceIncludeRemux", "sourceReleaseOrder")
internal val sourceRuleKeys = priorityKeys + listOf("sourceMode", "sourceQuality", "sourceMaxHeight", "sourceHdr",
    "sourceCodec", "sourceAudio", "sourceMaxGB", "sourceWait")

// References only rank existing sources. Device choices never enter the sync journal.
internal class SourcePreferences(context: Context, private val scope: String,
    private val editable: Boolean = true, private val publish: (String, Any?) -> Unit = { _, _ -> }) {
    private val prefs = context.getSharedPreferences("source_preferences", Context.MODE_PRIVATE)
    private fun values(key: String) = JSONObject(prefs.getString("$scope.$key", null) ?: "{}")
    val metadataLocked get() = !editable || prefs.getBoolean("$scope.metadataLocked", false)
    val orderLocked get() = !editable || prefs.getBoolean("$scope.orderLocked", false)
    fun locked(key: String) = !editable || if (key == "sourceOrder") orderLocked else values("locks").has(key)

    var device: Boolean
        get() = editable && prefs.getBoolean("$scope.override", false)
        set(value) { if (editable) prefs.edit { putBoolean("$scope.override", value) } }

    fun overridden(key: String) = device && !locked(key) && values("device").has(key)

    fun portable():JSONObject {
        require(scope.offlineScope())
        return values("rules").copyKeys(sourceRuleKeys).put("sourceOrder",JSONArray(saved(false))).put("metadataProvider",metadata)
    }

    fun seed(journal: SyncJournal) {
        if (prefs.contains("$scope.metadata")) journal.edit("metadataProvider", metadata, true)
        if (prefs.contains("$scope.order")) journal.edit("sourceOrder", JSONArray(saved(false)), true)
    }

    fun seedRules(journal: SyncJournal, fields: List<String> = sourceRuleKeys) {
        val saved = values("rules")
        for (key in fields) if (saved.has(key)) journal.edit(key, saved.get(key), true)
    }

    fun sync(locks: JSONObject, defaults: JSONObject?, value: (String) -> Any?, rules: Boolean = true, priorities: Boolean = true) {
        val provider = value("metadataProvider") as? String ?: "auto"
        val changed = provider != metadata
        prefs.edit {
            putBoolean("$scope.metadataLocked", locks.has("metadataProvider"))
            putBoolean("$scope.orderLocked", locks.has("sourceOrder"))
            putString("$scope.metadata", provider)
            putString("$scope.order", (value("sourceOrder") as? JSONArray)?.toString())
            putString("$scope.defaultOrder", defaults?.optJSONArray("sourceOrder")?.toString())
            if (rules) {
                val profile = JSONObject()
                val old = values("rules")
                for (key in sourceRuleKeys) profile.put(key, if (!priorities && key in priorityKeys) old.opt(key) else value(key))
                putString("$scope.rules", profile.toString())
                putString("$scope.defaults", defaults?.copyKeys(sourceRuleKeys)?.toString())
                putString("$scope.locks", locks.copyKeys(sourceRuleKeys).toString())
            }
        }
        if (changed) CinemaNetwork.clearDetails()
    }

    var metadata: String
        get() = prefs.getString("$scope.metadata", "auto") ?: "auto"
        set(value) {
            if (metadataLocked) return
            prefs.edit { putString("$scope.metadata", value) }
            publish("metadataProvider", value)
            CinemaNetwork.clearDetails()
        }

    fun rules(playbackAudio: String = ""): SourceRules {
        val profile = values("rules")
        if (device) {
            val local = values("device")
            val locks = values("locks")
            for (key in sourceRuleKeys) if (local.has(key) && !locks.has(key)) profile.put(key, local.get(key))
        }
        return SourceRules(
            profile.optString("sourceMode", SourceRules.PROVIDER_FIRST),
            profile.optInt("sourceQuality"), profile.optInt("sourceMaxHeight"),
            profile.optString("sourceHdr", "Auto"), profile.optString("sourceCodec", "Auto"),
            profile.optString("sourceAudio").ifEmpty { playbackAudio },
            profile.optDouble("sourceMaxGB", 0.0), profile.optInt("sourceWait", 3),
            priorityList(profile.opt("sourceReleaseOrder"), SourceFacts.releaseTypes) ?: emptyList(),
            profile.optBoolean("sourceIncludeRemux", false)
        )
    }

    // Clearing a field restores the next layer (profile or inherited default).
    fun change(key: String, value: Any?) {
        require(key in sourceRuleKeys || key == "sourceOrder")
        if (locked(key)) return
        if (device) {
            val local = values("device").put(key, value)
            prefs.edit { putString("$scope.device", local.toString()) }
            return
        }
        if (key == "sourceOrder") {
            prefs.edit { putString("$scope.order", value?.toString() ?: prefs.getString("$scope.defaultOrder", null)) }
        } else {
            val profile = values("rules").put(key, value ?: values("defaults").opt(key))
            prefs.edit { putString("$scope.rules", profile.toString()) }
        }
        publish(key, value)
    }

    private fun saved(local: Boolean = device): List<String> {
        val list = (if (local && !orderLocked) values("device").optJSONArray("sourceOrder") else null)
            ?: JSONArray(prefs.getString("$scope.order", "[]"))
        return List(list.length()) { list.getString(it) }
    }

    fun ordered(tabs: List<WatchTab>): List<WatchTab> {
        val rank = saved().withIndex().associate { it.value to it.index }
        return tabs.sortedBy { rank[it.key] ?: Int.MAX_VALUE }
    }

    fun save(tabs: List<WatchTab>) {
        if (orderLocked) return
        // Keep providers absent for this title in their previous slots.
        val keys = tabs.map { it.key }.distinct()
        val remaining = keys.iterator()
        val merged = saved().map { if (it in keys) remaining.next() else it } + remaining.asSequence().toList()
        change("sourceOrder", JSONArray(merged.take(500)))
    }

    fun reset() = change("sourceOrder", null)
}
