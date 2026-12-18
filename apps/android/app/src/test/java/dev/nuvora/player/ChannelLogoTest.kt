package dev.nuvora.player

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

internal fun logoDocument(width: Int = 800, height: Int = 200): ByteArray {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.BLUE)
    val output = ByteArrayOutputStream()
    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
    return output.toByteArray()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChannelLogoTest {
    private val secret = KeyGenerator.getInstance("AES").generateKey()
    private fun library() = LocalLibrary(RuntimeEnvironment.getApplication()) { secret }
    private fun station(link: String) = "#EXTINF:-1 tvg-logo=\"$link\",Station\nhttps://media.invalid/1".byteInputStream()

    @Test fun thumbnailsAreBoundedAndKeepAspectRatioAndTransparency() {
        val image = readLogo(logoDocument().inputStream())
        val bytes = image.logoPixels()
        assertEquals(24576, bytes.size)
        val copy = logoBitmap(bytes)
        assertEquals(Color.BLUE, copy.getPixel(48, 32))
        assertEquals(Color.TRANSPARENT, copy.getPixel(48, 3))
        assertThrows(IllegalArgumentException::class.java) { logoBitmap(ByteArray(3)) }
        for (invalid in listOf(logoDocument(4097, 64), logoDocument().copyOf(2097153), "not an image".toByteArray()))
            assertThrows(IllegalArgumentException::class.java) { readLogo(invalid.inputStream()) }
        for (link in listOf("file:///private", "https://user@host/image", "http://host", "https://host/a#b"))
            assertNull(logoLink(link))
    }

    @Test fun upgradeSaveRefreshResetAndFinalRemovalKeepProviderDataIndependent() {
        val link = "https://icons.invalid/one?token=private"
        library().use { db ->
            db.publish(PlaylistTarget("Original"), station(link), {}, {})
            removeLogos(db.writableDatabase)
            db.writableDatabase.version = 10
        }
        library().use { db ->
            assertEquals(17, db.readableDatabase.version)
            val row = db.playlists().single()
            assertNull(db.channelLogo(1, null).provider)
            db.publish(PlaylistTarget(row.name, row), station(link), {}, {})
            assertEquals(link, db.channelLogo(1, null).provider)
            db.readableDatabase.rawQuery("SELECT logo FROM playlist_items", null).use {
                assertTrue(it.moveToFirst())
                assertFalse(String(it.getBlob(0)).contains("private"))
            }
            db.publish(PlaylistTarget("Other"), station("$link-2"), {}, {})
            val other = db.playlists().first()
            assertEquals("$link-2", db.channelLogo(1, other.id).provider)
            val logo = ChannelLogo(0, readLogo(logoDocument().inputStream()), null)
            db.saveLogo(1, other.id, logo)
            assertEquals(409, assertThrows(ServerError::class.java) { db.saveLogo(1, null, logo) }.status)
            db.publish(PlaylistTarget(other.name, other), station("$link-3"), {}, {})
            db.favorite(1, true)
        }
        library().use { db ->
            val other = db.playlists().first()
            assertEquals("$link-3", db.channelLogo(1, other.id).provider)
            assertEquals(link, db.channelLogo(1, null).provider)
            val home = db.home().favorites.single()
            assertEquals(Color.BLUE, home.logo!!.getPixel(48, 32))
            assertNotNull(db.timeline(GuideRequest(0, playlist = other.id)).items.single().logo)
            db.saveLogo(1, null, ChannelLogo(1, null, null))
            assertNull(db.library(Filter()).items.single().logo)
            assertEquals(2, db.channelLogo(1, null).revision)
            db.changePlaylist(other, null, false)
            assertEquals(404, assertThrows(ServerError::class.java) { db.channelLogo(1, other.id) }.status)
            db.changePlaylist(db.playlists().single(), null, false)
            db.readableDatabase.rawQuery("SELECT count(*) FROM channel_logos", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
    }
}
