package dev.nuvora.player

import android.content.Context
import javax.crypto.KeyGenerator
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

    @Test fun selectedStreamOnlyFollowsBoundedPermittedHttpsRedirects() {
        val cdn = "https://cdn.invalid"
        val stream = AddonMedia("https://source.invalid", AddonPolicy(personal = false,
            rules = mapOf(cdn to "allowed", "https://blocked.invalid" to "blocked")))
        for (url in listOf("http://cdn.invalid/a", "https://token@cdn.invalid/a", "https://cdn.invalid/a#b",
                "https://unknown.invalid/a", "https://blocked.invalid/a")) {
            assertTrue(runCatching { stream.connect(url, 1) }.isFailure)
        }
        assertTrue(runCatching { stream.connect("$cdn/a", 0) }.isFailure)
        assertTrue(runCatching { stream.connect("$cdn/a", 5) }.isFailure)
        val redirected = stream.connect("$cdn/a", 1)
        assertFalse(redirected.instanceFollowRedirects)
        assertNull(redirected.getRequestProperty("Authorization"))
        redirected.disconnect()
        stream.accepted("$cdn/a", "application/dash+xml; charset=utf-8")
        assertEquals(Delivery.DASH, stream.manifest)
        stream.connect("$cdn/segment.ts", 0).disconnect()
        assertTrue(runCatching { ServerTransport("https://source.invalid", emptyMap()).connection("$cdn/a") }.isFailure)
    }

    @Test fun rejectsUnsafeAddressesAndAmbiguousManifests() {
        for (link in listOf("http://x/manifest.json", "https://user@x/manifest.json", "https://x/path",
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

    @Test fun changesPersistAndCannotOverrideManagedPriority() {
        val first = sampleAddon()
        val second = sampleAddon("Events", "https://second.invalid/manifest.json")
        val third = sampleAddon("Festival", "https://third.invalid/manifest.json")
        val policy = AddonPolicy(1, false, mapOf(first.origin to "required", second.origin to "allowed",
            third.origin to "allowed"))
        var state = AddonBrowser(Member("User", "dark", false, false), "local", policy,
            listOf(Installation(first, managed = true), Installation(second), Installation(third)))
        val actions = AddonActions(store, { state }, { state = it }) { _, call ->
            state = runBlocking { call(policy) }
        }
        actions.manage(first)
        actions.edit(AddonActions.Edit.REMOVE)
        assertEquals(3, state.rows.size)
        actions.manage(third)
        actions.edit(AddonActions.Edit.UP)
        assertEquals(listOf(first, third, second), state.active)
        actions.edit(AddonActions.Edit.TOGGLE)
        assertEquals(listOf(first, second), state.active)
        assertFalse(store.read("local")[1].enabled)
        actions.edit(AddonActions.Edit.REMOVE)
        assertEquals(listOf(first.id, second.id), store.read("local").map { it.addon.id })
        assertTrue(state.copy(policy = AddonPolicy(2, false)).active.isEmpty())
    }
}
