package dev.nuvora.player

import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class ConnectTest {
    @Test fun privateConnectOriginsAreStrictAndRelayGrantsStayOnTheirServer() {
        for (host in listOf("10.2.3.4", "172.16.0.10", "172.31.0.1", "192.168.10.11")) {
            val url = "http://$host:3000"
            assertEquals(url, serverOrigin("$url/"))
            assertThrows(Exception::class.java) { mediaOrigin(url) }
            assertThrows(Exception::class.java) { Xtream(url, "user", "password") }
        }
        for (host in listOf("localhost", "127.0.0.1", "169.254.169.254", "172.15.0.1", "172.32.0.1",
            "192.169.1.1", "10.1", "010.0.0.1", "10.0.1.256", "10.0.0.1:", "10.0.0.1:0",
            "10.0.0.1:99999", "10.0.0.1/path", "example.com@10.0.0.1", "10.0.0.1.example.org",
            "10.0.0.1?query", "10.0.0.1#fragment", "10.0.0.1@8.8.8.8")) {
            assertThrows(Exception::class.java) { serverOrigin("http://$host") }
        }
        val origin = "http://192.168.1.7:3000"
        val token = "b".repeat(64)
        val url = "$origin/api/relay/$token/stream.m3u8"
        assertEquals(url, connectPlayback(origin,url))
        val art = "$origin/api/provider-art/$token"
        assertEquals(art, connectArtwork(origin,art))
        assertNull(connectArtwork("https://nuvora.example",art))
        assertThrows(UnsupportedStream::class.java) { playlistUrl(url) }
        assertThrows(UnsupportedStream::class.java) { connectPlayback("http://192.168.1.7:3001",url) }
        assertThrows(UnsupportedStream::class.java) { connectPlayback("https://example.org",url) }
        assertThrows(UnsupportedStream::class.java) { connectPlayback(origin,"$origin/api/login") }
        assertThrows(UnsupportedStream::class.java) { connectPlayback(origin,art) }
    }

    @Test fun publicOriginsRequireHttps() {
        assertEquals("https://tv.example:9443", serverOrigin(" https://tv.example:9443/ "))
        for (invalid in listOf("https://host/path", "http://host", "https://user:pw@host",
            "https://host#fragment", "https://host?abc", "file:///local", "https://host:99999")) {
            assertThrows(Exception::class.java) { serverOrigin(invalid) }
        }
        assertThrows(UnsupportedStream::class.java) { playbackUrl("http://insecure/movie") }
        assertThrows(IllegalArgumentException::class.java) { Session("https://host", "bad\nCookie: another") }
        assertThrows(IllegalArgumentException::class.java) { Connect.pair("https://host", "short") }
    }

    @Test fun playlistUploadChecksLimitsAndStopsBetweenChunks() {
        val output = java.io.ByteArrayOutputStream()
        val data = ByteArray(128 * 1024)
        assertEquals(413, assertThrows(ServerError::class.java) {
            copyPlaylist(data.inputStream(), output, limit = 1024) {}
        }.status)
        assertEquals(0, output.size())
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            copyPlaylist(data.inputStream(), output) {
                if (output.size() > 0) throw kotlinx.coroutines.CancellationException()
            }
        }
        assertEquals(64 * 1024, output.size())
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
        assertNull(restored.refresh)
        val pair = Session(session.origin, session.token, "b".repeat(64))
        val encrypted = Envelope.seal(key, pair)
        assertFalse(String(encrypted).contains(requireNotNull(pair.refresh)))
        assertEquals(pair.refresh, Envelope.open(key, encrypted).refresh)
        assertThrows(IllegalArgumentException::class.java) { Session(pair.origin, pair.token, "bad") }
        ciphertext[15] = ciphertext[15].inc()
        assertThrows(java.security.GeneralSecurityException::class.java) { Envelope.open(key, ciphertext) }
    }
}
