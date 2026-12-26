package dev.nuvora.player

import org.junit.Assert.*
import org.junit.Test

class LiveChannelsTest {
    private val request = GuideRequest(1800, after = 27, favorites = true, playlist = 4, group = "Sports")
    private fun title(id: Int, slot: Int) = Title(id, "Station $id", "Sports", "live", 0.0, true,
        channelPosition = slot)

    @Test fun automaticLiveReserveScalesToTheWindowAndNeverMovesCloserToTheEdge() {
        val second = 1_000_000L
        fun start(window: Long, original: Long, buffer: LiveBuffer = LiveBuffer.AUTO) =
            buffer.startPositionUs(window * second, original * second) / second
        assertEquals(8L, start(24,18))
        assertEquals(28L, start(48,32))
        assertEquals(18L, start(48,32,LiveBuffer.STEADY))
        assertEquals(32L, start(48,32,LiveBuffer.QUICK))
        assertEquals(3L, start(9,6))
        assertEquals(2L, start(9,2))
        assertEquals(0L, start(9,0))
        assertEquals(10L, start(48,10))
        assertEquals(-1L, start(-1,-1))
    }

    @Test fun transportAlternativesRequireAnExactXtreamLiveAddress() {
        val account = Xtream("https://tv.invalid","viewer","secret")
        val prefix = "https://tv.invalid/live/viewer/secret/42"
        for (type in Delivery.entries) assertEquals(prefix, account.liveBase("$prefix." + type.extension))
        for (invalid in listOf(prefix.replace("tv.invalid","other.invalid"),prefix.replace("live","movie"),
            prefix.replace("viewer","else"),prefix.replace("secret","no"),"$prefix/1","${prefix}a")) {
            assertNull(account.liveBase("$invalid.m3u8"))
        }
        assertNull(account.liveBase("$prefix.m3u8?token=test"))
        assertNull(account.liveBase("$prefix.mp4"))
    }

    @Test fun automaticUsesOnlyOfferedFormatsAndHonorsSavedChoicesAfterDiscovery() {
        val live = StreamFormats("https://tv.invalid/live/42.m3u8", null)
        live.selectLive("TS")
        assertEquals(Delivery.HLS, live.selected)
        live.choices[Delivery.TS] = "https://tv.invalid/live/42.ts"
        live.selectLive(null)
        assertEquals(Delivery.TS, live.selected)
        live.selectLive("DASH")
        assertEquals(Delivery.TS, live.selected)
        live.selectLive("HLS")
        assertEquals(Delivery.HLS, live.selected)
        live.selectLive("TS")
        assertEquals(Delivery.TS, live.selected)
        val unknown = StreamFormats("https://tv.invalid/live/42", null)
        unknown.selectLive(null)
        assertNull(unknown.selected)
    }

    @Test fun networkRetriesBackOffAndResetOnlyAfterStablePlayback() {
        val retry = LiveRetries()
        val network = androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        assertNull(retry.retry(androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED, 1))
        assertEquals(1000L, retry.retry(network, 10))
        retry.playing(1200)
        assertEquals(3000L, retry.retry(network, 2000))
        assertNull(retry.retry(network, 6000))
        retry.playing(9000)
        assertEquals(1000L, retry.retry(network, 39000))
    }

    @Test fun previousUsesSlotsAndPreservesScopeEvenOnAPartialFirstPage() {
        val first = title(100, 8)
        val current = title(3, 10)
        val next = title(2, 14)
        val calls = mutableListOf<GuideRequest>()
        val target = request.channelTarget(current.id, -1) {
            calls.add(it)
            if (it.anchor != null) Page(listOf(current, next), null, 0)
            else Page(listOf(first, current, next), null)
        }
        assertEquals(first, target)
        assertEquals(listOf(request.copy(after = 0, anchor = current.id), request.copy(after = 0)), calls)
    }

    @Test fun missingAnchorOrBoundaryNeverTunesAnotherStation() {
        val only = title(44, 1)
        for (steps in -1..1) {
            assertNull(request.channelTarget(42, steps) { Page(listOf(only), null) })
            assertNull(request.channelTarget(42, steps) { Page(emptyList(), null) })
        }
        for (steps in listOf(-1, 1)) {
            assertNull(request.channelTarget(44, steps) { Page(listOf(only), null) })
        }
    }

    @Test fun reopeningAndFailedStartsKeepTheLastTwoSuccessfulIds() {
        val channels = LiveChannels()
        channels.started(3)
        channels.started(3)
        assertNull(channels.lastFrom(3))
        channels.started(10)
        assertEquals(10, channels.lastFrom(8))
        channels.started(10)
        assertEquals(3, channels.lastFrom(10))
        channels.started(3)
        assertEquals(10, channels.lastFrom(3))
    }
}
