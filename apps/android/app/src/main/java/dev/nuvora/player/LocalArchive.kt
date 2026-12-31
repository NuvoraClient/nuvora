package dev.nuvora.player

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import org.json.JSONArray
import org.json.JSONObject

internal val backupParts=listOf("Settings","Lists","Activity","Providers")

internal fun SQLiteDatabase.createRecovery() {
    execSQL("CREATE TABLE IF NOT EXISTS recovery(section TEXT, fingerprint TEXT, type TEXT, name TEXT, data TEXT NOT NULL, PRIMARY KEY(section,fingerprint,type,name))")
    execSQL("CREATE INDEX IF NOT EXISTS moved_channels ON media(id) WHERE channel_position IS NOT NULL")
    execSQL("CREATE INDEX IF NOT EXISTS changed_media ON media(id) WHERE favorite=1 OR seconds>0 OR watched>0")
}

// The reference is a digest of the original stream, independent of row IDs and device keys.
private fun LocalLibrary.exportPersonal(parts:Set<String>,checkActive:()->Unit,write:(String)->Unit) {
    write("[")
    var comma=false
    fun emit(row:String) {
        checkActive()
        if(comma)write(",")
        comma=true
        write(row)
    }
    readableDatabase.transaction {
        fun rows(section:String,type:String,query:String) {
            if(section !in parts)return
            rawQuery(query,null).use { cursor ->
                val fields=cursor.columnNames
                while(cursor.moveToNext()) {
                    val row=JSONObject().put("type",type)
                    for((i,name) in fields.withIndex())when(cursor.getType(i)) {
                        Cursor.FIELD_TYPE_INTEGER -> row.put(name,cursor.getLong(i))
                        Cursor.FIELD_TYPE_FLOAT -> row.put(name,cursor.getDouble(i))
                        Cursor.FIELD_TYPE_STRING -> row.put(name,cursor.getString(i))
                    }
                    emit(row.toString())
                }
            }
        }
        rawQuery("SELECT section,data FROM recovery",null).use { c ->
            while(c.moveToNext())if(c.getString(0) in parts)emit(c.getString(1))
        }
        rows("Activity","activity","""SELECT fingerprint,favorite,seconds,watched,c.media IS NOT NULL AS completed,h.visit
            FROM (SELECT id FROM media WHERE favorite=1 OR seconds>0 OR watched>0 UNION SELECT media FROM completed UNION SELECT media FROM live_history) x
            JOIN media m ON m.id=x.id LEFT JOIN completed c ON c.media=m.id LEFT JOIN live_history h ON h.media=m.id""")
        rows("Settings","order","SELECT fingerprint,channel_position FROM media WHERE channel_position IS NOT NULL")
        rows("Settings","group","SELECT name FROM channel_groups")
        rows("Settings","member","SELECT name,fingerprint FROM channel_group_members x JOIN channel_groups g ON g.id=x.group_id JOIN media m ON m.id=x.media")
        rows("Settings","hidden","SELECT name,fingerprint FROM hidden_channels x LEFT JOIN media m ON m.id=x.media")
        rows("Settings","label","SELECT fingerprint,label_name,label_number FROM channel_labels x JOIN media m ON m.id=x.media")
        rows("Settings","guide","SELECT fingerprint,channel,minutes FROM guide_settings x JOIN media m ON m.id=x.media")
    }
    write("]")
}

internal fun legacyPersonal(tables:JSONObject):JSONArray {
    fun rows(key:String)=tables.optJSONArray(key)?.objectsList().orEmpty()
    val completed=rows("completed").map { it.getInt("media") }.toSet()
    val history=rows("live_history").associate { it.getInt("media") to it.getLong("visit") }
    val result=JSONArray()
    val refs=mutableMapOf<Int,String>()
    for(row in rows("media")) {
        val id=row.optInt("id",-1)
        val ref=row.getString("fingerprint")
        refs[id]=ref
        if(row.has("channel_position"))result.put(JSONObject(row,arrayOf("fingerprint","channel_position")).put("type","order"))
        if(id in completed || id in history || row.optInt("completed")==1 || row.optInt("favorite")==1 || row.optDouble("seconds",0.0)>0 || row.optLong("watched")>0)
            result.put(JSONObject(row,arrayOf("fingerprint","favorite","seconds","watched")).put("type","activity")
                .put("completed",if(id in completed)1 else row.optInt("completed")).put("visit",history[id]))
    }
    val groups=rows("channel_groups").associate { it.getInt("id") to it.getString("name") }
    groups.values.forEach { result.put(JSONObject().put("type","group").put("name",it)) }
    for((table,type) in mapOf("channel_group_members" to "member","hidden_channels" to "hidden","channel_labels" to "label","guide_settings" to "guide"))
        for(row in rows(table)) {
            val item=JSONObject(row,arrayOf("name","label_name","label_number","minutes","channel")).put("type",type)
            if(row.has("media"))item.put("fingerprint",refs.getValue(row.getInt("media")))
            if(type=="member")item.put("name",groups.getValue(row.getInt("group_id")))
            result.put(item)
        }
    return result
}

