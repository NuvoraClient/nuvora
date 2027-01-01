package dev.nuvora.player

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

internal val appearanceKeys="accent canvas panel ink focusColor font fontScale uiScale radius spacing motion dim blur opacity posterSize aspect density logos ratings quality watched progressBars customThemes".split(" ")
internal val homeKeys=listOf("hero","heroRow","continueRow","shelves")
internal val navigationKeys=listOf("navigation","startup","side","expand")
internal val guideKeys="guideLayout rowHeight timeline channelLogos logoSize channelNumbers channelNames programmeColor selectedColor nowColor guideOpacity guideInfo previewArt liveStart startGroup startChannel lastAction reverse wrap".split(" ")
internal val styleKeys=appearanceKeys+homeKeys+navigationKeys+guideKeys+listOf("clockFormat","performance","remote","channelFormats","backupChannels","recordingBuffer","recordingQuota","recordingQuality")
internal fun JSONObject.copyKeys(names:List<String>)=JSONObject(this,names.toTypedArray())
internal fun JSONObject.merge(other:JSONObject):JSONObject {
    for(key in other.keys())put(key,other.get(key))
    return this
}
internal fun JSONObject.itemsFor(key:String)=optJSONArray(key)?.objectsList().orEmpty()
internal fun JSONObject.factor(key:String)=when(optString(key)) {
    "Small" -> .82f
    "Large" -> 1.2f
    else -> 1f
}
// Reject malformed structures before an offline restore changes any of the databases.
internal fun validateCustomization(data:JSONObject) {
    if(data.has("clockFormat"))require(data.getString("clockFormat") in clockFormats)
    fun items(key:String,limit:Int):List<JSONObject> {
        if(!data.has(key))return emptyList()
        val list=data.getJSONArray(key)
        require(list.length()<=limit)
        return list.objectsList()
    }
    fun label(value:String)=require(value.isNotBlank() && value.length<=80 && !value.contains("://"))
    for(theme in items("customThemes",12)){
        label(theme.getString("name"))
        val values=theme.getJSONObject("values")
        require(values.keys().asSequence().all { it in appearanceKeys && it!="customThemes" })
    }
    val refs=Regex("[0-9a-f]{64}")
    for(key in listOf("shelves","navigation")) {
        val nav=key=="navigation"
        val rows=items(key,if(nav)24 else 40)
        val ids=mutableSetOf<String>()
        for(row in rows) {
            val id=row.getString("id")
            require(id.matches(Regex("[a-zA-Z0-9-]{1,48}")) && ids.add(id))
            label(row.getString("title"))
            if(nav)require(row.getString("page") in shortcuts.keys+"search")
            else {
                require(row.getString("source") in shelfSources)
                require(row.references().size<=12 && row.references().all { refs.matches(it) })
            }
        }
        if(nav && data.has(key))require(rows.any { it.optString("page")=="home" && !it.optBoolean("hidden") })
    }
}

internal class Customization(context:Context) {
    private val prefs=context.getSharedPreferences("customization",Context.MODE_PRIVATE)
    private fun read(scope:String,key:String)=JSONObject(prefs.getString("$scope.$key",null) ?: "{}")
    fun account(scope:String)=read(scope,"account")
    fun locks(scope:String)=read(scope,"locks")
    fun independent(scope:String)=scope.offlineScope() && prefs.getBoolean("$scope.independent",false)
    fun device(scope:String)=read(scope,"device")
    fun saveDevice(scope:String,data:JSONObject)=prefs.edit { putString("$scope.device",data.toString()) }
    fun toggle(scope:String,enabled:Boolean,rows:JSONArray?=null,tabs:JSONArray?=null) {
        // Snapshot legacy ordering too. Keep managed overrides outside the private copy.
        val copy=read(scope,"defaults").merge(account(scope)).copyKeys(homeKeys+navigationKeys)
        if(!copy.has("shelves"))copy.put("shelves",rows)
        if(!copy.has("navigation"))copy.put("navigation",tabs)
        prefs.edit {
            if(enabled && !prefs.contains("$scope.layout"))putString("$scope.layout",copy.toString())
            putBoolean("$scope.independent",enabled)
        }
    }
    fun effective(scope:String):JSONObject {
        val defaults=read(scope,"defaults")
        val base=JSONObject().merge(defaults).merge(account(scope))
        if(independent(scope)){
            for(key in homeKeys+navigationKeys)base.remove(key)
            base.merge(read(scope,"layout"))
        }
        base.merge(device(scope))
        val enforced=locks(scope)
        for(key in enforced.keys())base.put(key,if(enforced.isNull(key))defaults.opt(key) else enforced.get(key))
        return base
    }
    @Synchronized fun save(scope:String,values:JSONObject,keys:Collection<String>,publish:(String,Any?)->Unit) {
        val local=independent(scope)
        val locks=locks(scope)
        val data=account(scope)
        val layout=read(scope,"layout")
        for(key in keys) {
            if(key !in styleKeys || locks.has(key))continue
            val target=if(local && (key in homeKeys || key in navigationKeys)) layout else data
            val value=values.opt(key)
            if(target.opt(key)?.toString()==value?.toString())continue
            target.put(key,value)
            if(target===data)publish(key,value)
        }
        prefs.edit {
            putString("$scope.account",data.toString())
            if(local)putString("$scope.layout",layout.toString())
        }
    }
    @Synchronized fun sync(scope:String,journal:SyncJournal,changes:Set<String>) {
        val snapshot=journal.state()
        val data=if("reset" in changes)JSONObject() else account(scope)
        for(key in styleKeys)if(key in changes || "locks" in changes || "rejected" in changes || "reset" in changes) {
            if (key != "clockFormat" || snapshot.optInt("syncVersion") >= 7) data.put(key,journal.get(key))
        }
        prefs.edit {
            putString("$scope.account",data.toString())
            for(name in listOf("locks","defaults"))putString("$scope.$name",
                snapshot.optJSONObject(name)?.copyKeys(styleKeys)?.toString() ?: "{}")
        }
    }
    fun restore(data:JSONObject,replace:Boolean,scope:String="local") {
        val base=if(replace)JSONObject() else account(scope)
        prefs.edit { putString("$scope.account",base.merge(data.copyKeys(styleKeys)).toString()) }
    }
}
internal fun LibraryModel.defaultRows()=JSONArray().apply {
    val labels=homeRows+mapOf("liveHistory" to "Recent channels","favorites" to "Favorites","history" to "History")
    for(id in order("rows")+listOf("liveHistory","favorites","history"))
        put(JSONObject().put("id",id).put("title",labels.getValue(id)).put("source",id))
}
internal fun LibraryModel.defaultNavigation()=JSONArray().apply {
    for(id in order("tabs"))put(JSONObject().put("id",id).put("page",id).put("title",navTabs.getValue(id)))
}

internal fun GuidePosition.encodeScope(station:Title?=null)=JSONObject().put("playlist",playlist).put("group",group)
    .put("favorites",favorites).put("channel",station?.id).put("identity",station?.let { syncHash(it.title) })
internal fun JSONObject.guidePosition()=GuidePosition(playlist=optInt("playlist").takeIf { it>0 },
    group=opt("group") as? String,favorites=optBoolean("favorites"),anchor=optInt("channel").takeIf { it>0 })
