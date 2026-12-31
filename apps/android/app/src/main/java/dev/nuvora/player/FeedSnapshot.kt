package dev.nuvora.player

import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

internal fun SQLiteDatabase.createFeedSnapshots() {
    execSQL("""CREATE TABLE IF NOT EXISTS feed_snapshots(playlist INTEGER, kind TEXT, mode TEXT,
        digest TEXT, processed INTEGER, skipped INTEGER, PRIMARY KEY(playlist,kind)) WITHOUT ROWID""")
    execSQL("""CREATE TRIGGER IF NOT EXISTS delete_snapshots AFTER DELETE ON playlists BEGIN
        DELETE FROM feed_snapshots WHERE playlist=old.id;
        END""")
}

internal fun SQLiteDatabase.invalidateGuide(id: Int) =
    execSQL("DELETE FROM feed_snapshots WHERE playlist=? AND kind='guide'", arrayOf(id))

private const val MAX_BYTES = 512L * 1024 * 1024
private const val BLOCK = 65536

private fun InputStream.block(bytes: ByteArray, checkActive: () -> Unit): Int {
    var size = 0
    while (size < bytes.size) {
        checkActive()
        val n = read(bytes, size, bytes.size - size)
        if (n < 0) break
        size += n
    }
    return size
}

// A provider may stream once and offer no validators. Compare only complete inputs.
// Never put raw links in the cache. Unlink the scratch file before the first write,
// and discard the per-run key even if parsing or publication fails.
internal fun <T> encryptedReplay(
    cache: File, input: InputStream, checkActive: () -> Unit, observe: (ByteArray, Int) -> Unit,
    matched: () -> T?, changed: (InputStream) -> T
): T {
    val file = File.createTempFile("refresh-", null, cache)
    try {
        FileInputStream(file).use { source ->
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            var blocks = 0
            FileOutputStream(file).use { output ->
                check(file.delete())
                val data = DataOutputStream(output)
                val bytes = ByteArray(BLOCK)
                var total = 0L
                while (true) {
                    val size = input.block(bytes, checkActive)
                    if (size == 0) break
                    total += size
                    if (total > MAX_BYTES) throw PlaylistTooLarge()
                    observe(bytes, size)
                    val payload = if (size == BLOCK) bytes else bytes.copyOf(size)
                    val encrypted = Envelope.encrypt(key, payload, blocks.toString().toByteArray(), cipher)
                    data.writeInt(encrypted.size)
                    data.write(encrypted)
                    blocks++
                    if (size < BLOCK) break
                }
            }
            checkActive()
            matched()?.let { return it }
            val data = DataInputStream(source)
            val chunks = (0 until blocks).asSequence().map { index ->
                checkActive()
                val length = data.readInt()
                require(length in 29..BLOCK + 28)
                val bytes = ByteArray(length)
                data.readFully(bytes)
                Envelope.decrypt(key, bytes, index.toString().toByteArray())
            }
            return changed(PlaylistStream(chunks.iterator()))
        }
    } finally {
        if (file.exists()) file.delete()
    }
}

private fun MessageDigest.signature() = Base64.encodeToString(digest(), Base64.NO_WRAP)

// The signature and counts commit with the imported rows, never on a failed read.
// This optional optimization must never evict cached artwork to make space.
@android.annotation.SuppressLint("UsableSpace")
internal fun SQLiteDatabase.refreshFeed(
    cache: File, id: Int, kind: String, mode: String, input: InputStream, checkActive: () -> Unit,
    matched: (ImportSummary) -> Unit, replace: (InputStream) -> ImportSummary
): ImportSummary {
    // When the prefix already differs, start publishing immediately. Small
    // feeds can be compared entirely in memory, even on a nearly full device.
    val stream = BufferedInputStream(input, BLOCK)
    val digest = MessageDigest.getInstance("SHA-256")
    val prefix = ByteArray(BLOCK)
    stream.mark(BLOCK)
    val length = stream.block(prefix, checkActive)
    stream.reset()
    digest.update(prefix, 0, length)
    val first = digest.signature()
    val scope = "$mode:$first"
    val old = rawQuery("""SELECT digest,processed,skipped FROM feed_snapshots
        WHERE playlist=? AND kind=? AND mode=?""", arrayOf(id.toString(), kind, scope)).use {
        if (it.moveToFirst()) it.getString(0) to ImportSummary(it.getInt(1), it.getInt(2)) else null
    }
    fun store(stream: InputStream): ImportSummary {
        val result = replace(DigestInputStream(stream, digest))
        checkActive()
        execSQL("INSERT OR REPLACE INTO feed_snapshots VALUES(?,?,?,?,?,?)",
            arrayOf(id, kind, scope, digest.signature(), result.processed, result.skipped))
        return result
    }
    if (old == null) return store(stream)
    fun reuse(): ImportSummary {
        checkActive()
        matched(old.second)
        checkActive()
        return old.second
    }
    if (length < BLOCK) return if (first == old.first) reuse() else store(stream)
    if (cache.usableSpace < MAX_BYTES * 2) return store(stream)
    return encryptedReplay(cache, stream, checkActive, { bytes,n -> digest.update(bytes,0,n) },
        { if (digest.signature() == old.first) reuse() else null }, ::store)
}
