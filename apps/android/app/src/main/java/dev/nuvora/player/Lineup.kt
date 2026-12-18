package dev.nuvora.player

import android.database.sqlite.SQLiteDatabase

data class LiveList(val id: Int, val name: String)
data class SourceGroup(val code: String, val name: String, val entries: Int, val enabled: Boolean)
data class GroupChoices(val revision: Int, val all: Boolean, val items: List<SourceGroup>)
data class ProviderShow(val playlist: Int, val ref: String, val title: String, val code: String, val category: String,
    val poster:String?=null) {
    override fun toString()="ProviderShow($playlist,$ref)"
}

internal val contentParts = linkedMapOf("live" to "Channels", "vod" to "Movies", "episode" to "Series", "radio" to "Radio")
internal fun Int.includes(kind: String) = contentParts.keys.indexOf(kind).let { it >= 0 && this and (1 shl it) != 0 }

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

internal fun SQLiteDatabase.applyLineup(id: Int) {
    execSQL("""CREATE TEMP TABLE picks(media INTEGER PRIMARY KEY, category TEXT)""")
    execSQL("""INSERT INTO picks SELECT g.media,min(g.category) FROM lineup g
        JOIN playlist_items i USING(playlist,media,kind)
        WHERE g.playlist=? AND $selectedGroup GROUP BY g.media""", arrayOf(id))
    execSQL("""UPDATE playlist_items SET usable=media IN (SELECT media FROM picks),
        category=coalesce((SELECT p.category FROM picks p WHERE p.media=playlist_items.media),category)
        WHERE playlist=?""", arrayOf(id))
    execSQL("DROP TABLE picks")
}

internal const val groupUnion = """SELECT playlist,kind,code,category FROM lineup WHERE playlist=?1 AND kind=?2
    UNION ALL SELECT playlist,'episode',code,category FROM playlist_shows WHERE playlist=?1 AND ?2='episode'"""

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
    applyLineup(id)
}
