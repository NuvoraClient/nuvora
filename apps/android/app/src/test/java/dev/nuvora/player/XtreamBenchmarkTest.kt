package dev.nuvora.player

import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class XtreamBenchmarkTest {
    @Test fun streamLargeCatalogs() {
        val env = System.getenv()
        assumeTrue("Run npm run bench:xtream", !env["NUVORA_CATALOG_SIZE"].isNullOrEmpty())
        val channels = env.getValue("NUVORA_CATALOG_SIZE").toInt()
        val origin = env.getValue("NUVORA_FIXTURE_ORIGIN")
        val app = RuntimeEnvironment.getApplication()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        withFixtureCertificate {
            val provider = Xtream(origin, "test user", "sample+pass&key")
            provider.test()
            LocalLibrary(app) { key }.use { writer ->
                LocalLibrary(app) { key }.use { reader ->
                    writer.playlists()
                    reader.playlists()
                    measure("local", provider, channels, writer, reader)
                }
            }
            val api = Connect.login(origin, "viewer", env.getValue("NUVORA_FIXTURE_PASSWORD"))
            measure("connected", provider, channels, api, Connect(api.session))
            api.me()
            val feed = buildString {
                repeat(5000) { n ->
                    append("#EXTINF:60,Demo $n (2024)\nhttps://demo.invalid/movie/$n.mp4\n")
                }
            }
            fun replace(text: String) {
                val previous = api.playlists().singleOrNull { it.name == "Personal" }
                val target = PlaylistTarget("Personal", previous, replayCache = app.cacheDir)
                val saved = api.publish(target, text.byteInputStream(), {}, {})
                assertEquals(ImportSummary(5000, 0), saved.result)
                assertNotEquals(previous?.handle, saved.handle)
            }
            replace(feed)
            replace(feed)
            val renamed = feed.replace("Demo 0 ", "Renamed ")
            replace(renamed)
            val list = api.playlists().single { it.name == "Personal" }
            assertEquals("Renamed (2024)", api.library(Filter(playlist = list.id, query = "Renamed")).items.single().title)
            replace(renamed.replace("/movie/0.", "/movie/other."))
            api.logout()
            println("CATALOG completed")
        }
    }

    private fun measure(mode: String, provider: Xtream, channels: Int, writer: LibrarySource, reader: LibrarySource) {
        val runtime = Runtime.getRuntime()
        val sampler = Executors.newSingleThreadScheduledExecutor()
        val peak = AtomicLong()
        sampler.scheduleAtFixedRate({
            val used = runtime.totalMemory() - runtime.freeMemory()
            peak.updateAndGet { maxOf(it, used) }
        }, 0, 20, TimeUnit.MILLISECONDS)
        fun <T> timed(label: String, block: () -> T): T {
            val start = System.nanoTime()
            val result = block()
            println("CATALOG $mode $label ${(System.nanoTime() - start) / 1000000} ms")
            return result
        }
        fun publish(choice: Choice, count: Int, previous: Playlist? = null, check: () -> Unit = {}) {
            val saved = provider.playlist(choice, check) {
                writer.publish(PlaylistTarget(choice.name, previous), it, {}, {})
            }
            assertEquals(ImportSummary(count, 0), saved.result)
        }
        try {
            val series = Choice(Catalog.SERIES, "Drama", "6")
            val first = timed("first series page") { provider.browse(series, 0) {} }
            assertTrue(first.more)
            assertEquals(50, first.rows.size)
            val last = timed("last series page") { provider.browse(series, channels / 50 - 1) {} }
            assertFalse(last.more)
            val show = last.rows.last()
            assertEquals(channels.toString(), show.id)
            val seasons = channels / 50
            val season = timed("last season page") { provider.browse(show, seasons / 50 - 1) {} }.rows.last()
            assertEquals(seasons, season.season)
            timed("selected season") { publish(season, 1000) }
            val live = Choice(Catalog.LIVE, "Live", "1")
            timed("live import") { publish(live, channels) }
            val original = reader.playlists().single { it.name == "Live" }
            assertEquals(channels, original.entries)
            val id = reader.library(Filter(playlist = original.id)).items.first().id
            reader.favorite(id, true)
            fun verify(title: String) {
                val favorite = reader.library(Filter("favorites")).items.single()
                assertEquals(id, favorite.id)
                assertEquals(title, favorite.title)
                val stream = reader.stream(id)
                assertTrue(stream.url.endsWith("/1.m3u8"))
                stream.playbackId?.let { (reader as Connect).releasePlayback(it) }
            }
            val refresh = live.copy(id = "2")
            var rows = 0
            var cancel = 0L
            assertThrows(CancellationException::class.java) {
                publish(refresh, channels, original) {
                    if (++rows == channels / 2) {
                        cancel = System.nanoTime()
                        throw CancellationException()
                    }
                }
            }
            println("CATALOG $mode cancel unwind ${(System.nanoTime() - cancel) / 1000} us")
            assertEquals(original, reader.playlists().single { it.id == original.id })
            verify("Channel 1")
            rows = 0
            timed("refresh") {
                publish(refresh, channels, original) {
                    if (++rows == channels / 2) timed("mid-refresh favorite and stream") { verify("Channel 1") }
                }
            }
            assertEquals(channels, rows)
            verify("Updated 1")
            timed("movie import") { publish(Choice(Catalog.MOVIES, "Cinema", "3"), channels * 5) }
            val playlists = reader.playlists()
            assertEquals(3, playlists.size)
            assertEquals(1000, playlists.single { it.name == show.name }.entries)
            assertEquals(channels * 5, playlists.single { it.name == "Cinema" }.entries)
            val searches = LongArray(50) { index ->
                val movie = "Movie ${channels * 5 - index}"
                val start = System.nanoTime()
                val match = runBlocking {
                    withTimeout(60000) {
                        retryIndexing({ println("CATALOG $mode waiting for search") }) {
                            reader.library(Filter(query = movie)).items.single()
                        }
                    }
                }
                assertEquals(movie, match.title)
                (System.nanoTime() - start) / 1000
            }
            println("CATALOG $mode first search ${searches.first()} us, p95 ${searches.sorted()[47]} us")

            timed("50 library pages") {
                var cursor = 0
                repeat(50) {
                    val page = reader.library(Filter(after = cursor))
                    assertEquals(50, page.items.size)
                    assertTrue(page.items.first().id > cursor)
                    cursor = requireNotNull(page.next)
                }
            }
            verify("Updated 1")
        } finally {
            sampler.shutdownNow()
            println("CATALOG $mode sampled JVM heap peak ${peak.get() shr 20} MiB of ${runtime.maxMemory() shr 20} MiB")
        }
    }
}
