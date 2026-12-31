package dev.nuvora.player

import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class ConnectTest {
    @Test fun indexingRetryCancelsAndOtherServiceErrorsPropagate() {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val marker = java.util.concurrent.atomic.AtomicBoolean(true)
        server.createContext("/api/library") { request ->
            if (marker.get()) request.responseHeaders.set("X-Nuvora-Error", "SEARCH_INDEXING")
            request.sendResponseHeaders(503, -1)
            request.close()
        }
        server.start()
        try {
            val api = Connect(Session("http://127.0.0.1:${server.address.port}", "a".repeat(64)))
            fun search() = api.library(Filter(query = "Example"))
            assertThrows(SearchIndexing::class.java) { search() }
            var notices = 0
            runBlocking {
                assertNull(withTimeoutOrNull(250) { retryIndexing({ notices++ }) { search() } })
            }
            assertEquals(1, notices)
            marker.set(false)
            val error = assertThrows(ServerError::class.java) {
                runBlocking { retryIndexing({ fail() }) { search() } }
            }
            assertFalse(error is SearchIndexing)
        } finally { server.stop(0) }
    }

    @Test fun onlyCompatibilityConflictsLeaveConnectedMode() {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1",0),0)
        var unsupported = true
        server.createContext("/api/me") { request ->
            if (unsupported && request.requestHeaders.getFirst("X-Nuvora-Client") == clientHeader)
                request.responseHeaders.set("X-Nuvora-Error", "CLIENT_UNSUPPORTED")
            request.sendResponseHeaders(409, -1)
            request.close()
        }
        server.start()
        try {
            val origin = "http://127.0.0.1:${server.address.port}"
            val api = Connect(Session(origin, "a".repeat(64)))
            assertEquals(origin, assertThrows(UnsupportedClient::class.java) { api.me() }.origin)
            unsupported = false
            val conflict = assertThrows(ServerError::class.java) { api.me() }
            assertFalse(conflict is UnsupportedClient)
            assertEquals(409, conflict.status)
        } finally { server.stop(0) }
    }

    @Test fun explicitHttpSupportsHostsAndRelayGrantsStayOnTheirServer() {
        for (host in listOf("10.2.3.4", "172.16.0.10", "192.168.10.11", "server.local", "media.example", "[::1]")) {
            val url = "http://$host:8787"
            assertEquals(url, serverOrigin("$url/"))
            assertEquals(url, mediaOrigin(url))
            Xtream(url, "user", "password")
        }
        for (host in listOf("10.1", "010.0.0.1", "10.0.1.256", "10.0.0.1:", "10.0.0.1:0",
            "10.0.0.1:99999", "10.0.0.1/path", "example.com@10.0.0.1",
            "10.0.0.1?query", "10.0.0.1#fragment", "10.0.0.1@8.8.8.8")) {
            assertThrows(Exception::class.java) { serverOrigin("http://$host") }
        }
        val origin = "http://192.168.1.7:8787"
        val token = "b".repeat(64)
        val url = "$origin/api/relay/$token/stream.m3u8"
        assertEquals(url, connectPlayback(origin,url))
        val art = "$origin/api/provider-art/$token"
        assertEquals(art, connectArtwork(origin,art))
        assertNull(connectArtwork("https://nuvora.example",art))
        val video = "http://provider.example/title"
        assertThrows(UnsupportedStream::class.java) { connectPlayback(origin,video) }
        assertEquals(video, connectPlayback(origin,video,directHttp = true))
        assertThrows(UnsupportedStream::class.java) { connectPlayback("http://192.168.1.7:3001",url) }
        assertThrows(UnsupportedStream::class.java) { connectPlayback("https://example.org",url) }
        assertThrows(UnsupportedStream::class.java) { connectPlayback(origin,"$origin/api/login") }
        assertThrows(UnsupportedStream::class.java) { connectPlayback(origin,art) }
    }

    @Test fun manualHttpProviderReadsOnlyTheSelectedOrigin() {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/catalog") { request ->
            val bytes = "fixture".toByteArray()
            request.sendResponseHeaders(200, bytes.size.toLong())
            request.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val origin = "http://127.0.0.1:${server.address.port}"
            val transport = ServerTransport(origin, emptyMap())
            assertEquals("fixture",transport.request("/catalog"))
            assertThrows(MediaUnavailable::class.java) { transport.connection("http://elsewhere.invalid/catalog") }
            assertThrows(MediaUnavailable::class.java) {
                ServerTransport(origin.replace("http:", "https:"), emptyMap()).connection("$origin/catalog")
            }
        } finally { server.stop(0) }
    }

    @Test fun originsRequireHttpOrHttps() {
        assertEquals("https://tv.example:9443", serverOrigin(" https://tv.example:9443/ "))
        for (invalid in listOf("https://host/path", "ftp://host", "https://user:pw@host",
            "https://host#fragment", "https://host?abc", "file:///local", "https://host:99999")) {
            assertThrows(Exception::class.java) { serverOrigin(invalid) }
        }
        assertThrows(UnsupportedStream::class.java) { playbackUrl("file:///movie") }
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
