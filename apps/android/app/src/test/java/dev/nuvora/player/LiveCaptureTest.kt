package dev.nuvora.player

import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveCaptureTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val url = "https://media.invalid/channel?token=private"
    private val dir get() = File(app.filesDir, "capture")
    private val packet = ByteArray(188).apply { this[0] = 0x47 }
    private fun box(type: String) = ByteBuffer.allocate(9).putInt(9).put(type.toByteArray()).put(0).array()
    private val init = box("ftyp") + box("moov")
    private val fragment = box("moof") + box("mdat")
    private val dash = """<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT6S" minBufferTime="PT2S">
        <Period><AdaptationSet mimeType="video/mp4" codecs="avc1.42001e">
        <SegmentTemplate timescale="1" duration="2" initialization="a.mp4" media="v${'$'}Number${'$'}.m4s"/>
        <Representation id="1" bandwidth="999" width="640" height="360"/>
        </AdaptationSet><AdaptationSet mimeType="audio/mp4" codecs="mp4a.40.2" lang="en">
        <SegmentTemplate timescale="1" initialization="b.mp4" media="a${'$'}Time${'$'}.m4s">
        <SegmentTimeline><S t="0" d="3" r="1"/></SegmentTimeline></SegmentTemplate>
        <Representation id="2" bandwidth="100"/>
        </AdaptationSet></Period></MPD>"""
    private fun record(files: CaptureFiles, serve: (String) -> ByteArray) {
        runBlocking {
            LiveCapture(files) { address, read -> read(serve(address.substringAfterLast('/')).inputStream()) }
                .run(url, {}) { if (files.index.exists()) assertFalse(files.index.readText().contains("https")) }
            files.finish()
        }
    }

    @Test fun splitDashUsesSeparateTimelinesAndRecoversCompleteTracksWithoutProviderUrls() {
        val requests = mutableListOf<String>()
        fun serve(path: String): ByteArray {
            requests.add(path)
            return when {
                path.endsWith("private") -> dash.toByteArray()
                path.endsWith(".mp4") -> init
                else -> fragment
            }
        }
        record(CaptureFiles(dir, MIB, false), ::serve)
        assertEquals(listOf("v1.m4s", "a0.m4s", "v2.m4s", "a3.m4s", "v3.m4s"), requests.takeLast(5))
        val restored = CaptureFiles(dir, MIB, false)
        restored.recover()
        assertTrue(restored.index.readText().contains("LANGUAGE=\"en\""))
        assertEquals(6000000L, restored.nextSource)
        assertEquals(6000000L, restored.next(1))
        assertTrue(File(dir, "track1.m3u8").readText().contains("#EXT-X-MAP:URI=\"t1-init.mp4\""))
        requests.clear()
        record(restored, ::serve)
        assertEquals(listOf("channel?token=private"), requests)
        dir.listFiles()!!.forEach { assertFalse(it.readText().contains("private")) }
    }

    @Test fun rawTransportUsesClockAndPreservesCutsAcrossReconnects() {
        fun sample(second: Int) = packet.clone().apply {
            this[3] = 0x30
            this[4] = 7
            this[5] = 0x50
            val clock = second * 90000
            this[6] = (clock shr 25).toByte()
            this[7] = (clock shr 17).toByte()
            this[8] = (clock shr 9).toByte()
            this[9] = (clock shr 1).toByte()
            this[10] = (clock shl 7).toByte()
        }
        val bytes = sample(0) + sample(1) + sample(2) + sample(3)
        val files = CaptureFiles(dir, MIB, false)
        record(files) { bytes }
        assertEquals(2, files.count)
        assertTrue(files.index.readText().contains("#EXTINF:2.0,"))
        val restored = CaptureFiles(dir, MIB, false)
        restored.recover()
        record(restored) { bytes }
        assertTrue(files.index.readText().contains("#EXT-X-DISCONTINUITY\n#EXTINF:2.0,\n2.ts"))
    }

    @Test fun qualityChoosesOneVariantWithItsAudioAndSubtitlesAndSharesOneRollingBudget() {
        val master = """#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="group",NAME="English",LANGUAGE="en",URI="sound.m3u8"
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="captions",NAME="French",LANGUAGE="fr",URI="text.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080
high.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,AUDIO="group",SUBTITLES="captions"
low.m3u8"""
        val files = CaptureFiles(dir, 800, true)
        files.quality = "720p"
        record(files) { path ->
            when (path) {
                "channel?token=private" -> master
                "sound.m3u8", "low.m3u8" -> "#EXTM3U\n#EXTINF:2,\na.ts\n#EXTINF:2,\nb.ts\n#EXT-X-ENDLIST"
                "text.m3u8" -> "#EXTM3U\n#EXTINF:4,\nc.vtt\n#EXT-X-ENDLIST"
                "c.vtt" -> "WEBVTT\n\n"
                "a.ts", "b.ts" -> return@record packet
                else -> error(path)
            }.toByteArray()
        }
        assertTrue(files.index.readText().contains("SUBTITLES=\"SUBTITLES\""))
        assertTrue(files.index.readText().contains("LANGUAGE=\"fr\""))
        assertTrue(File(dir, "t2-0.vtt").exists())
        val store = Recordings(app)
        store.configure("local", 64, 512, "720p")
        assertEquals("720p", Recordings(app).quality("local"))
        assertEquals("Best", store.quality("other"))
    }

    @Test fun protectedOversizedAndForeignDashNeverRequestMedia() {
        for (invalid in listOf(
            dash.replace("<Period>", "<Period><ContentProtection/>"),
            dash.replace("a.mp4", "https://other.invalid/a.mp4"),
            dash.replace("r=\"1\"", "r=\"2147483647\""),
            dash.replace("r=\"1\"", "r=\"-1\""),
            "<!DOCTYPE MPD>$dash"
        )) {
            val error = assertThrows(CaptureFailure::class.java) {
                record(CaptureFiles(dir, MIB, false)) { path ->
                    assertEquals("channel?token=private", path)
                    invalid.toByteArray()
                }
            }
            assertEquals(RecordingStatus.UNSUPPORTED, error.reason)
        }
    }

    @Test fun fragmentedHlsPublishesOnlyValidatedMediaAndHonorsQuotaIncludingInit() {
        val playlist = "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:2,\npart.m4s\n#EXT-X-ENDLIST"
        for (full in listOf(true, false)) {
            val files = CaptureFiles(dir, if (full) 30 else MIB, true)
            val error = assertThrows(CaptureFailure::class.java) {
                record(files) { path ->
                    when (path) {
                        "init.mp4" -> init
                        "part.m4s" -> if (full) fragment else box("moof")
                        else -> playlist.toByteArray()
                    }
                }
            }
            assertEquals(if (full) RecordingStatus.FULL else RecordingStatus.UNSUPPORTED, error.reason)
            assertFalse(files.index.exists())
            assertFalse(File(dir, "pending").exists())
        }
    }

    @Test fun rollingDashKeepsNewTimesWhenTheWindowSlidesWithoutRenumbering() {
        val template = dash.substringBefore("</AdaptationSet>") + "</AdaptationSet></Period></MPD>"
        fun live(time: Int) = template.replace("type=\"static\"", "type=\"dynamic\" availabilityStartTime=\"2026-01-01T00:00:00Z\"")
            .replace("mediaPresentationDuration=\"PT6S\"", "")
            .replace("duration=\"2\"", "")
            .replace("<Period>", "<Period start=\"PT0S\">")
            .replace("Number", "Time")
            .replace(".m4s\"/>", ".m4s\"><SegmentTimeline><S t=\"$time\" d=\"2\" r=\"2\"/></SegmentTimeline></SegmentTemplate>")
        assertEquals(3, dashTracks(java.net.URI(url), live(0), "Best").single().parts.size)
        val files = CaptureFiles(dir, MIB, true)
        val requested = mutableListOf<String>()
        var refresh = 0
        val stop = assertThrows(CaptureFailure::class.java) {
            runBlocking {
                LiveCapture(files) { address, read ->
                    val path = address.substringAfterLast('/')
                    val data = when (path) {
                        "channel?token=private" -> {
                            if (++refresh > 2) failCapture(RecordingStatus.STOPPED)
                            live((refresh - 1) * 2).toByteArray()
                        }
                        "a.mp4" -> init
                        else -> { requested.add(path); fragment }
                    }
                    read(data.inputStream())
                }.run(url, { if (files.count == 4) failCapture(RecordingStatus.STOPPED) })
            }
        }
        assertEquals(RecordingStatus.STOPPED, stop.reason)
        assertEquals(listOf("v0.m4s", "v2.m4s", "v4.m4s", "v6.m4s"), requested)
        assertTrue(files.index.readText().contains("3.m4s"))
    }
}
