package dev.nuvora.player

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SourceSelectionTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @Test fun clockTracksPlaybackSpeedSeeksAndMidnight() {
        val now=java.util.Calendar.getInstance().apply { set(2027,0,1,23,30,0) }.timeInMillis
        assertTrue(playbackClock(app,now,3600000,0,1f).contains("tomorrow"))
        assertFalse(playbackClock(app,now,3600000,2400000,1f).contains("tomorrow"))
        assertEquals(playbackClock(app,now,3600000,1800000,1f), playbackClock(app,now,3600000,0,2f))
        assertFalse(playbackClock(app,now,-1,0,1f).contains("Ends"))
    }

    @Test fun remuxRequiresOptInAndReleasePriorityFollowsResolution() {
        val remux=WatchOption("Film.2160p.UHD.BluRay.REMUX",Origin.ADDON){}
        val automatic=SourceRules()
        assertFalse(automatic.allowed(remux.facts(automatic)))
        for (name in listOf("BluRayRemux", "BDRemux", "4K.Remux", "remux-1080p"))
            assertEquals("Remux", SourceFacts.releaseType(name))
        assertTrue(remux.playable)
        assertNull(automatic.rank(0,remux.facts(automatic)))
        for(tag in listOf("BDRip","BRRip","Blu-Ray","BluRay"))assertEquals("Blu-ray",SourceFacts.releaseType(tag))
        for(tag in listOf("WEB_DL","webdl","WEB.DL"))assertEquals("WEB-DL",SourceFacts.releaseType(tag))
        assertEquals("WEBRip",SourceFacts.releaseType("Movie_WEBRip"))
        val ranked=automatic.copy(releaseOrder=SourceFacts.releaseTypes, includeRemux=true, quality=2160)
        val web=SourceFacts(2160, releaseType="WEB-DL")
        assertTrue(ranked.rank(0,remux.facts(ranked))!! < ranked.rank(0,web)!!)
        assertTrue(ranked.rank(0,web)!! < ranked.rank(0,SourceFacts(1080,releaseType="Remux"))!!)
        val autoResolution = ranked.copy(quality = 0)
        assertTrue(autoResolution.rank(0,web)!! < autoResolution.rank(0,SourceFacts(1080,releaseType="Remux"))!!)
        assertFalse(ranked.rank(0,web)!!.immediate)
        assertTrue(ranked.copy(includeRemux=false).rank(0,web.copy(releaseType="Blu-ray"))!!.immediate)
        val prefs=SourcePreferences(app,"local")
        prefs.change("sourceReleaseOrder",JSONArray(SourceFacts.releaseTypes.reversed()))
        assertFalse("Remux" in prefs.rules().rankedTypes)
        prefs.change("sourceIncludeRemux",true)
        assertEquals("Remux",prefs.rules().rankedTypes.last())
    }

    @Test fun comparesEveryVersionWithinTheFirstProviderAndOnlyCrossesProvidersForBestMatch() {
        val requested = SourceRules(quality = 1080, hdr = "HDR10", audio = "de", codec = "HEVC")
        val exact = SourceFacts(1080, range = "HDR10", languages = setOf("de"), codec = "HEVC")
        val low = SourceFacts(720)
        fun SourceRules.score(provider: Int, data: SourceFacts) = requireNotNull(rank(provider,data))
        assertTrue(requested.score(0,low) < requested.score(1,exact))
        assertTrue(requested.score(0,exact) < requested.score(0, low))
        assertTrue(requested.score(0,exact).immediate)
        assertFalse(requested.score(1,exact).immediate)
        assertFalse(requested.score(0, low).immediate)
        val best = requested.copy(mode = SourceRules.BEST_MATCH)
        assertTrue(best.score(1,exact) < best.score(0,low))
        assertTrue(best.score(0,exact) < best.score(1,exact))
        assertTrue(best.score(1,exact) < best.score(0,exact.copy(range="SDR")))
        assertTrue(best.score(1,exact) < best.score(0,exact.copy(languages=setOf("fr"))))
        assertTrue(best.score(1,exact) < best.score(0,exact.copy(codec="AV1")))
        assertFalse(best.score(0,exact).immediate)
        val auto = SourceRules(mode = SourceRules.BEST_MATCH)
        assertTrue(auto.score(2,exact) < auto.score(0,low))
        assertTrue(SourceRules().score(0, SourceFacts()).immediate)
        assertNull(SourceRules(mode = SourceRules.ASK).rank(0,exact))
    }

    @Test fun unknownOrOversizeSourcesCannotPassAutomaticLimits() {
        val rules = SourceRules(maxHeight=1080, maxGB=1.25)
        val ok = SourceFacts(height=1080,bytes=1_250_000_000)
        assertNotNull(rules.rank(0,ok))
        assertNull(rules.rank(0,ok.copy(bytes=1_250_000_001)))
        assertNull(rules.rank(0,ok.copy(height=2160)))
        assertNull(rules.rank(0,ok.copy(height=0)))
        assertNull(rules.rank(0,ok.copy(bytes=0)))
        assertFalse(rules.needsTracks(SourceFacts()))
        assertTrue(rules.needsTracks(ok.copy(height=0)))
        assertFalse(SourceRules().needsTracks(SourceFacts()))
    }

    @Test fun automaticLimitWaitsForTheProviderAndDropsAContradictedReleaseTag() {
        val rules = SourceRules(maxHeight=1080)
        val ranks = SourceRanking<String>(rules)
        val release = SourceFacts.read("Westward.720p",0,0,"","",false)
        assertTrue(rules.needsTracks(release))
        ranks.update("a",0,release,pending=true)
        assertNull(ranks.best())
        ranks.update("b",1,SourceFacts(1080))
        assertEquals("b",ranks.best()?.first)
        val provider = SourceFacts.read("Westward.720p",0,0,"3840×2160 · HEVC","",false)
        ranks.update("a",0,provider)
        assertEquals("b",ranks.best()?.first)
        val only = SourceRanking<String>(rules)
        only.update("a",0,release,pending=true)
        only.update("a",0,provider)
        assertNull(only.best())
    }

    @Test fun correctedTracksCanLowerTheWinningScoreAndTiesKeepTheOriginalOrder() {
        val rules = SourceRules(mode=SourceRules.BEST_MATCH,quality=1080,audio="de")
        val ranks = SourceRanking<String>(rules)
        val english = SourceFacts(1080,languages=setOf("en"))
        val german = SourceFacts(1080,languages=setOf("de"))
        ranks.update("early",0,english,pending=true)
        ranks.update("other",1,german,pending=true)
        assertEquals("other",ranks.best()?.first)
        ranks.update("other",1,english.copy(height=720))
        assertEquals("early",ranks.best()?.first)
        ranks.update("later",0,german)
        assertEquals("later",ranks.best()?.first)
        ranks.update("early",0,german)
        assertEquals("early",ranks.best()?.first)
    }

    @Test fun parsesOnlyDeclaredFactsAndPrefersProviderTrackData() {
        fun parse(release:String, video:String="", audio:String="") =
            SourceFacts.read(release,0,0,video,audio,true)
        val tracks = parse("Westward.720p.DV.AV1.EN", "3840×2160 · HEVC (H.265) · HDR10+", "AAC ENG  /  E-AC-3 5.1 GER")
        assertEquals(SourceFacts(2160,0,"HDR10+","HEVC", setOf("de","en")), tracks)
        val release = parse("Westward_1080p.DoVi.x264.French.mkv")
        assertEquals(SourceFacts(1080,0,"Dolby Vision","H.264",setOf("fr")),release)
        assertEquals("VP9", parse("4K [VP9] SDR").codec)
        assertEquals(2160, parse("4K [VP9] SDR").height)
        assertEquals("HEVC",parse("2160p x265").codec)
        assertEquals("AV1",parse("2160p AV1").codec)
        assertEquals("HDR10",parse("2160p HDR10").range)
        assertEquals(SourceFacts(),parse("Westward in 2019"))
        assertEquals(SourceFacts(),parse("Westward.2019.MP4",audio="AAC 5.1"))
        assertEquals("de",SourceFacts.language("deu"))
    }

    @Test fun perDeviceChangesNeverSyncAndLocksWinEvenOverExistingOverrides() {
        val changes = mutableListOf<String>()
        val p = SourcePreferences(app,"rules") { field, _ -> changes.add(field) }
        val first = WatchTab(Origin.PLAYLIST, "playlist-9")
        val second = WatchTab(Origin.SERVER)
        val tabs = listOf(first, second)
        p.change("sourceMode", "Best match")
        p.change("sourceWait", 1)
        p.save(tabs)
        p.device = true
        p.change("sourceWait", 0)
        p.change("sourceQuality", 2160)
        p.save(tabs.reversed())
        assertEquals(tabs.reversed(),SourcePreferences(app,"rules").ordered(tabs))
        assertEquals(0,p.rules().waitSeconds)
        assertEquals(2160,p.rules().quality)
        assertEquals("Best match",p.rules().mode)
        assertEquals("de",p.rules("de").audio)
        assertEquals(SourceRules(),SourcePreferences(app,"other").rules())
        val defaults = JSONObject().put("sourceWait", 5).put("sourceMode","Always ask")
        val locks = JSONObject().put("sourceWait",5).put("sourceOrder",JSONArray(tabs.map { it.key }))
        p.sync(locks, defaults, { locks.opt(it) ?: defaults.opt(it) })
        assertEquals("Always ask",p.rules().mode)
        p.change("sourceWait", 10)
        p.save(tabs.reversed())
        assertEquals(tabs,p.ordered(tabs))
        assertEquals(5,p.rules().waitSeconds)
        assertEquals(2160,p.rules().quality)
        val limited = SourcePreferences(app,"rules",false)
        assertEquals(0,limited.rules().quality)
        p.sync(JSONObject(),defaults,defaults::opt)
        assertEquals(0,p.rules().waitSeconds)
        assertEquals(tabs.reversed(),p.ordered(tabs))
        p.change("sourceWait",null)
        p.reset()
        assertEquals(5,p.rules().waitSeconds)
        assertEquals(tabs,p.ordered(tabs))
        assertEquals(listOf("sourceMode","sourceWait","sourceOrder"),changes)
        p.device = false
        assertEquals(0,p.rules().quality)
        p.change("sourceWait",15)
        p.sync(JSONObject(),null,{ null },rules=false)
        assertEquals(15,p.rules().waitSeconds)
        p.change("sourceWait",null)
        assertEquals(5,p.rules().waitSeconds)
    }
}
