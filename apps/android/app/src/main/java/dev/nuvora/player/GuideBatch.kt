package dev.nuvora.player

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase

// All operations, including trigger suspension, run in the caller's write transaction.
// On failure SQLite restores the original triggers along with the previous snapshot.
internal fun SQLiteDatabase.suspendIndex(trigger: String): String {
    check(inTransaction() && trigger in setOf("index_title", "add_programme"))
    val definition = DatabaseUtils.stringForQuery(this,
        "SELECT sql FROM sqlite_master WHERE type='trigger' AND name=?", arrayOf(trigger))
    execSQL("DROP TRIGGER $trigger")
    return definition
}

// Bound staging to one block of text and artwork. Only integer IDs survive across
// blocks, so a large rolling guide doesn't require another full copy in memory.
internal class GuideBatch(
    private val db: SQLiteDatabase,
    private val playlist: Int,
    keepUnmatched: Boolean
) {
    private val restore = db.suspendIndex("add_programme")
    private val last = DatabaseUtils.longForQuery(db, "SELECT coalesce(max(rowid),0) FROM programmes", null)
    private val replacing = DatabaseUtils.longForQuery(db,
        "SELECT EXISTS(SELECT 1 FROM programmes WHERE playlist=?)", arrayOf(playlist.toString())) != 0L
    private val rows = BatchInsert(db, "INSERT OR IGNORE INTO listings", "(?,?,?,?,?,?,?)")
    private val match = """FROM listings b CROSS JOIN programmes p
        ON p.playlist=$playlist AND p.channel=b.channel AND p.starts=b.starts"""
    private var next = last
    private var pending = 0
    private var artwork = false
    private val filter = !keepUnmatched

    init {
        db.execSQL("""CREATE TEMP TABLE listings(id INTEGER, channel TEXT, starts INTEGER,
            ends INTEGER, title TEXT, description TEXT, art BLOB, PRIMARY KEY(channel,starts)) WITHOUT ROWID""")
        if (replacing) db.execSQL("CREATE TEMP TABLE retained(id INTEGER PRIMARY KEY)")
    }

    fun add(channel: String, show: Programme, link: ByteArray?) {
        rows.write(++next, channel, show.start, show.stop, show.title, show.description, link)
        if (link != null) artwork = true
        if (++pending == 1000) flush()
    }

    private fun flush() {
        if (pending == 0) return
        rows.flush()
        if (filter) db.execSQL("""DELETE FROM listings WHERE NOT EXISTS(
            SELECT 1 FROM playlist_items WHERE playlist=$playlist AND provider=listings.channel AND kind='live')
            AND NOT EXISTS(SELECT 1 FROM guide_settings WHERE playlist=$playlist AND channel=listings.channel)""")
        if (replacing) {
            // First valid occurrence wins, even for duplicates in later blocks.
            // Replace artwork with its listing because the encrypted link is randomized.
            db.execSQL("""DELETE FROM programmes WHERE rowid IN (SELECT p.rowid $match
                WHERE p.rowid<=$last AND p.rowid NOT IN (SELECT id FROM retained)
                AND (p.ends<>b.ends OR p.title<>b.title OR p.description<>b.description OR b.art IS NOT NULL
                    OR EXISTS(SELECT 1 FROM programme_artwork a WHERE a.playlist=$playlist
                        AND a.channel=b.channel AND a.starts=b.starts)))""")
            db.execSQL("""INSERT OR IGNORE INTO retained SELECT p.rowid $match WHERE p.rowid<=$last""")
        }
        db.execSQL("""INSERT OR IGNORE INTO programmes(rowid,playlist,channel,starts,ends,title,description)
            SELECT id,$playlist,channel,starts,ends,title,description FROM listings""")
        if (artwork) db.execSQL("""INSERT INTO programme_artwork
            SELECT $playlist,b.channel,b.starts,b.art FROM listings b JOIN programmes p ON p.rowid=b.id
            WHERE b.art IS NOT NULL""")
        db.execSQL("DELETE FROM listings")
        artwork = false
        pending = 0
    }

    fun finish(): Int {
        flush()
        db.execSQL("DROP TABLE listings")
        if (replacing) {
            db.execSQL("""DELETE FROM programmes WHERE playlist=$playlist AND rowid<=$last
                AND rowid NOT IN (SELECT id FROM retained)""")
            db.execSQL("DROP TABLE retained")
        }
        db.execSQL("""INSERT INTO programme_search(docid,title)
            SELECT rowid,title FROM programmes WHERE rowid>$last""")
        db.execSQL(restore)
        return DatabaseUtils.longForQuery(db, "SELECT count(*) FROM programmes WHERE playlist=?",
            arrayOf(playlist.toString())).toInt()
    }
}
