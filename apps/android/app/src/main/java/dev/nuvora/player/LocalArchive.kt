package dev.nuvora.player

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import androidx.core.database.sqlite.transaction
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal val backupParts=listOf("Settings","Lists","Activity","Providers","Library")
private val localTables=listOf("playlists","media","playlist_items","lineup","lineup_selection","group_order",
    "playlist_shows","guide_settings","channel_groups","channel_group_members","hidden_channels","channel_labels",
    "channel_logos","live_history","completed")
private fun SQLiteDatabase.columns(table:String)=rawQuery("PRAGMA table_info($table)",null).use { rows ->
    buildList { while(rows.moveToNext())add(rows.getString(1)) }
}

private fun fingerprint(address:String)=Base64.encodeToString(MessageDigest.getInstance("SHA-256")
    .digest(address.toByteArray()),Base64.NO_WRAP)

// The allowlist excludes session storage, scheduled jobs, recordings and disposable guide caches.
internal fun LocalLibrary.exportLibrary(privateLinks:Boolean,activity:Boolean,library:Boolean):JSONObject {
    val result=JSONObject()
    readableDatabase.transaction {
        for(table in localTables) {
            if(!library && table!="media")continue
            val records=JSONArray()
            val fields=when {
                !library -> "fingerprint,favorite,seconds,watched,id IN (SELECT media FROM completed) AS completed"
                table=="playlist_items" && privateLinks -> "playlist_items.*, (SELECT fingerprint FROM media WHERE id=playlist_items.media) AS binding"
                else -> "*"
            }
            rawQuery("SELECT $fields FROM $table",null).use { rows ->
                while(rows.moveToNext()) {
                    val row=JSONObject()
                    for((i,field) in rows.columnNames.withIndex()) {
                        when {
                            field=="address" -> if(privateLinks)row.put(field,openAddress(rows.getBlob(i),rows.getString(rows.getColumnIndexOrThrow("fingerprint"))))
                            field=="binding" || field=="recordable" -> Unit
                            field=="logo" || field=="poster" -> if(privateLinks && !rows.isNull(i)) {
                                fun value(name:String)=rows.getString(rows.getColumnIndexOrThrow(name))
                                val prefix=if(field=="logo")"logo:"+value("playlist")+":"+value("binding")
                                    else "show:"+value("playlist")+":"+value("ref")
                                row.put(field,openAddress(rows.getBlob(i),prefix))
                            }
                            !activity && field in listOf("favorite","seconds","watched") -> Unit
                            rows.isNull(i) -> Unit
                            rows.getType(i)==Cursor.FIELD_TYPE_INTEGER -> row.put(field,rows.getLong(i))
                            rows.getType(i)==Cursor.FIELD_TYPE_FLOAT -> row.put(field,rows.getDouble(i))
                            rows.getType(i)==Cursor.FIELD_TYPE_BLOB -> row.put(field,Base64.encodeToString(rows.getBlob(i),Base64.NO_WRAP))
                            else -> row.put(field,rows.getString(i))
                        }
                    }
                    if(table=="media" && library && activity)row.put("completed",0)
                    records.put(row)
                }
            }
            if(activity || table !in listOf("live_history","completed"))result.put(table,records)
        }
    }
    return result
}

internal fun LocalLibrary.restoreLibrary(tables:JSONObject,rebuild:Boolean,activity:Boolean) {
    writableDatabase.transaction {
        if(!rebuild) {
            if(activity) {
                val completed=tables.optJSONArray("completed")?.objectsList()?.map { it.getInt("media") }?.toSet().orEmpty()
                for(row in tables.getJSONArray("media").objectsList()) {
                    val hash=row.getString("fingerprint")
                    execSQL("UPDATE media SET favorite=?,seconds=?,watched=?,revision=revision+1 WHERE fingerprint=?",
                        arrayOf(row.getInt("favorite"),row.getDouble("seconds"),row.getLong("watched"),hash))
                    execSQL("DELETE FROM completed WHERE media IN (SELECT id FROM media WHERE fingerprint=?)",arrayOf(hash))
                    if(row.optInt("completed")==1 || row.optInt("id") in completed)
                        execSQL("INSERT INTO completed SELECT id FROM media WHERE fingerprint=?",arrayOf(hash))
                }
            }
            return@transaction
        }
        if(!activity)require(!rawQuery("SELECT 1 FROM media WHERE favorite=1 OR seconds>0 OR watched>0 OR id IN (SELECT media FROM completed) LIMIT 1",null).use { it.moveToFirst() })
        require(tables.has("playlists") && tables.has("media") && tables.has("playlist_items"))
        for(table in localTables.asReversed())delete(table,null,null)
        delete("feed_snapshots",null,null)
        delete("programmes",null,null)
        for(table in localTables) {
            val rows=tables.optJSONArray(table) ?: continue
            val fields=columns(table)
            for(i in 0 until rows.length()) {
                val row=rows.getJSONObject(i)
                val values=ContentValues()
                if(!activity && table in listOf("completed","live_history"))continue
                for(field in fields) {
                    if(field=="recordable" || row.isNull(field) || !activity && field in listOf("favorite","seconds","watched"))continue
                    when(field) {
                        "logo","poster" -> {
                            val playlist=row.getInt("playlist")
                            val binding=if(field=="logo") {
                                val hash=rawQuery("SELECT fingerprint FROM media WHERE id=?",arrayOf(row.getString("media"))).use {
                                    require(it.moveToFirst())
                                    it.getString(0)
                                }
                                "logo:$playlist:$hash"
                            } else "show:$playlist:"+row.getString("ref")
                            values.put(field,sealAddress(row.getString(field),binding))
                        }
                        "address" -> {
                            val address=row.getString(field)
                            val hash=row.getString("fingerprint")
                            require(fingerprint(address)==hash)
                            if(!portalReference.matches(address))playbackUrl(if(address.startsWith("{"))JSONObject(address).getString("url") else address)
                            values.put(field,sealAddress(address,hash))
                        }
                        "pixels" -> values.put(field,Base64.decode(row.getString(field),Base64.NO_WRAP).also { require(it.size==24576) })
                        else -> values.put(field,row.getString(field))
                    }
                }
                insertOrThrow(table,null,values)
            }
        }
        execSQL("UPDATE media_sequence SET last_id=max(last_id,coalesce((SELECT max(id) FROM media),0))")
        require(!rawQuery("""SELECT 1 FROM playlist_items i LEFT JOIN playlists p ON p.id=i.playlist
            LEFT JOIN media m ON m.id=i.media WHERE m.id IS NULL OR p.id IS NULL LIMIT 1""",null).use { it.moveToFirst() })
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
