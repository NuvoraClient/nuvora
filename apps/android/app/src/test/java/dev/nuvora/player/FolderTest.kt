package dev.nuvora.player

import android.net.Uri
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FolderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val dav = networkFolder(FolderKind.DAV, "https://example.org/films", "viewer", "private")
    private val file = FolderItem("series/clip.mp4", "clip.mp4", false, 8192)
    @Test fun webDavReadsNestedEscapedNamesAndSeeks() {
        val cert = System.getenv("NUVORA_DAV_FIXTURE_CERT")
        org.junit.Assume.assumeTrue(!cert.isNullOrEmpty())
        val trust = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType())
        trust.load(null, null)
        java.io.File(cert!!).inputStream().use {
            trust.setCertificateEntry("fixture", java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(it))
        }
        val managers = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm())
        managers.init(trust)
        val tls = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }
        val http = okhttp3.OkHttpClient.Builder().followRedirects(false)
            .sslSocketFactory(tls.socketFactory, managers.trustManagers.single() as javax.net.ssl.X509TrustManager).build()
        fun dav(password: String) = DavFolder(networkFolder(FolderKind.DAV, "https://127.0.0.1:19443/",
            "viewer", password), http)
        assertTrue(runCatching { dav("wrong").list("") {} }.exceptionOrNull() is SecurityException)
        dav("fixture9").use { reader ->
            val folders = buildList { reader.list("") { add(it) } }
            val folder = folders.single { it.name == "Season 1" }
            assertTrue(folder.directory)
            val files = buildList { reader.list(folder.path) { add(it) } }
            val clip = files.single { it.name == "Été & snow.mp4" }
            assertTrue(clip.size > 200)
            reader.open(clip, clip.size - 192).use { assertEquals(192, it.readBytes().size) }
        }
    }


    @Test fun sambaReadsSignedShareAndSeeks() {
        val port = System.getenv("NUVORA_SAMBA_FIXTURE")
        org.junit.Assume.assumeTrue(!port.isNullOrEmpty())
        fun reader(password: String) = SmbFolder(networkFolder(FolderKind.SMB,
            "smb://127.0.0.1:$port/Films", "viewer", password))
        assertTrue(runCatching { reader("wrong").close() }.isFailure)
        reader("fixture9").use { smb ->
            val folders = mutableListOf<FolderItem>()
            smb.list("") { folders.add(it) }
            assertTrue(folders.single { it.name == "series" }.directory)
            val entries = buildList { smb.list("series") { add(it) } }
            val clip = entries.single { it.name == file.name }
            assertTrue(clip.size >= 8192)
            smb.open(clip, clip.size - 192).use { assertEquals(192, it.readBytes().size) }
        }
    }

    @Test fun rejectsTraversalExternalMembersAndPartialListings() {
        val reader = DavFolder(dav)
        fun parse(href: String, status: Int = 200): List<FolderItem> {
            fun row(link: String, type: String, code: Int) = """<response><href>$link</href><propstat>
                <prop><resourcetype>$type</resourcetype><getcontentlength>8192</getcontentlength></prop>
                <status>HTTP/1.1 $code Result</status></propstat></response>"""
            val xml = """<multistatus xmlns="DAV:">${row("/films/", "<collection/>", 200)}
                ${row(href, "", status)}</multistatus>"""
            return buildList { reader.parse(dav.address, "", xml) { add(it) } }
        }
        assertEquals("a + b.mp4", parse("https://example.org/films/a%20+%20b.mp4").single().name)
        for (href in listOf("/films/%2e%2e/x", "/films/%2F", "//other/films/x", "/other/x", "/films/x?key",
            "https://other.invalid/films/x", "https://viewer@example.org/films/x", "/films/%5c"))
            assertTrue(href, runCatching { parse(href) }.isFailure)
        assertTrue(runCatching { parse("/films/x", 403) }.isFailure)
        for (url in listOf("smb://user@host/share", "smb://host/share/..", "smb://host", "http://host/share"))
            assertTrue(runCatching { networkFolder(FolderKind.SMB, url, "user", "private") }.isFailure)
    }

    @Test fun failedOrCancelledRescanRetainsNestedPageProgressAndScope() {
        var count = 34
        var issue: Exception? = null
        val reader = object : FolderReader {
            override fun list(parent: String, emit: (FolderItem) -> Unit) {
                if (parent == "") {
                    emit(FolderItem("series", "Series", true))
                    emit(FolderItem("note", "note.txt", false))
                } else {
                    repeat(count) { emit(FolderItem("series/$it", "$it.mp4", false, 234)) }
                    issue?.let { throw it }
                    emit(file)
                    emit(file)
                }
            }
            override fun open(file: FolderItem, offset: Long) = error("unused")
        }
        fun scan(store: FolderStore, scope: String = "local") = store.scan(scope, dav, "Library", reader, {}, {})
        val original = FolderStore(app) { key }.use { store ->
            val folder = scan(store)
            assertEquals(35, folder.count)
            assertTrue(store.page("local", folder, "", 0).items.single().directory)
            assertTrue(store.page("local", folder, "series", 0).more)
            store.positions.record(file.key("local", folder), Position(4.567, 0))
            folder
        }
        FolderStore(app) { key }.use { store ->
            assertEquals("private", store.access("local", original).password)
            assertTrue(store.roots("account").isEmpty())
            assertTrue(runCatching { store.access("account", original) }.isFailure)
            count = 1
            for (failure in listOf(SecurityException(), IOException(), CancellationException())) {
                issue = failure
                assertTrue(runCatching { scan(store) }.exceptionOrNull() === failure)
                assertEquals(original, store.roots("local").single())
                assertEquals(file, store.page("local", original, "series", 30).items.last())
            }
            issue = null
            val folder = scan(store)
            assertEquals(2, folder.count)
            assertEquals(folder, store.roots("local").single())
            assertEquals(4567L, store.positions.position(file.key("local", folder)))
            assertEquals(0L, store.positions.position(file.copy(size = 2).key("local", folder)))
            val other = scan(store, "account")
            store.remove("local", folder)
            assertTrue(store.references(dav))
            assertEquals(0L, store.positions.position(file.key("local", folder)))
            store.remove("account", other)
            assertFalse(store.references(dav))
        }
    }

    @Test fun playerClosesOnDisconnectAndReopensAtRequestedOffset() {
        var available = false
        var closed = 0
        val source = FolderPlayback(true, file) {
            object : FolderReader {
                override fun list(parent: String, emit: (FolderItem) -> Unit) = Unit
                override fun open(file: FolderItem, offset: Long): ByteArrayInputStream {
                    if (!available) throw SecurityException()
                    assertEquals(8190L, offset)
                    return ByteArrayInputStream(byteArrayOf(1, 2))
                }
                override fun close() { closed++ }
            }
        }
        val data = FolderDataSource(source)
        val spec = DataSpec.Builder().setUri(Uri.parse(source.uri)).setPosition(8190).build()
        assertTrue(runCatching { data.open(spec) }.exceptionOrNull() is IOException)
        available = true
        assertEquals(2L, data.open(spec))
        assertEquals(2, data.read(ByteArray(20), 0, 20))
        assertEquals(-1, data.read(ByteArray(20), 0, 20))
        data.close()
        assertEquals(2, closed)
    }
}
