package dev.nuvora.player

import android.database.DatabaseUtils
import java.io.IOException
import java.util.concurrent.CancellationException
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeedRefreshTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private fun library() = LocalLibrary(app) { key }
    private val channel = "#EXTINF:-1 tvg-id=\"one\" group-title=\"News\",Station\nhttps://media.invalid/live/1"
    private val feed = channel + "\n#EXTINF:42,Movie\nhttps://media.invalid/movie/2"
    private fun LocalLibrary.load(data: String, parts: Int = 15, automatic: Boolean = false) =
        publish(PlaylistTarget("Test", playlists().singleOrNull(), parts=parts, automatic=automatic),
            data.byteInputStream(), {}, {})

    @Test fun identicalFeedsKeepRowsAndStateAcrossReopenButStillRotateTheHandle() {
        library().use { db ->
            db.load(feed)
            val row = db.playlists().single()
            db.favorite(2,true)
            db.save(2,Position(12.0,0))
            db.chooseGroup(row.id,row.revision,"live","n:News",false)
        }
        library().use { db ->
            val old = db.playlists().single()
            db.writableDatabase.execSQL("""CREATE TEMP TRIGGER guard BEFORE DELETE ON playlist_items
                BEGIN SELECT RAISE(ABORT,'rewrote unchanged items'); END""")
            assertEquals(ImportSummary(2,0),db.load(feed).result)
            val current = db.playlists().single()
            assertEquals(old.revision+1,current.revision)
            assertNotEquals(old.handle,current.handle)
            assertThrows(ServerError::class.java) {
                db.publish(PlaylistTarget("Test",old),feed.byteInputStream(),{}, {})
            }
            db.writableDatabase.execSQL("DROP TRIGGER guard")
            assertFalse(db.sections(current.id,"live","",0).items.single().enabled)
            assertEquals(1,db.load(feed,parts=2).result.processed)
            assertTrue(db.sections(current.id,"live","",0).items.isEmpty())
            db.load(feed.replace("Movie","Cinema"))
            val movie = db.library(Filter(query="Cinema")).items.single()
            assertEquals(2,movie.id)
            assertTrue(movie.favorite)
            assertEquals(12.0,movie.seconds,0.0)
            assertTrue(db.library(Filter(query="Movie")).items.isEmpty())
            db.changePlaylist(db.playlists().single(),null,false)
            assertEquals(0L,DatabaseUtils.longForQuery(db.readableDatabase,"SELECT count(*) FROM feed_snapshots",null))
        }
    }

    @Test fun failedReadCancellationAndSkippedAutomaticImportNeverPublish() {
        library().use { db ->
            val partial = feed+"\ninvalid"
            assertEquals(1,db.load(partial).result.skipped)
            val row = db.playlists().single()
            assertThrows(InvalidPlaylist::class.java) { db.load(partial,automatic=true) }
            val broken = object : java.io.ByteArrayInputStream(partial.toByteArray()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (available()==0) throw IOException()
                    return super.read(b,off,len)
                }
            }
            assertThrows(IOException::class.java) {
                db.publish(PlaylistTarget("Test",row),broken,{}, {})
            }
            assertThrows(CancellationException::class.java) {
                db.publish(PlaylistTarget("Test",row),partial.byteInputStream(),{}, {throw CancellationException()})
            }
            assertEquals(row,db.playlists().single())
            assertEquals(1,db.load(partial).result.skipped)
            assertFalse(app.cacheDir.listFiles().orEmpty().any { it.name.startsWith("refresh-") })
        }
    }

    @Test fun encryptedReplayRechecksChangesBeyondTheFirstBlock() {
        val padding = ("#" + "x".repeat(4094) + "\n").repeat(32)
        library().use { db ->
            db.load(padding + feed)
            assertEquals(2,db.load(padding + feed).result.processed)
            val latest = padding + feed.replace("Movie","New")
            assertEquals(2,db.load(latest).result.processed)
            assertEquals("New",db.library(Filter("vod")).items.single().title)
            assertThrows(InvalidPlaylist::class.java) { db.load(padding) }
            db.load(latest)
            assertEquals("New",db.library(Filter("vod")).items.single().title)
            assertFalse(app.cacheDir.listFiles().orEmpty().any { it.name.startsWith("refresh-") })
        }
    }

    @Test fun rollingGuideKeepsUnchangedRowsAndIndexesOnlyCurrentListings() {
        library().use { db ->
            db.load(channel)
            fun listing(id: String, title: String, icon: String = "") =
                """<programme channel="$id" start="20261215110000 +0000" stop="20261215120000 +0000">
                    <title>$title</title>$icon</programme>"""
            fun load(body: String, check: () -> Unit = {}) = db.importGuide(db.playlists().single(),
                "<tv>$body</tv>".byteInputStream(), {}, check, true)
            fun count(sql: String) = DatabaseUtils.longForQuery(db.readableDatabase,sql,null)
            val stable = (1..1000).joinToString("") { listing("station$it","Same") }
            val icon = """<icon src="https://icons.invalid/test"/>"""
            load(stable+listing("one","Original",icon)+listing("gone","Removed"))
            val old = count("SELECT rowid FROM programmes WHERE channel='station1'")
            val update = listing("one","Replacement")+stable+listing("station1","Duplicate",icon)+listing("new","Added",icon)
            var flush = false
            assertThrows(CancellationException::class.java) {
                db.importGuide(db.playlists().single(),"<tv>$update</tv>".byteInputStream(),
                    { flush=true }, { if (flush) throw CancellationException() }, true)
            }
            assertEquals(1L,count("SELECT count(*) FROM programme_search WHERE title MATCH 'Original'"))
            assertEquals(ImportSummary(1002,1),load(update))
            assertEquals(old,count("SELECT rowid FROM programmes WHERE channel='station1'"))
            assertEquals(1L,count("SELECT count(*) FROM programme_artwork WHERE channel='new'"))
            assertEquals(1L,count("SELECT count(*) FROM programme_artwork"))
            assertEquals(2L,count("SELECT count(*) FROM programme_search WHERE title MATCH 'Added OR Replacement'"))
            assertEquals(1000L,count("SELECT count(*) FROM programme_search WHERE title MATCH 'Same'"))
            assertEquals(1002L,count("SELECT count(*) FROM programme_search"))
            db.writableDatabase.execSQL("""CREATE TEMP TRIGGER guard BEFORE DELETE ON programmes
                BEGIN SELECT RAISE(ABORT,'rewrote unchanged guide'); END""")
            assertEquals(ImportSummary(1002,1),load(update))
        }
    }

    @Test fun identicalGuideRechecksChannelChangesAndManualMappings() {
        library().use { db ->
            db.load(channel)
            val xml = fixtureGuide("one",1700000000)
            fun guide(keep: Boolean = false) =
                db.importGuide(db.playlists().single(),xml.inputStream(),{}, {},keep).processed
            assertEquals(2,guide())
            val row = db.playlists().single()
            db.saveGuideSettings(row.id,1,row.revision,"other",0)
            assertEquals(3,guide())
            db.load(channel.replace("one","two"))
            assertEquals(1,guide())
            assertEquals(3,guide(true))
            assertEquals(1,guide())
        }
    }
}