internal fun LocalLibrary.restorePersonal(rows:JSONArray,parts:Set<String>,replace:Boolean)=writableDatabase.transaction {
    if(replace) for(section in parts)delete("recovery","section=?",arrayOf(section))
    for(i in 0 until rows.length()){
        val row=rows.getJSONObject(i)
        val type=row.getString("type")
        val section=if(type=="activity")"Activity" else "Settings"
        if(section !in parts)continue
        val fields=when(type) {
            "activity"->listOf("seconds","favorite","completed","watched","visit")
            "group","hidden","member"->listOf("name")
            "guide"->listOf("channel","minutes")
            "order"->listOf("channel_position")
            "label"->listOf("label_name","label_number")
            else->error("Invalid personal record")
        }
        require(row.keys().asSequence().all { it in fields || it=="type" || it=="fingerprint" })
        val ref=row.optString("fingerprint")
        require((ref.isEmpty() && (type=="group" || type=="hidden")) || ref.length==44)
        if(type=="activity")require(row.getDouble("seconds")>=0 && row.getInt("favorite") in 0..1 && row.getInt("completed") in 0..1)
        execSQL("INSERT OR REPLACE INTO recovery VALUES(?,?,?,?,?)",arrayOf(section,ref,type,row.optString("name"),row.toString()))
    }
    reconnectPersonal()
}

internal fun SQLiteDatabase.reconnectPersonal() {
    rawQuery("""SELECT r.rowid,r.type,r.data,m.id FROM recovery r LEFT JOIN media m ON m.fingerprint=r.fingerprint
        WHERE r.fingerprint='' OR m.id IS NOT NULL""",null).use { c ->
        val done=mutableListOf<Long>()
        while(c.moveToNext()){
            val row=JSONObject(c.getString(2))
            val id=if(c.isNull(3))null else c.getInt(3)
            val name=row.optString("name")
            when(c.getString(1)){
                "activity"->{
                    execSQL("UPDATE media SET favorite=?,seconds=?,watched=?,revision=revision+1 WHERE id=?",arrayOf<Any?>(row.getInt("favorite"),row.getDouble("seconds"),row.getLong("watched"),id))
                    execSQL("DELETE FROM completed WHERE media=?",arrayOf(id))
                    if(row.getInt("completed")==1)execSQL("INSERT INTO completed VALUES(?)",arrayOf(id))
                    if(row.has("visit"))execSQL("INSERT OR REPLACE INTO live_history VALUES(?,?)",arrayOf<Any?>(id,row.getLong("visit")))
                }
                "group","member"->{
                    execSQL("INSERT OR IGNORE INTO channel_groups(name) VALUES(?)",arrayOf(name))
                    if(id!=null)execSQL("INSERT OR IGNORE INTO channel_group_members SELECT id,? FROM channel_groups WHERE name=?",arrayOf<Any?>(id,name))
                }
                "order"->execSQL("UPDATE media SET channel_position=? WHERE id=?",arrayOf(row.getInt("channel_position"),id))
                "hidden"->execSQL("INSERT OR IGNORE INTO hidden_channels(media,name) VALUES(?,?)",arrayOf<Any?>(id,name))
                "label"->execSQL("INSERT OR IGNORE INTO channel_labels VALUES(?,?,?,1)",arrayOf(id,row.opt("label_name"),row.opt("label_number")))
                "guide"->{
                    val playlist=rawQuery("SELECT DISTINCT playlist FROM playlist_items WHERE media=? LIMIT 2",arrayOf(id.toString())).use {
                        if(it.count==1 && it.moveToFirst())it.getInt(0) else null
                    } ?: continue
                    execSQL("INSERT OR REPLACE INTO guide_settings VALUES(?,?,?,?)",arrayOf(playlist,id,row.opt("channel"),row.getInt("minutes")))
                }
            }
            done.add(c.getLong(0))
        }
        for(key in done)execSQL("DELETE FROM recovery WHERE rowid=?",arrayOf(key))
    }
}

internal fun UnifiedStore.Index.savedLists():JSONArray {
    require(scope.offlineScope())
    val rows=JSONArray()
    for(list in listOf(CollectionName(WATCHLIST,""))+discover.collections()) {
        val cards=JSONArray()
        do {
            val matches=discover.picks(list.id,cards.length())
            matches.forEach { cards.put(JSONObject(it.encode())) }
        }while(matches.size>UNIFIED_PAGE)
        rows.put(JSONObject().put("id",list.id).put("name",list.name).put("items",cards))
    }
    return rows
}

internal fun UnifiedStore.Index.loadLists(rows:JSONArray) {
    require(scope.offlineScope())
    for(row in rows.objectsList()) {
        val name=row.getString("name")
        val id=if(row.getString("id")==WATCHLIST)WATCHLIST else
            discover.collections().find { it.name.equals(name,true) }?.id ?: discover.name(name)
        for(item in row.getJSONArray("items").objectsList().asReversed())discover.set(Card.decode(item.toString()),id,true)
    }
}

// Base64 encloses an 8-byte header, 16-byte salt, 12-byte nonce and 16-byte
// tag. Reject oversize exports while reading rows, before creating a file.
internal const val BACKUP_BYTES=32*1024*1024
internal fun LocalLibrary.backupPayload(data:JSONObject,parts:Set<String>,
    limit:Int=BACKUP_BYTES,checkActive:()->Unit):ByteArray {
    require(data.has("version") && !data.has("tables"))
    val output=java.io.ByteArrayOutputStream()
    val max=limit/4*3-52
    fun write(text:String) {
        val bytes=text.toByteArray()
        require(bytes.size<=max-output.size())
        output.write(bytes)
    }
    write(data.toString().dropLast(1))
    write(",\"personal\":")
    exportPersonal(parts,checkActive,::write)
    write("}")
    return output.toByteArray()
}
