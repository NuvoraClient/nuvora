package dev.nuvora.player

import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CancellationException
import java.util.zip.GZIPOutputStream
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

internal fun fixtureGuide(channel: String, now: Long, gzip: Boolean = true): ByteArray {
    val clock = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT+0530") }
    fun time(offset: Int) = clock.format(Date((now + offset) * 1000))
    val entries = """
        <tv>
        <channel id="$channel"><display-name>News</display-name></channel>
        <programme channel="$channel" start="${time(60)}" stop="${time(120)}"><title>Forecast</title></programme>
        <programme channel="other" start="${time(0)}" stop="${time(60)}"><title>Other</title></programme>
        <programme channel="$channel" start="${time(-60)}" stop="${time(60)}">
            <title>News &amp; sport</title><title>Other language</title><desc><![CDATA[Today's highlights]]></desc>
        </programme>
        </tv>
    """.trimIndent().toByteArray()
    if (!gzip) return entries
    return ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(entries) } }.toByteArray()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuideTest {
    private val now = System.currentTimeMillis() / 1000
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private fun library() = LocalLibrary(RuntimeEnvironment.getApplication()) { key }
    private val m3u = "#EXTINF:-1 tvg-id=\"one\",Station\nhttps://media.invalid/live/1"
    private val guide = fixtureGuide("one", now)

    @Test fun conventionalDeclarationAndUtcTimesWithoutSeconds() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE tv SYSTEM "xmltv.dtd">
            <tv><programme channel="one" start="202601010000" stop="202601010100 -0200">
              <title>New year</title></programme></tv>"""
        assertEquals(1, readGuide(xml.byteInputStream(), {}, {}) { _, show ->
            assertEquals(1767225600L, show.start)
            assertEquals(10800L, show.stop - show.start)
        })
    }

    @Test fun schemaTwoUpgradePreservesPlaylistsAndAllowsGuideImport() {
        library().use { db ->
            db.importPlaylist(m3u.byteInputStream(), {}, {})
            db.writableDatabase.execSQL("DROP TABLE programmes")
            db.writableDatabase.execSQL("DROP INDEX live_providers")
            db.writableDatabase.version = 2
        }
        library().use { db ->
            val list = db.playlists().single()
            assertEquals(1, list.entries)
            assertEquals(2, db.importGuide(list, guide.inputStream(), {}, {}).processed)
        }
    }

    @Test fun gzipGuidePersistsAndMatchesOnlyTheChosenPlaylist() {
        library().use { db ->
            db.publish(PlaylistTarget("First"), m3u.byteInputStream(), {}, {})
            val row = db.playlists().single()
            assertEquals(ImportSummary(2, 1), db.importGuide(row, guide.inputStream(), {}, {}))
            assertThrows(ServerError::class.java) { db.importGuide(row, guide.inputStream(), {}, {}) }
            db.publish(PlaylistTarget("Second"), m3u.byteInputStream(), {}, {})
            assertTrue(db.library(Filter(playlist = db.playlists().first().id)).items.single().guide.isEmpty())
        }
        library().use { db ->
            val shows = db.library(Filter()).items.single().guide
            assertEquals(listOf("News & sport", "Forecast"), shows.map { it.title })
            assertEquals("Today's highlights", shows.first().description)
            assertEquals(now - 60, shows.first().start)
            assertEquals(shows, db.home().recent.single().guide)
            db.changePlaylist(db.playlists().last(), "First", false)
            assertTrue(db.library(Filter()).items.single().guide.isEmpty())
            db.changePlaylist(db.playlists().last(), null, false)
            db.readableDatabase.rawQuery("SELECT count(*) FROM programmes", null).use {
                it.moveToFirst()
                assertEquals(0, it.getInt(0))
            }
        }
    }

    @Test fun streamingImportReadsTheFinalBatchAndRollsBackLateCancellation() {
        val size = if (System.getenv("NUVORA_LOCAL_BENCH") == "1") 100000 else 1000
        val date = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val bytes = ByteArrayOutputStream().apply {
            GZIPOutputStream(this).bufferedWriter().use { out ->
                out.append("<tv>")
                var start = date.format(Date((now - 60L * size + 30) * 1000))
                repeat(size) { i ->
                    val stop = date.format(Date((now - 60L * (size - i - 1) + if (i == size - 1) 600 else 30) * 1000))
                    out.append("""<programme channel="one" start="$start" stop="$stop"><title>Show $i</title></programme>""")
                    start = stop
                }
                out.append("</tv>")
            }
        }.toByteArray()
        library().use { db ->
            db.importPlaylist(m3u.byteInputStream(), {}, {})
            val row = db.playlists().single()
            assertThrows(CancellationException::class.java) {
                db.importGuide(row, bytes.inputStream(), { throw CancellationException() }, {})
            }
            assertTrue(db.library(Filter()).items.single().guide.isEmpty())
            val before = System.nanoTime()
            val result = db.importGuide(row, bytes.inputStream(), {}, {})
            println("XMLTV saved ${result.processed} programmes in ${(System.nanoTime() - before) / 1000000} ms")
            assertEquals(size, result.processed)
            assertEquals("Show ${size - 1}", db.library(Filter()).items.single().guide.single().title)
        }
    }

    @Test fun invalidTruncatedAndUnmatchedReplacementsPreserveTheGuide() {
        library().use { db ->
            db.importPlaylist(m3u.byteInputStream(), {}, {})
            val xml = String(fixtureGuide("one", now, false))
            db.importGuide(db.playlists().single(), xml.byteInputStream(), {}, {})
            val row = db.playlists().single()
            for (bad in listOf(xml.dropLast(5), xml.replace("one", "ONE"), xml.replace("stop=", "bad="),
                "<!DOCTYPE tv [<!ENTITY x 'test'>]>" + xml, xml.replaceFirst(Regex("[0-9]{14}"), "20260230000000"),
                "<tv/>", xml + xml)) {
                assertThrows(Exception::class.java) { db.importGuide(row, bad.byteInputStream(), {}, {}) }
            }
            assertThrows(Exception::class.java) { db.importGuide(row, guide.copyOf(guide.size - 6).inputStream(), {}, {}) }
            assertThrows(CancellationException::class.java) { db.importGuide(row, guide.inputStream(), {}) { throw CancellationException() } }
            assertThrows(PlaylistTooLarge::class.java) { readGuide(guide.inputStream(), {}, {}, 150) { _, _ -> } }
            assertEquals(row, db.playlists().single())
            assertEquals(2, db.home().recent.single().guide.size)
        }
    }
}
