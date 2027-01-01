package dev.nuvora.player

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import androidx.core.database.sqlite.transaction
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

private const val RESUMABLE = "seconds > 0 AND kind IN ('vod','episode')"
private const val FIELDS = "id,title,category,kind,seconds,favorite,duration,revision,watched"
private const val CHANNEL_POSITION = "coalesce(channel_position,id)"
private const val PLAYLIST_ORDER = "COALESCE(p.display_position,0),p.id DESC"
private val words = Regex("""[\p{L}\p{N}]+""")

internal fun libraryKey() = keystoreKey("nuvora.library.v1")

// Each worker has its own helper. WAL keeps reads available during a background replacement.
internal class LocalLibrary(
    private val context: Context,
    val localScope:String="local",
    private val wrappingKey: () -> SecretKey = ::libraryKey
) : SQLiteOpenHelper(context, if(localScope.startsWith("direct-"))"$localScope.db" else offlineDatabase(localScope), null, 22), LibrarySource {
    constructor(context:Context,wrappingKey:()->SecretKey):this(context,"local",wrappingKey)
    private val viewer by lazy { LocalProfiles(context).list().find { it.id==localScope } }
    init { setWriteAheadLoggingEnabled(true) }
    override val origin: String? = null

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE settings (theme TEXT NOT NULL, wrapped BLOB NOT NULL)")
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        db.execSQL("INSERT INTO settings VALUES ('dark', ?)", arrayOf(Envelope.encrypt(wrappingKey(), key.encoded)))
        db.execSQL("""CREATE TABLE media (
            id INTEGER PRIMARY KEY, fingerprint TEXT NOT NULL UNIQUE, address BLOB NOT NULL,
            title TEXT NOT NULL, category TEXT NOT NULL, provider TEXT NOT NULL,
            kind TEXT NOT NULL, duration INTEGER, favorite INTEGER NOT NULL DEFAULT 0,
            seconds REAL NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 0,
            watched INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX category_filter ON media(kind,id)")
        db.execSQL("CREATE INDEX favorites ON media(id) WHERE favorite=1")
        db.execSQL("CREATE INDEX history ON media(watched)")
        db.execSQL("CREATE INDEX ongoing ON media(watched) WHERE $RESUMABLE")
        db.execSQL("CREATE VIRTUAL TABLE titles USING fts4(title,category,tokenize=unicode61)")
        db.execSQL("""CREATE TRIGGER index_title AFTER INSERT ON media BEGIN
            INSERT INTO titles(docid,title,category) VALUES(new.id,new.title,new.category);
            END""")
        createPlaylists(db)
        createGuide(db)
        indexGuide(db)
        createGuideSettings(db)
        addPlaylistOrder(db)
        createChannelGroups(db)
        createChannelLabels(db)
        createHiddenChannels(db)
        addChannelOrder(db)
        createLogos(db)
        createLiveHistory(db)
        createArtwork(db)
        createArchives(db)
        createSeries(db)
        addConnections(db)
        db.createLineup()
        db.createGroupOrder()
        db.createFeedSnapshots()
        db.createRecovery()
        db.execSQL("ALTER TABLE playlist_shows ADD COLUMN provider TEXT")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createPlaylists(db)
        if (oldVersion < 3) createGuide(db)
        if (oldVersion < 4) indexGuide(db)
        if (oldVersion < 5) createGuideSettings(db)
        if (oldVersion < 6) addPlaylistOrder(db)
        if (oldVersion < 7) createChannelGroups(db)
        if (oldVersion < 8) createChannelLabels(db)
        if (oldVersion < 9) createHiddenChannels(db)
        if (oldVersion < 10) addChannelOrder(db)
        if (oldVersion < 11) createLogos(db)
        if (oldVersion < 12) createLiveHistory(db)
        if (oldVersion < 13) createArtwork(db)
        if (oldVersion < 14) createArchives(db)
        if (oldVersion < 15) createSeries(db)
        if (oldVersion < 16) addConnections(db)
        if (oldVersion < 18) db.createLineup()
        if (oldVersion < 19) db.createGroupOrder()
        if (oldVersion < 20) {
            db.createFeedSnapshots()
            db.execSQL("DELETE FROM feed_snapshots")
        }
        if(oldVersion<22)db.createRecovery()
        if(oldVersion<21) db.execSQL("ALTER TABLE playlist_shows ADD COLUMN provider TEXT")
    }

    override fun canCapture(id: Int) = readableDatabase.rawQuery("""
        SELECT 1 FROM active_items i
        JOIN playlists p ON p.id=i.playlist JOIN media m ON m.id=i.media
        WHERE i.media=? AND p.enabled=1 AND m.visible=1 AND m.kind='live' AND i.kind='live' LIMIT 1
    """, arrayOf(id.toString())).use { it.moveToFirst() && it.getInt(0) == 1 }

    override fun capture(id: Int, recording: String?): Stream {
        if (!canCapture(id)) throw ServerError(403)
        if (recording != null) return Stream(recording, Position(0.0, 0))
        val stream = stream(id)
        val hls = stream.formats.choices[Delivery.HLS]
        return Stream(hls ?: stream.url, stream.position, connections = stream.connections, recordable = true).also { it.capacityKey = stream.capacityKey }
    }


    private fun addConnections(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE playlist_items ADD COLUMN connections INTEGER CHECK(connections BETWEEN 1 AND 999999)")
    }

    private fun createSeries(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE playlist_items ADD COLUMN series TEXT")
        db.execSQL("ALTER TABLE playlist_items ADD COLUMN ordinal INTEGER")
        db.execSQL("CREATE INDEX episode_sequence ON playlist_items(series,ordinal,media) WHERE series IS NOT NULL")
        // The existing watched column is visit order, independent of completion.
        db.execSQL("CREATE TABLE completed(media INTEGER PRIMARY KEY)")
        db.execSQL("""CREATE TRIGGER delete_completion AFTER DELETE ON media BEGIN
            DELETE FROM completed WHERE media=old.id;
        END""")
    }

    private fun createArchives(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE playlist_items ADD COLUMN archive_days INTEGER")
        db.execSQL("ALTER TABLE playlist_items ADD COLUMN archive_zone TEXT")
    }

    private fun createArtwork(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE programme_artwork(playlist INTEGER NOT NULL, channel TEXT NOT NULL,
            starts INTEGER NOT NULL, link BLOB NOT NULL, PRIMARY KEY(playlist,channel,starts)) WITHOUT ROWID""")
        db.execSQL("""CREATE TRIGGER delete_programme_artwork AFTER DELETE ON programmes BEGIN
            DELETE FROM programme_artwork WHERE playlist=old.playlist AND channel=old.channel AND starts=old.starts;
        END""")
    }

    private fun createLiveHistory(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE live_history(media INTEGER PRIMARY KEY, visit INTEGER NOT NULL UNIQUE)")
        db.execSQL("INSERT INTO live_history SELECT id,watched FROM media WHERE kind='live' AND watched>0")
        db.execSQL("""CREATE TRIGGER delete_live_history AFTER DELETE ON media BEGIN
            DELETE FROM live_history WHERE media=old.id;
        END""")
    }

    private fun createLogos(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE playlist_items ADD COLUMN logo BLOB")
        db.execSQL("""CREATE TABLE channel_logos(media INTEGER PRIMARY KEY, revision INTEGER NOT NULL,
            pixels BLOB CHECK(length(pixels)=24576))""")
        db.execSQL("""CREATE TRIGGER delete_channel_logo AFTER DELETE ON media BEGIN
            DELETE FROM channel_logos WHERE media=old.id;
        END""")
    }

    private fun addChannelOrder(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE media ADD COLUMN channel_position INTEGER CHECK(channel_position>0)")
        db.execSQL("CREATE INDEX channel_order ON media($CHANNEL_POSITION)")
        db.execSQL("CREATE INDEX live_channel_order ON media(kind,$CHANNEL_POSITION)")
    }

    private fun createHiddenChannels(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE hidden_channels(id INTEGER PRIMARY KEY AUTOINCREMENT,
            media INTEGER UNIQUE, name TEXT NOT NULL)""")
        db.execSQL("CREATE UNIQUE INDEX hidden_provider_group ON hidden_channels(name) WHERE media IS NULL")
        db.execSQL("""CREATE TRIGGER delete_hidden_channel AFTER DELETE ON media BEGIN
            DELETE FROM hidden_channels WHERE media=old.id;
            END""")
    }

    private fun createChannelLabels(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE channel_labels(media INTEGER PRIMARY KEY, label_name TEXT,
            label_number INTEGER UNIQUE CHECK(label_number BETWEEN 1 AND 999999), label_version INTEGER NOT NULL)""")
        db.execSQL("""CREATE TRIGGER delete_channel_label AFTER DELETE ON media BEGIN
            DELETE FROM channel_labels WHERE media=old.id;
            END""")
        // Keep both the original and the personal label searchable, including after a refresh.
        db.execSQL("DROP TRIGGER IF EXISTS replace_title")
        db.execSQL("""CREATE TRIGGER replace_title AFTER UPDATE OF title,category,kind ON media
            WHEN old.title != new.title OR old.category != new.category OR old.kind != new.kind BEGIN
            UPDATE titles SET title=(${indexedTitle("new.id")}),category=new.category WHERE docid=new.id;
            END""")
    }

    private fun indexedTitle(id: String) = """SELECT m.title || CASE WHEN m.kind='live'
        THEN ' ' || coalesce(l.label_name,'') || ' ' || coalesce(l.label_number,'') ELSE '' END
        FROM media m LEFT JOIN channel_labels l ON l.media=m.id WHERE m.id=$id"""

    private fun createChannelGroups(db: SQLiteDatabase) {
        // A stale editor must never target a different channel after a playlist refresh.
        // Track the last issued ID without rebuilding media and its search index.
        db.execSQL("CREATE TABLE media_sequence(last_id INTEGER NOT NULL)")
        db.execSQL("INSERT INTO media_sequence SELECT coalesce(max(id),0) FROM media")
        db.execSQL("""CREATE TABLE channel_groups(id INTEGER PRIMARY KEY AUTOINCREMENT,
            name TEXT NOT NULL UNIQUE, revision INTEGER NOT NULL DEFAULT 1)""")
        db.execSQL("""CREATE TABLE channel_group_members(group_id INTEGER NOT NULL, media INTEGER NOT NULL,
            PRIMARY KEY(group_id,media))""")
        db.execSQL("CREATE INDEX member_channel ON channel_group_members(media)")
        // Playlist refresh rebuilds playlist_items. Only final removal of a stream drops membership.
        db.execSQL("""CREATE TRIGGER delete_channel_memberships AFTER DELETE ON media BEGIN
            DELETE FROM channel_group_members WHERE media=old.id;
            END""")
        db.execSQL("""CREATE TRIGGER delete_group_members AFTER DELETE ON channel_groups BEGIN
            DELETE FROM channel_group_members WHERE group_id=old.id;
            END""")
    }

    private fun addPlaylistOrder(db: SQLiteDatabase) {
        // Existing and newly imported playlists precede ranked rows, newest first.
        db.execSQL("ALTER TABLE playlists ADD COLUMN display_position INTEGER CHECK(display_position > 0)")
    }

    private fun createGuideSettings(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE guide_settings(playlist INTEGER NOT NULL, media INTEGER NOT NULL,
            channel TEXT, minutes INTEGER NOT NULL CHECK(minutes BETWEEN -1440 AND 1440),
            PRIMARY KEY(playlist,media))""")
        db.execSQL("CREATE INDEX manual_channels ON guide_settings(playlist,channel) WHERE channel IS NOT NULL")
    }

    private fun indexGuide(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX guide_groups ON media(category,id) WHERE visible=1 AND kind='live'")
        db.execSQL("CREATE INDEX source_groups ON playlist_items(playlist,category,media) WHERE kind='live'")
        db.execSQL("CREATE VIRTUAL TABLE programme_search USING fts4(title,tokenize=unicode61)")
        db.execSQL("INSERT INTO programme_search(docid,title) SELECT rowid,title FROM programmes")
        db.execSQL("""CREATE TRIGGER add_programme AFTER INSERT ON programmes BEGIN
            INSERT INTO programme_search(docid,title) VALUES(new.rowid,new.title);
            END""")
        db.execSQL("""CREATE TRIGGER remove_programme AFTER DELETE ON programmes BEGIN
            DELETE FROM programme_search WHERE docid=old.rowid;
            END""")
    }

    private fun createGuide(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE programmes(playlist INTEGER NOT NULL, channel TEXT NOT NULL,
            starts INTEGER NOT NULL, ends INTEGER NOT NULL, title TEXT NOT NULL, description TEXT NOT NULL,
            PRIMARY KEY(playlist,channel,starts))""")
        db.execSQL("CREATE INDEX live_providers ON playlist_items(playlist,provider) WHERE kind='live'")
    }

    private fun createPlaylists(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE media ADD COLUMN visible INTEGER NOT NULL DEFAULT 1")
        db.execSQL("""CREATE TABLE playlists(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL,
            enabled INTEGER NOT NULL DEFAULT 1, revision INTEGER NOT NULL DEFAULT 1,
            quick INTEGER NOT NULL DEFAULT 0, handle TEXT NOT NULL)""")
        db.execSQL("CREATE UNIQUE INDEX quick_import ON playlists(quick) WHERE quick=1")
        db.execSQL("""CREATE TABLE playlist_items(playlist INTEGER NOT NULL, media INTEGER NOT NULL,
            title TEXT,kind TEXT,category TEXT,provider TEXT,duration INTEGER,PRIMARY KEY(playlist,media))""")
        db.execSQL("CREATE INDEX item_membership ON playlist_items(media,playlist)")
        db.execSQL("""CREATE TRIGGER delete_title AFTER DELETE ON media BEGIN
            DELETE FROM titles WHERE docid=old.id;
            END""")
        db.execSQL("""INSERT INTO playlists(name,quick,handle)
            SELECT 'Imported files',1,? WHERE EXISTS(SELECT 1 FROM media)""", arrayOf(UUID.randomUUID().toString()))
        db.execSQL("INSERT INTO playlist_items SELECT 1,id,title,kind,category,provider,duration FROM media")
    }

    // Unwrap once per open library so large imports avoid a Keystore call per title.
    private val key by lazy {
        readableDatabase.rawQuery("SELECT wrapped FROM settings", null).use {
            check(it.moveToFirst())
            SecretKeySpec(Envelope.decrypt(wrappingKey(), it.getBlob(0)), "AES")
        }
    }

    internal fun openAddress(data:ByteArray,hash:String)=String(Envelope.decrypt(key,data,hash.toByteArray()))
    internal fun sealAddress(address:String,hash:String)=Envelope.encrypt(key,address.toByteArray(),hash.toByteArray())

    override fun me() = readableDatabase.rawQuery("SELECT theme FROM settings", null).use {
        check(it.moveToFirst())
        Member(context.getString(R.string.local_device), it.getString(0), false, true,profileName=viewer?.name,localScope=localScope)
    }

    override fun setTheme(theme: String?, device: Boolean): Member {
        require(theme in listOf("dark","light","oled"))
        writableDatabase.execSQL("UPDATE settings SET theme=?", arrayOf(theme))
        return me()
    }

    override fun importPlaylist(input: InputStream, report: (Int) -> Unit, checkActive: () -> Unit) =
        ingest(input, null, report, checkActive)

    private fun quick(db: SQLiteDatabase): Int {
        db.rawQuery("SELECT id FROM playlists WHERE quick=1", null).use {
            if (it.moveToFirst()) {
                db.execSQL("UPDATE playlists SET revision=revision+1 WHERE quick=1")
                db.invalidateGuide(it.getInt(0))
                return it.getInt(0)
            }
        }
        return db.insertOrThrow("playlists", null, ContentValues().apply {
            put("name", "Imported files")
            put("quick", 1)
            put("handle", UUID.randomUUID().toString())
        }).toInt()
    }

    private fun ingest(input: InputStream, target: Int?, report: (Int) -> Unit, checkActive: () -> Unit,
                       portal: Boolean = false, parts: Int = 15, append: Boolean = false, reused:()->Unit={}): ImportSummary {
        val db = writableDatabase
        val secret = key
        val cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        val digest = MessageDigest.getInstance("SHA-256")
        val batch = mutableListOf<LocalEntry>()
        val groups=mutableSetOf<Pair<String,String>>()
        // Bind each entry once. SQLite fans out the same metadata into media,
        // playlist membership and group membership inside the transaction.
        fun SQLiteDatabase.startBatch() = execSQL("""CREATE TEMP TABLE entries(
            id INTEGER, fingerprint TEXT, address BLOB, title TEXT, kind TEXT, category TEXT,
            provider TEXT, duration INTEGER, logo BLOB, days INTEGER, zone TEXT, series TEXT,
            ordinal INTEGER, connections INTEGER, code TEXT)""")
        if (target != null) db.startBatch()
        var committed = 0
        fun flush() {
            if (batch.isEmpty()) return
            db.transaction {
                val playlist = target ?: quick(this)
                val previous = compileStatement("SELECT last_id FROM media_sequence").use { it.simpleQueryForLong() }
                var lastId = previous
                if (target == null) startBatch()
                val entries = BatchInsert(this, "INSERT INTO entries", "(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")
                val updates = mutableListOf<Pair<Long, LocalEntry>>()
                val addShow=BatchInsert(this,"INSERT OR REPLACE INTO playlist_shows","(?,?,?,?,?,?,?)")
                val addresses = batch.map { (it.config?.encode(it.url) ?: it.url).toByteArray() }
                val hashes=addresses.map { Base64.encodeToString(digest.digest(it),Base64.NO_WRAP) }
                val known=HashMap<String,Long>()
                val marks=hashes.joinToString(",") { "?" }
                if(previous>0) rawQuery("SELECT fingerprint,id FROM media WHERE fingerprint IN ($marks)",hashes.toTypedArray()).use {
                    while(it.moveToNext()) known[it.getString(0)]=it.getLong(1)
                }
                for ((index,item) in batch.withIndex()) {
                    checkActive()
                    if (target != null && !append && (groups.size>=10000 || groups.add(item.kind to item.group))) execSQL("INSERT OR IGNORE INTO group_order VALUES(?,?,?,?)",
                        arrayOf<Any>(playlist,item.kind,item.group,item.groupOrder ?: (10001L+committed+index)))
                    if (item.show != null) {
                        if (target == null || append) throw InvalidPlaylist()
                        val poster = item.logo?.let { Envelope.encrypt(secret,it.toByteArray(),"show:$playlist:${item.show}".toByteArray(),cipher) }
                        addShow.write(playlist,item.show,item.title,item.code,item.group,poster,item.provider)
                        continue
                    }
                    if (append && item.kind != "episode") throw InvalidPlaylist()
                    val hash = hashes[index]
                    // A named import reconciles shared URLs once, after all batches.
                    // Quick imports commit each batch and still update media immediately.
                    val existing = known[hash] ?: 0L
                    if(existing!=0L) reused()
                    val id = if (existing != 0L) existing else {
                        if (lastId >= Int.MAX_VALUE) throw PlaylistTooLarge()
                        ++lastId
                    }
                    val address = if (existing == 0L) {
                        known[hash] = id
                        Envelope.encrypt(secret, addresses[index], hash.toByteArray(), cipher)
                    } else {
                        if (target == null) updates.add(id to item)
                        null
                    }
                    val logo = item.logo?.let {
                        Envelope.encrypt(secret, it.toByteArray(), "logo:$playlist:$hash".toByteArray(),cipher)
                    }
                    entries.write(id, if (address != null) hash else null, address, item.title, item.kind,
                        item.group, item.provider, item.duration, logo, item.archiveDays, item.archiveZone,
                        item.series?.let { Base64.encodeToString(digest.digest(it.toByteArray()), Base64.NO_WRAP) },
                        item.ordinal, item.connections, item.code)
                }
                entries.flush()
                if (lastId != previous) execSQL("""INSERT INTO media(id,fingerprint,address,title,category,provider,kind,duration)
                    SELECT id,fingerprint,address,title,category,provider,kind,duration FROM entries WHERE address IS NOT NULL""")
                if (append) execSQL("INSERT OR IGNORE INTO affected SELECT id FROM entries")
                if (target != null) execSQL("""INSERT OR REPLACE INTO lineup
                    SELECT ?,id,kind,code,category FROM entries ORDER BY rowid""", arrayOf(playlist))
                for ((id,item) in updates) {
                    execSQL("UPDATE media SET visible=1,title=?,category=?,provider=?,kind=?,duration=? WHERE id=?",
                        arrayOf<Any?>(item.title,item.group,item.provider,item.kind,item.duration,id))
                }
                // Explicit columns also work with older databases that have a retired recording flag.
                execSQL("""INSERT OR REPLACE INTO playlist_items
                    (playlist,media,title,kind,category,provider,duration,logo,archive_days,archive_zone,series,ordinal,connections,usable)
                    SELECT ?,id,title,kind,category,provider,duration,logo,days,zone,series,ordinal,connections,1
                    FROM entries ORDER BY rowid""", arrayOf(playlist))
                execSQL(if (target == null) "DROP TABLE entries" else "DELETE FROM entries")
                addShow.flush()
                if (lastId != previous) execSQL("UPDATE media_sequence SET last_id=?", arrayOf(lastId))
                checkActive()
            }
            committed += batch.size
            batch.clear()
            report(committed)
        }
        val result = parseLocalPlaylist(input, checkActive, portal = portal) {
            if (parts.includes(it.kind)) batch.add(it)
            if (batch.size == 250) flush()
        }
        flush()
        if (target != null) db.execSQL("DROP TABLE entries")
        if (committed == 0) throw InvalidPlaylist()
        if(target==null)db.transaction { reconnectPersonal() }
        return ImportSummary(committed,result.skipped)
    }

    override fun playlists() = readPlaylists(false)
    override fun pickerPlaylists() = readPlaylists(true)
    private fun readPlaylists(picker:Boolean):List<Playlist> = readableDatabase.rawQuery(
        if(picker) """SELECT p.id,p.name,p.enabled,p.revision,p.handle,0,0,p.parts,p.quick
           FROM playlists p ORDER BY $PLAYLIST_ORDER""" else
        """SELECT p.id,p.name,p.enabled,p.revision,p.handle,count(i.media)+(SELECT count(*) FROM playlist_shows WHERE playlist=p.id),min(i.kind='radio'),p.parts,p.quick
           FROM playlists p
           LEFT JOIN playlist_items i ON i.playlist=p.id GROUP BY p.id ORDER BY $PLAYLIST_ORDER""", null
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) add(Playlist(rows.getInt(0), rows.getString(1), rows.getInt(2) == 1,
                rows.getInt(3), rows.getString(4), rows.getInt(5), radioOnly = rows.getInt(6) == 1, parts=rows.getInt(7),quick=rows.getInt(8)==1))
        }
    }

    override fun guidePlaylists() = readableDatabase.rawQuery("""SELECT p.id,p.name FROM playlists p WHERE p.enabled=1
        AND EXISTS(SELECT 1 FROM active_items WHERE playlist=p.id AND kind='live') ORDER BY $PLAYLIST_ORDER""",null).use {
        buildList { while (it.moveToNext()) add(LiveList(it.getInt(0),it.getString(1))) }
    }

    override fun shows(id: Int,query: String,offset: Int, provider:String?) = readableDatabase.rawQuery("""
        SELECT ref,title,code,category,poster,provider FROM (SELECT *,'episode' AS kind FROM playlist_shows) g
        WHERE playlist=? AND $selectedGroup AND (instr(lower(title),lower(?))>0 OR provider=nullif(?,'')) ORDER BY title,ref LIMIT 50 OFFSET ?
    """,arrayOf(id.toString(),query,provider.orEmpty(),offset.toString())).use {
        buildList { while (it.moveToNext()) add(ProviderShow(id,it.getString(0),it.getString(1),it.getString(2),it.getString(3),
            if(it.isNull(4)) null else String(Envelope.decrypt(key,it.getBlob(4),"show:$id:${it.getString(0)}".toByteArray())),it.getString(5))) }
    }

    override fun sections(id: Int,kind: String,query: String,offset: Int): GroupChoices {
        val db = readableDatabase
        val args = arrayOf(id.toString(),kind)
        val (revision,all) = db.rawQuery("""SELECT revision,NOT EXISTS(SELECT 1 FROM lineup_selection
            WHERE playlist=?1 AND kind=?2 AND code='') FROM playlists WHERE id=?1""",args).use {
            if (!it.moveToFirst()) throw ServerError(404)
            it.getInt(0) to (it.getInt(1)==1)
        }
        val items = db.rawQuery("""SELECT code,min(category),count(*),$selectedGroup FROM ($groupUnion) g
            WHERE instr(lower(category),lower(?3))>0 GROUP BY code
            ORDER BY min(coalesce((SELECT position FROM group_order o WHERE o.playlist=g.playlist
                AND o.kind=g.kind AND o.category=g.category),g.fallback)),code LIMIT 50 OFFSET ?4""",
            args + arrayOf(query,offset.toString())).use {
            buildList { while (it.moveToNext()) add(SourceGroup(it.getString(0),it.getString(1),it.getInt(2),it.getInt(3)==1)) }
        }
        return GroupChoices(revision,all,items)
    }

    override fun chooseGroup(id: Int,revision: Int,kind: String,code: String?,enabled: Boolean): Int =
        writableDatabase.transaction {
            val changed=compileStatement("UPDATE playlists SET revision=revision+1 WHERE id=? AND revision=? AND quick=0").use {
                it.bindLong(1,id.toLong())
                it.bindLong(2,revision.toLong())
                it.executeUpdateDelete()
            }
            if(changed!=1) throw ServerError(409)
            execSQL("CREATE TEMP TABLE affected(media INTEGER PRIMARY KEY)")
            // Changing one group cannot affect a different content type or an unrelated stream.
            execSQL("INSERT OR IGNORE INTO affected SELECT media FROM lineup WHERE playlist=? AND kind=?"+
                if(code==null) "" else " AND code=?", listOfNotNull<Any>(id,kind,code).toTypedArray())
            changeSelection(id,kind,code,enabled)
            // Only a URL shared between playlists can switch metadata providers.
            execSQL("""CREATE TEMP TABLE shared AS SELECT a.media FROM affected a WHERE EXISTS(
                SELECT 1 FROM playlist_items i WHERE i.media=a.media AND i.playlist<>?)""",arrayOf(id))
            execSQL("""UPDATE media SET visible=(SELECT p.enabled AND i.usable FROM playlist_items i
                JOIN playlists p ON p.id=i.playlist WHERE i.media=media.id AND i.playlist=?),
                category=(SELECT category FROM playlist_items i WHERE i.media=media.id AND i.playlist=?)
                WHERE id IN (SELECT media FROM affected EXCEPT SELECT media FROM shared)""",arrayOf(id,id))
            execSQL("DELETE FROM affected")
            execSQL("INSERT INTO affected SELECT media FROM shared")
            execSQL("DROP TABLE shared")
            reconcile()
            revision+1
        }

    override fun reorderPlaylists(expected: List<Int>, order: List<Int>) {
        if (expected.size !in 1..MAX_ORDER_SIZE || order.size != expected.size) throw ServerError(400)
        val remaining = expected.toMutableSet()
        if (remaining.size != expected.size || order.any { it <= 0 || !remaining.remove(it) }) throw ServerError(400)
        writableDatabase.transaction {
            // Compare the entire reviewed order under the write lock without scanning media.
            rawQuery("SELECT p.id FROM playlists p ORDER BY $PLAYLIST_ORDER LIMIT ?",
                arrayOf((expected.size + 1).toString())).use { rows ->
                for (id in expected) {
                    if (!rows.moveToNext() || rows.getInt(0) != id) throw ServerError(409)
                }
                if (rows.moveToNext()) throw ServerError(409)
            }
            if (order == expected) return@transaction
            compileStatement("UPDATE playlists SET display_position=? WHERE id=?").use { update ->
                order.forEachIndexed { index, id ->
                    update.bindLong(1, index + 1L)
                    update.bindLong(2, id.toLong())
                    if (update.executeUpdateDelete() != 1) throw ServerError(409)
                }
            }
        }
    }

    private fun SQLiteDatabase.editPlaylist(previous: Playlist, values: ContentValues = ContentValues()) {
        values.put("revision", previous.revision + 1)
        values.put("quick", 0)
        val changed = update("playlists", values, "id=? AND revision=?",
            arrayOf(previous.id.toString(), previous.revision.toString()))
        if (changed != 1) throw ServerError(409)
    }

    private fun SQLiteDatabase.trackItems(previous: Playlist?) {
        execSQL("CREATE TEMP TABLE affected(media INTEGER PRIMARY KEY)")
        if (previous != null) execSQL("INSERT INTO affected SELECT media FROM playlist_items WHERE playlist=?",
            arrayOf(previous.id))
    }

    private fun SQLiteDatabase.reconcile() {
        // Deleted rows with no remaining source never need a temporary copy of their metadata.
        execSQL("""DELETE FROM media WHERE id IN (SELECT a.media FROM affected a WHERE NOT EXISTS(
            SELECT 1 FROM playlist_items i WHERE i.media=a.media))""")
        // Choose one metadata row per URL, even when the last active source is hidden.
        execSQL("""CREATE TEMP TABLE chosen AS SELECT i.media,i.title,i.kind,i.category,i.provider,i.duration,
                (p.enabled AND i.usable) AS enabled FROM affected a
            JOIN playlist_items i ON i.rowid=(SELECT x.rowid FROM playlist_items x
                JOIN playlists s ON s.id=x.playlist WHERE x.media=a.media
                ORDER BY (s.enabled AND x.usable) DESC,s.quick DESC,s.id LIMIT 1)
            JOIN playlists p ON p.id=i.playlist""")
        execSQL("CREATE UNIQUE INDEX temp.by_media ON chosen(media)")
        val metadata = listOf("title","kind","category","provider","duration").joinToString(",") {
            "$it=(SELECT c.$it FROM chosen c WHERE c.media=media.id)"
        }
        execSQL("""UPDATE media SET $metadata,visible=(SELECT enabled FROM chosen c WHERE c.media=media.id)
            WHERE id IN (SELECT c.media FROM chosen c JOIN media m ON m.id=c.media
                WHERE m.visible IS NOT c.enabled OR m.title IS NOT c.title OR m.kind IS NOT c.kind
                   OR m.category IS NOT c.category OR m.provider IS NOT c.provider
                   OR m.duration IS NOT c.duration)""")
        execSQL("DROP TABLE chosen")
        execSQL("DROP TABLE affected")
    }

    // Clearing the last playlist can use SQLite's whole-table deletes. Suspend only the
    // per-row cleanup triggers inside the transaction, then restore their exact definitions.
    private fun SQLiteDatabase.clearLastPlaylist() {
        val triggers=rawQuery("""SELECT name,sql FROM sqlite_master WHERE type='trigger'
            AND tbl_name IN ('media','programmes') AND sql LIKE '%AFTER DELETE%'""",null).use {
            buildList { while(it.moveToNext()) add(it.getString(0) to it.getString(1)) }
        }
        for((name,_) in triggers) {
            require(name.matches(Regex("[a-z_]+")))
            execSQL("DROP TRIGGER $name")
        }
        for(table in listOf("playlist_items","guide_settings","programme_artwork","programmes",
            "programme_search","channel_group_members","completed","channel_labels","live_history",
            "channel_logos","titles","media")) execSQL("DELETE FROM $table")
        execSQL("DELETE FROM hidden_channels WHERE media IS NOT NULL")
        for((_,sql) in triggers) execSQL(sql)
    }

    override fun changePlaylist(previous: Playlist, name: String?, enabled: Boolean) {
        writableDatabase.transaction {
            if (name==null && android.database.DatabaseUtils.longForQuery(this,
                    "SELECT count(*) FROM playlists",null)==1L) {
                if(delete("playlists","id=? AND revision=?", arrayOf(previous.id.toString(),previous.revision.toString()))!=1)
                    throw ServerError(409)
                clearLastPlaylist()
                return@transaction
            }
            editPlaylist(previous)
            trackItems(previous)
            if (name == null) {
                execSQL("DELETE FROM playlist_items WHERE playlist=?", arrayOf(previous.id))
                execSQL("DELETE FROM programmes WHERE playlist=?", arrayOf(previous.id))
                execSQL("DELETE FROM guide_settings WHERE playlist=?", arrayOf(previous.id))
                execSQL("DELETE FROM playlists WHERE id=?", arrayOf(previous.id))
            } else {
                execSQL("UPDATE playlists SET name=?,enabled=? WHERE id=?",
                    arrayOf<Any>(name, if (enabled) 1 else 0, previous.id))
            }
            reconcile()
        }
    }

    override fun publish(target: PlaylistTarget, input: InputStream, report: (Int) -> Unit,
                         checkActive: () -> Unit): Published = writableDatabase.transaction {
        val previous = target.previous
        if (target.append) {
            requireNotNull(previous)
            if (playlists().none { it.id==previous.id && it.revision==previous.revision && it.enabled }) throw ServerError(409)
            execSQL("CREATE TEMP TABLE affected(media INTEGER PRIMARY KEY)")
            val result = replaceItems(target, previous.id, input, report, checkActive)
            reconnectPersonal()
            return@transaction Published(previous.handle, result)
        }
        val handle = UUID.randomUUID().toString()
        val id = if (previous == null) {
            insertOrThrow("playlists", null, ContentValues().apply {
                put("name", target.name)
                put("handle", handle)
                put("parts", target.parts)
            }).toInt()
        } else {
            editPlaylist(previous, ContentValues().apply {
                put("handle", handle)
                put("parts", target.parts)
            })
            previous.id
        }
        val result = refreshFeed(context.cacheDir, id, "playlist", "formats:${target.parts}:${target.portal}",
            input, checkActive, matched = {
                if (target.automatic && it.skipped != 0) throw InvalidPlaylist()
                report(it.processed)
            }) { stream ->
            trackItems(previous)
            if (previous != null) {
                execSQL("DELETE FROM group_order WHERE playlist=?",arrayOf(id))
                execSQL("DELETE FROM lineup WHERE playlist=?",arrayOf(id))
                execSQL("DELETE FROM playlist_shows WHERE playlist=?",arrayOf(id))
                execSQL("DELETE FROM playlist_items WHERE playlist=?", arrayOf(id))
                invalidateGuide(id)
            }
            replaceItems(target, id, stream, report, checkActive)
        }
        reconnectPersonal()
        Published(handle, result)
    }

    private fun SQLiteDatabase.replaceItems(target: PlaylistTarget, id: Int, input: InputStream,
                                            report: (Int) -> Unit, checkActive: () -> Unit): ImportSummary {
        val previous = target.previous
        val index = suspendIndex("index_title")
        val last = android.database.DatabaseUtils.longForQuery(this,"SELECT last_id FROM media_sequence",null)
        var shared=false
        val result = ingest(input, id, report, checkActive, target.portal,target.parts,target.append) { shared=true }
        if (target.automatic && result.skipped != 0) throw InvalidPlaylist()
        execSQL("INSERT INTO titles(docid,title,category) SELECT id,title,category FROM media WHERE id>?", arrayOf(last))
        execSQL(index)
        // A new list of unique addresses already has the correct metadata and visibility.
        if(previous==null && !shared) {
            execSQL("DROP TABLE affected")
            checkActive()
            return result
        }
        applyLineup(id,onlyAffected=target.append)
        if(!target.append) execSQL("""DELETE FROM guide_settings WHERE playlist=? AND NOT EXISTS(
            SELECT 1 FROM playlist_items i WHERE i.playlist=guide_settings.playlist
            AND i.media=guide_settings.media AND i.kind='live')""", arrayOf(id))
        if(!target.append) execSQL("INSERT OR IGNORE INTO affected SELECT media FROM playlist_items WHERE playlist=?", arrayOf(id))
        reconcile()
        checkActive()
        return result
    }

    internal fun hasGuide(id:Int)=readableDatabase.rawQuery("SELECT 1 FROM programmes WHERE playlist=? LIMIT 1",
        arrayOf(id.toString())).use { it.moveToFirst() }

    override fun importGuide(row: Playlist, input: InputStream, report: (Int) -> Unit,
                             checkActive: () -> Unit, keepUnmatched: Boolean, automatic:Boolean): ImportSummary = writableDatabase.transaction(exclusive=false) {
        val id = row.id.toString()
        val updated = update("playlists", ContentValues().apply { put("revision", row.revision + 1) },
            "id=? AND revision=?", arrayOf(id, row.revision.toString()))
        if (updated != 1) throw ServerError(409)
        refreshFeed(context.cacheDir, row.id, "guide", "$keepUnmatched:$automatic", input, checkActive,
            matched = { report(it.processed + it.skipped) }) { stream ->
            replaceGuide(row, stream, report, checkActive, keepUnmatched, automatic)
        }
    }

    private fun SQLiteDatabase.replaceGuide(row: Playlist, input: InputStream, report: (Int) -> Unit,
        checkActive: () -> Unit, keepUnmatched: Boolean, automatic: Boolean): ImportSummary {
        val aliases = if (automatic) GuideAliases(this,row.id) else null
        val batch = GuideBatch(this, row.id, keepUnmatched)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        val total = readGuide(input, checkActive, report, automatic=automatic,
            displayName={ channel,name -> aliases?.register(channel,name) }) { raw, show, artwork ->
            val channel = aliases?.resolve(raw) ?: raw
            val link = artwork?.let {
                Envelope.encrypt(key, it.toByteArray(), artworkBinding(row.id, channel, show.start), cipher)
            }
            batch.add(channel, show, link)
        }
        checkActive()
        val saved = batch.finish()
        if (saved == 0) throw InvalidGuide()
        checkActive()
        return ImportSummary(saved, total - saved)
    }

    private fun artworkBinding(playlist: Int, channel: String, start: Long) =
        "art:$playlist:$start:$channel".toByteArray()

    private fun programmeSource(playlist: Int?): String {
        val scope = if (playlist != null) "p.id=?" else "m.kind='live'"
        val labels = if (playlist != null) "i." else "m."
        return """WITH source AS (
            SELECT m.address,m.fingerprint,i.archive_days,i.archive_zone,i.playlist,
                coalesce(x.channel,i.provider) AS channel,coalesce(x.minutes,0)*60 AS delta
            FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
            LEFT JOIN guide_settings x ON x.media=i.media AND x.playlist=i.playlist
            WHERE m.id=? AND m.visible=1 AND p.enabled=1 AND i.kind='live' AND $scope
                AND ${shownChannels(labels, "m.")} ORDER BY p.quick DESC,p.id LIMIT 1
        )"""
    }

    override fun replay(id: Int, request: Replay): Stream {
        val show = request.show
        val args = listOfNotNull(id.toString(), request.playlist?.toString(), show.start.toString()).toTypedArray()
        return readableDatabase.rawQuery("""${programmeSource(request.playlist)}
            SELECT s.address,s.fingerprint,s.archive_days,s.archive_zone,g.title,g.ends+s.delta
            FROM source s JOIN programmes g ON g.playlist=s.playlist AND g.channel=s.channel
            WHERE g.starts=?-s.delta""", args).use { row ->
            if (!row.moveToFirst() || row.getString(4) != show.title || row.getLong(5) != show.stop ||
                !show.copy(archiveDays = row.getInt(2)).canReplay(System.currentTimeMillis() / 1000))
                throw ServerError(404)
            val bytes = Envelope.decrypt(key, row.getBlob(0), row.getString(1).toByteArray())
            val raw = String(bytes, Charsets.UTF_8)
            request.timeshift(if (raw.startsWith("{")) org.json.JSONObject(raw).getString("url") else raw, row.getString(3))
        }
    }

    override fun programmeArtwork(media: Int, playlist: Int?, show: Programme): String? {
        val args = listOfNotNull(media.toString(), playlist?.toString(), show.start.toString()).toTypedArray()
        return readableDatabase.rawQuery("""${programmeSource(playlist)}
            SELECT a.playlist,a.channel,a.starts,a.link,g.title,g.ends+s.delta
            FROM source s JOIN programmes g ON g.playlist=s.playlist AND g.channel=s.channel
            JOIN programme_artwork a ON a.playlist=g.playlist AND a.channel=g.channel AND a.starts=g.starts
            WHERE g.starts=?-s.delta""", args).use { row ->
            if (!row.moveToFirst() || row.getString(4) != show.title || row.getLong(5) != show.stop) return null
            val binding = artworkBinding(row.getInt(0), row.getString(1), row.getLong(2))
            artworkLink(String(Envelope.decrypt(key, row.getBlob(3), binding), Charsets.UTF_8))
        }
    }

    override fun guideSettings(playlist: Int, media: Int, query: String, after: String?): GuideSettings {
        val db = readableDatabase
        val sql = """SELECT p.revision,i.provider,s.channel,coalesce(s.minutes,0)
            FROM active_items i JOIN playlists p ON p.id=i.playlist
            LEFT JOIN guide_settings s ON s.playlist=i.playlist AND s.media=i.media
            WHERE i.playlist=? AND i.media=? AND p.enabled=1 AND i.kind='live'"""
        val settings = db.rawQuery(sql, arrayOf(playlist.toString(), media.toString())).use {
            if (!it.moveToFirst()) throw ServerError(404)
            GuideSettings(it.getInt(0), it.getString(1), it.getString(2), it.getInt(3), GuidePage())
        }
        val ids = db.rawQuery("""SELECT DISTINCT channel FROM programmes WHERE playlist=? AND channel>?
            AND instr(lower(channel),lower(?))>0 ORDER BY channel LIMIT ${GUIDE_RESULTS + 1}""",
            arrayOf(playlist.toString(), after.orEmpty(), query)).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
        return settings.copy(ids = GuidePage(ids.take(GUIDE_RESULTS), ids.size > GUIDE_RESULTS))
    }

    override fun saveGuideSettings(playlist: Int, media: Int, revision: Int, channel: String?, minutes: Int) {
        require(minutes in -1440..1440 && (channel == null ||
            (channel.isNotBlank() && channel.length <= 256 && '\u0000' !in channel)))
        writableDatabase.transaction {
            val changed = update("playlists", ContentValues().apply { put("revision", revision + 1) },
                """id=? AND revision=? AND enabled=1 AND EXISTS(SELECT 1 FROM active_items i
                    WHERE i.playlist=playlists.id AND i.media=? AND i.kind='live')""",
                arrayOf(playlist.toString(), revision.toString(), media.toString()))
            if (changed != 1) throw ServerError(409)
            invalidateGuide(playlist)
            if (channel == null && minutes == 0) {
                delete("guide_settings", "playlist=? AND media=?", arrayOf(playlist.toString(), media.toString()))
            } else {
                execSQL("INSERT OR REPLACE INTO guide_settings(playlist,media,channel,minutes) VALUES(?,?,?,?)",
                    arrayOf<Any?>(playlist, media, channel, minutes))
            }
        }
    }

    private fun guide(media: Int, playlist: String?, now: Long, window: Long?): List<Programme> {
        val args = mutableListOf(media.toString())
        val scope = if (playlist == null) "" else "AND p.id=?".also { args.add(playlist) }
        val schedule = if (window == null) {
            repeat(3) { args.add(now.toString()) }
            """SELECT * FROM (SELECT * FROM schedule WHERE starts<=?-delta AND ends>?-delta ORDER BY starts DESC LIMIT 1)
               UNION ALL SELECT * FROM (SELECT * FROM schedule WHERE starts>?-delta ORDER BY starts LIMIT 1)"""
        } else {
            args.add((window - 604800).toString())
            args.add((window + GUIDE_WINDOW).toString())
            args.add(window.toString())
            "SELECT * FROM schedule WHERE starts>?-delta AND starts<?-delta AND ends>?-delta ORDER BY starts LIMIT $GUIDE_SHOWS"
        }
        return readableDatabase.rawQuery("""WITH source AS (
            SELECT i.playlist,i.archive_days,coalesce(x.channel,i.provider) AS provider,coalesce(x.minutes,0)*60 AS delta
            FROM active_items i JOIN playlists p ON p.id=i.playlist
            LEFT JOIN guide_settings x ON x.playlist=i.playlist AND x.media=i.media
            WHERE i.media=? AND p.enabled=1 AND i.kind='live' $scope ORDER BY p.quick DESC,p.id LIMIT 1
        ), schedule AS (
            SELECT starts,ends,title,description,delta,EXISTS(SELECT 1 FROM programme_artwork a
                WHERE a.playlist=g.playlist AND a.channel=g.channel AND a.starts=g.starts) AS has_art,s.archive_days
            FROM programmes g JOIN source s
            ON g.playlist=s.playlist AND g.channel=s.provider
        ) $schedule""", args.toTypedArray()).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val delta = rows.getLong(4)
                    add(Programme(rows.getLong(0) + delta, rows.getLong(1) + delta,
                        rows.getString(2), rows.getString(3), rows.getInt(5) != 0, rows.getInt(6)))
                }
            }
        }
    }

    private fun channelTitle(source: String) = """CASE WHEN $source.kind='live' THEN
        coalesce(l.label_number || ' · ','') || coalesce(l.label_name,$source.title) ELSE $source.title END"""

    private fun mediaSource(scoped: Boolean, liveHistory: Boolean = false): String {
        // Keep the visit index first. Otherwise SQLite can scan every live channel and sort.
        val rows = if (liveHistory) "live_history h CROSS JOIN media m ON m.id=h.media" else "media m"
        val watched = if (liveHistory) "h.visit" else "m.watched"
        val source = if (scoped) "i" else "m"
        val playlist = if (!scoped) "" else """JOIN active_items i ON i.media=m.id
            JOIN playlists p ON p.id=i.playlist AND p.enabled=1 AND p.id=?"""
        val playlistName = if (scoped) "p.name" else """(SELECT p.name FROM active_items i
            JOIN playlists p ON p.id=i.playlist WHERE i.media=m.id AND p.enabled=1 AND i.kind='live'
            ORDER BY p.quick DESC,p.id LIMIT 1)"""
        return """(SELECT m.id,m.channel_position,m.visible,m.seconds,m.revision,m.favorite,$watched AS watched,$source.title AS original,
            $source.kind,$source.category,$source.duration,${channelTitle(source)} AS title,
            CASE WHEN $source.kind='live' THEN $playlistName END AS playlist_name,
            l.label_name,l.label_number,coalesce(l.label_version,0) AS label_version
            FROM $rows $playlist LEFT JOIN channel_labels l ON l.media=m.id)"""
    }

    override fun artwork(ids:List<Int>,playlist:Int?):Map<Int,String> {
        require(ids.size in 1..50)
        val sql="""SELECT m.id,i.logo,i.playlist,m.fingerprint FROM media m JOIN active_items i ON i.media=m.id
            JOIN playlists p ON p.id=i.playlist WHERE m.visible=1 AND p.enabled=1 AND i.logo IS NOT NULL
            AND m.id IN (${ids.joinToString { "?" }}) AND ${if(playlist==null) "m.kind=i.kind" else "p.id=?"}
            ORDER BY p.quick DESC,p.id"""
        return readableDatabase.rawQuery(sql,(ids+listOfNotNull(playlist)).map { it.toString() }.toTypedArray()).use { rows ->
            buildMap {
                while(rows.moveToNext()) {
                    val id=rows.getInt(0)
                    if(id in this) continue
                    val binding="logo:${rows.getInt(2)}:${rows.getString(3)}".toByteArray()
                    put(id,String(Envelope.decrypt(key,rows.getBlob(1),binding)))
                }
            }
        }
    }

    override fun channelLogo(media: Int, playlist: Int?): ChannelLogo {
        val sql = """SELECT coalesce(l.revision,0),l.pixels,i.logo,i.playlist,m.fingerprint
            FROM media m JOIN active_items i ON i.media=m.id JOIN playlists p ON p.id=i.playlist
            LEFT JOIN channel_logos l ON l.media=m.id WHERE m.id=? AND m.visible=1 AND p.enabled=1
            AND i.kind='live' AND ${if (playlist == null) "m.kind='live'" else "p.id=?"}
            ORDER BY p.quick DESC,p.id LIMIT 1"""
        val args = listOfNotNull(media.toString(), playlist?.toString()).toTypedArray()
        return readableDatabase.rawQuery(sql, args).use { row ->
            if (!row.moveToFirst()) throw ServerError(404)
            val link = if (row.isNull(2)) null else {
                val binding = "logo:${row.getInt(3)}:${row.getString(4)}".toByteArray()
                String(Envelope.decrypt(key, row.getBlob(2), binding), Charsets.UTF_8)
            }
            ChannelLogo(row.getInt(0), if (row.isNull(1)) null else logoBitmap(row.getBlob(1)), link)
        }
    }

    override fun saveLogo(media: Int, playlist: Int?, logo: ChannelLogo) {
        writableDatabase.transaction {
            val current = channelLogo(media, playlist)
            if (logo.revision != current.revision) throw ServerError(409)
            if (logo.image != null && current.image == null) {
                val count = compileStatement("SELECT count(*) FROM channel_logos WHERE pixels IS NOT NULL")
                    .use { it.simpleQueryForLong() }
                if (count >= 1024) throw ServerError(422)
            }
            execSQL("INSERT OR REPLACE INTO channel_logos(media,revision,pixels) VALUES(?,?,?)",
                arrayOf<Any?>(media, logo.revision + 1, logo.image?.logoPixels()))
        }
    }

    override fun channelLabel(media: Int, playlist: Int?): ChannelLabel {
        val sql = """SELECT original,label_name,label_number,label_version FROM ${mediaSource(playlist != null)}
            WHERE visible=1 AND id=? AND kind='live'"""
        val args = listOfNotNull(playlist?.toString(), media.toString()).toTypedArray()
        return readableDatabase.rawQuery(sql, args).use { row ->
            if (!row.moveToFirst()) throw ServerError(404)
            ChannelLabel(row.getString(0), row.getString(1), if (row.isNull(2)) null else row.getInt(2), row.getInt(3))
        }
    }

    override fun saveChannelLabel(media: Int, playlist: Int?, label: ChannelLabel) {
        if (label.name != null && !validChannelName(label.name) ||
            label.number != null && label.number !in 1..999999) throw ServerError(400)
        writableDatabase.transaction {
            if (channelLabel(media, playlist).revision != label.revision) throw ServerError(409)
            val values = ContentValues().apply {
                put("media", media)
                put("label_name", label.name?.trim())
                put("label_number", label.number)
                put("label_version", label.revision + 1)
            }
            // Never use REPLACE here. A conflicting number must not evict another channel.
            val changed = if (label.revision == 0)
                insertWithOnConflict("channel_labels", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
            else updateWithOnConflict("channel_labels", values, "media=?", arrayOf(media.toString()),
                SQLiteDatabase.CONFLICT_IGNORE) == 1
            if (!changed) throw ServerError(409)
            execSQL("UPDATE titles SET title=(${indexedTitle("?")}) WHERE docid=?", arrayOf(media, media))
        }
    }

    override fun hiddenEntries(before: Int?): GuidePage<HiddenEntry> {
        val cursor = if (before == null) "" else "WHERE id<?"
        val sql = "SELECT id,media,name FROM hidden_channels $cursor ORDER BY id DESC LIMIT ${GUIDE_RESULTS + 1}"
        return readableDatabase.rawQuery(sql, listOfNotNull(before?.toString()).toTypedArray()).use { rows ->
            val entries = buildList {
                while (rows.moveToNext()) add(HiddenEntry(rows.getInt(0),
                    if (rows.isNull(1)) null else rows.getInt(1), rows.getString(2)))
            }
            GuidePage(entries.take(GUIDE_RESULTS), entries.size > GUIDE_RESULTS)
        }
    }

    override fun hideChannel(media: Int, playlist: Int?, group: String?) {
        writableDatabase.transaction {
            val sql = """SELECT title,category FROM ${mediaSource(playlist != null)}
                WHERE visible=1 AND id=? AND kind='live'"""
            val args = listOfNotNull(playlist?.toString(), media.toString()).toTypedArray()
            val name = rawQuery(sql, args).use { row ->
                if (!row.moveToFirst()) throw ServerError(404)
                if (group != null && group != row.getString(1)) throw ServerError(409)
                group ?: row.getString(0)
            }
            val values = ContentValues().apply {
                if (group == null) put("media", media)
                put("name", name)
            }
            if (insertWithOnConflict("hidden_channels", null, values, SQLiteDatabase.CONFLICT_IGNORE) == -1L)
                throw ServerError(409)
        }
    }

    override fun restoreHidden(id: Int) {
        if (writableDatabase.delete("hidden_channels", "id=?", arrayOf(id.toString())) != 1)
            throw ServerError(404)
    }

    private fun shownChannels(source: String = "", media: String = "") = """(${source}kind<>'live' OR (
        ${media}id NOT IN (SELECT media FROM hidden_channels WHERE media IS NOT NULL)
        AND ${source}category NOT IN (SELECT name FROM hidden_channels WHERE media IS NULL)))"""

    private fun query(where: String, order: String, limit: Int, args: Array<String> = emptyArray(),
                      scoped: Boolean = false, window: Long? = null, liveHistory: Boolean = false,
                      now: Long = System.currentTimeMillis() / 1000): Page {
        val items = mutableListOf<Title>()
        // Avoid one empty schedule query per live row. A single-channel
        // lookup already needs at most one query, so skip the probe there.
        val hasListings by lazy(LazyThreadSafetyMode.NONE) {
            limit == 1 || readableDatabase.rawQuery("SELECT 1 FROM programmes LIMIT 1", null).use { it.moveToFirst() }
        }
        var cursor = 0
        val slot = if (order == CHANNEL_POSITION) CHANNEL_POSITION else "id"
        val logo = "CASE WHEN kind='live' THEN (SELECT pixels FROM channel_logos WHERE media=id) END"
        val sql = "SELECT $FIELDS,$slot,$logo,id IN (SELECT media FROM completed),playlist_name FROM ${mediaSource(scoped, liveHistory)} WHERE visible=1 AND ${shownChannels()} AND $where ORDER BY $order LIMIT ${limit + 1}"
        readableDatabase.rawQuery(sql, args).use { rows ->
            while (rows.moveToNext()) {
                if (items.size == limit) return Page(items, cursor)
                items.add(Title(rows.getInt(0), rows.getString(1), rows.getString(2), rows.getString(3),
                    rows.getDouble(4), rows.getInt(5) == 1, if (rows.isNull(6)) null else rows.getInt(6),
                    rows.getInt(7), if (rows.getString(3) == "live" && hasListings)
                        guide(rows.getInt(0), if (scoped) args.first() else null, now, window) else emptyList(),
                    rows.getInt(9), if (rows.isNull(10)) null else logoBitmap(rows.getBlob(10)), rows.getInt(11) == 1,
                    rows.getString(12)))
                cursor = if (order == "watched DESC") rows.getInt(8) else rows.getInt(9)
            }
        }
        return Page(items, null)
    }

    override fun home() = Shelves(
        query(RESUMABLE, "watched DESC", 10).items,
        query("favorite=1", "id DESC", 10).items,
        query("1", "id DESC", 10).items,
        query("watched>0", "watched DESC", 10).items,
        query("kind='live'", "watched DESC", 10, liveHistory = true).items
    )

    override fun channelGroups(media: Int?): List<ChannelGroup> {
        if (media != null && media <= 0) throw ServerError(400)
        val sql = """SELECT g.id,g.name,g.revision,EXISTS(SELECT 1 FROM channel_group_members
            WHERE group_id=g.id AND media=?) FROM channel_groups g ORDER BY g.id"""
        return readableDatabase.rawQuery(sql, arrayOf((media ?: 0).toString())).use { rows ->
            buildList {
                while (rows.moveToNext()) add(ChannelGroup(rows.getInt(0), rows.getString(1),
                    rows.getInt(2), rows.getInt(3) == 1))
            }
        }
    }

    private fun groupName(name: String): String =
        name.trim().takeIf { playlistName.matches(it) } ?: throw ServerError(400)

    override fun createChannelGroup(name: String, media: Int?): Int = writableDatabase.transaction {
        val values = ContentValues().apply { put("name", groupName(name)) }
        val count = compileStatement("SELECT count(*) FROM channel_groups").use { it.simpleQueryForLong() }
        if (count >= MAX_CHANNEL_GROUPS) throw ServerError(409)
        val id = insertWithOnConflict("channel_groups", null, values, SQLiteDatabase.CONFLICT_IGNORE).toInt()
        if (id <= 0) throw ServerError(409)
        if (media != null) editMembership(id, media, true)
        id
    }

    private fun SQLiteDatabase.editGroup(group: ChannelGroup, values: ContentValues?) {
        if (group.id <= 0 || group.revision <= 0) throw ServerError(400)
        val where = "id=? AND revision=?"
        val args = arrayOf(group.id.toString(), group.revision.toString())
        val changed = if (values == null) delete("channel_groups", where, args) else {
            values.put("revision", group.revision + 1)
            updateWithOnConflict("channel_groups", values, where, args, SQLiteDatabase.CONFLICT_IGNORE)
        }
        if (changed != 1) throw ServerError(409)
    }

    override fun changeChannelGroup(group: ChannelGroup, name: String?) {
        writableDatabase.transaction {
            editGroup(group, name?.let { ContentValues().apply { put("name", groupName(it)) } })
        }
    }

    override fun setChannelGroup(group: ChannelGroup, media: Int, member: Boolean) {
        writableDatabase.transaction {
            editGroup(group, ContentValues())
            editMembership(group.id, media, member)
        }
    }

    private fun SQLiteDatabase.editMembership(groupId: Int, media: Int, member: Boolean) {
        if (media <= 0) throw ServerError(400)
        // A shared URL can be VOD globally and live in another enabled playlist.
        val eligible = if (!member) "" else """AND visible=1 AND EXISTS(SELECT 1 FROM active_items i
            JOIN playlists p ON p.id=i.playlist WHERE i.media=m.id AND i.kind='live' AND p.enabled=1)"""
        rawQuery("SELECT 1 FROM media m WHERE m.id=? $eligible", arrayOf(media.toString())).use {
            if (!it.moveToFirst()) throw ServerError(409)
        }
        if (member) {
            execSQL("INSERT OR IGNORE INTO channel_group_members(group_id,media) VALUES(?,?)", arrayOf(groupId, media))
        } else {
            delete("channel_group_members", "group_id=? AND media=?", arrayOf(groupId.toString(), media.toString()))
        }
    }

    private fun GuideRequest.membership(column: String) = if (customGroup == null) "" else
        " AND $column IN (SELECT media FROM channel_group_members WHERE group_id=?)"

    override fun moveChannel(source: Title, target: Title, playlist: Int?) {
        val from = source.channelPosition
        val to = target.channelPosition
        if (source.id == target.id || from == to) throw ServerError(400)
        writableDatabase.transaction {
            val sql = """SELECT $CHANNEL_POSITION FROM ${mediaSource(playlist != null)}
                WHERE id=? AND visible=1 AND kind='live' AND ${shownChannels()}"""
            for (item in listOf(source, target)) {
                val args = listOfNotNull(playlist?.toString(), item.id.toString()).toTypedArray()
                rawQuery(sql, args).use { row ->
                    if (!row.moveToFirst() || row.getInt(0) != item.channelPosition) throw ServerError(409)
                }
            }
            // Rotate the same interval across all sources, including temporarily hidden rows.
            execSQL("""UPDATE media SET channel_position=CASE WHEN id=? THEN ? ELSE $CHANNEL_POSITION+? END
                WHERE $CHANNEL_POSITION BETWEEN ? AND ?""",
                arrayOf(source.id, to, if (from < to) -1 else 1, minOf(from, to), maxOf(from, to)))
        }
    }

    private fun GuideRequest.liveFilter() = "kind='live'" + (if (favorites) " AND favorite=1" else "") +
        (if (group != null) " AND category=?" else "") + membership("id")

    override fun channelInfo(request: GuideRequest, media: Int): Title? {
        val args = listOfNotNull(request.playlist?.toString(), request.group,
            request.customGroup?.toString(), media.toString()).toTypedArray()
        return query(request.liveFilter() + " AND id=?", CHANNEL_POSITION, 1, args,
            request.playlist != null, now = request.start).items.singleOrNull()
    }

    override fun channelByNumber(request: GuideRequest, number: Int): Title? {
        require(number in 1..999999)
        val args = listOfNotNull(request.playlist?.toString(), request.group,
            request.customGroup?.toString(), number.toString()).toTypedArray()
        val where = request.liveFilter() + " AND id=(SELECT media FROM channel_labels WHERE label_number=?)"
        return query(where, CHANNEL_POSITION, 1, args, request.playlist != null).items.singleOrNull()
    }

    private fun GuideRequest.cursor() = anchor?.let { media ->
        readableDatabase.rawQuery("SELECT $CHANNEL_POSITION FROM media WHERE id=?", arrayOf(media.toString())).use {
            if (it.moveToFirst()) it.getInt(0) - 1 else 0
        }
    } ?: after

    private fun GuideRequest.pageArgs(cursor: Int) =
        listOfNotNull(playlist?.toString(), group, customGroup?.toString(), cursor.toString()).toTypedArray()

    // An addon index has a single synthetic playlist with opaque tvg-id keys.
    // Scheduling only needs those keys, not labels, logos or the old schedule.
    internal fun addonChannels(request: GuideRequest): List<String> {
        val sql = """SELECT (SELECT provider FROM active_items WHERE media=id AND kind='live' LIMIT 1)
            FROM ${mediaSource(request.playlist != null)}
            WHERE visible=1 AND ${shownChannels()} AND ${request.liveFilter()}
            AND $CHANNEL_POSITION>CAST(? AS INTEGER) ORDER BY $CHANNEL_POSITION LIMIT $GUIDE_ROWS"""
        return readableDatabase.rawQuery(sql, request.pageArgs(request.cursor())).use { rows ->
            buildList { while (rows.moveToNext()) if (!rows.isNull(0)) add(rows.getString(0)) }
        }
    }

    override fun timeline(request: GuideRequest): Page {
        val after = request.cursor()
        val scope = request.playlist != null
        val args = request.pageArgs(after)
        val where = request.liveFilter()
        val rows = query("$where AND $CHANNEL_POSITION>CAST(? AS INTEGER)", CHANNEL_POSITION,
            GUIDE_ROWS, args, scope, if (request.nowNext) null else request.start, now = request.start)
        val page = if (request.nowNext) rows else readableDatabase.rawQuery(
            """SELECT count(*),sum($CHANNEL_POSITION<=CAST(? AS INTEGER)) FROM ${mediaSource(scope)}
                WHERE visible=1 AND ${shownChannels()} AND $where""",
            arrayOf(after.toString()) + args.dropLast(1)).use {
                it.moveToFirst()
                rows.copy(total=it.getInt(0),preceding=it.getInt(1))
            }
        if (after == 0) return page
        val earlier = """SELECT $CHANNEL_POSITION FROM ${mediaSource(scope)} WHERE visible=1
            AND ${shownChannels()} AND $where AND $CHANNEL_POSITION<=CAST(? AS INTEGER)
            ORDER BY $CHANNEL_POSITION DESC LIMIT ${GUIDE_ROWS + 1}"""
        return readableDatabase.rawQuery(earlier, args).use { rows ->
            page.copy(previous = when {
                rows.moveToPosition(GUIDE_ROWS) -> rows.getInt(0)
                rows.count > 0 -> 0
                else -> null
            })
        }
    }

    override fun guideGroups(request: GuideRequest, after: String?, query: String) =
        readGroups(request, after, query, null)

    internal fun groupsThrough(request: GuideRequest, target: String) =
        readGroups(request, null, "", target)

    private fun readGroups(request: GuideRequest, after: String?, query: String, target: String?): GuidePage<String> {
        val scope = if (request.playlist != null) "p.id=?" else "m.kind=i.kind AND m.category=i.category"
        val favorites = if (request.favorites) "AND m.favorite=1" else ""
        val sql = """SELECT i.category FROM playlists p JOIN playlist_items i ON i.playlist=p.id
            JOIN media m ON m.id=i.media LEFT JOIN group_order o ON o.playlist=i.playlist
                AND o.kind=i.kind AND o.category=i.category
            WHERE p.enabled=1 AND i.usable=1 AND m.visible=1 AND i.kind='live'
                AND $scope AND ${shownChannels("i.","m.")} $favorites
            GROUP BY p.id,i.category ORDER BY $PLAYLIST_ORDER,min(coalesce(o.position,i.rowid)),min(i.rowid)"""
        return readableDatabase.rawQuery(sql, listOfNotNull(request.playlist?.toString()).toTypedArray()).use { rows ->
            // Names shared by multiple playlists appear at the first visible occurrence.
            val seen = mutableSetOf<String>()
            val groups = mutableListOf<String>()
            var ready = after == null
            var limit = GUIDE_RESULTS
            while (groups.size <= limit && rows.moveToNext()) {
                val name = rows.getString(0)
                if (!seen.add(name)) continue
                if (!ready) ready = name == after else if (name.contains(query,ignoreCase=true)) groups.add(name)
                if (target != null && groups.size == limit && target !in seen) limit += GUIDE_RESULTS
            }
            if (target != null && target !in seen) limit = GUIDE_RESULTS
            GuidePage(groups.take(limit), groups.size > limit)
        }
    }

    override fun searchChannels(request:GuideRequest, query:String, after:Int):GuidePage<ChannelHit> {
        val args=listOfNotNull(request.playlist?.toString(),request.group,request.customGroup?.toString(),
            after.toString(),query,query)
        val rows=readableDatabase.rawQuery("""
            SELECT id,title FROM ${mediaSource(request.playlist!=null)}
            WHERE visible=1 AND ${shownChannels()} AND ${request.liveFilter()} AND id>?
              AND (instr(lower(title),lower(?))>0 OR instr(lower(original),lower(?))>0)
            ORDER BY id LIMIT ${GUIDE_RESULTS+1}
        """,args.toTypedArray()).use { cursor ->
            buildList { while(cursor.moveToNext())add(ChannelHit(cursor.getInt(0),cursor.getString(1))) }
        }
        return GuidePage(rows.take(GUIDE_RESULTS),rows.size>GUIDE_RESULTS)
    }

    override fun searchGuide(request: GuideRequest, query: String, after: ProgrammeCursor?): GuidePage<ProgrammeHit> {
        val tokens = words.findAll(query).joinToString(" ") { "\"${it.value}*\"" }
        if (tokens.isEmpty()) return GuidePage()
        val labels = if (request.playlist == null) "m" else "i"
        val source = if (request.playlist != null) "i.playlist=?" else """m.kind='live' AND i.playlist=(
            SELECT a.playlist FROM active_items a JOIN playlists b ON b.id=a.playlist
            WHERE a.media=m.id AND a.kind='live' AND b.enabled=1 ORDER BY b.quick DESC,b.id LIMIT 1)"""
        val favorites = if (request.favorites) "AND m.favorite=1" else ""
        val group = if (request.group == null) "" else "AND $labels.category=?"
        val start = "(g.starts+coalesce(s.minutes,0)*60)"
        val cursor = if (after == null) "" else "AND ($start>CAST(? AS INTEGER) OR ($start=CAST(? AS INTEGER) AND m.id>?))"
        val args = listOfNotNull(tokens, request.playlist?.toString(), request.group, request.customGroup?.toString(),
            after?.start?.toString(), after?.start?.toString(), after?.channel?.toString())
        // Arithmetic expressions have no SQLite column affinity. Compare numeric cursor values explicitly.
        val sql = """SELECT m.id,${channelTitle(labels)},$start,g.ends+coalesce(s.minutes,0)*60,g.title FROM programme_search
            JOIN programmes g ON g.rowid=programme_search.docid
            JOIN active_items i ON i.playlist=g.playlist AND i.media IN (
                SELECT media FROM active_items WHERE playlist=g.playlist AND provider=g.channel AND kind='live'
                UNION ALL SELECT media FROM guide_settings WHERE playlist=g.playlist AND channel=g.channel)
            LEFT JOIN guide_settings s ON s.playlist=i.playlist AND s.media=i.media
            JOIN playlists p ON p.id=i.playlist JOIN media m ON m.id=i.media
            LEFT JOIN channel_labels l ON l.media=m.id
            WHERE programme_search MATCH ? AND p.enabled=1 AND i.kind='live' AND m.visible=1
              AND ${shownChannels("$labels.", "m.")} AND coalesce(s.channel,i.provider)=g.channel AND $source $favorites $group${request.membership("m.id")} $cursor
            ORDER BY $start,m.id LIMIT ${GUIDE_RESULTS + 1}"""
        return readableDatabase.rawQuery(sql, args.toTypedArray()).use { rows ->
            val hits = buildList {
                while (rows.moveToNext()) add(ProgrammeHit(rows.getInt(0), rows.getString(1),
                    Programme(rows.getLong(2), rows.getLong(3), rows.getString(4), "")))
            }
            GuidePage(hits.take(GUIDE_RESULTS), hits.size > GUIDE_RESULTS)
        }
    }

    fun versions(after: Int, filter: VersionFilter? = null): List<Version> {
        val args = mutableListOf<String>()
        val membership=filter?.playlist?.let {
            args.add(it.toString())
            "?"
        } ?: """(SELECT x.playlist FROM active_items x JOIN playlists a ON a.id=x.playlist
                WHERE x.media=m.id AND a.enabled=1 ORDER BY a.quick DESC,a.id LIMIT 1)"""
        args.add(after.toString())
        val where = if (filter == null) "" else buildString {
            append(" AND m.kind=? AND (instr(lower(m.title),lower(?))>0")
            args.add(filter.kind)
            args.add(filter.word)
            for (id in filter.ids) {
                append(" OR lower(m.provider)=? OR instr(m.title,?)>0")
                args.add(id)
                args.add(id)
            }
            append(")")
        }
        return readableDatabase.rawQuery("""
            SELECT m.id,m.title,p.name,m.kind,m.provider,i.ordinal,i.series,i.category,i.duration,p.id FROM media m
            JOIN active_items i ON i.media=m.id AND i.playlist=$membership
            JOIN playlists p ON p.id=i.playlist AND p.enabled=1
            WHERE m.id>? AND m.visible=1 AND m.kind IN ('vod','episode') $where ORDER BY m.id LIMIT 200""",
            args.toTypedArray()).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val n = if (rows.isNull(5)) null else rows.getInt(5)
                    add(playlistVersion(rows.getInt(0),rows.getString(1),rows.getString(2),rows.getString(3),
                        rows.getString(4),n?.div(100000),n?.rem(100000),rows.getString(6)).also {
                        it.extra.put("category", rows.getString(7)).put("duration", rows.getInt(8)).put("playlist", rows.getInt(9))
                    })
                }
            }
        }
    }

    override fun library(filter: Filter): Page {
        require(filter.query.length <= 120 && filter.after >= 0)
        val args = mutableListOf<String>()
        filter.playlist?.let { args.add(it.toString()) }
        val clauses = mutableListOf<String>()
        val liveHistory = filter.kind == "liveHistory"
        val history = liveHistory || filter.kind == "history" || filter.kind == "continue"
        val order = when {
            history -> "watched DESC"
            filter.kind == "live" -> CHANNEL_POSITION
            else -> "id"
        }
        if (history) {
            if (liveHistory) clauses.add("kind='live'")
            clauses.add("watched>0")
            if (filter.after > 0) {
                clauses.add("watched<?")
                args.add(filter.after.toString())
            }
            if (filter.kind == "continue") clauses.add(RESUMABLE)
        } else {
            clauses.add("$order>CAST(? AS INTEGER)")
            args.add(filter.after.toString())
            when (filter.kind) {
                "" -> Unit
                "favorites" -> clauses.add("favorite=1")
                else -> {
                    clauses.add("kind=?")
                    args.add(filter.kind)
                }
            }
        }
        if (filter.query.isNotBlank()) {
            val tokens = words.findAll(filter.query).joinToString(" ") { "\"${it.value}*\"" }
            if (tokens.isEmpty()) return Page(emptyList(), null)
            if (filter.playlist == null) {
                clauses.add("id IN (SELECT docid FROM titles WHERE titles MATCH ?)")
                args.add(tokens)
            } else {
                for (word in words.findAll(filter.query)) {
                    clauses.add("instr(lower(original || ' ' || title || ' ' || category),lower(?))>0")
                    args.add(word.value)
                }
            }
        }
        return query(clauses.joinToString(" AND "), order, 50, args.toTypedArray(), filter.playlist != null, liveHistory = liveHistory)
    }

    private data class Anchor(val playlist: Int, val title: String, val series: String?, val ordinal: Int)

    private fun SQLiteDatabase.anchor(id: Int, playlist: Int?): Anchor {
        val scope = if (playlist == null) "" else "AND p.id=?"
        val sql = """SELECT i.kind,i.playlist,i.title,i.series,i.ordinal FROM active_items i
            JOIN playlists p ON p.id=i.playlist WHERE i.media=? AND p.enabled=1 $scope
            ORDER BY p.quick DESC,p.id LIMIT 1"""
        return rawQuery(sql, listOfNotNull(id.toString(), playlist?.toString()).toTypedArray()).use {
            if (!it.moveToFirst() || it.getString(0) != "episode") throw ServerError(412)
            Anchor(it.getInt(1), it.getString(2), it.getString(3), it.getInt(4))
        }
    }

    private fun SQLiteDatabase.adjacent(anchor: Anchor, id: Int, next: Boolean): Episode? {
        val series = anchor.series ?: return null
        val order = if (next) "ASC" else "DESC"
        val compare = if (next) ">" else "<"
        val sql = """SELECT i.media,i.playlist,i.title,i.ordinal FROM active_items i
            JOIN playlists p ON p.id=i.playlist WHERE i.series=? AND i.ordinal $compare ?
            AND i.media<>? AND i.kind='episode' AND p.enabled=1
            ORDER BY i.ordinal $order,i.media,p.quick DESC,p.id LIMIT 1"""
        return rawQuery(sql, arrayOf(series, anchor.ordinal.toString(), id.toString())).use {
            if (!it.moveToFirst()) null else
                Episode(it.getInt(0), it.getInt(1), it.getString(2), it.getInt(3) / 100000, it.getInt(3) % 100000)
        }
    }

    internal fun episodes(id:Int,playlist:Int,after:Int):List<Episode> = readableDatabase.rawQuery("""
        SELECT i.media,i.playlist,i.title,i.ordinal,m.seconds,i.duration,m.id IN (SELECT media FROM completed)
        FROM active_items a JOIN playlists s ON s.id=a.playlist
        JOIN active_items i ON i.series=a.series JOIN playlists p ON p.id=i.playlist
        JOIN media m ON m.id=i.media
        WHERE a.media=? AND a.playlist=? AND a.kind='episode' AND s.enabled=1
        AND i.kind='episode' AND p.enabled=1 AND i.ordinal>?
        ORDER BY i.ordinal,i.media,p.quick DESC,p.id LIMIT 200
    """, arrayOf(id.toString(),playlist.toString(),maxOf(after,99999).toString())).use { rows ->
        buildList { while(rows.moveToNext()) add(Episode(rows.getInt(0),rows.getInt(1),rows.getString(2),
            rows.getInt(3)/100000,rows.getInt(3)%100000,
            watchFraction(rows.getDouble(4),rows.getLong(5),rows.getInt(6)!=0))) }
    }

    override fun episode(item: Title, playlist: Int?, from: EpisodeStep?): Stream = writableDatabase.transaction {
        val current = anchor(item.id, playlist)
        if (current.title != item.title) throw ServerError(412)
        if (from != null) {
            val target = adjacent(anchor(from.id, from.playlist), from.id, from.next)
            if (target?.id != item.id || target.playlist != current.playlist) throw ServerError(412)
        }
        val stream = stream(item.id)
        Stream(stream.url, stream.position, episodes = Episodes(current.playlist,
            adjacent(current, item.id, false), adjacent(current, item.id, true))).also { it.formats = stream.formats }
    }

    internal fun liveHandle(id: Int): String? = readableDatabase.rawQuery(
        """SELECT p.handle FROM active_items i JOIN playlists p ON p.id=i.playlist
            WHERE i.media=? AND p.enabled=1 AND i.kind='live' ORDER BY p.quick DESC,p.id LIMIT 1""",
        arrayOf(id.toString())).use { if (it.moveToFirst()) it.getString(0) else null }

    // Local database lookup only. Metadata queries must never resolve or open a stream.
    internal fun storedAddress(id: Int): Pair<String, Position> {
        val sql = "SELECT address,fingerprint,seconds,revision,id IN (SELECT media FROM completed) FROM media WHERE id=? AND visible=1"
        return readableDatabase.rawQuery(sql, arrayOf(id.toString())).use {
            check(it.moveToFirst())
            val bytes = Envelope.decrypt(key, it.getBlob(0), it.getString(1).toByteArray())
            String(bytes, Charsets.UTF_8) to Position(it.getDouble(2), it.getInt(3), it.getInt(4) == 1)
        }
    }

    override fun stream(id: Int, resolve: (String, String) -> String) = liveStream(id, null, resolve)

    override fun liveStream(id: Int, playlist: Int?, resolve: (String, String) -> String): Stream {
        val (address, position) = storedAddress(id)
        val filter = if (playlist == null) "" else " AND p.id=?"
        val params = listOfNotNull(id.toString(), playlist?.toString()).toTypedArray()
        val membership = readableDatabase.rawQuery("""SELECT p.id,p.handle,i.connections FROM active_items i
            JOIN playlists p ON p.id=i.playlist WHERE p.enabled=1 AND i.media=? AND i.kind='live' $filter
            ORDER BY p.id LIMIT 1""", params).use {
            if (it.moveToFirst()) Triple(it.getInt(0), it.getString(1), it.getInt(2).takeIf { n -> n > 0 }) else null
        }
        if (playlist != null && membership == null) throw ServerError(404)
        if (!portalReference.matches(address)) {
            val cap = if (playlist != null) membership?.third else readableDatabase.rawQuery("""SELECT min(i.connections) FROM playlist_items i
                JOIN playlists p ON p.id=i.playlist WHERE p.enabled=1 AND i.media=?""",
                arrayOf(id.toString())).use { it.moveToFirst(); it.getInt(0).takeIf { n -> n > 0 } }
            val config = if (address.startsWith("{")) org.json.JSONObject(address) else null
            val url = playbackUrl(config?.getString("url") ?: address)
            return Stream(url, position, connections = cap, recordable = canCapture(id)).apply {
                if (membership != null) capacityKey = "playlist-${membership.first}-${providerOrigin()}"
                if (config != null) formats = StreamFormats(url, StreamConfig.read(url, config))
            }
        }
        val handle = membership?.second ?: throw PortalUnavailable()
        return Stream(playbackUrl(resolve(handle, address)), position, connections = 1, portal = true)
    }

    override fun favorite(id: Int, enabled: Boolean) {
        writableDatabase.execSQL("UPDATE media SET favorite=? WHERE id=? AND visible=1", arrayOf(if (enabled) 1 else 0, id))
    }

    fun clearHistory() {
        writableDatabase.transaction {
            execSQL("DELETE FROM live_history")
            execSQL("""UPDATE media SET watched=0,seconds=0,revision=revision+1
                WHERE watched>0 OR seconds>0 OR id IN (SELECT media FROM completed)""")
            execSQL("DELETE FROM completed")
        }
    }

    override fun clearLiveHistory() {
        writableDatabase.transaction {
            // Keep a later non-live visit if another source shares this stream.
            execSQL("""UPDATE media SET watched=0 WHERE id IN (SELECT media FROM live_history)
                AND watched=(SELECT visit FROM live_history WHERE media=id)""")
            execSQL("DELETE FROM live_history")
        }
    }

    fun played(id: Int, live: Boolean = false) {
        writableDatabase.transaction {
            execSQL("UPDATE media SET watched=(SELECT MAX(watched)+1 FROM media) WHERE id=?", arrayOf(id))
            if (live) execSQL("""INSERT OR REPLACE INTO live_history(media,visit)
                SELECT id,watched FROM media WHERE id=?""", arrayOf(id))
        }
    }

    override fun save(id: Int, position: Position): Position {
        require(position.seconds.isFinite() && position.seconds >= 0)
        val next = position.copy(revision = position.revision + 1)
        val changes = ContentValues().apply {
            put("seconds", next.seconds)
            put("revision", next.revision)
        }
        require(!next.watched || next.seconds == 0.0)
        writableDatabase.transaction {
            val updated = update("media", changes,
                """id=? AND revision=? AND visible=1 AND EXISTS(
                    SELECT 1 FROM active_items i JOIN playlists p ON p.id=i.playlist
                    WHERE i.media=media.id AND i.kind IN ('vod','episode') AND p.enabled=1)""",
                arrayOf(id.toString(), position.revision.toString()))
            check(updated == 1)
            if (next.watched) execSQL("INSERT OR IGNORE INTO completed VALUES(?)", arrayOf(id))
            else delete("completed", "media=?", arrayOf(id.toString()))
        }
        return next
    }
}

// At most 50 × 16 parameters, under the SQLite limit even on older TVs.
internal class BatchInsert(val db:SQLiteDatabase, val sql:String, val tuple:String) {
    private val args=ArrayList<Any?>()
    private var size=0
    fun write(vararg values:Any?) {
        args.addAll(values)
        if(++size==50) flush()
    }
    fun flush() {
        if(size==0) return
        db.execSQL(sql+" VALUES "+List(size) { tuple }.joinToString(","),args.toTypedArray())
        args.clear()
        size=0
    }
}
