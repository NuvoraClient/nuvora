package dev.nuvora.player

import android.app.Application
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkCacheTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val root = Files.createTempDirectory(app.cacheDir.toPath(),"art-test-").toFile()

    @Test fun originalsAreEncryptedScopedBoundedAndRemainReadableAfterRestart() {
        val payload = ByteArray(1_100_000) { (it%256).toByte() }
        var budget = 2_300_000L
        val disk = ArtworkDisk(root) { budget }
        val one = disk.Library("one",key)
        val two = disk.Library("two",key)
        one.write("first",payload,42)
        val file = root.listFiles()!!.single()
        assertFalse(file.name.contains("first"))
        assertFalse(file.readBytes().copyOfRange(20,100).contentEquals(payload.copyOf(80)))
        assertNull(two.read("first"))
        one.write("second",payload)
        assertArrayEquals(payload,one.read("first")!!.second)
        two.write("third",payload)
        assertNull(one.read("second"))
        assertEquals(42L,one.read("first")!!.first)
        assertArrayEquals(payload,ArtworkDisk(root) { budget }.Library("one",key).read("first")!!.second)
        assertTrue(root.listFiles()!!.sumOf(File::length)<=budget)
        budget = 1_150_000L
        one.read("first")
        assertTrue(root.listFiles()!!.sumOf(File::length)<=budget)
        disk.remove("one")
        one.write("late",payload)
        assertNull(disk.Library("one",key).read("late"))
        assertNull(one.read("first"))
    }

    @Test fun corruptOrReclaimedArtIsAMissAndCanBeReplaced() {
        val disk = ArtworkDisk(root) { artworkDiskBudget(8) }.Library("test",key)
        val data = ByteArray(2000) { 12 }
        disk.write("sample",data)
        val file = root.listFiles()!!.single()
        file.writeBytes(ByteArray(2000))
        assertNull(disk.read("sample"))
        disk.write("sample",data)
        assertArrayEquals(data,disk.read("sample")!!.second)
        assertTrue(file.delete())
        assertNull(disk.read("sample"))
        disk.write("sample",ByteArray(MAX_CATALOG_ART+1))
        assertNull(disk.read("sample"))
    }

    @Test fun cachedArtworkResizesWithoutAPageReadAndRespectsAccess() = runBlocking {
        CinemaNetwork.clear()
        val address = "https://image.tmdb.org/t/p/original/scoped.jpg"
        val bytes = ByteArrayOutputStream()
        Bitmap.createBitmap(1280,720,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG,100,bytes)
        UnifiedStore(app){ key }.use { store ->
            val index = store.library("local")
            index.artwork.write(positionDigest(address),bytes.toByteArray())
            val network = CinemaNetwork(index,true)
            val cover = requireNotNull(network.image(address,480))
            assertEquals(480,cover.width)
            assertEquals(1280,network.image(address,1920)!!.width)
            assertSame(cover,network.image(address,480) { fail("Memory hit waited for scroll") })
            assertNull(CinemaNetwork(index,false).image(address,480))
            assertNull(CinemaNetwork(store.library("another"),true).cachedImage(address,480))
            assertNull(index.feed(positionDigest(address)))
            CinemaNetwork.clear()
            assertNull(network.cachedImage(address,480))
            assertEquals(480,network.image(address,480)!!.width)
            store.removeProfile("local")
            assertNull(index.artwork.read(positionDigest(address)))
            assertNull(network.cachedImage(address,480))
            assertNull(network.image(address,480))
            assertNull(CinemaNetwork(store.library("local"),true).cachedImage(address,480))
        }
    }

    @Test fun queuePrioritizesFocusAndRemovesSupersededWaiters() = runBlocking {
        val queue = ArtworkQueue { 2 }
        val events = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        val first = launch { queue.run("first",ArtPriority.VISIBLE) { release.await() } }
        val second = launch { queue.run("second",ArtPriority.NEARBY) { release.await() } }
        fun schedule(name: String, priority: ArtPriority) = launch {
            queue.run(name,priority) { events.add(name) }
        }
        val jobs = listOf(schedule("cache",ArtPriority.BACKGROUND),schedule("near",ArtPriority.NEARBY),
            schedule("poster",ArtPriority.VISIBLE),schedule("logo",ArtPriority.FOCUS))
        val obsolete = schedule("obsolete",ArtPriority.FOCUS)
        yield()
        assertTrue(events.isEmpty())
        obsolete.cancelAndJoin()
        release.complete(Unit)
        (jobs + first + second).joinAll()
        assertEquals(listOf("logo","poster","near","cache"),events)
    }
}
