package dev.nuvora.player

import android.util.Base64
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaylistDeltaTest {
    private val a = "#EXTINF:30,Café\r\nhttps://demo.invalid/movie/1\r\n"
    private val b = "#EXTINF:40,B\nhttps://demo.invalid/movie/2"
    private fun patch(vararg parts: String): PlaylistDelta {
        val blocks = JSONArray()
        for (p in parts) {
            val bytes = p.toByteArray()
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            blocks.put(JSONObject().put("lines", 2).put("bytes", bytes.size).put("digest",digest))
        }
        return PlaylistDelta(blocks)
    }
    @Test fun changedLengthsKeepLaterBlocksAndPartialLinesIntact() {
        val input = a.replace("Café","Shorter") + b
        val change = patch(a,b)
        input.toByteArray().forEach { change.observe(byteArrayOf(it),1) }
        val frames = requireNotNull(change.finish())
        assertEquals(1, frames.length())
        val first = frames.getJSONObject(0)
        assertEquals(0, first.getInt("frame"))
        assertEquals(input.removeSuffix(b), String(Base64.decode(first.getString("data"), Base64.NO_WRAP)))
        val same = patch(a,b)
        val bytes = (a+b).toByteArray()
        same.observe(bytes, bytes.size)
        assertEquals(0, same.finish()?.length())
    }
    @Test fun structuralChangesReplayOneShotInputInFull() {
        val cache = RuntimeEnvironment.getApplication().cacheDir
        val original = (a.repeat(2200)+b).toByteArray()
        val delta = patch(a,b)
        val replay = encryptedReplay(cache, original.inputStream(), {}, delta::observe,
            { delta.finish()?.let { byteArrayOf() } }, { it.readBytes() })
        assertArrayEquals(original,replay)
    }
}
