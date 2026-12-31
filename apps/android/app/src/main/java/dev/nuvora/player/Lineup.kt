package dev.nuvora.player

import android.database.sqlite.SQLiteDatabase

data class LiveList(val id: Int, val name: String)
data class SourceGroup(val code: String, val name: String, val entries: Int, val enabled: Boolean)
data class GroupChoices(val revision: Int, val all: Boolean, val items: List<SourceGroup>)
data class ProviderShow(val playlist: Int, val ref: String, val title: String, val code: String, val category: String,
    val poster:String?=null, val provider:String?=null, val expanded:Boolean=false, val series:String?=null) {
    override fun toString()="ProviderShow($playlist,$ref)"
}

internal val contentParts = linkedMapOf("live" to "Channels", "vod" to "Movies", "episode" to "Series", "radio" to "Radio")
private val partBits = contentParts.keys.withIndex().associate { it.value to (1 shl it.index) }
internal fun Int.includes(kind: String) = this and (partBits[kind] ?: 0) != 0

internal fun SQLiteDatabase.createLineup() {
    if (rawQuery("PRAGMA table_info(playlists)",null).use { rows ->
        var found = false
        while (rows.moveToNext()) if (rows.getString(1)=="parts") found=true
        !found
    }) execSQL("ALTER TABLE playlists ADD COLUMN parts INTEGER NOT NULL DEFAULT 15")
    execSQL("ALTER TABLE playlist_items ADD COLUMN usable INTEGER NOT NULL DEFAULT 1")
    execSQL("CREATE VIEW active_items AS SELECT * FROM playlist_items WHERE usable=1")
    execSQL("""CREATE TABLE lineup(playlist INTEGER, media INTEGER, kind TEXT, code TEXT, category TEXT,
        PRIMARY KEY(playlist,media,kind,code)) WITHOUT ROWID""")
    execSQL("CREATE INDEX lineup_by_group ON lineup(playlist,kind,code)")
    execSQL("INSERT INTO lineup SELECT playlist,media,kind,'n:'||category,category FROM playlist_items")
    execSQL("CREATE TABLE lineup_selection(playlist INTEGER,kind TEXT,code TEXT,PRIMARY KEY(playlist,kind,code)) WITHOUT ROWID")
    execSQL("""CREATE TABLE playlist_shows(playlist INTEGER,ref TEXT,title TEXT,code TEXT,category TEXT,poster BLOB,
        PRIMARY KEY(playlist,ref)) WITHOUT ROWID""")
    execSQL("""CREATE TRIGGER delete_lineup AFTER DELETE ON playlists BEGIN
        DELETE FROM lineup WHERE playlist=old.id;
        DELETE FROM lineup_selection WHERE playlist=old.id;
        DELETE FROM playlist_shows WHERE playlist=old.id;
        END""")
}

internal const val selectedGroup = """(NOT EXISTS(SELECT 1 FROM lineup_selection s
    WHERE s.playlist=g.playlist AND s.kind=g.kind AND s.code='') OR EXISTS(SELECT 1 FROM lineup_selection s
    WHERE s.playlist=g.playlist AND s.kind=g.kind AND s.code=g.code))"""

internal fun SQLiteDatabase.applyLineup(id: Int, onlyAffected:Boolean=false) {
    val subset=if(onlyAffected) "AND g.media IN (SELECT media FROM affected)" else ""
    val affected=if(onlyAffected) "AND media IN (SELECT media FROM affected)" else ""
    execSQL("""CREATE TEMP TABLE picks(media INTEGER PRIMARY KEY, category TEXT, position INTEGER)""")
    // SQLite takes the bare category from the row with the smallest position.
    execSQL("""INSERT INTO picks SELECT g.media,g.category,min(coalesce(o.position,i.rowid)) FROM lineup g
        JOIN playlist_items i USING(playlist,media,kind)
        LEFT JOIN group_order o ON o.playlist=g.playlist AND o.kind=g.kind AND o.category=g.category
        WHERE g.playlist=? $subset AND $selectedGroup GROUP BY g.media""", arrayOf(id))
    execSQL("""UPDATE playlist_items SET usable=media IN (SELECT media FROM picks),
        category=coalesce((SELECT p.category FROM picks p WHERE p.media=playlist_items.media),category)
        WHERE playlist=? $affected AND (usable IS NOT (media IN (SELECT media FROM picks)) OR
            category IS NOT coalesce((SELECT category FROM picks WHERE media=playlist_items.media),category))""", arrayOf(id))
    execSQL("DROP TABLE picks")
}

internal const val groupUnion = """SELECT l.playlist,l.kind,l.code,l.category,coalesce(i.rowid,l.media) AS fallback
    FROM lineup l LEFT JOIN playlist_items i USING(playlist,media) WHERE l.playlist=?1 AND l.kind=?2
    UNION ALL SELECT playlist,'episode',code,category,2147483647 FROM playlist_shows WHERE playlist=?1 AND ?2='episode'"""

internal fun SQLiteDatabase.changeSelection(id: Int, kind: String, code: String?, enabled: Boolean) {
    val args = arrayOf<Any>(id,kind)
    if (code == null) {
        execSQL("DELETE FROM lineup_selection WHERE playlist=? AND kind=?",args)
        if (!enabled) execSQL("INSERT INTO lineup_selection VALUES(?,?,'')",args)
    } else {
        execSQL("""INSERT OR IGNORE INTO lineup_selection SELECT playlist,kind,code FROM ($groupUnion)
            WHERE NOT EXISTS(SELECT 1 FROM lineup_selection WHERE playlist=?1 AND kind=?2 AND code='')""",args)
        execSQL("INSERT OR IGNORE INTO lineup_selection VALUES(?,?,'')",args)
        execSQL(if (enabled) "INSERT OR IGNORE INTO lineup_selection VALUES(?,?,?)"
            else "DELETE FROM lineup_selection WHERE playlist=? AND kind=? AND code=?",arrayOf<Any>(id,kind,code))
    }
    applyLineup(id,onlyAffected=true)
}

// Older playlists have insertion order on playlist_items. A refresh also supplies the
// provider's category order, which can differ from the order of its channel stream.
internal fun SQLiteDatabase.createGroupOrder() {
    execSQL("""CREATE TABLE IF NOT EXISTS group_order(playlist INTEGER, kind TEXT, category TEXT, position INTEGER NOT NULL,
        PRIMARY KEY(playlist,kind,category)) WITHOUT ROWID""")
    execSQL("""CREATE TRIGGER IF NOT EXISTS delete_group_order AFTER DELETE ON playlists BEGIN
        DELETE FROM group_order WHERE playlist=old.id; END""")
}
