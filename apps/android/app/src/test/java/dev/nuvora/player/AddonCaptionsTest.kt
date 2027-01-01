package dev.nuvora.player

import android.app.Activity
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AddonCaptionsTest {
    private val source = sampleAddon()
    private fun link(lang: String, key: String) =
        AddonLink(source, "https://cdn.invalid/$key", "Release", emptyList(), lang = lang)

    private fun group(lang: String? = null, forced: Boolean = false, supported: Boolean = true): Tracks.Group {
        val format = Format.Builder().setLanguage(lang)
            .setSampleMimeType(if (lang == null) MimeTypes.VIDEO_H264 else MimeTypes.TEXT_VTT)
            .setSelectionFlags(if (forced) C.SELECTION_FLAG_FORCED else 0).build()
        return Tracks.Group(TrackGroup("test", format), false,
            intArrayOf(if (supported) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE), booleanArrayOf(false))
    }

    @Test fun understandsAddonLanguagesAndRetainsLargeListsIncludingEntriesWithoutIds() {
        for (tag in listOf("eng", "en", "en_GB", "English", "EN-us", "English (US)"))
            assertEquals("en", captionLanguage(tag))
        assertEquals("de", captionLanguage("ger"))
        assertEquals("de", captionLanguage("deu"))
        assertEquals("fr", captionLanguage("fre"))
        assertEquals("und", captionLanguage(null))
        val rows = (1..183).joinToString(",") { """{"lang":"eng","url":"https://cdn.invalid/$it"}""" }
        val payload = JSONObject("""{"streams":[{"url":"https://cdn.invalid/movie","subtitles":[$rows]}]}""")
        assertEquals(183, payload.links(source, false).single().captions.size)
        assertTrue(payload.links(source.configured(setOf("subtitles")), false).single().captions.isEmpty())
    }

    @Test fun nativeTrackSupportPreferencesAndManualChoicesGateFallback() {
        val base = TrackSelectionParameters.DEFAULT
        val video = Tracks(listOf(group()))
        val english = group("en-GB")
        assertNull(preferredCaptions("en", base, Tracks.EMPTY))
        assertEquals("en", preferredCaptions("en", base, Tracks(listOf(english))))
        assertEquals("en", preferredCaptions("en", base, Tracks(listOf(group("de")))))
        assertEquals("en", preferredCaptions("en", base, Tracks(listOf(group("en", forced = true)))))
        assertEquals("en", preferredCaptions("en", base, Tracks(listOf(group("en", supported = false)))))
        val android = base.buildUpon().setPreferredTextLanguage("en-US").build()
        assertEquals("en", preferredCaptions("", android, video))
        assertNull(preferredCaptions("", base, video))
        for (mode in listOf(TrackDefaults.OFF, TrackDefaults.FORCED))
            assertNull(preferredCaptions(mode, android, video))
        assertNull(preferredCaptions("en", TrackOption("Off", false, null).applyTo(base), video))
        val override = TrackSelectionOverride(english.mediaTrackGroup, 0)
        assertNull(preferredCaptions("en", base.buildUpon().setOverrideForType(override).build(), video))
    }

    private val file get() = runBlocking {
        ExternalSubtitle.read("WEBVTT\n\n00:00.000 --> 00:01.000\nHello\n".byteInputStream())
    }

    private fun withPlayer(test: (PlayerView, Player, Screen.Playing, CoroutineScope) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val engine = ExoPlayer.Builder(activity).build()
            val player = object : ForwardingPlayer(engine) {
                override fun getCurrentTracks() = Tracks(listOf(group()))
            }
            val scope = MainScope()
            try {
                test(PlayerView(activity), player, Screen.Playing(Stream("https://cdn.invalid/video", Position(0.0, 0)), null), scope)
            } finally {
                scope.cancel()
                engine.release()
            }
        }
    }

    @Test fun addonOnlyEnglishStartsWithoutOpeningTracksAndSkipsBrokenMatches() = withPlayer { view, player, state, scope ->
        val bad = link("eng", "bad")
        val english = link("en-US", "good")
        val german = link("ger", "other")
        val calls = mutableListOf<AddonLink>()
        val defaults = TrackDefaults(subtitles = "en")
        val timing = VideoTiming(defaults.video)
        val captions = AddonCaptions(view, player, defaults, timing, scope, state, read = {
            calls.add(it)
            require(it != bad)
            file
        }) { flowOf(listOf(german), listOf(german, bad, english)) }
        val initial = view.childCount
        captions.start()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(bad, english), calls)
        assertSame(english, captions.selected)
        assertEquals(initial + 1, view.childCount)
        assertTrue(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
        val groups = Design(view.context).captionGroups(emptyList(), captions.options, captions.selected, {}, {})
        assertEquals(listOf("en", "de"), groups.map { it.language })
        val rows = groups.first().rows
        assertTrue(rows.last().selected)
        assertNotEquals(rows.first().label, rows.last().label)
        captions.release()
        assertEquals(initial, view.childCount)
        val restored = AddonCaptions(view, player, defaults, timing, scope, state, read = { error("Downloaded twice") }) { emptyFlow() }
        restored.start()
        assertSame(english, restored.selected)
        assertEquals(initial + 1, view.childCount)
        restored.clear()
        assertNull(state.addonSubtitle)
        assertEquals(initial, view.childCount)
        restored.release()
    }

    @Test fun retryShowsAllResultsWithoutReplacingAnExplicitFile() = withPlayer { view, player, state, scope ->
        state.subtitle = file
        val english = link("eng", "one")
        val defaults = TrackDefaults(subtitles = "en")
        var requests = 0
        var downloads = 0
        val captions = AddonCaptions(view, player, defaults, VideoTiming(defaults.video), scope, state,
            read = { downloads++; file }) {
            flow {
                if (requests++ == 0) throw AddonFailure(R.string.caption_failed)
                emit(listOf(english))
            }
        }
        captions.start()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(captions.failed)
        captions.reload()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(captions.failed)
        assertFalse(captions.loading)
        assertEquals(listOf(english), captions.options)
        assertEquals(0, downloads)
        captions.choose(english)
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(english, captions.selected)
        assertEquals(1, downloads)
        captions.release()
    }

    @Test fun captionLabelsUseFlagsAndFileExtensionsWithoutInspectingUrlTokens() {
        val rows = JSONObject("""{"subtitles":[
            {"lang":"en","url":"https://cdn.invalid/a.SDH.sup?token=forced"},
            {"lang":"en","url":"https://cdn.invalid/file","forced":true,"codec":"ass"}
        ]}""").links(source,true)
        assertEquals(SubtitleInfo(false,true,"PGS"),rows.first().subtitle)
        assertEquals(SubtitleInfo(true,false,"ASS"),rows.last().subtitle)
        val native = Format.Builder().setRoleFlags(C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND)
            .setSampleMimeType(MimeTypes.TEXT_VTT).build()
        assertTrue(native.subtitleInfo().sdh)
        assertTrue(native.buildUpon().setLabel("Forced").build().subtitleInfo().forced)
    }

    @Test fun anEmbeddedTieWinsAndOnlyOneBetterAddonMayReplaceIt() = withPlayer { view, player, state, scope ->
        val order = listOf("Forced","SDH","Normal")
        val defaults = TrackDefaults(subtitles="en",subtitleOrder=order)
        val tracks = Tracks(listOf(group("en")))
        val rows = MutableStateFlow(listOf(link("eng","ordinary.srt")))
        val calls = mutableListOf<String>()
        val captions = AddonCaptions(view, player, defaults, VideoTiming(defaults.video), scope, state,
            read = { calls.add(it.subtitle.type); file }) { rows }
        captions.tracksChanged(tracks)
        captions.start()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(calls.isEmpty())
        assertTrue(player.trackSelectionParameters.overrides.keys.any { it.type == C.TRACK_TYPE_TEXT })
        rows.value = listOf(link("eng","english.sdh.srt"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("SDH", captions.selected?.subtitle?.type)
        rows.value = listOf(link("eng","english.forced.srt"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("SDH"),calls)
        captions.release()
    }

    @Test fun aLateDownloadCannotUpgradeButCanStillBeSelectedManually() = withPlayer { view, player, state, scope ->
        val defaults = TrackDefaults(subtitles="en",subtitleOrder=listOf("SDH","Normal","Forced"))
        val better = link("eng","english.sdh.srt")
        var time = 0L
        val captions = AddonCaptions(view, player, defaults, VideoTiming(defaults.video), scope, state,
            read = { time = 5001L; file }, nowMs = { time }) { flowOf(listOf(better)) }
        captions.tracksChanged(Tracks(listOf(group("en"))))
        captions.start()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(captions.selected)
        captions.choose(better)
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(better,captions.selected)
        captions.release()
    }

    @Test fun turningOffDuringDownloadWinsOverLateResults() = withPlayer { view, player, state, scope ->
        val pending = CompletableDeferred<ExternalSubtitle>()
        val english = link("eng", "one")
        val defaults = TrackDefaults(subtitles = "en")
        val captions = AddonCaptions(view, player, defaults, VideoTiming(defaults.video), scope, state,
            read = { pending.await() }) { flowOf(listOf(english)) }
        captions.start()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(english), captions.options)
        captions.clear()
        pending.complete(file)
        captions.tracksChanged(player.currentTracks)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(captions.selected)
        captions.release()
    }
}
