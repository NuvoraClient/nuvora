package dev.nuvora.player

import android.content.Context
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DebridTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val store get() = DebridStore(app) { key }
    private val first = CloudProfile(DebridService.ALL, positionDigest(DebridService.ALL.name,"one"), "Free", null)
    private val second = first.copy(binding = "two")
    private val file = CloudItem("7", "Film")

    @Test fun oldProfilesLoseNamesAndIdsWhileKeepingTheirPlaybackBinding() {
        val prefs=app.getSharedPreferences("debrid", Context.MODE_PRIVATE)
        val old="""[{"service":"ALL","id":"one","name":"Private viewer","enabled":true,
            "plan":"Free","expires":0,"access":"key"}]"""
        val scope="other".toByteArray()
        val sealed=Envelope.encrypt(key,old.toByteArray(),scope)
        prefs.edit().putString("other",android.util.Base64.encodeToString(sealed,2)).commit()
        store.migrateProfiles()
        val data=android.util.Base64.decode(prefs.getString("other",null),2)
        val record=org.json.JSONArray(String(Envelope.decrypt(key,data,scope))).getJSONObject(0)
        assertFalse(record.has("id") || record.has("name"))
        assertEquals(first,store.profiles("other").single())
        assertEquals(first.service.label,first.label)
    }

    @Test fun allDebridPublicDemo() {
        org.junit.Assume.assumeTrue(System.getenv("NUVORA_ALLDEBRID_DEMO") == "1")
        kotlinx.coroutines.runBlocking {
            // Public static example from the AllDebrid API documentation. Never open demo media.
            val api = DebridApi(DebridService.ALL, CloudToken("staticDemoApikeyPrem"), DebridTransport())
            assertEquals("Premium", api.profile().plan)
            val folder = api.page(null, 0).items.first()
            assertTrue(folder.folder)
            assertTrue(api.page(folder.id, 0).items.any { !it.folder })
        }
    }

    @Test fun credentialsAndProgressAreBoundToOneAccountAndLibrary() {
        store.link("local", first, CloudToken("personal-private-key"))
        val prefs = app.getSharedPreferences("debrid", Context.MODE_PRIVATE)
        val data = prefs.getString("local", null)!!
        assertFalse(data.contains("personal-private-key") || data.contains("Viewer"))
        assertTrue(store.profiles("member").isEmpty())
        prefs.edit().putString("member", data).commit()
        assertTrue(runCatching { store.profiles("member") }.isFailure)
        val position = first.positionKey("local", file)
        store.positions.record(position, Position(5.5, 0))
        assertEquals(5500L, store.positions.position(position))
        assertEquals(0L, store.positions.position(second.positionKey("local", file)))
        assertEquals(0L, store.positions.position(first.positionKey("member", file)))
        assertEquals(0L, store.positions.position(first.copy(service = DebridService.REAL,binding = positionDigest(DebridService.REAL.name,"one")).positionKey("local", file)))
        assertEquals(0L, store.positions.position(first.positionKey("local", file.copy(parent = "folder"))))
    }

    @Test fun reLinkPreservesOrderAndDisabledStateAndRemovalClearsOnlyThatAccount() {
        for (profile in listOf(first, second)) {
            store.link("local", profile, CloudToken("sample"))
            store.positions.record(profile.positionKey("local", file), Position(2.0, 0))
        }
        fun rows() = store.profiles("local")
        store.edit("local", rows(), second, CloudEdit.UP)
        store.edit("local", rows(), second, CloudEdit.TOGGLE)
        store.link("local", second, CloudToken("replacement"))
        assertEquals(listOf(second.copy(enabled = false), first), rows())
        store.edit("local", rows(), rows().first(), CloudEdit.REMOVE)
        assertEquals(listOf(first), rows())
        assertEquals(0L, store.positions.position(second.positionKey("local", file)))
        assertEquals(2000L, store.positions.position(first.positionKey("local", file)))
    }
}
