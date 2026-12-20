package dev.nuvora.player

import android.content.Context
import androidx.core.net.toUri
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import androidx.core.database.sqlite.transaction
import java.io.Closeable
import java.io.InputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

internal enum class FolderKind { DEVICE, SMB, DAV }
internal data class MediaFolder(val id: String, val kind: FolderKind, val label: String, val count: Int)
internal class FolderAccess(val kind: FolderKind, val address: String, val user: String = "", val password: String = "") {
    val identity = positionDigest(kind.name, address, user)
    fun id(scope: String) = positionDigest(scope, identity)
}
internal data class FolderItem(val path: String, val name: String, val directory: Boolean, val size: Long = -1) {
    fun key(scope: String, root: MediaFolder) = "$scope.${root.id}." + positionDigest(path, size.toString())
}
internal data class FolderPage(val items: List<FolderItem>, val more: Boolean)
internal const val FOLDER_PAGE = 30

internal interface FolderReader : Closeable {
    fun list(parent: String, emit: (FolderItem) -> Unit)
    fun open(file: FolderItem, offset: Long): InputStream
    override fun close() {}
}

private val videoExtensions = setOf("mp4", "m4v", "mov", "mkv", "webm", "avi", "ts", "m2ts")
private val extensions = videoExtensions + setOf("m4a",
    "mp3", "aac", "flac", "wav", "ogg", "opus")

