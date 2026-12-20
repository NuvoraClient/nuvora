package dev.nuvora.player

import androidx.core.database.sqlite.transaction
import org.json.JSONArray
import org.json.JSONObject

// Only opaque references leave the device. Provider order is captured for each refresh.
internal class DirectLayout(private val library:DirectLibrary,private val layout:JSONObject) {
    private val local get()=library.local
    private val db get()=local.writableDatabase
    private fun JSONArray?.values():List<String> = if(this==null) emptyList() else List(length()){getString(it)}
    private fun JSONObject.section(name:String)=optJSONObject(name)?:JSONObject().also {put(name,it)}
    private fun rows(sql:String,vararg params:String)=db.rawQuery(sql,params).use {c->buildList {
        while(c.moveToNext())add(c.getString(0))
    }}
    private fun order(kind:String)=rows("SELECT category FROM group_order WHERE kind=? ORDER BY position,category",kind)
    private fun applyOrder(kind:String){
        db.execSQL("UPDATE group_order SET position=(SELECT original FROM direct_order d WHERE d.kind=group_order.kind AND d.category=group_order.category) WHERE kind=?",arrayOf(kind))
        val ranks=layout.optJSONObject("order")?.optJSONArray(kind).values().withIndex().associate { it.value to it.index }
        if(ranks.isEmpty())return
        for(category in order(kind)){
            val rank=ranks[syncHash(category)]?:continue
            db.execSQL("UPDATE group_order SET position=? WHERE kind=? AND category=?",arrayOf<Any>(rank-10001,kind,category))
        }
    }
    fun apply(list:Playlist){
        val signature=syncHash(list.handle+layout.toString())
        db.execSQL("CREATE TABLE IF NOT EXISTS direct_cache(signature TEXT,handle TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS direct_order(kind TEXT,category TEXT,original INTEGER,PRIMARY KEY(kind,category))")
        if(rows("SELECT signature FROM direct_cache").firstOrNull()==signature)return
        db.transaction(exclusive=false){
            if(rows("SELECT handle FROM direct_cache").firstOrNull()!=list.handle){
                db.execSQL("DELETE FROM direct_order")
                db.execSQL("INSERT INTO direct_order SELECT kind,category,position FROM group_order")
            }
            db.execSQL("DELETE FROM lineup_selection")
            for(kind in contentParts.keys){
                applyOrder(kind)
                val selected=layout.optJSONObject("selected")?.optJSONArray(kind)?.values()?.toSet()?:continue
                db.execSQL("INSERT INTO lineup_selection VALUES(?,?,'')",arrayOf<Any>(list.id,kind))
                val codes=rows("SELECT DISTINCT code FROM ($groupUnion)",list.id.toString(),kind)
                for(code in codes)if(syncHash(code) in selected)db.execSQL("INSERT OR IGNORE INTO lineup_selection VALUES(?,?,?)",arrayOf<Any>(list.id,kind,code))
            }
            db.applyLineup(list.id)
            db.execSQL("UPDATE media SET visible=EXISTS(SELECT 1 FROM active_items a WHERE a.media=media.id),category=coalesce((SELECT i.category FROM playlist_items i WHERE i.media=media.id),category)")
            db.execSQL("DELETE FROM hidden_channels")
            db.execSQL("UPDATE media SET channel_position=NULL WHERE kind='live'")
            for(hash in layout.optJSONArray("hidden").values())db.execSQL("INSERT OR IGNORE INTO hidden_channels(media,name) SELECT id,title FROM media WHERE fingerprint=?",arrayOf(hash.base64Digest()))
            val groups=layout.optJSONArray("hiddenGroups").values().toSet()
            if(groups.isNotEmpty())for(group in order("live"))if(syncHash(group) in groups)db.execSQL("INSERT OR IGNORE INTO hidden_channels(name) VALUES(?)",arrayOf(group))
            val channels=layout.optJSONArray("channels").values()
            if(channels.isNotEmpty()){
                val ranks=channels.withIndex().associate {it.value.base64Digest() to it.index}
                val names=rows("SELECT fingerprint FROM media WHERE kind='live' ORDER BY id").sortedBy {ranks[it]?:Int.MAX_VALUE}
                val ids=rows("SELECT id FROM media WHERE kind='live' ORDER BY id")
                for((i,ref) in names.withIndex())db.execSQL("UPDATE media SET channel_position=? WHERE fingerprint=?",arrayOf(ids[i],ref))
            }
            db.execSQL("DELETE FROM direct_cache")
            db.execSQL("INSERT INTO direct_cache VALUES(?,?)",arrayOf(signature,list.handle))
        }
    }
    private fun push(){
        db.execSQL("UPDATE direct_cache SET signature=''")
        library.remote.directLayout(library.service,layout)
    }
    fun change(list:Playlist,revision:Int,kind:String,selection:Pair<String?,Boolean>?,move:Pair<String,String>?){
        if(!library.me().canEdit)throw ServerError(403)
        if(selection!=null){
            local.chooseGroup(list.id,revision,kind,selection.first,selection.second)
            val codes=rows("SELECT code FROM lineup_selection WHERE kind=?",kind)
            val selected=layout.section("selected")
            if(codes.isEmpty())selected.remove(kind) else selected.put(kind,JSONArray(codes.filter {it.isNotEmpty()}.map(::syncHash)))
        }
        if(move!=null){
            val order=order(kind).toMutableList()
            val index=order.indexOf(move.first)
            val saved=layout.section("order")
            if(move.second=="reset")saved.remove(kind) else{
                if(index<0)throw ServerError(409)
                order.removeAt(index)
                order.add((index+if(move.second=="earlier")-1 else 1).coerceIn(0,order.size),move.first)
                saved.put(kind,JSONArray(order.map(::syncHash)))
            }
            applyOrder(kind)
        }
        if(selection!=null || move!=null)push()
    }
    fun saveChannels(move:Boolean){
        if(move)layout.put("channels",JSONArray(rows("SELECT fingerprint FROM media WHERE kind='live' ORDER BY coalesce(channel_position,id)").map{it.hexDigest()}))
        else{
            layout.put("hidden",JSONArray(rows("SELECT fingerprint FROM media WHERE id IN (SELECT media FROM hidden_channels)").map{it.hexDigest()}))
            layout.put("hiddenGroups",JSONArray(rows("SELECT name FROM hidden_channels WHERE media IS NULL").map(::syncHash)))
        }
        push()
    }
}
