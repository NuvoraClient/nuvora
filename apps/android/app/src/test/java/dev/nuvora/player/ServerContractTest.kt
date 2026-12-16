package dev.nuvora.player

import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.robolectric.Robolectric
import javax.crypto.KeyGenerator
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerContractTest {
    private inline fun <reified T : Screen> await(model: LibraryModel): T {
        val main = shadowOf(Looper.getMainLooper())
        for (i in 0..1000) {
            main.idle()
            val screen = model.screen.value
            if (screen is T) return screen
            Thread.sleep(10)
        }
        throw AssertionError("Expected ${T::class.simpleName}, saw ${model.screen.value.javaClass.simpleName}")
    }

    private fun checkPairingLifecycle(model: LibraryModel) {
        Robolectric.buildActivity(MainActivity::class.java).create().use { controller ->
            val activity = controller.get()
            val factory = viewModelFactory { initializer { model } }
            ViewModelProvider(activity, factory)[LibraryModel::class.java]
            controller.start().resume().visible()
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            fun shows(code: String) = root.descendants.filterIsInstance<TextView>().any { it.text == code }
            root.descendants.filterIsInstance<Button>().single { it.text == "Pair a device" }.performClick()
            val code = await<Screen.Pairing>(model).code
            main.idle()
            assertTrue(shows(code))
            assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            controller.pause()
            main.idle()
            assertFalse(shows(code))
            assertEquals(R.string.code_hidden, await<Screen.Devices>(model).notice)
            controller.resume()
            main.idle()
            assertFalse(shows(code))
            model.issueCode()
            val timed = await<Screen.Pairing>(model)
            main.idle()
            assertTrue(shows(timed.code))
            main.idleFor(121, java.util.concurrent.TimeUnit.SECONDS)
            assertFalse(shows(timed.code))
            assertEquals(R.string.code_expired, await<Screen.Devices>(model).notice)
        }
    }

    private fun fixture(path: String) {
        val address = System.getenv("NUVORA_FIXTURE_ORIGIN")
        val request = URL("$address/fixture/$path").openConnection() as HttpsURLConnection
        try {
            assertEquals(204, request.responseCode)
        } finally {
            request.disconnect()
        }
    }

    private fun checkPortal(model: LibraryModel, origin: String, store: SessionStore) {
        val endpoint = "$origin/fixture/portal.php"
        fun portal(suffix: String) = Portal(endpoint, "02:00:00:00:01:$suffix")
        for (suffix in listOf("03", "04", "05", "07")) {
            model.testProvider(portal(suffix))
            val expected = if (suffix == "05") R.string.provider_expired else R.string.provider_denied
            assertEquals(expected, await<Screen.Playlists>(model).notice)
            assertNotNull(store.restore())
        }
        model.testProvider(portal("02"))
        val options = await<Screen.Provider>(model)
        assertTrue(options.portal)
        assertEquals(listOf("News", "Invalid link"), options.options.rows.map { it.name })
        assertFalse(options.toString().contains("02:00:00"))
        model.addSelection(options.options.rows.first(), "Portal")
        val row = await<Screen.Playlists>(model).rows.single()
        assertTrue(row.portal && row.linked && !row.xtream)
        val api = Connect(requireNotNull(store.restore()))
        val item = api.library(Filter(playlist = row.id)).items.single()
        assertEquals("Portal News", item.title)
        assertEquals("live", item.kind)
        assertThrows(PortalUnavailable::class.java) { api.stream(item.id) }
        fun noLease() = assertEquals(0, api.devices().single { it.current }.activePlaybacks)
        noLease()
        val stopped = assertThrows(ServerError::class.java) {
            api.stream(item.id) { _, _ ->
                api.changeDevice(api.devices().single { it.current }, DeviceAction.STOP)
                "$origin/live.m3u8"
            }
        }
        assertEquals(404, stopped.status)
        noLease()
        model.openPlaylist(row)
        await<Screen.Library>(model)
        fun play(): String {
            model.play(item)
            val stream = await<Screen.Playing>(model).stream
            assertTrue(stream.url.startsWith("$origin/live.m3u8?lease="))
            model.reload()
            await<Screen.Library>(model)
            noLease()
            return stream.url
        }
        val url = play()
        assertNotEquals(url, play())
        model.libraryBack()
        await<Screen.Playlists>(model)
        model.publishPlaylist(PlaylistTarget(row.name, row))
        val refreshed = await<Screen.Playlists>(model).rows.single()
        assertNotEquals(row.handle, refreshed.handle)
        assertEquals(item, api.library(Filter(playlist = row.id)).items.single())
        model.testProvider(portal("06"))
        model.addSelection(await<Screen.Provider>(model).options.rows.first(), "Truncated")
        assertEquals(R.string.invalid_playlist, await<Screen.Problem>(model).message)
        model.playlists()
        assertEquals(refreshed, await<Screen.Playlists>(model).rows.single())
        model.testProvider(saved = refreshed)
        model.addSelection(await<Screen.Provider>(model).options.rows.last(), "Bad link")
        val bad = await<Screen.Playlists>(model).rows.first()
        model.play(api.library(Filter(playlist = bad.id)).items.single())
        assertEquals(R.string.portal_unavailable, await<Screen.Problem>(model).message)
        noLease()
        model.playlists()
        for (saved in await<Screen.Playlists>(model).rows) {
            model.changePlaylist(saved, null, false)
            await<Screen.Playlists>(model)
        }
        assertTrue(api.playlists().isEmpty())
    }

    private fun checkXtream(model: LibraryModel, origin: String, store: SessionStore) {
        model.testProvider(Xtream(origin, "wrong", "wrong"))
        assertEquals(R.string.provider_denied, await<Screen.Playlists>(model).notice)
        model.testProvider(Xtream(origin, "expired", "wrong"))
        assertEquals(R.string.provider_expired, await<Screen.Playlists>(model).notice)
        val account = Xtream(origin, "test user", "sample+pass&key")
        model.testProvider(account)
        val root = await<Screen.Provider>(model)
        assertFalse(root.toString().contains("sample+pass"))
        val live = root.options.rows.first { it.kind == Catalog.LIVE }
        model.browseProvider(live)
        val station = await<Screen.Provider>(model).options.rows.single()
        model.addSelection(station, "Channels")
        val source = await<Screen.Playlists>(model).rows.single()
        val guide = fixtureGuide("channel.test", System.currentTimeMillis() / 1000)
        assertTrue(model.startPick(PlaylistTarget(source.name, source, guide = true)))
        model.finishPick { guide.inputStream() }
        val imported = await<Screen.Playlists>(model)
        assertTrue(imported.guide)
        assertEquals(ImportSummary(2, 1), imported.result)
        var channels = imported.rows.single()
        assertEquals(source.revision + 1, channels.revision)
        assertTrue(channels.xtream && channels.linked)
        val api = Connect(requireNotNull(store.restore()))
        val entry = api.library(Filter(playlist = channels.id)).items.single()
        assertEquals("live", entry.kind)
        assertEquals("Local news", entry.group)
        assertEquals(listOf("News & sport", "Forecast"), entry.guide.map { it.title })
        assertEquals(entry.guide, api.home().recent.first().guide)
        model.openGuide(channels)
        val window = await<Screen.Timeline>(model)
        assertEquals(entry.guide, window.page.items.single().guide)
        val scope = window.position.request
        assertEquals(listOf("Local news"), api.guideGroups(scope, null).items)
        assertTrue(api.guideGroups(scope, "Local news").items.isEmpty())
        assertTrue(api.searchGuide(scope.copy(group = "Missing"), "news", null).items.isEmpty())
        val filtered = scope.copy(group = "Local news")
        val match = api.searchGuide(filtered, "NEWS & spo", null).items.single()
        assertTrue(api.searchGuide(filtered, "news", match.cursor).items.isEmpty())
        assertEquals(entry.id, match.id)
        assertEquals(match.show.title, api.timeline(filtered).items.single().guide.first().title)
        assertTrue(api.timeline(window.position.request.copy(start = entry.guide.last().stop))
            .items.single().guide.isEmpty())
        model.editChannelGuide(window.page.items.single())
        val editor = await<Screen.GuideEditor>(model)
        assertEquals("channel.test", editor.settings.provider)
        assertEquals(listOf("channel.test"), editor.settings.ids.items)
        editor.draft.channel = "test.manual"
        editor.draft.minutes = "-60"
        model.saveGuideEdit()
        val adjusted = await<Screen.Timeline>(model)
        assertEquals(R.string.guide_saved, adjusted.notice)
        assertTrue(adjusted.page.items.single().guide.isEmpty())
        val saved = api.guideSettings(channels.id, entry.id)
        assertEquals(-60, saved.minutes)
        assertEquals("test.manual", saved.channel)
        model.closeGuide()
        val lists = await<Screen.Playlists>(model)
        assertEquals(channels.id, lists.focusId)
        val later = fixtureGuide("test.manual", entry.guide.first().start + 3660)
        assertTrue(model.startPick(PlaylistTarget(channels.name, lists.rows.single(), guide = true, keepUnmatched = true)))
        model.finishPick { later.inputStream() }
        val mapped = await<Screen.Playlists>(model)
        assertEquals(ImportSummary(3, 0), mapped.result)
        assertEquals(entry.guide, api.timeline(filtered).items.single().guide)
        assertEquals(match, api.searchGuide(filtered, "news", null).items.single())
        channels = mapped.rows.single()
        val stream = api.stream(entry.id)
        assertEquals("$origin/live/test%20user/sample%2Bpass%26key/20.m3u8", stream.url)
        api.releasePlayback(requireNotNull(stream.playbackId))
        model.testProvider(saved = channels)
        val movies = await<Screen.Provider>(model).options.rows.first { it.kind == Catalog.MOVIES }
        model.browseProvider(movies)
        val categories = await<Screen.Provider>(model)
        assertTrue(categories.options.more)
        assertEquals(50, categories.options.rows.size)
        model.browseProvider(movies, 1)
        assertEquals("51", await<Screen.Provider>(model).options.rows.single().id)
        model.browseProvider(movies)
        model.addSelection(await<Screen.Provider>(model).options.rows[1], "Broken")
        assertEquals(R.string.invalid_playlist, await<Screen.Problem>(model).message)
        assertEquals(listOf(channels.id), api.playlists().map { it.id })
        model.playlists()
        await<Screen.Playlists>(model)
        model.testProvider(saved = channels)
        await<Screen.Provider>(model)
        model.browseProvider(movies)
        model.addSelection(await<Screen.Provider>(model).options.rows.first(), "Movies")
        val movieList = await<Screen.Playlists>(model).rows.first()
        assertEquals(1, movieList.entries)
        model.openPlaylist(movieList)
        val film = await<Screen.Library>(model).page.items.single()
        assertEquals("Demo film", film.title)
        assertEquals("vod", film.kind)
        model.search("vod", "Demo")
        assertEquals(movieList.id, await<Screen.Library>(model).filter.playlist)
        model.libraryBack()
        await<Screen.Playlists>(model)
        model.publishPlaylist(PlaylistTarget(movieList.name, movieList))
        val renewed = await<Screen.Playlists>(model).rows.first()
        assertNotEquals(movieList.handle, renewed.handle)
        assertTrue(renewed.xtream)
        model.testProvider(saved = renewed)
        val series = await<Screen.Provider>(model).options.rows.first { it.kind == Catalog.SERIES }
        model.browseProvider(series)
        model.browseProvider(await<Screen.Provider>(model).options.rows.single())
        val show = await<Screen.Provider>(model).options.rows.single()
        assertEquals("On the coast", show.name)
        model.browseProvider(show)
        val seasons = await<Screen.Provider>(model).options.rows
        assertEquals(listOf(2, 10), seasons.map { it.season })
        model.addSelection(seasons.first(), "Season 2")
        val rows = await<Screen.Playlists>(model).rows
        assertEquals(3, rows.size)
        val episode = api.library(Filter(playlist = rows.first().id)).items.single()
        assertEquals("episode", episode.kind)
        assertEquals("On the coast S02E03 Arrival", episode.title)
        assertEquals(58, episode.duration)
        val video = api.stream(episode.id)
        assertEquals("$origin/series/test%20user/sample%2Bpass%26key/71.mp4", video.url)
        api.releasePlayback(requireNotNull(video.playbackId))
        for (row in rows) {
            model.changePlaylist(row, null, false)
            await<Screen.Playlists>(model)
        }
        assertTrue(api.playlists().isEmpty())
    }

    @Test fun connectedClientUsesTheServerContract() {
        val env = System.getenv()
        assumeTrue("Run npm run test:android for a live fixture", env.containsKey("NUVORA_FIXTURE_CERT"))
        val origin = env.getValue("NUVORA_FIXTURE_ORIGIN")
        val certificate = File(env.getValue("NUVORA_FIXTURE_CERT")).inputStream().use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("fixture", certificate)
        }
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        managers.init(trust)
        val original = HttpsURLConnection.getDefaultSSLSocketFactory()
        val tls = SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }
        HttpsURLConnection.setDefaultSSLSocketFactory(tls.socketFactory)
        try {
            val code = env.getValue("NUVORA_FIXTURE_CODE")
            val app = RuntimeEnvironment.getApplication()
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = SessionStore(app, key)
            val model = LibraryModel(app, store, playlistKey = { key })
            await<Screen.Welcome>(model)
            val id = installation(app, origin)
            assertEquals(id, installation(app, origin))
            assertTrue(id != installation(app, "https://another.invalid"))
            model.previewPair(origin, code)
            val abandonedReview = await<Screen.ConfirmPair>(model)
            assertEquals("viewer", abandonedReview.username)
            assertEquals(origin, abandonedReview.origin)
            assertNull(store.restore())
            model.dismissReview()
            model.confirmPair(abandonedReview)
            await<Screen.Welcome>(model)
            assertNull(store.restore())
            model.previewPair(origin, code)
            val review = await<Screen.ConfirmPair>(model)
            fixture("limit")
            model.confirmPair(review)
            assertEquals(R.string.device_limit, await<Screen.Welcome>(model).message)
            assertNull(store.restore())
            fixture("unlimited")
            model.previewPair(origin, code.lowercase())
            model.confirmPair(await<Screen.ConfirmPair>(model))
            assertNull(await<Screen.Home>(model).shelves.featured)
            assertTrue(model.startPick())
            fixture("deny")
            var opened = false
            model.finishPick { opened = true; null }
            assertEquals(R.string.denied, await<Screen.Problem>(model).message)
            assertFalse(opened)
            model.reload()
            assertFalse(await<Screen.Home>(model).member.canImport)
            assertFalse(model.startPick())
            fixture("allow")
            model.reload()
            assertTrue(await<Screen.Home>(model).member.canImport)
            model.playlists()
            assertTrue(await<Screen.Playlists>(model).rows.isEmpty())
            checkPortal(model, origin, store)
            checkXtream(model, origin, store)
            model.publishPlaylist(PlaylistTarget("News"), "$origin/provider/playlist?token=test")
            val added = await<Screen.Playlists>(model).rows.single()
            assertTrue(added.linked && added.enabled)
            assertFalse(added.toString().contains("token="))
            model.publishPlaylist(PlaylistTarget("News", added), "$origin/provider/redirect")
            assertEquals(R.string.source_failed, await<Screen.Problem>(model).message)
            model.playlists()
            assertEquals(added, await<Screen.Playlists>(model).rows.single())
            model.publishPlaylist(PlaylistTarget("News", added))
            val refreshedList = await<Screen.Playlists>(model).rows.single()
            assertNotEquals(added.handle, refreshedList.handle)
            assertTrue(refreshedList.linked)
            model.changePlaylist(refreshedList, "Updated", false)
            val hidden = await<Screen.Playlists>(model).rows.single()
            assertEquals("Updated", hidden.name)
            assertTrue(hidden.linked && !hidden.enabled)
            model.changePlaylist(hidden, null, false)
            assertTrue(await<Screen.Playlists>(model).rows.isEmpty())
            model.reload()
            assertNull(await<Screen.Home>(model).shelves.featured)
            assertTrue(model.startPick())
            model.finishPick { "#EXTM3U\n#EXT-X-TARGETDURATION:5".byteInputStream() }
            assertEquals(R.string.invalid_playlist, await<Screen.Problem>(model).message)
            model.reload()
            await<Screen.Home>(model)
            assertTrue(model.startPick())
            val playlist = buildString {
                appendLine("#EXTM3U")
                repeat(80) { appendLine("#" + "x".repeat(1024)) }
                appendLine("unsupported")
                repeat(53) {
                    appendLine("#EXTINF:30 group-title=\"Test\",Film $it")
                    appendLine("https://media.invalid/$it.webm")
                }
            }
            model.finishPick { playlist.byteInputStream() }
            assertEquals(ImportSummary(53, 1), await<Screen.Imported>(model).result)
            model.reload()
            val home = await<Screen.Home>(model)
            assertEquals(10, home.shelves.recent.size)
            assertEquals("Film 52", home.shelves.featured?.title)
            assertTrue(home.shelves.favorites.isEmpty())
            model.search("", "")
            val library = await<Screen.Library>(model)
            assertEquals(50, library.page.items.size)
            model.next(requireNotNull(library.page.next))
            assertEquals(3, await<Screen.Library>(model).page.items.size)
            assertTrue(model.previous())
            assertEquals(1, await<Screen.Library>(model).pageNumber)
            val original = requireNotNull(store.restore())
            assertNotNull(original.refresh)
            fixture("expire")
            model.reload()
            await<Screen.Library>(model)
            val rotated = requireNotNull(store.restore())
            assertTrue(original.token != rotated.token)
            assertTrue(original.refresh != rotated.refresh)
            val paired = Connect(rotated)
            assertEquals(401, assertThrows(ServerError::class.java) { Connect.pair(origin, code) }.status)
            assertEquals("viewer", paired.me().name)
            model.search("vod", "Film 51")
            val item = await<Screen.Library>(model).page.items.single()
            assertTrue(item.canResume)
            assertEquals(30, item.duration)
            model.favorite(item)
            assertTrue(await<Screen.Library>(model).page.items.single().favorite)
            assertEquals(item.id, paired.library(Filter("favorites")).items.single().id)
            model.home()
            assertEquals(item.copy(favorite = true), await<Screen.Home>(model).shelves.favorites.single())
            model.search("vod", "Film 51")
            await<Screen.Library>(model)
            fixture("playback-limit")
            assertEquals(1, paired.me().playbackLimit)
            model.play(item)
            val initial = await<Screen.Playing>(model).stream
            assertEquals("https://media.invalid/51.webm", initial.url)
            model.checkpoint(8500)
            model.resume()
            val resumed = await<Screen.Playing>(model).stream
            val saved = resumed.position
            assertEquals(8.5, saved.seconds, 0.001)
            val other = Connect.login(origin, "viewer", env.getValue("NUVORA_FIXTURE_PASSWORD"))
            val current = requireNotNull(resumed.playbackId)
            paired.renewPlayback(current)
            assertEquals(409, assertThrows(ServerError::class.java) { other.stream(item.id) }.status)
            model.releasePlayback(resumed)
            model.reload()
            await<Screen.Library>(model)
            val competing = other.stream(item.id)
            assertEquals(saved, competing.position)
            model.play(item)
            assertEquals(R.string.playback_limit, await<Screen.Problem>(model).message)
            other.releasePlayback(requireNotNull(competing.playbackId))
            model.play(item)
            await<Screen.Playing>(model)
            fixture("playback-expire")
            model.verifySession()
            assertEquals(R.string.playback_expired, await<Screen.Problem>(model).message)
            model.reload()
            await<Screen.Library>(model)
            assertEquals(409, assertThrows(ServerError::class.java) {
                paired.save(item.id, initial.position)
            }.status)
            val reviewed = paired.home().ongoing.single()
            assertTrue(reviewed.canRestart)
            val latest = paired.save(item.id, saved.copy(seconds = 11.0))
            model.play(reviewed, restart = true)
            assertEquals(R.string.conflict, await<Screen.Problem>(model).message)
            model.reload()
            val refreshed = await<Screen.Library>(model).page.items.single()
            assertEquals(latest.seconds, refreshed.seconds, 0.001)
            model.play(refreshed, restart = true)
            val restarting = await<Screen.Playing>(model)
            assertTrue(restarting.restart)
            assertEquals(latest, restarting.stream.position)
            model.checkpoint(0)
            model.reload()
            assertFalse(await<Screen.Library>(model).page.items.single().canRestart)
            assertTrue(paired.home().ongoing.isEmpty())
            assertEquals("dark", paired.me().defaultTheme)
            assertEquals("light", paired.setTheme("light").preferredTheme)
            assertEquals("dark", paired.setTheme(null).theme)
            assertNull(other.me().preferredTheme)
            assertEquals("oled", paired.setTheme("oled").theme)
            assertEquals("oled", other.me().theme)
            fixture("limit")
            assertEquals(1, paired.me().deviceLimit)
            fixture("unlimited")
            assertNull(paired.me().deviceLimit)
            assertTrue(paired.me().supportsDeviceTheme)
            assertEquals("light", paired.setTheme("light", device = true).deviceTheme)
            assertEquals("oled", other.me().theme)
            assertNull(other.me().deviceTheme)
            fixture("lock")
            assertTrue(paired.me().managed)
            assertEquals("dark", paired.me().theme)
            assertEquals("dark", other.me().theme)
            assertEquals(403, assertThrows(ServerError::class.java) {
                paired.setTheme(null, device = true)
            }.status)
            fixture("release")
            assertEquals("light", paired.me().theme)
            assertEquals("oled", other.me().theme)
            val remote = other.stream(item.id)
            model.devices()
            val deviceList = await<Screen.Devices>(model)
            assertEquals(1, deviceList.rows.count { it.current })
            val target = deviceList.rows.single { it.activePlaybacks > 0 }
            model.renameDevice(target, "Küche TV")
            val named = await<Screen.Devices>(model)
            assertEquals(R.string.name_saved, named.notice)
            assertEquals(target.id, named.focusId)
            assertEquals("Küche TV", other.devices().single { it.current }.name)
            model.renameDevice(named.rows.single { it.id == target.id }, null)
            val cleared = await<Screen.Devices>(model)
            assertEquals(R.string.name_cleared, cleared.notice)
            assertNull(other.devices().single { it.current }.name)
            val old = cleared.rows.single { it.id == target.id }
            assertFalse(old.current)
            other.releasePlayback(requireNotNull(remote.playbackId))
            val replacement = other.stream(item.id)
            model.changeDevice(old, DeviceAction.STOP)
            val updated = await<Screen.Devices>(model)
            assertEquals(R.string.devices_changed, updated.notice)
            assertEquals(old.id, updated.focusId)
            other.renewPlayback(requireNotNull(replacement.playbackId))
            model.changeDevice(updated.rows.single { it.id == old.id }, DeviceAction.STOP)
            val stopped = await<Screen.Devices>(model)
            assertEquals(R.string.slots_released, stopped.notice)
            assertTrue(stopped.rows.all { it.activePlaybacks == 0 })
            assertEquals(404, assertThrows(ServerError::class.java) {
                other.renewPlayback(requireNotNull(replacement.playbackId))
            }.status)
            assertEquals("viewer", other.me().name)
            model.changeDevice(stopped.rows.single { it.id == old.id }, DeviceAction.REVOKE)
            val signedOut = await<Screen.Devices>(model)
            assertEquals(R.string.device_revoked, signedOut.notice)
            assertFalse(signedOut.rows.any { it.id == old.id })
            model.issueCode()
            val first = await<Screen.Pairing>(model)
            assertTrue(paired.remaining(first.code) in 1..120)
            model.issueCode()
            val next = await<Screen.Pairing>(model)
            assertEquals(0, paired.remaining(first.code))
            assertFalse(paired.cancelCode(first.code))
            assertTrue(paired.remaining(next.code) > 0)
            model.cancelCode()
            assertEquals(R.string.code_cancelled, await<Screen.Devices>(model).notice)
            assertEquals(401, assertThrows(ServerError::class.java) { Connect.pair(origin, next.code) }.status)

            model.issueCode()
            val abandoned = await<Screen.Pairing>(model)
            model.hideCode()
            assertEquals(R.string.code_hidden, await<Screen.Devices>(model).notice)
            model.issueCode()
            val expired = await<Screen.Pairing>(model)
            assertEquals(0, paired.remaining(abandoned.code))
            fixture("pair-expire")
            model.verifySession()
            assertEquals(R.string.code_inactive, await<Screen.Devices>(model).notice)
            assertEquals(401, assertThrows(ServerError::class.java) { Connect.pair(origin, expired.code) }.status)

            model.issueCode()
            val valid = await<Screen.Pairing>(model)
            fixture("limit")
            assertEquals(409, assertThrows(ServerError::class.java) { Connect.pair(origin, valid.code) }.status)
            assertTrue(paired.remaining(valid.code) > 0)
            fixture("unlimited")
            assertEquals(401, assertThrows(ServerError::class.java) {
                Connect.pair(origin, valid.code, username = "other")
            }.status)
            val linked = Connect.pair(origin, valid.code, username = "viewer")
            assertEquals("viewer", linked.me().name)
            model.verifySession()
            assertEquals(R.string.code_inactive, await<Screen.Devices>(model).notice)
            assertEquals(401, assertThrows(ServerError::class.java) { Connect.pair(origin, valid.code) }.status)
            linked.logout()
            model.issueCode()
            model.hideCode()
            model.devices()
            assertEquals(1, await<Screen.Devices>(model).rows.count { it.current })
            model.reload()
            assertEquals(item.id, await<Screen.Library>(model).page.items.single().id)
            assertEquals(401, assertThrows(ServerError::class.java) { other.me() }.status)
            model.devices()
            await<Screen.Devices>(model)
            checkPairingLifecycle(model)
            fixture("expire")
            val restored = LibraryModel(app, SessionStore(app, key))
            assertEquals("light", await<Screen.Home>(restored).member.theme)
            assertTrue(rotated.refresh != requireNotNull(store.restore()).refresh)
            fixture("offline")
            restored.verifySession()
            assertEquals(R.string.unavailable, await<Screen.Problem>(restored).message)
            assertNotNull(store.restore())
            restored.direct("https://media.invalid/example.webm")
            assertTrue(restored.screen.value is Screen.Problem)
            restored.reload()
            await<Screen.Home>(restored)
            restored.play(item)
            await<Screen.Playing>(restored)
            fixture("revoke")
            restored.verifySession()
            assertEquals(R.string.expired, await<Screen.Welcome>(restored).message)
            assertNull(store.restore())
            assertEquals(401, assertThrows(ServerError::class.java) { paired.stream(item.id) }.status)
            val login = Connect.login(origin, "viewer", env.getValue("NUVORA_FIXTURE_PASSWORD"), id)
            assertEquals("light", login.me().deviceTheme)
            assertEquals("oled", login.setTheme(null, device = true).theme)
            val brokenStore = Connect(login.session) { throw java.io.IOException() }
            fixture("expire")
            assertThrows(SessionStorageError::class.java) { brokenStore.me() }
            assertEquals(401, assertThrows(ServerError::class.java) { login.me() }.status)
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(original)
        }
    }
}
