package dev.nuvora.player

import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.SecretKey
import org.json.JSONArray
import org.json.JSONObject

internal fun syncHash(value:String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
    .joinToString("") { "%02x".format(it) }

internal fun createJournal(db:SQLiteDatabase) {
    db.execSQL("""CREATE TABLE IF NOT EXISTS journal(scope TEXT,name TEXT,revision INTEGER DEFAULT 0,
        data BLOB, pending BLOB, PRIMARY KEY(scope,name))""")
    db.execSQL("CREATE INDEX IF NOT EXISTS outbox ON journal(scope) WHERE pending IS NOT NULL")
}

// The same transaction stores an edit and the pending operation. Never hold it over HTTP.
internal class SyncJournal(private val db:SQLiteDatabase, private val scope:String,private val key:SecretKey) {
    private fun seal(name:String,value:JSONObject) = Envelope.encrypt(key,value.toString().toByteArray(),"sync:$scope:$name".toByteArray())
    private fun open(name:String,data:ByteArray) = JSONObject(String(Envelope.decrypt(key,data,"sync:$scope:$name".toByteArray())))
    fun row(name:String,pending:Boolean=false):JSONObject? {
        val column=if(pending) "pending" else "data"
        return db.rawQuery("SELECT $column FROM journal WHERE scope=? AND name=?",arrayOf(scope,name)).use {
            if(it.moveToFirst() && !it.isNull(0)) open(name,it.getBlob(0)) else null
        }
    }
    fun get(name:String):Any? = (row(name,true) ?: row(name))?.opt("value")?.takeUnless { it==JSONObject.NULL }
    fun state()=row("_state") ?: JSONObject()
    fun count()=db.rawQuery("SELECT count(*) FROM journal WHERE scope=? AND pending IS NOT NULL",arrayOf(scope))
        .use { it.moveToFirst();it.getInt(0) }

    fun edit(name:String,value:Any?,seed:Boolean=false) {
        if(scope.offlineScope())return
        db.transaction {
            if(state().optJSONObject("locks")?.has(name)==true)return@transaction
            val previous=row(name)
            val queued=row(name,true)
            if(seed && (previous!=null || queued!=null))return@transaction
            val edit=JSONObject().put("name",name).put("value",value ?: JSONObject.NULL)
                .put("id",UUID.randomUUID().toString()).put("base",queued?.optInt("base") ?: previous?.optInt("revision") ?: 0).put("seed",seed)
            execSQL("INSERT OR IGNORE INTO journal(scope,name) VALUES(?,?)",arrayOf(scope,name))
            execSQL("UPDATE journal SET pending=? WHERE scope=? AND name=?",arrayOf(seal(name,edit),scope,name))
        }
    }
    // Local libraries and pre-v5 servers keep dismissals here without
    // queuing an unsupported record or changing the playback journal.
    fun dismiss(key: String, point: String?) = db.transaction {
        require(key.startsWith("dismissed:"))
        if (scope.offlineScope() || state().optInt("syncVersion") < 5) {
            if (point == null) delete("journal","scope=? AND name=?", arrayOf(scope,key))
            else store(key, JSONObject().put("value", point))
        } else edit(key, point)
    }

    fun hasDismissals(): Boolean = db.rawQuery(
        "SELECT 1 FROM journal WHERE scope=? AND name GLOB 'dismissed:*' LIMIT 1",
        arrayOf(scope)).use { it.moveToFirst() }

    // Upload only local, unversioned dismissals after the first complete v5
    // pull. A server record (including a tombstone) has already replaced them.
    private fun publishLocalDismissals() = db.transaction {
        val keys = rawQuery("""SELECT name FROM journal WHERE scope=? AND name GLOB 'dismissed:*'
            AND revision=0 AND data IS NOT NULL AND pending IS NULL""",arrayOf(scope)).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
        for (name in keys) {
            val point = get(name) as? String ?: continue
            delete("journal","scope=? AND name=?", arrayOf(scope,name))
            edit(name,point,seed=true)
        }
    }

    private fun store(name:String,data:JSONObject) {
        db.execSQL("INSERT OR IGNORE INTO journal(scope,name) VALUES(?,?)",arrayOf(scope,name))
        db.execSQL("UPDATE journal SET data=?,revision=? WHERE scope=? AND name=?",
            arrayOf(seal(name,data),data.optInt("revision"),scope,name))
    }
    private fun clear(name:String) = db.execSQL("UPDATE journal SET pending=NULL WHERE scope=? AND name=?",arrayOf(scope,name))
    private fun batch(limit:Int)=db.rawQuery("""SELECT name,pending FROM journal WHERE scope=? AND pending IS NOT NULL
        ORDER BY rowid LIMIT $limit""",arrayOf(scope)).use {
        val rows=JSONArray()
        var bytes=0
        while(it.moveToNext()) {
            val name=it.getString(0)
            val pending=it.getBlob(1)
            // Bound the persisted retry blob as well as the HTTP request. A
            // single oversized item still goes through rejection handling.
            if(rows.length()>0 && (name=="vault" || bytes+pending.size>500*1024))break
            bytes+=pending.size
            rows.put(open(name,pending))
            if(name=="vault")break
        }
        rows
    }

    // Drain legacy UUIDs before enrolling. Persist the exact batch independently
    // of pending rows, which can be replaced while the network call is in flight.
    internal fun prepare(limit:Int):JSONObject? = db.transaction {
        val state=state()
        val enrolled=row("_writer")
        val modern=state.optInt("syncVersion")>=4
        if(enrolled!=null) {
            if(!modern) throw ServerError(409)
            if(enrolled.has("edits")) return@transaction enrolled
        }
        val edits=batch(limit)
        if(edits.length()==0) {
            if(modern && enrolled==null) store("_writer",JSONObject()
                .put("writer",UUID.randomUUID().toString()).put("sequence",1)
                .put("epoch",state.getString("epoch")))
            return@transaction null
        }
        val request=enrolled ?: JSONObject().put("epoch",state.getString("epoch"))
        request.put("edits",edits)
        if(enrolled!=null) store("_writer",request)
        request
    }

    private fun finish(request:JSONObject,accepted:Boolean) {
        if(!request.has("writer"))return
        val current=requireNotNull(row("_writer"))
        check(current.getString("writer")==request.getString("writer") &&
            current.getInt("sequence")==request.getInt("sequence") && current.has("edits"))
        current.remove("edits")
        if(accepted) current.put("sequence",current.getInt("sequence")+1)
        store("_writer",current)
    }

    fun exchange(api:Connect,index:UnifiedStore.Index):Set<String> {
        require(scope==api.recordingScope)
        val changed=mutableSetOf<String>()
        fun pull() {
            do {
                val state=state()
                val epoch=state.optString("epoch")
                val cursor=state.optInt("cursor")
                val page=try {
                    api.sync(if(epoch.isEmpty() || state.optInt("scheduleVersion")!=api.scheduleVersion) "snapshot" else "changes?epoch=$epoch&after=$cursor")
                } catch(e:ServerError) {
                    if(e.status!=409)throw e
                    api.sync("snapshot")
                }
                db.transaction {
                    if(epoch.isNotEmpty() && page.getString("epoch")!=epoch) {
                        delete("journal","scope=?",arrayOf(scope))
                        delete("picks","scope=?",arrayOf(scope))
                        delete("collections","scope=?",arrayOf(scope))
                        index.clearProgress()
                        changed.add("reset")
                    }
                    if(page.optJSONObject("defaults")?.toString()!=state.optJSONObject("defaults")?.toString())changed.add("defaults")
                    val locks=page.getJSONObject("locks")
                    if(locks.toString()!=state.optJSONObject("locks")?.toString())changed.add("locks")
                    for(name in locks.keys())clear(name)
                    val records=page.getJSONArray("records")
                    for(i in 0 until records.length()) {
                        val record=records.getJSONObject(i)
                        val name=record.getString("name")
                        store(name,record)
                        if(row(name,true)==null) {
                            index.applySynced(name,record.opt("value"))
                            changed.add(name)
                        }
                    }
                    page.remove("records")
                    page.put("scheduleVersion",api.scheduleVersion)
                    page.put("settingsVersion",api.profile?.optInt("syncVersion") ?: 0)
                    store("_state",page.put("time",System.currentTimeMillis()))
                }
            }while(page.getBoolean("more"))
        }
        pull()
        if (state().optInt("syncVersion") >= 5) publishLocalDismissals()
        var limit=20
        repeat(50) {
            val request=prepare(limit) ?: return changed
            val edits=request.getJSONArray("edits")
            var accepted=true
            val results=try {
                api.sync("push",request).getJSONArray("results")
            } catch(error:ServerError) {
                // A former server may reject the new fields with 400. Keep the
                // journal intact until a server supporting batches is available.
                val invalid=if(request.has("writer"))422 else 400
                if(error.status!=invalid && error.status!=413)throw error
                accepted=false
                // Isolate unsupported records so one incompatible value cannot block later edits.
                if(edits.length()>1) {
                    db.transaction { finish(request,false) }
                    limit=edits.length()/2
                    return@repeat
                }
                changed.add("rejected")
                JSONArray().put(JSONObject().put("id",edits.getJSONObject(0).getString("id")).put("status","invalid"))
            }
            limit=20
            db.transaction {
                require(results.length()==edits.length())
                finish(request,accepted)
                for(i in 0 until edits.length()) {
                    val edit=edits.getJSONObject(i)
                    val result=results.getJSONObject(i)
                    require(result.getString("id")==edit.getString("id"))
                    val name=edit.getString("name")
                    val current=row(name,true) ?: continue
                    if(current.getString("id")!=edit.getString("id")) {
                        if(result.getString("status")=="ok" && (name.startsWith("watch:")||name.startsWith("episode:")||name.startsWith("dismissed:")))
                            execSQL("UPDATE journal SET pending=? WHERE scope=? AND name=?",
                                arrayOf(seal(name,current.put("base",result.getInt("revision"))),scope,name))
                        continue
                    }
                    clear(name)
                    if(result.getString("status")!="ok") {
                        index.applySynced(name,row(name)?.opt("value"))
                        changed.add(name)
                    }
                }
            }
            pull()
        }
        return changed
    }
}
