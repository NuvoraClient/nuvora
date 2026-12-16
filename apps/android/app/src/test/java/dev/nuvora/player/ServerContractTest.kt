package dev.nuvora.player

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

class ServerContractTest {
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
            val paired = Connect.pair(origin, code)
            assertEquals(401, assertThrows(ServerError::class.java) { Connect.pair(origin, code) }.status)
            assertEquals("viewer", paired.me().name)
            val first = paired.library(Filter())
            assertEquals(50, first.items.size)
            val second = paired.library(Filter(after = requireNotNull(first.next)))
            assertEquals(3, second.items.size)
            assertNull(second.next)
            val item = paired.library(Filter("vod", "Film 51")).items.single()
            assertTrue(item.canResume)
            paired.favorite(item.id, true)
            assertEquals(item.id, paired.library(Filter("favorites")).items.single().id)
            val initial = paired.stream(item.id)
            assertEquals("https://media.invalid/51.webm", initial.url)
            val saved = paired.save(item.id, initial.position.copy(seconds = 8.5))
            val other = Connect.login(origin, "viewer", env.getValue("NUVORA_FIXTURE_PASSWORD"))
            assertEquals(saved, other.stream(item.id).position)
            assertEquals(409, assertThrows(ServerError::class.java) {
                paired.save(item.id, initial.position)
            }.status)
            assertEquals("oled", paired.setTheme("oled").theme)
            assertEquals("oled", other.me().theme)
            other.logout()
            assertEquals(401, assertThrows(ServerError::class.java) { other.me() }.status)
            val revoke = URL("$origin/fixture/revoke").openConnection() as HttpsURLConnection
            try {
                assertEquals(204, revoke.responseCode)
            } finally {
                revoke.disconnect()
            }
            assertEquals(401, assertThrows(ServerError::class.java) { paired.stream(item.id) }.status)
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(original)
        }
    }
}
