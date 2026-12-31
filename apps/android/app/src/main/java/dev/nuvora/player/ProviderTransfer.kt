package dev.nuvora.player

import android.content.Context
import androidx.core.database.sqlite.transaction
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun JSONArray.objectsList()=List(length()){getJSONObject(it)}
internal class ProviderTransfer(private val context:Context,private val addons:AddonStore,
    private val cloud:DebridStore,private val servers:ServerAccounts,private val folders:FolderStore,
    private val refresh:RefreshStore,private val links:PlaylistLinks,private val index:UnifiedStore.Index) {
    private val scope=index.scope

    // Public descriptors omit manifest paths, provider account identities and network share paths.
    fun descriptions():JSONArray {
        val records=JSONArray()
        fun add(type:String,label:String,identity:String,enabled:Boolean,origin:String?=null) {
            val id=UUID.nameUUIDFromBytes("$type:$identity".toByteArray())
            records.put(JSONObject().put("type",type).put("id",id.toString()).put("label",label.take(128))
                .put("enabled",enabled).put("origin",origin))
        }
        addons.read(scope).forEach {
            add("addon",it.addon.name,it.addon.origin+it.addon.id,it.enabled,it.addon.origin)
        }
        cloud.profiles(scope).forEachIndexed { i,p -> add("cloud",p.service.label,p.service.name+i,p.enabled) }
        servers.read(scope).forEach { add("server",it.system.label,it.system.name+it.origin,true,it.origin) }
        folders.roots(scope).filterNot { it.kind==FolderKind.DEVICE }.forEachIndexed { i,root ->
            add("folder",root.kind.name,root.kind.name+i,true)
        }
        val fields=index.settings()
        for(name in listOf("tmdb","tvdb","imdb","fanart","omdb"))if(fields.optString(name).isNotBlank())add("metadata",name,name,true)
        return records
    }

    fun applyOrder(records:JSONArray) {
        val rows=records.objectsList()
        val saved=addons.read(scope)
        val local=descriptions().objectsList()
        val ordered=saved.mapIndexed { i,a ->
            val id=local[i].getString("id")
            val rank=rows.indexOfFirst { it.getString("id")==id }
            val enabled=rows.getOrNull(rank)?.getBoolean("enabled") ?: a.enabled
            (if(rank<0)Int.MAX_VALUE else rank) to a.copy(enabled=enabled)
        }.sortedBy { it.first }.map { it.second }
        if(ordered!=saved)addons.save(scope,ordered)
        cloud.applyOrder(scope,rows.filter { it.optString("type")=="cloud" })
    }

    fun export(playlists:List<Playlist>,library:String):JSONObject {
        val personal=JSONArray()
        for(row in addons.read(scope))personal.put(JSONObject()
            .put("address",row.addon.address).put("enabled",row.enabled)
            .put("hidden",JSONArray(row.addon.hidden)).put("playlist",row.addon.playlist))
        val sources=JSONArray()
        for(row in links.list(playlists,emptySet())) {
            if(row.portal)continue
            val plan=refresh.read("$library:${row.id}")?.takeIf { it.matches(row) }
            val item=JSONObject().put("name",row.name).put("handle",row.handle).put("xtream",row.xtream)
            item.put("parts",row.parts).put("schedule",plan?.playlist?.json()).put("guideSchedule",plan?.guide?.json())
            if(row.linked)item.put("address",links.read(row.handle))
            if(plan?.encrypted!=null)item.put("guide",refresh.guideUrl(plan))
            sources.put(item)
        }
        val shares=JSONArray()
        for(root in folders.roots(scope).filterNot { it.kind==FolderKind.DEVICE }) {
            val access=folders.access(scope,root)
            shares.put(JSONObject().put("kind",root.kind.name).put("label",root.label)
                .put("address",access.address).put("user",access.user).put("password",access.password))
        }
        return JSONObject().put("version",1).put("addons",personal).put("playlists",sources).put("shares",shares)
            .put("cloud",cloud.portable(scope)).put("metadata",index.settings())
    }

    suspend fun import(data:JSONObject,playlists:List<Playlist>,library:String,
        commit:((()->Unit)->Unit)={ it() },check:()->Unit) {
        require(data.getInt("version")==1)
        val existing=addons.read(scope)
        val incoming=data.getJSONArray("addons").objectsList().also { require(it.size<=12) }.map {
            val address=addonAddress(it.getString("address"))
            check()
            val previous=existing.find { old->old.addon.address==address }?.addon
            val hidden=if(it.has("hidden"))it.strings("hidden") else previous?.hidden.orEmpty()
            val playlist=if(it.has("hidden"))it.optString("playlist").ifBlank { null } else previous?.playlist
            if(playlist!=null)addonOrigin(playlist)
            Installation(AddonTransport().manifest(address).configured(hidden,playlist),it.getBoolean("enabled"))
        }
        val updated=(incoming+existing).distinctBy { it.addon.address }
        require(updated.size<=12)
        val profiles=data.getJSONArray("cloud").objectsList().also { require(it.size<=12) }.map {
            val service=DebridService.valueOf(it.getString("service"))
            require(service!=DebridService.REAL)
            val token=CloudToken(it.getString("token"))
            check()
            CloudAccount(DebridApi(service,token,DebridTransport()).profile().copy(enabled=it.getBoolean("enabled")),token)
        }
        val shares=data.getJSONArray("shares").objectsList().also { require(it.size<=32) }.map {
            networkFolder(FolderKind.valueOf(it.getString("kind")),it.getString("address"),
                it.getString("user"),it.getString("password")) to it.getString("label")
        }
        val metadata=data.getJSONObject("metadata")
        val job=currentCoroutineContext()
        check()
        // Scan before publishing. Failed scans roll back together, without holding the library writer.
        folders.writableDatabase.transaction {
            for((access,label) in shares) {
                access.reader(context.contentResolver).use {
                    folders.scan(scope,access,label,it,{ job.ensureActive(); check() },{})
                }
            }
            check()
            val stores=listOf("addons","debrid").map { context.getSharedPreferences(it,Context.MODE_PRIVATE) }
            val saved=stores.associateWith { it.getString(scope,null) }
            try {
                commit {
                    check()
                    addons.save(scope,updated)
                    for(account in profiles)cloud.link(scope,account.profile,account.token)
                    restoreLinks(data,playlists,library)
                    if(metadata.length()>0)index.configure(metadata)
                }
            } catch (error:Exception) {
                for((prefs,value) in saved)prefs.edit { putString(scope,value) }
                throw error
            }
        }
    }

    fun restoreLinks(data:JSONObject,playlists:List<Playlist>,library:String) {
        val sources=data.getJSONArray("playlists").objectsList().mapNotNull { item ->
            val row=playlists.singleOrNull { it.handle==item.getString("handle") } ?: return@mapNotNull null
            val address=item.opt("address") as? String
            if(address!=null) {
                if(item.getBoolean("xtream"))Xtream.restore(address) else playlistUrl(address)
            }
            if(item.has("guide"))playlistUrl(item.getString("guide"))
            row to item
        }
        for((row,item) in sources) {
            if(item.has("address"))links.save(row.handle,item.getString("address"),item.getBoolean("xtream"))
            if(item.has("guide"))refresh.queueGuide(library,row,item.getString("guide"))
        }
    }
}
