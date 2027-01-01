package dev.nuvora.player

import android.app.job.JobScheduler
import java.io.IOException
import java.io.InputStream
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
class RefreshTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val store = RefreshStore(app) { key }
    private val links = PlaylistLinks(app, null, "local") { key }
    private val job get() = app.getSystemService(JobScheduler::class.java).getPendingJob(RefreshStore.JOB)
    private val now = refreshTime()
    private val due = now + 6 * 3600
    private val source = "https://provider.invalid/list?secret=private"
    private val guide = "https://provider.invalid/guide?token=hidden"
    private val m3u = "#EXTM3U\n#EXTINF:-1 tvg-id=\"one\",Station\nhttps://media.invalid/channel"
    private fun library() = LocalLibrary(app) { key }

    @Test fun visualRulesSurviveRestoreAndCoalesceOverlappingRuns() {
        val rules=listOf("15 7 * * MON-FRI","15 7 * * FRI","30 9 * * SAT,SUN")
        val saved=ClockSchedule(zone="UTC",rules=rules)
        val restored=org.json.JSONObject().put("schedule",saved.json()).clockSchedule("schedule")!!
        assertEquals(saved,restored)
        fun instant(s:String)=java.time.Instant.parse(s).toEpochMilli()
        val first=restored.next(instant("2027-01-01T07:14:00Z"))
        assertEquals(instant("2027-01-01T07:15:00Z"),first)
        assertEquals(instant("2027-01-02T09:30:00Z"),restored.next(first))
        assertEquals("Every 20 minutes from 7:00 AM to 6:40 PM on weekdays",CronBuilder.describe("*/20 7-18 * * MON-FRI",true))
        assertEquals("At 7:15 AM on weekdays",CronBuilder.describe(rules.first(),true))
        assertEquals("At 09:30 on weekends",CronBuilder.describe(rules.last(),false))
        assertEquals("*/10",CronBuilder.span(0,0,59,10))
        assertEquals("7-19/2",CronBuilder.span(1,7,19,2))
        assertThrows(IllegalArgumentException::class.java){ClockSchedule(rules=listOf("@daily","@daily"))}
    }

    @Test fun cronExpressionsUseCalendarDaysAndTheChosenZone() {
        fun instant(s:String)=java.time.Instant.parse(s).toEpochMilli()
        fun check(cron:String,zone:String,start:String,end:String) {
            val schedule=ClockSchedule(cron,zone)
            val saved=org.json.JSONObject().put("schedule",schedule.json()).clockSchedule("schedule")
            assertEquals(schedule,saved)
            assertEquals(instant(end),schedule.next(instant(start)))
        }
        check("* * * * *","UTC","2027-01-01T23:59:42Z","2027-01-02T00:00:00Z")
        check("*/10 8-18/2 * JAN,MAR MON-FRI","UTC","2027-01-01T08:50:00Z","2027-01-01T10:00:00Z")
        check("0 0 29 FEB */7","UTC","2032-03-01T00:00:00Z","2060-02-29T00:00:00Z")
        check("0 0 29 2 *","UTC","2096-03-01T00:00:00Z","2104-02-29T00:00:00Z")
        check("0 0 15 * 7","UTC","2027-01-01T00:00:00Z","2027-01-03T00:00:00Z")
        check("0 0 15 * 7","UTC","2027-01-14T00:00:00Z","2027-01-15T00:00:00Z")
        check("@monthly","Asia/Kathmandu","2027-01-14T00:00:00Z","2027-01-31T18:15:00Z")
        check("30 2 * * SUN","Europe/Oslo","2026-10-25T00:30:00Z","2026-10-25T01:30:00Z")
        check("30 2 * * Sun","Europe/Oslo","2026-03-28T00:00:00Z","2026-04-05T00:30:00Z")
        assertThrows(IllegalArgumentException::class.java) {
            ClockSchedule("0 2 8-14 MAR */7","America/New_York").next(instant("2027-01-01T00:00:00Z"))
        }
        for(bad in listOf("*/0 * * * *","0 0 31 FEB *","@reboot","* * * * * ls","* * * * * *","0 0 * 13 *","0 0 * * 1,1"))
            assertThrows(IllegalArgumentException::class.java){ClockSchedule(bad,"UTC")}
    }

    @Test fun halfHourTransitionsPreserveSkippedAndRepeatedClockSlots() {
        fun instant(s:String)=java.time.Instant.parse(s).toEpochMilli()
        val spring=ClockSchedule("45 2 * * *","Australia/Lord_Howe")
        val fall=ClockSchedule("45 1 * * *","Australia/Lord_Howe")
        assertEquals(instant("2026-10-03T15:45:00Z"),spring.next(instant("2026-10-03T15:15:00Z")))
        assertEquals(instant("2026-04-04T15:15:00Z"),fall.next(instant("2026-04-04T14:45:00Z")))
    }

    @Test fun weeklyRefreshAndIntervalsPersistIndependently() {
        val row=create()
        val rule=ClockSchedule(zone="Europe/Oslo",slots=listOf(
            ClockSlot(480,listOf(1,2,3,4,5)),ClockSlot(505,listOf(1)),ClockSlot(600,listOf(0,6))))
        val start=java.time.Instant.parse("2027-01-04T06:59:00Z").epochSecond
        val interval=ClockSchedule(intervalMinutes=25)
        store.configure("local",row,false,24,start,rule)
        store.configure("local",row,true,1,start,interval)
        val plan=RefreshStore(app) { key }.plans().single()
        assertEquals(rule,plan.playlist.schedule)
        assertEquals(start+60,plan.playlist.next)
        assertEquals(start+26*60,plan.playlist.finished(start+70,RefreshResult.UPDATED).next)
        assertEquals(start+86460,plan.playlist.finished(start+30*60,RefreshResult.UPDATED).next)
        assertEquals(interval,plan.guide.schedule)
        assertEquals(1500L,plan.guide.finished(0,RefreshResult.UPDATED).next)
        assertEquals(900000L,job?.intervalMillis)
        assertThrows(IllegalArgumentException::class.java) {
            ClockSchedule(slots=listOf(ClockSlot(1435,listOf(6)),ClockSlot(5,listOf(0))))
        }
        assertThrows(IllegalArgumentException::class.java) { ClockSchedule(intervalMinutes=14) }
        assertThrows(IllegalArgumentException::class.java) { ClockSchedule(intervalMinutes=43201) }
    }

    @Test fun localClocksUseRegionalDefaultsAndRelativeCalendarDates() {
        fun instant(s:String)=java.time.Instant.parse(s).toEpochMilli()
        val options=org.json.JSONObject()
        assertTrue(options.use24Hour(app,"Europe/Oslo"))
        assertFalse(options.use24Hour(app,"America/New_York"))
        val oslo=java.util.TimeZone.getTimeZone("Europe/Oslo")
        val now=instant("2027-01-01T22:59:00Z")
        options.put("clockFormat","24-hour")
        assertEquals("Today at 23:59",options.stamp(app,now,oslo,now))
        assertEquals("Tomorrow at 00:00",options.stamp(app,now+60000,oslo,now))
        options.put("clockFormat","AM/PM")
        assertEquals("Tomorrow at 12:00 AM",options.stamp(app,now+60000,oslo,now))
        assertEquals("Yesterday at 11:59 PM",options.stamp(app,now,oslo,now+60000))
    }

    @Test fun clockRefreshPersistsSeparatelyAndSkipsMissingLocalTime() {
        val row=create()
        val rule=ClockSchedule("30 2 * * 0","Europe/Berlin")
        val start=java.time.Instant.parse("2026-03-28T00:00:00Z").epochSecond
        val expected=java.time.Instant.parse("2026-04-05T00:30:00Z").epochSecond
        store.configure("local",row,false,1,start,rule)
        store.configure("local",row,true,6,start)
        val saved=RefreshStore(app) { key }.plans().single()
        assertEquals(rule,saved.playlist.schedule)
        assertEquals(expected,saved.playlist.next)
        assertFalse(saved.playlist.due(expected-1))
        assertTrue(saved.playlist.due(expected))
        assertEquals(expected+3600,saved.playlist.finished(expected,RefreshResult.RETRY).next)
        assertEquals(expected+7*86400,saved.playlist.finished(expected,RefreshResult.UPDATED).next)
        assertNull(saved.guide.schedule)
        assertEquals(6,saved.guide.hours)
        store.configure("local",row,false,0)
        assertFalse(store.plans().single().playlist.due(expected))
    }

    @Test fun queuedGuideSurvivesFirstFailureAndMatchesProviderNames() {
        assertEquals(guide,guideFromHeader("#EXTM3U x-tvg-url = 'http://rejected.invalid,$guide'"))
        library().use { db ->
            db.publish(PlaylistTarget("Stations"),m3u.replace("one","123").replace("Station","News").byteInputStream(),{}, {})
            val row=db.playlists().single()
            store.queueGuide("local",row,guide)
            val plan=store.plans().single()
            assertTrue(plan.discovered && plan.due(now))
            assertFalse(plan.encode().contains("hidden"))
            worker { throw IOException() }.guide(plan.key,db) {}
            val retry=store.plans().single()
            assertEquals(RefreshResult.RETRY,retry.guide.result)
            val xml=String(fixtureGuide("regional",now,false))
                .replace("<tv>","""<tv><programme channel="bad"><title>Missing time</title></programme>""")
            worker { url -> assertEquals(guide,url); xml.byteInputStream() }.run(retry.guide.next)
            assertEquals(RefreshResult.UPDATED,store.plans().single().guide.result)
            assertEquals("News & sport",db.timeline(GuideRequest(now)).items.single().programmeAt(now)?.title)
            assertEquals(2,db.home().recent.single().guide.size)
        }
    }

    private fun create(): Playlist = library().use { db ->
        val created = db.publish(PlaylistTarget("Demo"), m3u.byteInputStream(), {}, {})
        links.save(created.handle, source)
        val row = db.playlists().single()
        db.importGuide(row, fixtureGuide("one", now).inputStream(), {}, {}, true)
        store.importedGuide("local", row, guide, true, now)
        rows().single()
    }

    private fun rows() = library().use { store.decorate("local", links.list(it.playlists())) }
    private fun worker(load: (String) -> InputStream) =
        RefreshWorker(app, key = { key }, localKey = { key }) { url, consume -> load(url).use(consume) }

    @Test fun foregroundChecksLastSuccessPerFeedEvenAfterDisablingAndReopening() {
        val row = create()
        store.published("local", row, now)
        store.configure("local", row, false, 1, now + 600)
        store.configure("local", row, true, 2, now + 600)
        store.configure("local", row, false, 0)
        store.configure("local", row, false, 1, now + 900)
        val calls = mutableListOf<String>()
        val run = worker { url -> calls.add(url); m3u.byteInputStream() }
        library().use { db ->
            run.catchUp("other", db, now + 3600) {}
            run.catchUp("local", db, now + 3599) {}
            assertTrue(calls.isEmpty())
            run.catchUp("local", db, now + 3600) {}
            run.catchUp("local", db, now + 3610) {}
            assertEquals(listOf(source), calls)
            assertEquals(now + 3600, rows().single().refresh.updated)
            assertEquals(now, rows().single().guideRefresh?.updated)
        }
    }

    @Test fun everyHourThroughOneDayCanBeScheduledIndependently() {
        val row=create()
        for (h in 1..24) {
            store.configure("local",row,false,h,now)
            store.configure("local",row,true,25-h,now)
            val plan=store.plans().single()
            assertEquals(now+h*3600,plan.playlist.next)
            assertEquals(now+(25-h)*3600,plan.guide.next)
        }
        assertTrue(runCatching { store.configure("local",row,false,25) }.isFailure)
    }

    @Test fun encryptedLinksIndependentCadencesAndRotationSurviveReopen() {
        val row = create()
        assertNull(job)
        assertTrue(row.remotePlaylist)
        assertEquals(0, row.guideRefresh?.hours)
        assertFalse(store.plans().single().encode().contains("hidden"))
        assertFalse(row.toString().contains("private"))
        val plan = store.plans().single()
        assertThrows(Exception::class.java) { store.guideUrl(plan.copy(id = row.id + 1)) }
        assertThrows(Exception::class.java) { store.guideUrl(plan.copy(keep = false)) }
        store.configure("local", row, false, 6, now)
        store.configure("local", row, true, 12, now)
        assertTrue(requireNotNull(job).isPersisted)
        assertNotNull(job?.requiredNetwork)
        val calls = mutableListOf<String>()
        val run = worker { url ->
            calls.add(url)
            if (url == source) m3u.replace("Station", "Updated").byteInputStream()
            else fixtureGuide("one", now + 60).inputStream()
        }
        run.run(due - 1)
        assertTrue(calls.isEmpty())
        run.run(due)
        val first = rows().single()
        assertEquals(listOf(source), calls)
        assertNotEquals(row.handle, first.handle)
        assertEquals(source, links.read(first.handle))
        assertEquals(RefreshResult.UPDATED, first.refresh.result)
        assertEquals(RefreshResult.WAITING, first.guideRefresh?.result)
        run.run(due + 6 * 3600)
        assertEquals(listOf(source, source, guide), calls)
        val updated = rows().single()
        assertEquals(row.revision + 3, updated.revision)
        assertEquals(RefreshResult.UPDATED, updated.guideRefresh?.result)
        library().use { db ->
            val item = db.timeline(GuideRequest(now)).items.single()
            assertEquals("Updated", item.title)
            assertEquals(now + 180, item.guide.last().stop)
            assertEquals(listOf("one", "other"), db.guideSettings(row.id, item.id).ids.items)
        }
        store.configure("local", updated, true, 0)
        assertNotNull(job)
        store.configure("local", updated, false, 0)
        assertNull(job)
        assertEquals(0, rows().single().refresh.hours)
    }

    @Test fun offlineRetryThenPartialPlaylistAndMalformedXmlKeepLastGoodData() {
        val row = create()
        store.configure("local", row, false, 6, now)
        store.configure("local", row, true, 6, now)
        worker { throw IOException() }.run(due)
        val retry = rows().single()
        assertEquals(RefreshResult.RETRY, retry.refresh.result)
        assertEquals(due + 3600, retry.guideRefresh?.next)
        worker { fail("Retried too soon"); throw IOException() }.run(due + 3599)
        worker { url ->
            if (url == source) (m3u.replace("Station", "Bad") + "\n#EXTINF:20,Missing").byteInputStream()
            else "<tv><programme".byteInputStream()
        }.run(due + 3600)
        val failed = rows().single()
        assertEquals(row.revision, failed.revision)
        assertEquals(RefreshResult.FAILED, failed.refresh.result)
        assertEquals(RefreshResult.FAILED, failed.guideRefresh?.result)
        library().use { db ->
            val item = db.timeline(GuideRequest(now)).items.single()
            assertEquals("Station", item.title)
            assertEquals("Forecast", item.guide.last().title)
        }
    }

    @Test fun turnOffDuringReadAndSystemCancellationRollBack() {
        val row = create()
        store.configure("local", row, false, 6, now)
        worker {
            object : java.io.ByteArrayInputStream(m3u.replace("Station", "Bad").toByteArray()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    store.configure("local", row, false, 0)
                    return super.read(b, off, len)
                }
            }
        }.run(due)
        assertEquals(row, rows().single())
        assertNull(job)
        store.configure("local", row, false, 6, now)
        var reading = false
        assertThrows(CancellationException::class.java) {
            worker { reading = true; m3u.byteInputStream() }.run(due) {
                if (reading) throw CancellationException()
            }
        }
        assertEquals(row.revision, rows().single().revision)
        assertEquals(due, rows().single().refresh.next)
    }

    @Test fun staleEditsNeverOverwriteAnotherPublication() {
        val row = create()
        store.configure("local", row, true, 6, now)
        worker {
            library().use { db -> db.changePlaylist(row, "New name", true) }
            fixtureGuide("one", now + 120).inputStream()
        }.run(due)
        assertEquals("New name", rows().single().name)
        assertNull(rows().single().guideRefresh)
        assertNull(job)
        assertEquals(row.revision + 1, rows().single().revision)
    }

    @Test fun pauseResumeRemovalAndAccountCleanup() {
        val row = create()
        store.configure("local", row, true, 6, now)
        store.advance("local", row.id, row.revision, enabled = false)
        assertNull(job)
        worker { error("Disabled") }.run(due)
        store.advance("local", row.id, row.revision + 1, enabled = true)
        assertNotNull(job)
        store.configure("managed", row, false, 6, now)
        store.signOut()
        assertEquals("local", store.plans().single().scope)
        assertNotNull(job)
        store.advance("local", row.id, row.revision + 2, remove = true)
        assertNull(job)
        assertTrue(store.plans().isEmpty())
    }
}
