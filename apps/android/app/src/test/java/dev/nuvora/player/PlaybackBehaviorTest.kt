package dev.nuvora.player

import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.util.concurrent.TimeUnit
import java.util.concurrent.FutureTask
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class PlaybackBehaviorTest {
    @Test fun lookupUsesOnlyPublicIdentifiersAndRejectsMismatchedOrUnsafeSegments() {
        val film=Film("tt1234567","Never sent",true)
        val ep=Installment("tt1234567:1:2",1,2,"Episode","","","",null)
        val duration=1800000L
        assertEquals("imdb_id=tt1234567&season=1&episode=2&duration_ms=1800000",
            IntroDb.query(film,ep,duration))
        assertNull(IntroDb.query(film,null,duration))
        assertNull(IntroDb.query(film.copy(id="private"),ep,duration))
        val data=JSONObject("""{"type":"tv","season":1,"episode":2,
            "recap":[{"start_ms":null,"end_ms":60000}],
            "intro":[{"start_ms":70000,"end_ms":150000},{"start_ms":180000,"end_ms":null}],
            "preview":[{"start_ms":1680000,"end_ms":1710000}],
            "credits":[{"start_ms":1710000,"end_ms":null},{"start_ms":0,"end_ms":1800001}]}""")
        val times=IntroDb.parse(data,ep,duration)
        assertEquals(listOf(Segment.RECAP,Segment.INTRO,Segment.PREVIEW,Segment.CREDITS),times.map { it.segment })
        assertEquals(duration,times.last().end)
        assertTrue(IntroDb.parse(data,ep.copy(number=1),duration).isEmpty())
        assertTrue(IntroDb.parse(data,null,duration).isEmpty())
        assertEquals(ep.copy(number=3,id="3"),CatalogPlay(film.copy(episodes=listOf(ep,ep.copy(number=3,id="3"))),ep).next("2026-01-01"))
    }

    @Test fun playbackSegmentsDefaultToButtonsAndCanBeConfiguredIndividually() {
        val prefs=TrackPreferences(org.robolectric.RuntimeEnvironment.getApplication())
        val changes=mapOf(Segment.RECAP to SkipMode.OFF,Segment.INTRO to SkipMode.AUTO)
        prefs.save("one",TrackDefaults(skips=changes))
        assertEquals(changes,prefs.read("one").skips)
        assertTrue(prefs.read("two").skips.isEmpty())
        prefs.save("one",TrackDefaults())
        assertTrue(prefs.read("one").skips.isEmpty())
    }

    @Test fun completionRespectsDurationAndPostCreditsScenes() {
        assertEquals(Long.MAX_VALUE,completionAt(-1,true,emptyList()))
        assertEquals(570000L,completionAt(600000,true,emptyList()))
        assertEquals(3480000L,completionAt(3600000,true,emptyList()))
        assertEquals(6900000L,completionAt(7200000,false,emptyList()))
        val credits=Skip(R.string.skip_credits,3200000,3600000)
        assertEquals(3200000L,completionAt(3600000,true,listOf(credits)))
        assertEquals(3550000L,completionAt(3600000,true,listOf(credits.copy(end=3550000))))
    }

    @Test fun pausedRangePicksUpAtFirstUnreadByteOnlyWhenAuthorized() {
        val gate=BufferedPause()
        val opens=mutableListOf<Long>()
        val bytes=ByteArrayDataSource(ByteArray(16){it.toByte()})
        val reader=gate.wrap {
            object:DataSource by bytes {
                override fun getResponseHeaders()=mapOf("Accept-Ranges" to listOf("bytes"))
                override fun open(dataSpec:DataSpec):Long {
                    opens.add(dataSpec.position)
                    return bytes.open(dataSpec)
                }
            }
        }.createDataSource()
        reader.open(DataSpec(android.net.Uri.parse("memory://fixture")))
        val result=ByteArray(8)
        assertEquals(4,reader.read(result,0,4))
        gate.pause()
        assertTrue(gate.drain())
        val pending=FutureTask { reader.read(result,4,4) }
        Thread(pending).start()
        try {
            assertThrows(java.util.concurrent.TimeoutException::class.java) { pending.get(100,TimeUnit.MILLISECONDS) }
            assertEquals(listOf(0L),opens)
            gate.resume()
            assertEquals(4,pending.get(2,TimeUnit.SECONDS))
            assertEquals(listOf(0L,4L),opens)
            assertArrayEquals(ByteArray(8){it.toByte()},result)
        } finally { gate.release(); reader.close() }
    }
}
