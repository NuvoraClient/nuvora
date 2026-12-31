package dev.nuvora.player

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.json.JSONArray

internal const val UNIFIED_PAGE = 24
internal enum class Origin { PLAYLIST, FOLDER, SERVER, CLOUD, ADDON }

// Keep stable source references here. Every playback still requires fresh source authorization.
internal class Version(val source: Origin, val owner: String, val ref: String, val title: String,
    val label: String, val episode: Boolean, val automatic: String?, val extra: JSONObject = JSONObject(),
    val correction: String? = null) {
    val id = positionDigest(source.name, owner, ref, episode.toString())
    val match = (correction ?: automatic)?.takeUnless { it == "separate" } ?: "single:$id"
    val group = positionDigest(episode.toString(), match)
    val quality = extra.optInt("height").takeIf { it > 0 } ?: MediaMatch.quality(title)
    fun encode() = JSONObject().put("source", source.name).put("owner", owner).put("ref", ref)
        .put("title", title).put("label", label).put("episode", episode).put("automatic", automatic)
        .put("extra", extra).toString().toByteArray()
}

internal data class Edition(val version: Version, val count: Int)
internal class UnifiedStore(context: Context, databaseName:String, private val master: () -> SecretKey) :
    SQLiteOpenHelper(context, databaseName, null, 7) {
    constructor(context:Context,master:()->SecretKey):this(context,"unified.db",master)
    private val artwork by lazy { ArtworkDisk.open(context.cacheDir) }
    private fun feeds(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS pending_points(scope TEXT PRIMARY KEY)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS play_points(
            scope TEXT, work TEXT, playable TEXT, partial INTEGER, data BLOB, PRIMARY KEY(scope,work,playable))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS play_sources(
            scope TEXT, media INTEGER, work TEXT, playable TEXT, PRIMARY KEY(scope,media))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS episode_progress(
            scope TEXT, work TEXT, episode TEXT, data BLOB, PRIMARY KEY(scope, work, episode))""")
        db.execSQL("CREATE TABLE IF NOT EXISTS continuing(scope TEXT,work TEXT,data BLOB,PRIMARY KEY(scope,work))")
        db.execSQL("CREATE TABLE IF NOT EXISTS feeds(scope TEXT,id TEXT,stamp INTEGER,data BLOB,PRIMARY KEY(scope,id))")
        db.execSQL("CREATE INDEX IF NOT EXISTS feeds_age ON feeds(scope,stamp)")
        db.execSQL("CREATE TABLE IF NOT EXISTS expansions(scope TEXT,id TEXT,PRIMARY KEY(scope,id))")
    }
    override fun onCreate(db: SQLiteDatabase) {
        feeds(db)
        createJournal(db)
        db.execSQL("CREATE TABLE keys(scope TEXT PRIMARY KEY, key BLOB)")
        db.execSQL("CREATE TABLE versions(scope TEXT, id TEXT, source TEXT, owner TEXT, work TEXT, quality INTEGER, data BLOB, PRIMARY KEY(scope,id))")
        db.execSQL("CREATE INDEX works ON versions(scope,work,quality DESC,id)")
        db.execSQL("CREATE INDEX listing ON versions(scope)")
        db.execSQL("CREATE INDEX membership ON versions(scope,work)")
        db.execSQL("CREATE INDEX origins ON versions(scope,source,owner)")
        db.execSQL("CREATE TABLE corrections(scope TEXT,id TEXT,work TEXT,data BLOB, PRIMARY KEY(scope,id))")
        db.execSQL("CREATE TABLE cache(scope TEXT,work TEXT,data BLOB, PRIMARY KEY(scope,work))")
        db.execSQL("CREATE TABLE settings(scope TEXT PRIMARY KEY,data BLOB)")
        createDiscovery(db)
        db.execSQL("CREATE TABLE pending_catalog(scope TEXT PRIMARY KEY)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        feeds(db)
        createJournal(db)
        if(oldVersion<7)db.execSQL("INSERT OR IGNORE INTO pending_points SELECT DISTINCT scope FROM continuing")
        if (oldVersion < 4) {
            // Previous versions included a provider username or customer number in the label.
            db.rawQuery("SELECT scope,key FROM keys WHERE scope IN (SELECT scope FROM versions WHERE source='CLOUD')",null).use { keys ->
                while (keys.moveToNext()) {
                    val scope=keys.getString(0)
                    val key=SecretKeySpec(Envelope.decrypt(master(),keys.getBlob(1),scope.toByteArray()),"AES")
                    Index(db,scope,key,artwork).removeAccountLabels(oldVersion>=2)
                }
            }
        }
        if (oldVersion>=2) return
        createDiscovery(db)
        db.execSQL("CREATE TABLE pending_catalog(scope TEXT PRIMARY KEY)")
        db.execSQL("INSERT INTO pending_catalog SELECT scope FROM keys")
    }

    fun removeProfile(scope:String) {
        artwork.remove(scope)
        writableDatabase.transaction {
            for(table in listOf("pending_points","play_points","play_sources","episode_progress","continuing","feeds","expansions","journal","versions",
                "corrections","cache","settings","catalog","words","collections","picks","pending_catalog","keys")) {
                delete(table,"scope=?",arrayOf(scope))
            }
        }
    }

    fun library(scope: String): Index {
        val db = writableDatabase
        val key = db.transaction {
            rawQuery("SELECT key FROM keys WHERE scope=?", arrayOf(scope)).use {
                if (it.moveToFirst()) SecretKeySpec(Envelope.decrypt(master(), it.getBlob(0), scope.toByteArray()), "AES")
                else KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key ->
                    execSQL("INSERT INTO keys VALUES(?,?)", arrayOf(scope, Envelope.encrypt(master(), key.encoded, scope.toByteArray())))
                }
            }
        }
        return Index(db, scope, key,artwork).apply { migrate() }
    }

    class Index(private val db: SQLiteDatabase, val scope: String, private val key: SecretKey, storage: ArtworkDisk) {
        val artwork = storage.Library(scope,key)
        private fun seal(bytes: ByteArray, binding: String) = Envelope.encrypt(key, bytes, binding.toByteArray())
        private fun read(bytes: ByteArray, binding: String) = String(Envelope.decrypt(key, bytes, binding.toByteArray()))

        val journal = SyncJournal(db,scope,key)
        val discover = DiscoverIndex(db, scope, key)
        fun applySynced(name:String,value:Any?) {
            if(name=="language" || name=="small") {
                val fields=settings()
                if(value==null || value==JSONObject.NULL)fields.remove(name) else fields.put(name,value)
                configure(fields)
            } else if(name.startsWith("match:") && value is JSONObject) {
                val id=value.getString("id")
                if(name!="match:"+syncHash(id))return
                val episode=value.getBoolean("episode")
                val edit=runCatching { MediaMatch.correction(value.getString("value"),episode) }.getOrElse { return }
                val version=db.rawQuery("SELECT data FROM versions WHERE scope=? AND id=?",arrayOf(scope,id)).use {
                    if(it.moveToFirst())decode(Envelope.decrypt(key,it.getBlob(0),id.toByteArray()),edit) else null
                }
                if(version!=null && version.episode!=episode)return
                if(edit==null)db.delete("corrections","scope=? AND id=?",arrayOf(scope,id))
                else db.execSQL("INSERT OR REPLACE INTO corrections VALUES(?,?,?,?)",arrayOf(scope,id,
                    positionDigest(episode.toString(),if(edit=="separate")"single:$id" else edit),seal(edit.toByteArray(),"edit:$id")))
                if(version!=null){
                    db.execSQL("UPDATE versions SET work=? WHERE scope=? AND id=?",arrayOf(version.group,scope,id))
                    discover.record(version)
                }
            } else if(name.startsWith("episode:") && value is JSONObject) {
                val item=ContinueItem.decode(value)
                if(name!="episode:"+syncHash(item.play.episode?.id ?: return))return
                progress(item,value.optBoolean("watched"),true)
            } else if(name.startsWith("watch:") && value is JSONObject) {
                val item=ContinueItem.decode(value)
                if(name!="watch:"+syncHash(item.play.film.id))return
                // Episode records take precedence over a stale series summary.
                val episode=item.play.episode
                if(episode!=null && journal.get("episode:"+syncHash(episode.id)) is JSONObject)return
                val old=continuing().firstOrNull { it.play.film.id==item.play.film.id }
                val play=if(old!=null && old.play.episode?.id==item.play.episode?.id) old.play else item.play
                progress(item.copy(play=play),value.optBoolean("watched"),true)
            } else discover.applySynced(name,value)
        }

        fun removeAccountLabels(indexed:Boolean) {
            db.rawQuery("SELECT id,data FROM versions WHERE scope=? AND source='CLOUD'",arrayOf(scope)).use { rows ->
                while(rows.moveToNext()) {
                    val id=rows.getString(0)
                    val data=JSONObject(read(rows.getBlob(1),id))
                    data.put("label",data.getString("label").substringBefore(" · "))
                    val row=decode(data.toString().toByteArray(),null)
                    require(row.id==id)
                    db.execSQL("UPDATE versions SET data=? WHERE scope=? AND id=?",arrayOf(seal(row.encode(),id),scope,id))
                    if(indexed) discover.record(saved(row))
                }
            }
        }

        fun migrate() = db.transaction {
            // Decrypt the old single-card records only when their profile opens.
            if(delete("pending_points","scope=?",arrayOf(scope))>0) {
                rawQuery("SELECT work,data FROM continuing WHERE scope=? ORDER BY rowid",arrayOf(scope)).use { rows ->
                    while(rows.moveToNext()) {
                        val work=rows.getString(0)
                        val bytes=read(rows.getBlob(1),"continue:$work")
                        val item=ContinueItem.decode(JSONObject(bytes))
                        val playable=positionDigest(work,item.play.episode?.id ?: item.play.film.id)
                        execSQL("INSERT OR IGNORE INTO play_points VALUES(?,?,?,1,?)",
                            arrayOf(scope,work,playable,seal(bytes.toByteArray(),"point:$playable")))
                        if(item.media>0)execSQL("INSERT OR IGNORE INTO play_sources VALUES(?,?,?,?)",
                            arrayOf<Any>(scope,item.media,work,playable))
                    }
                }
            }
            if (delete("pending_catalog","scope=?",arrayOf(scope)) == 0) return@transaction
            rawQuery("""SELECT v.id,v.data,c.data,v.work FROM versions v LEFT JOIN corrections c
                ON c.scope=v.scope AND c.id=v.id WHERE v.scope=?""", arrayOf(scope)).use {
                while (it.moveToNext()) discover.record(it.version())
            }
            rawQuery("SELECT work FROM cache WHERE scope=?",arrayOf(scope)).use {
                while (it.moveToNext()) {
                    val work = it.getString(0)
                    cached(work)?.let { value -> discover.details(work,value) }
                }
            }
        }

        // The entire replacement runs on one worker thread. Failure or cancellation restores the old versions.
        fun replace(source: Origin, owner: String, scan: ((Version) -> Unit) -> Unit) = db.transaction {
            delete("versions", "scope=? AND source=? AND owner=?", arrayOf(scope, source.name, owner))
            scan { require(it.source == source && it.owner == owner); save(it) }
        }

        fun retain(source: Origin, owners: Set<String>) = db.transaction {
            val stale = rawQuery("SELECT DISTINCT owner FROM versions WHERE scope=? AND source=?",
                arrayOf(scope, source.name)).use { rows ->
                buildList { while (rows.moveToNext()) if (rows.getString(0) !in owners) add(rows.getString(0)) }
            }
            stale.forEach { delete("versions", "scope=? AND source=? AND owner=?", arrayOf(scope, source.name, it)) }
        }

        fun save(row: Version) {
            if (db.inTransaction()) insert(row) else db.transaction { insert(row) }
        }

        private fun insert(row: Version) {
            db.execSQL("""INSERT OR REPLACE INTO versions VALUES(?,?,?,?,coalesce(
                (SELECT work FROM corrections WHERE scope=? AND id=?),?),?,?)""",
                arrayOf(scope, row.id, row.source.name, row.owner, scope, row.id, row.group, row.quality, seal(row.encode(), row.id)))
            discover.record(if (row.episode) saved(row) else row)
        }

        fun saved(row: Version): Version = db.rawQuery("""SELECT v.id,v.data,c.data,v.work
            FROM versions v LEFT JOIN corrections c ON c.scope=v.scope AND c.id=v.id
            WHERE v.scope=? AND v.id=?""", arrayOf(scope, row.id)).use { rows ->
            require(rows.moveToFirst())
            rows.version()
        }

        fun remove(row: Version) {
            db.delete("versions", "scope=? AND id=?", arrayOf(scope, row.id))
        }

        fun corrected(row:Version):String = db.rawQuery("SELECT data FROM corrections WHERE scope=? AND id=?",
            arrayOf(scope,row.id)).use { if(it.moveToFirst()) read(it.getBlob(0),"edit:"+row.id) else row.match }

        // An explicit match may share no words or provider IDs with this film.
        // Send only numeric references for a fresh server permission check.
        fun correctedPlaylists(episode: Boolean, matches: Set<String>): List<Int> = buildSet {
            for (match in matches) {
                val work = positionDigest(episode.toString(), match)
                db.rawQuery("""SELECT v.id,v.data,c.data,v.work FROM versions v
                    JOIN corrections c ON c.scope=v.scope AND c.id=v.id
                    WHERE v.scope=? AND v.work=? AND v.source=?""",
                    arrayOf(scope, work, Origin.PLAYLIST.name)).use { rows ->
                    while (rows.moveToNext()) rows.version().ref.toIntOrNull()?.let { add(it) }
                }
            }
        }.sorted()

        fun correct(row: Version, input: String): Version = db.transaction {
            val value = MediaMatch.correction(input, row.episode)
            journal.edit("match:"+syncHash(row.id),JSONObject().put("id",row.id).put("episode",row.episode).put("value",value.orEmpty()))
            val changed = decode(row.encode(), value)
            if (value == null) delete("corrections", "scope=? AND id=?", arrayOf(scope, row.id))
            else execSQL("INSERT OR REPLACE INTO corrections VALUES(?,?,?,?)",
                arrayOf(scope, row.id, changed.group, seal(value.toByteArray(), "edit:"+row.id)))
            execSQL("UPDATE versions SET work=? WHERE scope=? AND id=? AND work=?",
                arrayOf(changed.group, scope, row.id, row.group))
            require(android.database.DatabaseUtils.longForQuery(this, "SELECT changes()", null) == 1L)
            discover.record(changed)
            changed
        }

        private fun decode(bytes: ByteArray, correction: String?) = with(JSONObject(String(bytes))) {
            Version(Origin.valueOf(getString("source")), getString("owner"), getString("ref"), getString("title"),
                getString("label"), getBoolean("episode"), opt("automatic") as? String, getJSONObject("extra"), correction)
        }

        private fun android.database.Cursor.version(): Version {
            val id = getString(0)
            val edit = if (isNull(2)) null else read(getBlob(2), "edit:$id")
            return decode(Envelope.decrypt(key, getBlob(1), id.toByteArray()), edit).also {
                require(it.id == id && it.group == getString(3))
            }
        }

        // Find the first occurrence of each work with an indexed probe. Stop as soon as the
        // page fills instead of grouping and sorting every source on every Back or page action.
        fun page(offset: Int): List<Edition> = db.rawQuery("""SELECT v.id,v.data,c.data,v.work,
            (SELECT count(*) FROM versions n WHERE n.scope=v.scope AND n.work=v.work)
            FROM versions v INDEXED BY listing LEFT JOIN corrections c ON c.scope=v.scope AND c.id=v.id
            WHERE v.scope=? AND NOT EXISTS(SELECT 1 FROM versions prior
                WHERE prior.scope=v.scope AND prior.work=v.work AND prior.rowid<v.rowid)
            ORDER BY v.rowid LIMIT ? OFFSET ?""",
            arrayOf(scope, (UNIFIED_PAGE+1).toString(), offset.toString())).use { rows ->
            buildList { while (rows.moveToNext()) add(Edition(rows.version(), rows.getInt(4))) }
        }

        fun versions(work: String, offset: Int, preferSmall: Boolean): List<Version> {
            val direction = if (preferSmall) "ASC" else "DESC"
            return db.rawQuery("""SELECT v.id,v.data,c.data,v.work FROM versions v LEFT JOIN corrections c
                ON c.scope=v.scope AND c.id=v.id WHERE v.scope=? AND v.work=?
                ORDER BY v.quality=0,v.quality $direction,v.id LIMIT ? OFFSET ?""",
                arrayOf(scope, work, (UNIFIED_PAGE+1).toString(), offset.toString())).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.version()) }
            }
        }

        fun browse(criteria: Criteria, offset: Int, parent: Card? = null, recommend: Boolean = false): List<Card> {
            if (criteria == Criteria() && parent == null && !recommend) return page(offset).map { it.version.card() }
            return discover.results(criteria,offset,parent,recommend).map { id ->
                val row = db.rawQuery("""SELECT v.id,v.data,c.data,v.work FROM versions v LEFT JOIN corrections c
                    ON c.scope=v.scope AND c.id=v.id WHERE v.scope=? AND v.rowid=?""",arrayOf(scope,id)).use {
                    check(it.moveToFirst())
                    it.version()
                }
                when {
                    criteria.kind == VideoKind.SHOW -> with(requireNotNull(row.point())) {
                        Card(VideoKind.SHOW,match,title,Discovery.year(title))
                    }
                    parent?.kind == VideoKind.SHOW -> parent.copy(kind=VideoKind.SEASON,
                        season=requireNotNull(row.point()).season,description="")
                    else -> row.card()
                }
            }
        }

        fun position(play:CatalogPlay):Position? {
            val work=positionDigest(scope,play.film.id)
            val playable=positionDigest(work,play.episode?.id ?: play.film.id)
            val point=db.rawQuery("SELECT data FROM play_points WHERE scope=? AND work=? AND playable=?",
                arrayOf(scope,work,playable)).use {
                if(it.moveToFirst()) JSONObject(read(it.getBlob(0),"point:$playable")) else null
            }
            if(point!=null)return Position(point.getLong("seconds").toDouble(),0,point.optBoolean("watched"))
            val prior=continuing().firstOrNull { it.play.film.id==play.film.id && it.play.episode?.id==play.episode?.id }
            if(prior!=null)return Position(prior.seconds.toDouble(),0)
            val name=play.episode?.let { "episode:"+syncHash(it.id) } ?: "watch:"+syncHash(play.film.id)
            val saved=journal.get(name) as? JSONObject ?: return null
            return Position(saved.getLong("seconds").toDouble(),0,saved.optBoolean("watched"))
        }

        fun linked(media:Int):CatalogPlay?=db.rawQuery("""SELECT p.playable,p.data FROM play_sources s
            JOIN play_points p USING(scope,work,playable) WHERE s.scope=? AND s.media=?""",
            arrayOf(scope,media.toString())).use {
            if(it.moveToFirst())ContinueItem.decode(JSONObject(read(it.getBlob(1),"point:"+it.getString(0)))).play else null
        }

        fun mark(plays:List<CatalogPlay>,watched:Boolean)=db.transaction {
            require(plays.isNotEmpty() && plays.all { it.film.id==plays.first().film.id && it.film.series==(it.episode!=null) })
            plays.forEach { progress(ContinueItem(it,0),watched) }
        }

        // Each episode has an independent checkpoint. Only the newest partial one goes on Home.
        // Keep the completion marker (1f) even when the resume point is cleared.
        fun progress(item: ContinueItem, watched: Boolean = false, remote:Boolean=false) = db.transaction {
            val id=positionDigest(scope,item.play.film.id)
            if (!remote && item.seconds > 0 && journal.hasDismissals()) {
                val previous = ResumeKey.of(item)
                if (journal.get(previous.name) != null) dismiss(previous, false)
            }
            val playable = item.play.episode?.id ?: item.play.film.id.takeUnless { item.play.film.series }
            if(playable!=null) {
                val key=positionDigest(id,playable)
                val point=item.localValue().put("watched",watched)
                execSQL("INSERT OR REPLACE INTO play_points VALUES(?,?,?,?,?)",arrayOf(scope,id,key,
                    if(item.seconds>0 && !watched)1 else 0,seal(point.toString().toByteArray(),"point:$key")))
                if(item.media>0)execSQL("INSERT OR REPLACE INTO play_sources VALUES(?,?,?,?)",arrayOf<Any>(scope,item.media,id,key))
            }
            val latest=if(item.seconds>0 && !watched)item else db.rawQuery(
                "SELECT playable,data FROM play_points WHERE scope=? AND work=? AND partial=1 ORDER BY rowid DESC LIMIT 1",
                arrayOf(scope,id)).use {
                    if(it.moveToFirst())ContinueItem.decode(JSONObject(read(it.getBlob(1),"point:"+it.getString(0)))) else null
                }
            if(!remote && !scope.offlineScope()) {
                val value=item.syncValue(watched)
                item.play.episode?.let {
                    journal.edit("episode:"+syncHash(it.id),value)
                }
                journal.edit("watch:"+syncHash(item.play.film.id),if(latest!=null && latest!==item)latest.syncValue(false) else value)
            }
            if (playable != null) {
                val key = positionDigest(id, playable)
                val fraction = if (watched) 1f else item.fraction
                if (fraction != null) {
                    val data = JSONObject().put("id", playable).put("fraction", fraction.toDouble())
                    execSQL("INSERT OR REPLACE INTO episode_progress VALUES(?,?,?,?)",
                        arrayOf(scope, id, key, seal(data.toString().toByteArray(), "episode:$key")))
                } else if (item.seconds <= 0 || !item.play.film.series) {
                    delete("episode_progress", "scope=? AND work=? AND episode=?", arrayOf(scope, id, key))
                }
            }
            if(latest==null) db.delete("continuing","scope=? AND work=?",arrayOf(scope,id))
            else db.execSQL("INSERT OR REPLACE INTO continuing VALUES(?,?,?)",
                arrayOf(scope,id,seal(latest.encode(),"continue:$id")))
        }

        // A completed episode has a saved meter and no partial checkpoint.
        // An explicit reset removes the meter. Keep the payload encrypted at rest.
        fun completedSeries() = db.rawQuery("""SELECT p.playable,p.data FROM play_points p
            JOIN episode_progress e ON e.scope=p.scope AND e.work=p.work AND e.episode=p.playable
            WHERE p.scope=? AND p.partial=0 GROUP BY p.work ORDER BY MAX(p.rowid) DESC LIMIT 100""",
            arrayOf(scope)).use { rows ->
            buildList {
                while(size<12 && rows.moveToNext()) {
                    val value=JSONObject(read(rows.getBlob(1),"point:"+rows.getString(0)))
                    if(value.optBoolean("watched") && value.has("video")) add(ContinueItem.decode(value).play)
                }
            }
        }

        fun continuing()=db.rawQuery("SELECT work,data FROM continuing WHERE scope=? ORDER BY rowid DESC LIMIT 50",
            arrayOf(scope)).use { rows ->
            buildList {
                while(rows.moveToNext()) add(ContinueItem.decode(JSONObject(read(rows.getBlob(1),"continue:"+rows.getString(0)))))
            }
        }

        // Read a page of posters together, off the UI thread. Older installations
        // only have resume points, which CinemaPane also uses for the Resume action.
        fun movieProgress(ids: Collection<String>): Map<String, Float> = buildMap {
            for (batch in ids.distinct().chunked(100)) {
                val works = batch.map { positionDigest(scope, it) }
                val marks = works.joinToString(",") { "?" }
                db.rawQuery("SELECT episode,data FROM episode_progress WHERE scope=? AND work IN ($marks)",
                    (listOf(scope) + works).toTypedArray()).use { rows ->
                    while (rows.moveToNext()) {
                        val point = JSONObject(read(rows.getBlob(1), "episode:" + rows.getString(0)))
                        val id = point.getString("id")
                        if (id in batch) put(id, point.getDouble("fraction").toFloat())
                    }
                }
            }
        }

        fun episodeProgress(film: Film): Map<String, Float> {
            val work = positionDigest(scope, film.id)
            return db.rawQuery("SELECT episode,data FROM episode_progress WHERE scope=? AND work=?",
                arrayOf(scope, work)).use { rows ->
                buildMap {
                    while (rows.moveToNext()) {
                        val point = JSONObject(read(rows.getBlob(1), "episode:" + rows.getString(0)))
                        put(point.getString("id"), point.getDouble("fraction").toFloat())
                    }
                }
            }
        }

        fun savedEpisodes(portable:Boolean=false):JSONArray {
            require(scope.offlineScope())
            return db.rawQuery("""SELECT e.work,e.episode,e.data,p.data FROM episode_progress e
                LEFT JOIN play_points p ON p.scope=e.scope AND p.work=e.work AND p.playable=e.episode
                WHERE e.scope=? ORDER BY p.rowid""",arrayOf(scope)).use { rows ->
                val result=JSONArray()
                while(rows.moveToNext()) {
                    val point=JSONObject(read(rows.getBlob(2),"episode:"+rows.getString(1)))
                    if(!rows.isNull(3)) {
                        val value=JSONObject(read(rows.getBlob(3),"point:"+rows.getString(1)))
                        val checkpoint = ContinueItem.decode(value).portable().put("watched",value.optBoolean("watched"))
                        if(portable)checkpoint.put("media",0)
                        point.put("checkpoint",checkpoint)
                    }
                    result.put(point.put("work",rows.getString(0)))
                }
                result
            }
        }

        fun loadEpisodes(items:JSONArray,portable:Boolean=false) {
            require(scope.offlineScope())
            for(row in items.objectsList()) {
                val work=row.optJSONObject("checkpoint")?.let { positionDigest(scope,it.getString("id")) } ?: row.getString("work")
                val id=row.getString("id")
                val episode=positionDigest(work,id)
                val fraction=row.getDouble("fraction")
                require(work.length==44 && fraction in 0.0..1.0)
                row.optJSONObject("checkpoint")?.let { value ->
                    val item=ContinueItem.decode(value).let { if(portable)it.copy(media=0) else it }
                    require(work==positionDigest(scope,item.play.film.id) && id==(item.play.episode?.id ?: item.play.film.id))
                    progress(item,value.optBoolean("watched"))
                }
                val point=JSONObject().put("id",id).put("fraction",fraction)
                db.execSQL("INSERT OR REPLACE INTO episode_progress VALUES(?,?,?,?)",arrayOf(scope,work,episode,
                    seal(point.toString().toByteArray(),"episode:$episode")))
            }
        }

        fun clearProgress() = db.transaction {
            if (scope.offlineScope()) delete("journal","scope=? AND name GLOB 'dismissed:*'",arrayOf(scope))
            delete("play_points","scope=?",arrayOf(scope))
            delete("play_sources","scope=?",arrayOf(scope))
            delete("episode_progress", "scope=?", arrayOf(scope))
            delete("continuing", "scope=?", arrayOf(scope))
        }

        fun feed(id:String):Pair<Long,ByteArray>? = db.rawQuery("SELECT stamp,data FROM feeds WHERE scope=? AND id=?",
            arrayOf(scope,id)).use { if (!it.moveToFirst()) null else it.getLong(0) to
                Envelope.decrypt(key,it.getBlob(1),"feed:$id".toByteArray()) }

        fun cacheFeed(id:String, data:ByteArray) {
            if(data.size>1024*1024) return
            val bytes=seal(data,"feed:$id")
            db.transaction {
                execSQL("INSERT OR REPLACE INTO feeds VALUES(?,?,?,?)",arrayOf(scope,id,System.currentTimeMillis(),bytes))
                execSQL("DELETE FROM feeds WHERE rowid IN (SELECT rowid FROM feeds WHERE scope=? ORDER BY stamp DESC LIMIT -1 OFFSET 160)",arrayOf(scope))
            }
        }
        fun expanded(id:String) = db.rawQuery("SELECT 1 FROM expansions WHERE scope=? AND id=?",
            arrayOf(scope,id)).use { it.moveToFirst() }

        fun rememberShow(id:String) {
            db.execSQL("INSERT OR IGNORE INTO expansions VALUES(?,?)",arrayOf(scope,id))
        }

        fun nextEpisode(media:Int):Card? {
            val id=positionDigest(Origin.PLAYLIST.name,"playlist",media.toString(),"true")
            return db.rawQuery("""SELECT v.id,v.data,c.data,v.work FROM catalog a
                JOIN catalog b ON b.scope=a.scope AND b.series=a.series
                JOIN versions v ON v.scope=b.scope AND v.id=b.id
                LEFT JOIN corrections c ON c.scope=v.scope AND c.id=v.id
                WHERE a.scope=? AND a.id=? AND (b.season>a.season OR b.season=a.season AND b.number>a.number)
                ORDER BY b.season,b.number LIMIT 1""",arrayOf(scope,id)).use {
                if(it.moveToFirst()) it.version().card() else null
            }
        }

        fun settings() = db.rawQuery("SELECT data FROM settings WHERE scope=?", arrayOf(scope)).use {
            if (it.moveToFirst()) JSONObject(read(it.getBlob(0), "settings")) else JSONObject()
        }
        fun preferSmall(value: Boolean) {
            journal.edit("small",value)
            val data = settings().put("small", value)
            db.execSQL("INSERT OR REPLACE INTO settings VALUES(?,?)", arrayOf(scope, seal(data.toString().toByteArray(), "settings")))
        }
        fun configure(data: JSONObject) = db.transaction {
            execSQL("INSERT OR REPLACE INTO settings VALUES(?,?)", arrayOf(scope, seal(data.toString().toByteArray(), "settings")))
            delete("cache", "scope=?", arrayOf(scope))
        }
        fun cached(work: String): JSONObject? = db.rawQuery("SELECT data FROM cache WHERE scope=? AND work=?",
            arrayOf(scope, work)).use { if (it.moveToFirst()) JSONObject(read(it.getBlob(0), "meta:$work")) else null }

        fun cache(work: String, value: JSONObject) = db.transaction {
            val bytes = value.toString().toByteArray()
            require(bytes.size <= 512 * 1024)
            execSQL("INSERT OR REPLACE INTO cache VALUES(?,?,?)", arrayOf(scope, work, seal(bytes, "meta:$work")))
            discover.details(work,value)
            execSQL("DELETE FROM cache WHERE rowid IN (SELECT rowid FROM cache WHERE scope=? ORDER BY rowid DESC LIMIT -1 OFFSET 100)",
                arrayOf(scope))
        }
    }
}
