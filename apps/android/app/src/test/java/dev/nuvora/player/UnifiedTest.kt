package dev.nuvora.player

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import java.io.ByteArrayInputStream
import java.util.concurrent.CancellationException
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UnifiedTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val view = UnifiedBrowser(Member("Viewer", "dark", false, true), "local")
    private fun store() = UnifiedStore(app) { key }
    private fun movie(id: Int, name: String, provider: String = "") =
        playlistVersion(id, name, "Films", "vod", provider, null, null)

    @Test fun ambiguousTitlesRemakesAndEpisodeCoordinates() {
        assertNotEquals(movie(1, "Echo").group, movie(2, "Echo").group)
        assertNotEquals(movie(1, "Echo 2024 Part 1").group, movie(2, "Echo 2024 Part 2").group)
        assertEquals("tmdb:1:0:3", MediaMatch.external("tmdb:1:00:03", true))
        assertNotEquals(movie(1, "Echo 1960").group, movie(2, "Echo 2024").group)
        assertEquals(movie(1, "ÉCHO (2024) 4K").group, movie(2, "Écho.2024.720p.mp4").group)
        assertNotEquals(movie(1, "Echo 2024", "tt1234567").group, movie(2, "Echo 2024", "tt1234568").group)
        assertEquals(movie(1, "Echo", "tt1234567").group, movie(2, "Other [tt1234567]").group)
        assertNotEquals(movie(1, "Echo", "37").group, movie(2, "Echo", "37").group)
        val a = MediaMatch.identify("Show (2023) S02E03 · North", true)
        assertEquals("name:show:2023:2:3", a)
        assertEquals(a, MediaMatch.identify("Show.2023.s2 e3.mkv", true))
        assertNotEquals(a, MediaMatch.identify("Show.2023.S02E04", true))
        assertNull(MediaMatch.identify("Show S01E01", true))
        assertNull(MediaMatch.identify("Show 2023 S01E01", true, season = 2, number = 1))
        assertNull(MediaMatch.external("tmdb:123", true))
        assertNull(MediaMatch.external("tmdb:123:1:2", false))
    }

    @Test fun pageAcrossVersionsWithoutMaterializingTheLibrary() {
        val n = if (System.getenv("NUVORA_LOCAL_BENCH") == "1") 100000 else 1000
        store().use {
            val index = it.library("local")
            val start = System.nanoTime()
            index.replace(Origin.PLAYLIST, "playlist") { add ->
                repeat(n) { i -> add(movie(i, "Title ${i / 2} (2024)")) }
            }
            val indexed = System.nanoTime()
            val page = index.page(0)
            val read = System.nanoTime()
            assertEquals(UNIFIED_PAGE + 1, page.size)
            assertTrue(page.all { it.count == 2 })
            assertEquals(page.last().version.id, index.page(UNIFIED_PAGE).first().version.id)
            assertEquals(1, index.page(n / 2 - 1).size)
            val before = System.nanoTime()
            val found = index.browse(Criteria((n/2-1).toString(),VideoKind.MOVIE),0)
            assertEquals(1,found.size)
            val search = System.nanoTime()
            assertEquals(UNIFIED_PAGE+1,index.browse(Criteria(kind=VideoKind.MOVIE),0).size)
            val movies = System.nanoTime()
            index.discover.set(found.single(),WATCHLIST,true)
            assertEquals(UNIFIED_PAGE+1,index.browse(Criteria(),0,recommend=true).size)
            println("Discover search ${(search-before)/1000000.0} ms, movies ${(movies-search)/1000000.0} ms, suggestions ${(System.nanoTime()-movies)/1000000.0} ms")
            println("Unified library $n versions, scan ${(indexed-start)/1000000} ms, first page ${(read-indexed)/1000000.0} ms")
        }
    }

    @Test fun matchingAnEpisodeAcrossSourcesKeepsOtherSeasonsSeparate() {
        store().use {
            val index = it.library("local")
            val a = playlistVersion(1, "Dawn (2020) S01E02", "First", "episode", "", 1, 2)
            val b = Version(Origin.FOLDER, "usb", "file", "Dawn.2020.S1E2.mkv", "USB", true,
                MediaMatch.identify("Dawn.2020.S1E2.mkv", true))
            val c = playlistVersion(3, "Dawn (2020) S02E02", "First", "episode", "", 2, 2)
            listOf(a, b, c).forEach(index::save)
            assertEquals(listOf(2, 1), index.page(0).map { it.count })
            val split = index.correct(a, "separate")
            assertEquals(3, index.page(0).size)
            index.correct(split, "tmdb:77:1:2")
            index.correct(b, "tmdb:77:1:2")
            assertEquals(listOf(2, 1), index.page(0).map { it.count })
            assertThrows(IllegalArgumentException::class.java) { index.correct(c, "tmdb:77") }
            index.retain(Origin.FOLDER, emptySet())
            assertEquals(listOf(1, 1), index.page(0).map { it.count })
        }
    }

    @Test fun upgradeRemovesOldAccountLabelWithoutLosingTheLinkedFile() {
        val file=Version(Origin.CLOUD,"account","file","Movie","Service · private",false,null)
        store().use {
            it.library("local").apply { save(file); correct(file,"tmdb:77") }
            it.writableDatabase.version=3
        }
        store().use {
            val row=it.library("local").saved(file)
            assertEquals("Service",row.label)
            assertEquals("tmdb:77",row.match)
        }
    }

    @Test fun addingACloudLinkAgainUsesItsExistingCorrection() {
        store().use {
            val index = it.library("local")
            val file = Version(Origin.CLOUD, "account", "file", "Echo", "Cloud", false, null)
            index.save(file)
            index.correct(file, "tmdb:77")
            index.remove(file)
            index.save(file)
            val reopened = index.open(view, index.saved(file))
            assertEquals("tmdb:77", reopened.versions.single().match)
        }
    }

    @Test fun changingTheLicensedGatewayCannotForwardSavedCredentials() {
        store().use {
            val index = it.library("local")
            index.updateSettings(mapOf("imdbOrigin" to "https://first.invalid", "imdb" to "test-token"), false)
            assertThrows(IllegalArgumentException::class.java) {
                index.updateSettings(mapOf("imdbOrigin" to "https://second.invalid"), false)
            }
            assertEquals("https://first.invalid", index.settings().getString("imdbOrigin"))
        }
    }

    @Test fun correctionsRollbackAndEncryptedScopesSurviveReopening() {
        val a = movie(1, "Echo (2024) 720p")
        val b = movie(2, "Echo (2024) 1080p")
        store().use { store ->
            val index = store.library("local")
            index.replace(Origin.PLAYLIST, "playlist") { it(a); it(b) }
            assertEquals(2, index.page(0).single().count)
            assertEquals(b.id, index.versions(a.group, 0, false).first().id)
            assertEquals(a.id, index.versions(a.group, 0, true).first().id)
            assertThrows(CancellationException::class.java) {
                index.replace(Origin.PLAYLIST, "playlist") { it(b); throw CancellationException() }
            }
            assertEquals(2, index.page(0).single().count)
            index.correct(a, "tvdb:42")
            assertEquals(listOf(1), index.correctedPlaylists(false,setOf("tvdb:42")))
            assertTrue(index.correctedPlaylists(true,setOf("tvdb:42")).isEmpty())
            index.updateSettings(mapOf("tmdb" to "fixture-secret"), false)
            index.preferSmall(true)
            val other = store.library("connect")
            assertEquals(0, other.page(0).size)
            assertFalse(other.settings().has("tmdb"))
            other.save(a)
            assertTrue(other.correctedPlaylists(false,setOf("tvdb:42")).isEmpty())
            assertNull(other.page(0).single().version.correction)
        }
        store().use { store ->
            val index = store.library("local")
            val rename = movie(1, "New label")
            index.replace(Origin.PLAYLIST, "playlist") { it(rename); it(b) }
            assertEquals("tvdb:42", index.page(0).first().version.match)
            assertTrue(index.list(view).small)
            assertEquals("fixture-secret", index.settings().getString("tmdb"))
            index.correct(index.page(0).first().version, "")
            assertTrue(index.correctedPlaylists(false,setOf("tvdb:42")).isEmpty())
            assertNull(index.page(0).first().version.correction)
            index.replace(Origin.PLAYLIST, "playlist") { it(b) }
            assertEquals(b.id, index.page(0).single().version.id)
            assertThrows(IllegalArgumentException::class.java) { index.correct(b, "tmdb:../12") }
            store.readableDatabase.rawQuery("SELECT data FROM versions", null).use {
                while (it.moveToNext()) assertFalse(String(it.getBlob(0)).contains("Echo"))
            }
        }
    }

    @Test fun realPlaylistAndFolderRefreshPreservePositionsAndRemoveStaleLinks() = runBlocking {
        val folders = FolderStore(app) { key }
        val sources = UnifiedSources(folders, ServerAccounts(app), DebridStore(app){ key }, AddonStore(app))
        val library = LocalLibrary(app) { key }
        val reader = object : FolderReader {
            override fun list(parent: String, emit: (FolderItem) -> Unit) =
                emit(FolderItem("abc", "Northern.Lights.2024.1080p.mp4", false, 123))
            override fun open(file: FolderItem, offset: Long) = ByteArrayInputStream(byteArrayOf())
        }
        val root = folders.scan("local", FolderAccess(FolderKind.DEVICE, "content://fixture/tree/root"), "USB", reader, {}, {})
        val text = "#EXTINF:30,Northern Lights (2024) 720p\nhttps://media.invalid/a.mp4"
        library.publish(PlaylistTarget("Films"), text.byteInputStream(), {}, {})
        val media = library.library(Filter()).items.single()
        library.save(media.id, Position(12.0, 0))
        val list = library.playlists().single()
        store().use { store ->
            val index = store.library("local")
            assertTrue(sources.refresh(index, library) {})
            val row = index.page(0).single()
            assertEquals(2, row.count)
            val preferred = index.versions(row.version.group, 0, false).first()
            val folder = (sources.resolve(view, preferred, library) as ChoiceOfVersion.Folder).view
            val fileKey = folder.file!!.key("local", root)
            folders.positions.record(fileKey, Position(7.0, 0))
            index.correct(row.version, "tmdb:42")
            library.publish(PlaylistTarget("Films", list), text.replace("Lights", "Sky").byteInputStream(), {}, {})
            assertTrue(sources.refresh(index, library) {})
            assertEquals(2, index.page(0).size)
            val edited = index.page(0).single { it.version.match == "tmdb:42" }.version
            val checked = sources.resolve(view, edited, library) as ChoiceOfVersion.Playlist
            assertEquals(12.0, checked.item.seconds, 0.0)
            assertEquals(7000L, folders.positions.position(fileKey))
            library.changePlaylist(library.playlists().single(), null, false)
            assertTrue(sources.refresh(index, library) {})
            assertEquals(Origin.FOLDER, index.page(0).single().version.source)
            assertTrue(runCatching { sources.resolve(view, edited, library) }.isFailure)
            folders.remove("local", root)
            sources.reconcile(index)
            assertTrue(index.page(0).isEmpty())
        }
        folders.close()
        library.close()
    }

    @Test fun providerRequestsAreScopedAndRejectAmbiguousOrMismatchedResponses() {
        val config = JSONObject("""{"tmdb":"tm","tvdb":"tv","pin":"123","fanart":"art","imdbOrigin":"https://licensed.invalid","imdb":"im"}""")
        val provider = MetadataProviders(config) { req ->
            when (req.path) {
                "/v4/login" -> {
                    assertTrue(req.headers.isEmpty())
                    assertEquals("123", req.body!!.getString("pin"))
                    JSONObject("""{"data":{"token":"access"}}""")
                }
                "/v4/episodes/42/extended" -> {
                    assertEquals("Bearer access", req.headers["Authorization"])
                    JSONObject("""{"data":{"id":42,"seriesId":123,"name":"Arrival","overview":"Landing"}}""")
                }
                "/v3.2/tv/123" -> {
                    assertEquals(mapOf("api-key" to "art"), req.headers)
                    JSONObject("""{"tvposter":[{"url":"https://assets.fanart.tv/cover.jpg"}]}""")
                }
                "/graphql" -> {
                    assertEquals("https://licensed.invalid", req.origin)
                    assertEquals("Bearer im", req.headers["Authorization"])
                    assertTrue(req.body!!.getString("query").contains("tt1234567"))
                    JSONObject("""{"data":{"title":{"id":"tt1234567","titleText":{"text":"Echo"},"titleType":{"id":"movie"},"ratingsSummary":{"aggregateRating":8.4}}}}""")
                }
                "/3/tv/42/season/1/episode/3?append_to_response=credits,videos&language=en-US" ->
                    JSONObject("""{"season_number":1,"episode_number":3,"name":"Night"}""")
                else -> JSONObject("""{"total_pages":1,"results":[{"title":"Echo","release_date":"2024"},{"title":"Echo","release_date":"2024"}]}""")
            }
        }
        val episode = provider.lookup("tvdb:42", true)
        assertEquals("Arrival", episode.title)
        assertEquals("https://assets.fanart.tv/cover.jpg", episode.images.single())
        assertEquals("Night", provider.lookup("tmdb:42:1:3", true).title)
        assertEquals("8.4 / 10", provider.lookup("tt1234567", false).description)
        assertTrue(runCatching { provider.lookup("tt1234567", true) }.isFailure)
        assertTrue(runCatching { provider.lookup("name:echo:2024", false) }.isFailure)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cachedArtworkAndTextSurviveReopenAndReset() = runBlocking {
        val row = movie(1, "Echo (2024)")
        store().use {
            val index = it.library("local")
            index.save(row)
            index.updateSettings(mapOf("tmdb" to "example", "language" to "de-DE"), false)
            val result = index.lookup(index.open(view, row), { req ->
                assertEquals(mapOf("Authorization" to "Bearer example"), req.headers)
                when (req.path) {
                    "/3/search/movie?primary_release_year=2024&query=echo&language=de-DE" ->
                        JSONObject("""{"total_pages":1,"results":[{"id":42,"title":"Echo","release_date":"2024-01-01"}]}""")
                    "/3/movie/42?append_to_response=credits,videos&language=de-DE" ->
                        JSONObject("""{"id":42,"title":"Echo","overview":"Snow","poster_path":"/a.jpg"}""")
                    else -> error("unexpected path")
                }
            }) { url ->
                assertEquals("https://image.tmdb.org/t/p/w500/a.jpg", url)
                createBitmap(120, 180, Bitmap.Config.ARGB_8888)
            }
            assertEquals("Snow", result.details!!.description)
        }
        store().use {
            assertNull(it.library("other").cached(row.group))
            val index = it.library("local")
            assertEquals(180, index.open(view, row).details!!.artwork!!.height)
            index.updateSettings(emptyMap(), true)
            assertNull(index.cached(row.group))
        }
    }
}
