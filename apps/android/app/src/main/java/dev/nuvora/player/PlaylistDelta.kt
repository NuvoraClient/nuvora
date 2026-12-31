package dev.nuvora.player

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

// Server-selected boundaries end at a URL. Compare complete lines so a renamed
// title does not shift every following frame. An incompatible layout uses the
// encrypted full input already captured by encryptedReplay.
internal class PlaylistDelta(private val blocks: JSONArray) {
    private val changes = JSONArray()
    private val buffer = ByteArrayOutputStream()
    private var index = 0
    private var lines = 0
    private var sent = 0
    private var full = false
    private val hash = MessageDigest.getInstance("SHA-256")
    private val hex = "0123456789abcdef"

    private fun block() {
        val data = buffer.toByteArray()
        val digest = buildString(64) {
            for (b in hash.digest(data)) {
                append(hex[(b.toInt() ushr 4) and 15])
                append(hex[b.toInt() and 15])
            }
        }
        val old = blocks.getJSONObject(index)
        if (old.getString("digest") != digest || old.getInt("bytes") != data.size) {
            sent += data.size
            if (changes.length() >= 8 || sent > 1024 * 1024) {
                full = true
                return
            }
            changes.put(JSONObject().put("frame", index).put("data", Base64.encodeToString(data, Base64.NO_WRAP)))
        }
        buffer.reset()
        lines = 0
        index++
    }

    fun observe(bytes: ByteArray, size: Int) {
        if (full) return
        var start = 0
        for (i in 0 until size) {
            if (index >= blocks.length()) { full = true; return }
            if (bytes[i] == 10.toByte() && ++lines == blocks.getJSONObject(index).getInt("lines")) {
                buffer.write(bytes,start,i+1-start)
                block()
                if (full) return
                start = i+1
            }
        }
        buffer.write(bytes,start,size-start)
        if (buffer.size() > 1024*1024) full = true
    }

    fun finish(): JSONArray? {
        if (!full && buffer.size() > 0 && index == blocks.length()-1 &&
            lines+1 == blocks.getJSONObject(index).getInt("lines")) block()
        return changes.takeIf { !full && index == blocks.length() && buffer.size() == 0 }
    }
}
