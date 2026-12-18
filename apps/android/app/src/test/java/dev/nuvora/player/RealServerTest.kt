package dev.nuvora.player

import java.net.URI
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Opt in only with disposable libraries containing the generated test film.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealServerTest {
    @Test fun jellyfin() = verify(MediaSystem.JELLYFIN)
    @Test fun plex() = verify(MediaSystem.PLEX)
    @Test fun emby() = verify(MediaSystem.EMBY)

    @Test fun jellyfinHls() = verify(MediaSystem.JELLYFIN, true)
    @Test fun plexHls() = verify(MediaSystem.PLEX, true)
    @Test fun embyHls() = verify(MediaSystem.EMBY, true)

    private fun verify(system: MediaSystem, hls: Boolean = false) {
        val env = System.getenv()
        val address = env["NUVORA_TEST_${system.name}"]
        assumeTrue(address != null && env.containsKey("NUVORA_FIXTURE_CERT"))
        withFixtureCertificate {
            val api = authenticateServer(system, requireNotNull(address), "viewer",
                env.getValue("NUVORA_TEST_${system.name}_SECRET")).api
            val library = api.libraries().single { it.name == "Test" }
            fun movie() = api.page(library, 0).videos.single { it.name == "NuvoraTest" }
            val item = movie()
            println("REAL $system browsed ${item.duration} ms")
            if (!hls) {
                val direct = api.resolve(library, item.id, false)
                val conn = api.transport.connection(direct.url)
                try {
                    conn.setRequestProperty("Range","bytes=0-511")
                    check(conn.responseCode == 206)
                    check(conn.inputStream.use { String(it.readBytes(), Charsets.ISO_8859_1) }.contains("ftyp"))
                } finally { conn.disconnect() }
                println("REAL $system direct range")
                val offset = if (item.ms > 100000) 85000L else 115000L
                direct.report(ServerEvent.START, 0, item.duration)
                direct.report(ServerEvent.PROGRESS, offset, item.duration)
                direct.report(ServerEvent.STOP, offset, item.duration)
                Thread.sleep(1500)
                val saved = movie().ms
                println("REAL $system saved $saved expected $offset")
                check(kotlin.math.abs(saved - offset) < 1500)
                if (system != MediaSystem.PLEX) {
                    val prefix = if (system == MediaSystem.EMBY) "/emby" else ""
                    api.transport.request("$prefix/Sessions/Logout", org.json.JSONObject())
                    check(runCatching { api.checkAccess(library, item.id) }.exceptionOrNull() is MediaDenied)
                    println("REAL $system access revoked")
                }
                return@withFixtureCertificate
            }
            val transcode = api.resolve(library, item.id, true)
            try {
                var address = transcode.url
                repeat(3) {
                    val conn = api.transport.connection(address)
                    try {
                        check(conn.responseCode == 200) { "HLS ${conn.responseCode}" }
                        if (URI(address).path.endsWith(".m3u8")) {
                            val playlist = conn.inputStream.bufferedReader().use { it.readText() }
                            check(playlist.startsWith("#EXTM3U"))
                            address = URI(address).resolve(playlist.lineSequence().first { it.isNotBlank() && !it.startsWith("#") }).toString()
                        } else {
                            check(conn.inputStream.use { it.read(ByteArray(4096)) } > 0)
                            println("REAL $system received HLS segment")
                            return@withFixtureCertificate
                        }
                    } finally { conn.disconnect() }
                }
                error("No HLS media")
            } finally { runCatching { transcode.close() } }
        }
    }
}
