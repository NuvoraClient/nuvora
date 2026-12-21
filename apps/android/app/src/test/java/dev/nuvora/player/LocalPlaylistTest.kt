package dev.nuvora.player

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class LocalPlaylistTest {
    @Test fun handlesSplitUtf8QuotedMetadataAndPartialSuccess() {
        val text = """
            #EXTM3U
            #EXTINF:30.5 group-title="A,B" tvg-id="ID",Café 🎵
            https://test.invalid/movie/1
            #EXTINF:-1 radio="true" tvg-name="News",
            #EXTGRP:Radio group
            https://test.invalid/radio
            #EXTINF:-1,Station
            http://test.invalid/live/2
            #EXTINF:390,S2 E1
            https://test.invalid/series/3
            #EXTINF:bad
            https://test.invalid/not-valid
            file:///local
            ftp://test.invalid/unsupported
            https://user:pw@test.invalid/path
            #EXTINF:3,Unfinished
        """.trimIndent()
        val input = object : ByteArrayInputStream(("\uFEFF" + text).toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, 1)
        }
        val items = mutableListOf<LocalEntry>()
        assertEquals(ImportSummary(4,5), parseLocalPlaylist(input, {}) { items.add(it) })
        assertEquals(listOf("vod","radio","live","episode"), items.map { it.kind })
        assertEquals(listOf(30, null, null, 390), items.map { it.duration })
        assertEquals("Café 🎵", items.first().title)
        assertEquals("A,B", items.first().group)
        assertEquals("ID", items.first().provider)
        assertEquals("News", items[1].title)
        assertEquals("Radio group", items[1].group)
        assertFalse(items.first().toString().contains("https"))
    }

    @Test fun providerCredentialsCannotOverrideTheMediaRoute() {
        val text = """
            https://test.invalid/movie/live/series/42.mp4
            https://test.invalid/live/series/movie/20.ts
            https://test.invalid/series/movie/live/71.mp4
        """.trimIndent()
        val kinds = mutableListOf<String>()
        parseLocalPlaylist(text.byteInputStream(), {}) { kinds.add(it.kind) }
        assertEquals(listOf("vod", "live", "episode"), kinds)
    }

    @Test fun rejectsOversizeInputHlsAndEmptyFiles() {
        for (text in listOf("", "not a playlist", "#EXTM3U\n#EXT-X-TARGETDURATION:5", "x".repeat(16385))) {
            assertThrows(InvalidPlaylist::class.java) {
                parseLocalPlaylist(text.byteInputStream(), {}) { fail() }
            }
        }
        assertThrows(PlaylistTooLarge::class.java) {
            parseLocalPlaylist("https://test.invalid".byteInputStream(), {}, limit = 5) { fail() }
        }
    }
}
