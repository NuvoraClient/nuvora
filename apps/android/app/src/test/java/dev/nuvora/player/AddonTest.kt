package dev.nuvora.player

import android.content.Context
import javax.crypto.KeyGenerator
import java.net.InetAddress
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

internal fun sampleAddon(name: String = "Cinema", address: String = "https://addon.invalid/private/manifest.json") =
    Addon(address, JSONObject("""{
      "id":"test.$name", "version":"1.0.0", "name":"$name", "description":"Films and television",
      "types":["movie","series"],"idPrefixes":["tt"],
      "resources":["catalog","stream",{"name":"meta","types":["movie"]},"subtitles"],
      "catalogs":[{"id":"featured","type":"movie","name":"Featured films"}]
    }"""))

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddonTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val store get() = AddonStore(app) { key }

    @Test fun seriesRangesMatchThePremiereYearInXtream() {
        val source=sampleAddon()
        val film=JSONObject("""{"type":"series","id":"tt1234567","releaseInfo":"2015–2022","name":"Westward"}""")
            .item(source,"series",true).film(source)
        assertEquals(2015,film.year)
        val ep=Installment("tt1234567:3:1",3,1,"Home","","","",null)
        assertTrue("name:westward:2015:3:1" in film.matches(ep))
    }

    @Test fun globalSearchOnlyUsesMovieAndSeriesCatalogs() {
        for(type in listOf("movie","series","tv","other","channel")) {
            val catalog=AddonCatalog(JSONObject("""{"id":"test","type":"$type","extra":[{"name":"search"}]}"""))
            assertEquals(type in setOf("movie","series"),catalog.searchable)
        }
    }

    @Test fun liveReviewRequiresAChannelCatalogOrALinkedPlaylist() {
        val sample=sampleAddon()
        val raw=JSONObject(sample.raw.toString()).put("types",org.json.JSONArray().put("tv"))
            .put("behaviorHints",JSONObject().put("epgProvider",true)).put("catalogs",org.json.JSONArray())
        val handler=Addon(sample.address,raw)
        assertFalse(handler.liveEnabled)
        assertFalse("live" in handler.options() || "guide" in handler.options())
        val tv=Addon(sample.address,raw.put("catalogs",org.json.JSONArray("""[{"id":"tv","type":"tv","extra":[{"name":"date"}]}]""")))
        assertTrue(tv.liveEnabled)
        assertTrue("guide" in tv.options())
        assertTrue("home" in tv.options())
        assertFalse(tv.configured(setOf("live")).liveEnabled)
        assertFalse(tv.configured(setOf("catalog:tv:tv")).liveEnabled)
    }

    @Test fun metadataSelectionPersistsOnlyWithinTheCurrentProfile() {
        val prefs=SourcePreferences(app,"one")
        prefs.metadata="cinemeta"
        assertEquals("cinemeta",SourcePreferences(app,"one").metadata)
        assertEquals("auto",SourcePreferences(app,"two").metadata)
        prefs.metadata="managed:45"
        assertEquals("managed:45",SourcePreferences(app,"one").metadata)
    }

    @Test fun importChoicesAndPlaylistStayWithTheInstallation() {
        val addon=sampleAddon().configured(setOf("movie","catalog:movie:featured","search"),"https://tv.invalid/private")
        store.save("family",listOf(Installation(addon)))
        val saved=store.read("family").single().addon
        assertEquals(addon.hidden,saved.hidden)
        assertTrue(saved.catalogs.isEmpty())
        assertFalse(saved.supports("stream","movie","tt1234567"))
        assertTrue(saved.supports("stream","series","tt1234567:1:1"))
        assertTrue(saved.liveEnabled)
        assertFalse(saved.configured(setOf("playlist")).liveEnabled)
        assertEquals(saved.playlist,addon.playlist)
        assertEquals("https://addon.invalid/manifest.json",addonAddress("stremio://addon.invalid/manifest.json"))
    }

    @Test fun directPeerLinksNeverPlayButResolvedHttpStreamsCan() {
        val links=JSONObject("""{"streams":[{"infoHash":"unavailable"},
            {"url":"magnet:?xt=urn:btih:unavailable"},
            {"infoHash":"metadata","url":"https://cdn.invalid/resolved"}]}""").links(sampleAddon(), false)
        assertEquals(listOf("https://cdn.invalid/resolved"), links.filter { it.unsupported==null }.map { it.url })
        assertEquals("Torrent", links.first().unsupported)
    }

    @Test fun streamHintsAreValidatedPerResultAndKeepTheirOrder() {
        val links=JSONObject("""{"streams":[{"infoHash":"unavailable"},{"url":"https://cdn.invalid/video",
            "behaviorHints":{"proxyHeaders":{"request":{"referer":"https://example.org/"}}}},
            {"url":"https://cdn.invalid/reject","behaviorHints":{"proxyHeaders":{"request":{"Cookie":"bad"}}}}]}""")
            .links(sampleAddon(),false)
        assertEquals(listOf("Torrent",null,"Unsupported headers"),links.map { it.unsupported })
        assertEquals("https://example.org/",links[1].headers["Referer"])
    }

    @Test fun managedDeliveryAllowsHttpsCdnButRejectsPrivateNetworksAndDowngrades() {
        val source = "https://provider.invalid:9443/movie".toHttpUrl()
        assertTrue(source.permittedDelivery(source))
        assertTrue("https://cdn.invalid/part.ts".toHttpUrl().permittedDelivery(source))
        for (link in listOf("http://cdn.invalid/a", "https://token@cdn.invalid/a", "https://cdn.invalid:9443/a"))
            assertFalse(link.toHttpUrl().permittedDelivery(source))
        for (ip in listOf("10.0.0.1","127.0.0.1","169.254.169.254","100.64.0.1","::1","fc00::1","::ffff:192.168.1.1"))
            assertFalse(publicDeliveryAddress(InetAddress.getByName(ip)))
        assertTrue(publicDeliveryAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test fun selectedStreamOnlyFollowsBoundedPermittedHttpsRedirects() {
        val cdn = "https://cdn.invalid"
        val stream = AddonMedia("https://source.invalid")
        for (url in listOf("http://cdn.invalid/a", "https://token@cdn.invalid/a", "https://cdn.invalid/a#b")) {
            assertTrue(runCatching { stream.connect(url, 1) }.isFailure)
        }
        assertTrue(runCatching { stream.connect("$cdn/a", 0) }.isFailure)
        assertTrue(runCatching { stream.connect("$cdn/a", 5) }.isFailure)
        assertEquals(R.string.addon_media_redirect,stream.problem)
        assertTrue(runCatching { stream.accepted("$cdn/a","text/html; charset=UTF-8") }.isFailure)
        assertEquals(R.string.addon_media_page,stream.problem)
        val redirected = stream.connect("$cdn/a", 1)
        assertFalse(redirected.instanceFollowRedirects)
        assertNull(redirected.getRequestProperty("Authorization"))
        redirected.disconnect()
        stream.accepted("$cdn/a", "application/dash+xml; charset=utf-8")
        assertNull(stream.problem)
        assertEquals(Delivery.DASH, stream.manifest)
        stream.connect("$cdn/segment.ts", 0).disconnect()
        assertTrue(runCatching { ServerTransport("https://source.invalid", emptyMap()).connection("$cdn/a") }.isFailure)
    }

    @Test fun rejectsUnsafeAddressesAndAmbiguousManifests() {
        assertEquals("http://x/manifest.json", addonAddress("http://x/manifest.json"))
        for (link in listOf("ftp://x/manifest.json", "https://user@x/manifest.json", "https://x/path",
            "https://x/manifest.json?q=x", "https://x/a/../manifest.json", "https://x/%2e/manifest.json",
            "https://x:0/manifest.json", "https://x/manifest.json#")) {
            assertTrue(runCatching { addonAddress(link) }.isFailure)
        }
        for (text in listOf("""{"id":"first","id":"second"}""", "{}{}", """{"k":true,}""",
            "[".repeat(5000), "{\"v\":[" + "0,".repeat(60000) + "0]}")) {
            assertTrue(runCatching { addonJson(text) }.isFailure)
        }
        val addon = sampleAddon()
        for ((key, value) in listOf("id" to "test", "resources" to "meta", "version" to "bad",
            "name" to 123, "types" to JSONObject.NULL)) {
            val changed = JSONObject(addon.raw.toString()).put(key, value)
            assertTrue(runCatching { Addon(addon.address, changed) }.isFailure)
        }
        assertFalse(addon.supports("stream", "movie", "sample:2"))
        assertTrue(addon.supports("meta", "movie", "sample:2"))
        assertFalse(addon.supports("meta", "series", "tt1"))
        assertTrue(runCatching { addon.url("meta", "movie", "../secret") }.isFailure)
    }

    @Test fun encryptedOrderAndResumeBelongToOneLibrary() {
        val first = sampleAddon()
        val second = sampleAddon("Events", "https://second.invalid/manifest.json")
        store.save("local", listOf(Installation(second, false), Installation(first)))
        assertEquals(listOf("Events", "Cinema"), store.read("local").map { it.addon.name })
        assertFalse(store.read("local").first().enabled)
        val position = store.progressKey("local", first, "movie", "tt1")
        store.record(position, Position(13.45, 0))
        assertEquals(13450L, store.position(position))
        assertEquals(0L, store.position(store.progressKey("member", first, "movie", "tt1")))
        assertEquals(0L, store.position(store.progressKey("local", second, "movie", "tt1")))
        store.clearPositions("member")
        assertEquals(13450L, store.position(position))
        store.clearPositions("local")
        assertEquals(0L, store.position(position))
        val prefs = app.getSharedPreferences("addons", Context.MODE_PRIVATE)
        val encrypted = prefs.getString("local", null)!!
        assertFalse(encrypted.contains("private"))
        assertTrue(store.read("member").isEmpty())
        prefs.edit().putString("member", encrypted).commit()
        assertTrue(runCatching { store.read("member") }.isFailure)
    }

    @Test fun changesPersistAndAllInstallationsCanBeRemoved() {
        val first = sampleAddon()
        val second = sampleAddon("Events", "https://second.invalid/manifest.json")
        val third = sampleAddon("Festival", "https://third.invalid/manifest.json")
        var state = AddonBrowser(Member("User", "dark", false, false), "local",
            listOf(Installation(first), Installation(second), Installation(third)))
        val actions = AddonActions(store, { state }, { state = it }) { _, call ->
            state = runBlocking { call() }
        }
        actions.manage(third)
        actions.edit(AddonActions.Edit.UP)
        assertEquals(listOf(first, third, second), state.active)
        actions.edit(AddonActions.Edit.TOGGLE)
        assertEquals(listOf(first, second), state.active)
        assertFalse(store.read("local")[1].enabled)
        actions.edit(AddonActions.Edit.REMOVE)
        assertEquals(listOf(first.id, second.id), store.read("local").map { it.addon.id })
        actions.manage(first)
        actions.edit(AddonActions.Edit.REMOVE)
        assertEquals(listOf(second.id), store.read("local").map { it.addon.id })
    }
}