// Only hashed keys, sizes of the collections and ordering are needed outside the encrypted records.
internal class FolderStore(private val context: Context, private val master: () -> SecretKey) :
    SQLiteOpenHelper(context, "folders.db", null, 1) {
    val positions = DevicePositions(context, "folder-positions")

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE roots(id TEXT PRIMARY KEY, scope TEXT, identity TEXT, secret BLOB, files INTEGER)")
        db.execSQL("CREATE TABLE entries(root TEXT, id TEXT, parent TEXT, directory INTEGER, item BLOB, UNIQUE(root,id))")
        db.execSQL("CREATE INDEX children ON entries(root,parent,directory DESC)")
        db.execSQL("CREATE INDEX scan_queue ON entries(root,directory)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unknown folder schema")

    private fun decode(id: String, bytes: ByteArray) =
        JSONObject(String(Envelope.decrypt(master(), bytes, id.toByteArray())))

    private fun record(scope: String, root: MediaFolder) = readableDatabase.rawQuery(
        "SELECT secret FROM roots WHERE scope=? AND id=?", arrayOf(scope, root.id)).use {
        check(it.moveToFirst())
        decode(root.id, it.getBlob(0))
    }

    private fun indexKey(data: JSONObject) =
        SecretKeySpec(Base64.decode(data.getString("key"), Base64.NO_WRAP), "AES")

    fun access(scope: String, root: MediaFolder): FolderAccess = with(record(scope, root)) {
        FolderAccess(FolderKind.valueOf(getString("kind")), getString("address"),
            getString("user"), getString("password")).also { require(it.id(scope) == root.id && it.kind == root.kind) }
    }

    fun roots(scope: String) = readableDatabase.rawQuery(
        "SELECT id,secret,files FROM roots WHERE scope=? ORDER BY rowid", arrayOf(scope)).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val data = decode(id, cursor.getBlob(1))
                add(MediaFolder(id, FolderKind.valueOf(data.getString("kind")), data.getString("label"), cursor.getInt(2)))
            }
        }
    }

    fun references(access: FolderAccess) =
        (access.kind==FolderKind.DEVICE && LocalProfiles(context).list().any {
            OfflineBackups(context,it.id).uses(access.address.toUri())
        }) || readableDatabase.rawQuery(
        "SELECT 1 FROM roots WHERE identity=? LIMIT 1", arrayOf(access.identity)).use { it.moveToFirst() }

    fun removeProfile(scope:String) {
        writableDatabase.transaction {
            delete("entries","root IN (SELECT id FROM roots WHERE scope=?)",arrayOf(scope))
            delete("roots","scope=?",arrayOf(scope))
        }
        positions.clear(scope)
    }

    fun remove(scope: String, root: MediaFolder) {
        writableDatabase.transaction {
            check(delete("roots", "scope=? AND id=?", arrayOf(scope, root.id)) == 1)
            delete("entries", "root=?", arrayOf(root.id))
        }
        positions.clear("$scope.${root.id}")
    }

    // One writer, one transaction. SQLite itself queues nested directories so large trees
    // don't require an in-memory list. Keep this synchronous on the dedicated IO worker.
    fun scan(scope: String, access: FolderAccess, label: String, reader: FolderReader,
             checkActive: () -> Unit, report: (Int) -> Unit): MediaFolder = writableDatabase.transaction {
        require(label.isNotBlank() && label.length <= 256)
        val root = access.id(scope)
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val data = JSONObject().put("address", access.address).put("user", access.user)
            .put("password", access.password).put("kind", access.kind.name).put("label", label)
            .put("key", Base64.encodeToString(key.encoded, Base64.NO_WRAP))
        val secret = Envelope.encrypt(master(), data.toString().toByteArray(), root.toByteArray())
        delete("entries", "root=?", arrayOf(root))
        var files = 0
        var visited = 0
        var cursor = 0L
        var parent = ""
        compileStatement("INSERT OR IGNORE INTO entries(root,id,parent,directory,item) VALUES(?,?,?,?,?)").use { insert ->
            insert.bindString(1, root)
            while (true) {
                checkActive()
                insert.bindString(3, positionDigest(parent))
                reader.list(parent) { item ->
                    checkActive()
                    require(++visited <= 1_000_000 && item.path.length in 1..8192 && item.name.length in 1..1024)
                    if (item.directory || item.name.substringAfterLast('.', "").lowercase() in extensions) {
                        val id = positionDigest(item.path)
                        val bytes = JSONObject().put("path", item.path).put("name", item.name)
                            .put("size", item.size).toString().toByteArray()
                        insert.bindString(2, id)
                        insert.bindLong(4, if (item.directory) 1 else 0)
                        insert.bindBlob(5, Envelope.encrypt(key, bytes, id.toByteArray()))
                        if (insert.executeInsert() != -1L && !item.directory) files++
                    }
                    if (visited % 100 == 0) report(files)
                }
                checkActive()
                val next = rawQuery("SELECT rowid,id,item FROM entries WHERE root=? AND directory=1 AND rowid>? ORDER BY rowid LIMIT 1",
                    arrayOf(root, cursor.toString())).use {
                    if (!it.moveToFirst()) null else {
                        cursor = it.getLong(0)
                        decodeItem(key, it.getString(1), it.getBlob(2), true)
                    }
                } ?: break
                parent = next.path
            }
        }
        execSQL("INSERT OR REPLACE INTO roots(id,scope,identity,secret,files) VALUES(?,?,?,?,?)",
            arrayOf(root, scope, access.identity, secret, files))
        checkActive()
        MediaFolder(root, access.kind, label, files)
    }

    private fun decodeItem(key: SecretKey, id: String, bytes: ByteArray, directory: Boolean): FolderItem {
        val data = JSONObject(String(Envelope.decrypt(key, bytes, id.toByteArray())))
        return FolderItem(data.getString("path"), data.getString("name"), directory, data.getLong("size"))
    }

    fun videos(scope: String, root: MediaFolder, emit: (FolderItem) -> Unit) {
        val key = indexKey(record(scope, root))
        readableDatabase.rawQuery("SELECT id,item FROM entries WHERE root=? AND directory=0",
            arrayOf(root.id)).use { cursor ->
            while (cursor.moveToNext()) {
                val file = decodeItem(key, cursor.getString(0), cursor.getBlob(1), false)
                if (file.name.substringAfterLast('.').lowercase() in videoExtensions) emit(file)
            }
        }
    }

    fun video(scope: String, root: MediaFolder, id: String): FolderItem {
        val key = indexKey(record(scope, root))
        return readableDatabase.rawQuery("SELECT item FROM entries WHERE root=? AND id=? AND directory=0",
            arrayOf(root.id,id)).use { cursor ->
            require(cursor.moveToFirst())
            decodeItem(key, id, cursor.getBlob(0), false)
        }
    }

    fun page(scope: String, root: MediaFolder, parent: String, offset: Int): FolderPage {
        val key = indexKey(record(scope, root))
        return readableDatabase.rawQuery("SELECT id,item,directory FROM entries WHERE root=? AND parent=? " +
            "ORDER BY directory DESC,rowid LIMIT ? OFFSET ?", arrayOf(root.id, positionDigest(parent),
                (FOLDER_PAGE + 1).toString(), offset.toString())).use { cursor ->
            val rows = buildList {
                while (size < FOLDER_PAGE && cursor.moveToNext()) add(decodeItem(key, cursor.getString(0),
                    cursor.getBlob(1), cursor.getInt(2) == 1))
            }
            FolderPage(rows, cursor.count > FOLDER_PAGE)
        }
    }
}
