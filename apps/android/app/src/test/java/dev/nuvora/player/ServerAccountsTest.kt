package dev.nuvora.player

import android.content.Context
import javax.crypto.KeyGenerator
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerAccountsTest {
    @Test fun credentialsAreEncryptedAndBoundToOneLibrary() {
        val context = RuntimeEnvironment.getApplication()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val accounts = ServerAccounts(context) { key }
        val link = ServerAccount(MediaSystem.EMBY, "https://Films.invalid:443/", "Viewer", "id", "private-token")
        accounts.save("local", listOf(link))
        val saved = ServerAccounts(context) { key }.read("local").single()
        assertEquals(link.token, saved.token)
        assertEquals("https://films.invalid", saved.origin)
        assertTrue(accounts.read("other").isEmpty())
        val prefs = context.getSharedPreferences("media-servers", Context.MODE_PRIVATE)
        val data = requireNotNull(prefs.getString("local", null))
        assertFalse(data.contains(link.token))
        prefs.edit().putString("other", data).apply()
        assertTrue(runCatching { accounts.read("other") }.isFailure)
        accounts.save("local", emptyList())
        assertTrue(accounts.read("local").isEmpty())
    }

    @Test fun discoveryNeverAutoConnectsToCleartextOrRelay() {
        val suggestion = nearbyServer("""{"Address":"http://192.0.2.1:8096","Name":"Box"}""")
        assertEquals("https://192.0.2.1:8920", suggestion.address)
        val choices = plexServers(JSONArray("""[
          {"provides":"client","accessToken":"other"},
          {"provides":"server","name":"TV","accessToken":"personal","connections":[
          {"uri":"http://clear.invalid"},{"uri":"https://relay.invalid","relay":true},
          {"uri":"https://user@unsafe.invalid"},{"uri":"https://secure.invalid:32400"}]}]"""), "device")
        assertEquals("https://secure.invalid:32400", choices.single().origin)
        assertEquals("personal", choices.single().token)
    }

    @Test fun rejectsCrossOriginMediaAndCredentialInjection() {
        val server = ServerTransport("https://host.invalid", mapOf("Authorization" to "test"))
        for (uri in listOf("https://host.invalid.evil/track","https://host.invalid:9443/key",
            "http://host.invalid/video","file:///local","https://host.invalid@elsewhere.invalid/index.m3u8")) {
            assertThrows(MediaUnavailable::class.java) { server.connection(uri) }
        }
        assertThrows(IllegalArgumentException::class.java) { mediaId("../users") }
        assertThrows(IllegalArgumentException::class.java) {
            ServerAccount(MediaSystem.PLEX, "https://host.invalid", "Test", "id", "test\r\nnew: header")
        }
    }
}
