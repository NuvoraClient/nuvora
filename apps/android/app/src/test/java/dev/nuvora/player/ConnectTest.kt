package dev.nuvora.player

import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class ConnectTest {
    @Test fun onlyHttpsOriginsCanReceiveCredentials() {
        assertEquals("https://tv.example:9443", serverOrigin(" https://tv.example:9443/ "))
        for (invalid in listOf("https://host/path", "http://host", "https://user:pw@host",
            "https://host#fragment", "https://host?abc", "file:///local", "https://host:99999")) {
            assertThrows(Exception::class.java) { serverOrigin(invalid) }
        }
        assertThrows(UnsupportedStream::class.java) { playbackUrl("http://insecure/movie") }
        assertThrows(IllegalArgumentException::class.java) { Session("https://host", "bad\nCookie: another") }
        assertThrows(IllegalArgumentException::class.java) { Connect.pair("https://host", "short") }
    }

    @Test fun encryptedEnvelopeBindsOriginAndTokenAndRejectsTampering() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val session = Session("https://tv.example", "a".repeat(64))
        val ciphertext = Envelope.seal(key, session)
        assertFalse(ciphertext.contentEquals(Envelope.seal(key, session)))
        assertFalse(String(ciphertext).contains(session.token))
        val restored = Envelope.open(key, ciphertext)
        assertEquals(session.origin, restored.origin)
        assertEquals(session.token, restored.token)
        ciphertext[15] = ciphertext[15].inc()
        assertThrows(java.security.GeneralSecurityException::class.java) { Envelope.open(key, ciphertext) }
    }
}
