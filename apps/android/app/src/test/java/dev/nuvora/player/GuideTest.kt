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

    @Test fun selectedGroupCanBeReopenedPastTheFirstPageAndRemovedGroupsFallBack() {
        val file = (1..125).joinToString("\n") {
            "#EXTINF:-1 group-title=\"Group $it\",Channel $it\nhttps://media.invalid/live/$it.ts"
        }
        library().use { db ->
            db.importPlaylist(file.byteInputStream(), {}, {})
            val request = GuideRequest(now, playlist=db.playlists().single().id)
            val page = db.groupsThrough(request, "Group 87")
            assertEquals("Group 87", page.items[86])
            assertTrue(page.more)
            assertEquals("Group 101", db.guideGroups(request, page.items.last()).items.first())
            assertEquals(db.guideGroups(request, null), db.groupsThrough(request, "Removed"))
        }
    }

    @Test fun dashHintsAndSafeAlternativesSurviveReopenWithoutChangingOtherEntries() {
        val file = """#EXTINF:-1 nuvora-m3u8="https://media.invalid/live/1.m3u8?token=test",Station
            |#KODIPROP:inputstream.adaptive.manifest_type=mpd
            |https://media.invalid/channel
            |#EXTINF:-1,Other
            |https://media.invalid/2.ts
            |#EXTINF:-1 nuvora-mpd="https://other.invalid/channel.mpd",Invalid
            |https://media.invalid/3.ts""".trimMargin()
        library().use { assertEquals(1, it.importPlaylist(file.byteInputStream(), {}, {}).skipped) }
        library().use { db ->
            val rows = db.library(Filter()).items
            val station = db.stream(rows.single { it.title == "Station" }.id)
            assertEquals(Delivery.DASH, station.formats.selected)
            assertEquals("application/dash+xml", station.formats.item().localConfiguration?.mimeType)
            station.formats.preferred = Delivery.HLS
            assertEquals("https://media.invalid/live/1.m3u8?token=test", station.formats.item().localConfiguration?.uri.toString())
            assertEquals(Delivery.TS, db.stream(rows.single { it.title == "Other" }.id).formats.selected)
        }
    }

    @Test fun automaticLivePlaybackPrefersDeclaredTsAfterReopenAndKeepsTheOriginalForRecovery() {
        val hls = "https://media.invalid/live/1.m3u8"
        val ts = "https://media.invalid/live/1.ts"
        val file = "#EXTINF:-1 nuvora-ts=\"$ts\",Station\n$hls"
        library().use { it.importPlaylist(file.byteInputStream(), {}, {}) }
        library().use { db ->
            val id = db.library(Filter()).items.single().id
            val formats = db.stream(id).formats
            fun playing() = formats.item().localConfiguration?.uri.toString()
            assertEquals(hls, playing())
            formats.selectLive(null)
            assertEquals(ts, playing())
            assertEquals(hls, formats.item(formats.primary).localConfiguration?.uri.toString())
            formats.selectLive("HLS")
            assertEquals(hls, playing())
            formats.preferred = null
            assertEquals(ts, playing())
            assertEquals(hls, db.capture(id).url)
        }
    }

    @Test fun replayUsesCorrectedTimeAndRejectsChangedOrHiddenListingsAfterReopen() {
        val link = "https://example.invalid:8443/live/a%20b/c%2Bd/123.ts"
        val file = """#EXTINF:-1 tvg-id="one" catchup="xc" catchup-days="3" nuvora-zone="Europe/Berlin",One
            |$link""".trimMargin()
        library().use { db ->
            db.importPlaylist(file.byteInputStream(), {}, {})
            val row = db.playlists().single()
            db.importGuide(row, guide.inputStream(), {}, {})
            db.saveGuideSettings(row.id, 1, row.revision + 1, null, -60)
        }
        library().use { db ->
            val playlist = db.playlists().single().id
            val show = db.timeline(GuideRequest(now - 3600)).items.single().guide.first()
            assertEquals(3, show.archiveDays)
            assertEquals(now - 3660, show.start)
            assertTrue(show.canReplay(now))
            assertTrue(show.canReplay(show.stop))
            assertFalse(show.canReplay(show.stop - 1))
            assertTrue(show.canReplay(show.start + 3 * 86400))
            assertFalse(show.canReplay(show.start + 3 * 86400 + 1))
            val request = Replay(playlist, show)
            val actual = db.replay(1, request)
            assertEquals(actual.url, db.replay(1, Replay(null, show)).url)
            assertEquals(Position(0.0, 0), actual.position)
            assertFalse(actual.toString().contains("c%2Bd"))
            val clock = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Europe/Berlin")
            }
            val minutes = if (show.start % 60 == 0L) 2 else 3
            val time = clock.format(Date(show.start * 1000))
            assertEquals("https://example.invalid:8443/timeshift/a%20b/c%2Bd/$minutes/$time/123.ts", actual.url)
            fun rejected(replay: Replay) = assertEquals(404, assertThrows(ServerError::class.java) {
                db.replay(1, replay)
            }.status)
            rejected(request.copy(playlist = playlist + 1))
            rejected(request.copy(show = show.copy(title = "Other")))
            rejected(request.copy(show = show.copy(stop = now)))
            db.hideChannel(1)
            rejected(request)
            db.restoreHidden(db.hiddenEntries().items.single().id)
            db.importPlaylist(file.replace("xc", "unsupported").byteInputStream(), {}, {})
            rejected(request)
            assertEquals(link, db.stream(1).url)
        }
    }

    @Test fun invalidArchivesNeverOfferReplayOrFollowTemplates() {
        val listings = listOf("https://example.invalid/live/u/p/17.ts?redirect=other",
            "https://example.invalid/other/u/p/17.ts", "https://example.invalid/live/u/p/17.ts")
        for (link in listings) {
            val zone = if (link == listings.last()) "unknown" else "UTC"
            val file = """#EXTINF:-1 catchup="xc" catchup-days="1" nuvora-zone="$zone",Test
                |$link""".trimMargin()
            parseLocalPlaylist(file.byteInputStream(), {}) { assertNull(it.archiveDays) }
        }
    }

    @Test fun artworkUpgradePreservesListingsAndKeepsLinksPrivateAcrossReopenAndRefresh() {
        val link = "https://art.invalid/one?token=private&n=2"
        val file = String(fixtureGuide("regional", now + 3600, false))
            .replace("<title>News", """<icon src="http://bad.invalid/x"/><icon src="${link.replace("&", "&amp;")}"/>
                <icon src="https://unused.invalid/"/><title>News""")
            .replace("<title>Forecast", """<icon src="https://user:pass@bad.invalid/x"/><title>Forecast""")
        library().use { db ->
            db.importPlaylist(m3u.byteInputStream(), {}, {})
            db.importGuide(db.playlists().single(), guide.inputStream(), {}, {})
            removeArtwork(db.writableDatabase)
            db.writableDatabase.version = 12
        }
        library().use { db ->
            assertEquals(22, db.readableDatabase.version)
            assertFalse(db.timeline(GuideRequest(now)).items.single().guide.first().hasArtwork)
            val row = db.playlists().single()
            db.importGuide(row, file.byteInputStream(), {}, {}, true)
            db.saveGuideSettings(row.id, 1, row.revision + 1, "regional", -60)
            db.readableDatabase.rawQuery("SELECT link FROM programme_artwork", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.count)
                assertFalse(String(it.getBlob(0)).contains("private"))
            }
        }
        library().use { db ->
            val list = db.playlists().single()
            val title = db.timeline(GuideRequest(now)).items.single()
            assertFalse(title.toString().contains("private"))
            val show = title.guide.first()
            assertTrue(show.hasArtwork)
            assertFalse(title.guide.last().hasArtwork)
            assertEquals(link, db.programmeArtwork(1, list.id, show))
            assertEquals(link, db.programmeArtwork(1, null, show))
            assertNull(db.programmeArtwork(1, list.id + 1, show))
            assertNull(db.programmeArtwork(1, null, show.copy(title = "Other")))
            assertNull(db.programmeArtwork(1, null, show.copy(stop = now)))
            assertThrows(Exception::class.java) {
                db.importGuide(list, file.dropLast(5).byteInputStream(), {}, {}, true)
            }
            assertEquals(link, db.programmeArtwork(1, null, show))
            db.hideChannel(1)
            assertNull(db.programmeArtwork(1, null, show))
            db.importGuide(list, guide.inputStream(), {}, {})
            db.readableDatabase.rawQuery("SELECT count(*) FROM programme_artwork", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
    }

    @Test fun windowPagesLiveChannelsAndKeepsMissingRowsAndFavorites() {
        library().use { db ->
            val playlist = (1..14).joinToString("\n") { m3u.replace("live/1", "live/$it")
                .replace("one", if (it == 1) "one" else "station$it") }
            db.importPlaylist(playlist.byteInputStream(), {}, {})
            val list = db.playlists().single()
            db.importGuide(list, guide.inputStream(), {}, {})
            val request = GuideRequest(now, playlist = list.id)
            val first = db.timeline(request)
            assertEquals(listOf("one") + (2..12).map { "station$it" }, db.addonChannels(request))
            assertEquals(listOf("station13","station14"), db.addonChannels(request.copy(after=first.next!!)))
            assertEquals(12, first.items.size)
            assertEquals(first.items.last().id, first.next)
            assertEquals(2, first.items.first().guide.size)
            assertTrue(first.items.last().guide.isEmpty())
            val last = db.timeline(request.copy(after = first.next!!))
            assertEquals(2, last.items.size)
            assertNull(last.next)
            db.favorite(last.items.last().id, true)
            assertEquals(listOf("station14"), db.addonChannels(request.copy(favorites=true)))
            assertEquals(listOf("station14"), db.addonChannels(request.copy(anchor=last.items.last().id)))
            assertEquals(last.items.last().id, db.timeline(GuideRequest(now, favorites = true)).items.single().id)
            assertEquals("Forecast", db.timeline(request.copy(start = now + 60)).items.first().guide.single().title)
            assertTrue(db.timeline(request.copy(start = now - 60 - GUIDE_WINDOW)).items.first().guide.isEmpty())
            db.changePlaylist(db.playlists().single(), "Hidden", false)
            assertTrue(db.timeline(request).items.isEmpty())
        }
    }

    @Test fun groupOrderFollowsImportsAndProviderOrderAcrossRefresh() {
        library().use { db ->
            val names = (55 downTo 1).map { "Group $it" }
            fun publish(groups: List<String>, provider: Boolean = false) {
                val rows = groups.mapIndexed { i, group ->
                    val order = if (provider) "nuvora-order=\"${groups.lastIndex-i}\"" else ""
                    """#EXTINF:-1 group-title="$group" $order,Station $group
https://media.invalid/live/${group.substringAfterLast(' ')}"""
                }.joinToString("\n")
                db.publish(PlaylistTarget("Stations",db.playlists().singleOrNull()),rows.byteInputStream(),{}, {})
            }
            publish(names)
            val id = db.playlists().single().id
            val scope = GuideRequest(now,playlist=id)
            val first = db.guideGroups(scope,null)
            assertEquals(names.take(50), first.items)
            assertEquals(listOf("Group 2"),db.guideGroups(scope,null,"GROUP 2").items.takeLast(1))
            assertEquals(listOf("Group 1"),db.guideGroups(scope,"Group 2","Group 1").items)
            assertEquals(names.drop(50),db.guideGroups(scope,first.items.last()).items)
            assertEquals(names.take(50),db.sections(id,"live","",0).items.map { it.name })
            publish(names.reversed())
            assertEquals(names.reversed().take(50),db.guideGroups(GuideRequest(now),null).items)
            publish(names.reversed(),true)
            assertEquals(names.take(50),db.guideGroups(scope,null).items)
        }
    }

    @Test fun groupAndProgrammeCursorsRespectFavoritesAndPlaylistVisibility() {
        val rows = (1..55).joinToString("\n") { number ->
            val group = "Group " + number.toString().padStart(2, '0')
            """#EXTINF:-1 tvg-id="one" group-title="$group",Station $number
https://media.invalid/live/$number"""
        }
        library().use { db ->
            db.publish(PlaylistTarget("Stations"), rows.byteInputStream(), {}, {})
            val list = db.playlists().single()
            db.importGuide(list, guide.inputStream(), {}, {})
            val scope = GuideRequest(now, playlist = list.id)
            val groups = db.guideGroups(scope, null)
            assertTrue(groups.more)
            assertEquals(50, groups.items.size)
            assertEquals("Group 51", db.guideGroups(scope, groups.items.last()).items.first())
            val hits = db.searchGuide(scope, "spOR ne", null)
            assertTrue(hits.more)
            assertEquals(50, hits.items.size)
            val last = db.searchGuide(scope, "News", hits.items.last().cursor)
            assertFalse(last.more)
            assertEquals(5, last.items.size)
            val hit = last.items.last()
            assertEquals("Station 55", hit.channel)
            val filtered = scope.copy(group = "Group 55")
            assertEquals(hit, db.searchGuide(filtered, "news", null).items.single())
            assertEquals(hit.id, db.timeline(filtered).items.single().id)
            assertTrue(db.searchGuide(scope.copy(favorites = true), "news", null).items.isEmpty())
            db.favorite(hit.id, true)
            assertEquals(hit, db.searchGuide(scope.copy(favorites = true), "news", null).items.single())
            assertEquals(listOf("Group 55"), db.guideGroups(scope.copy(favorites = true), null).items)
            val jump = GuidePosition(playlist = list.id).locate(hit)
            val page = db.timeline(jump.request)
            assertEquals(hit.show.title, page.items.single().programmeAt(jump.time)?.title)
            val previous = db.timeline(jump.page(page.previous!!).request)
            assertEquals(12, previous.items.size)
            assertEquals(hit.id - 1, previous.items.last().id)
            db.changePlaylist(db.playlists().single(), "Stations", false)
            assertTrue(db.guideGroups(scope, null).items.isEmpty())
            assertTrue(db.searchGuide(scope, "news", null).items.isEmpty())
        }
    }

    @Test fun upgradeBackfillsSearchAndReplacementRemovesOldResults() {
        val scope = GuideRequest(now)
        library().use { db ->
            db.importPlaylist(m3u.byteInputStream(), {}, {})
            db.importGuide(db.playlists().single(), guide.inputStream(), {}, {})
            val sql = db.writableDatabase
            sql.execSQL("DROP TRIGGER add_programme")
            sql.execSQL("DROP TRIGGER remove_programme")
            sql.execSQL("DROP TABLE guide_settings")
            sql.execSQL("DROP TABLE programme_search")
            sql.execSQL("DROP INDEX source_groups")
            sql.execSQL("DROP INDEX guide_groups")
            legacyPlaylists(sql)
            sql.version = 3
        }
        library().use { db ->
            assertEquals("Forecast", db.searchGuide(scope, "fore", null).items.single().show.title)
            val file = String(fixtureGuide("one", now, false)).replace("Forecast", "Travel")
            db.importGuide(db.playlists().single(), file.byteInputStream(), {}, {})
            assertTrue(db.searchGuide(scope, "fore", null).items.isEmpty())
            assertEquals("Travel", db.searchGuide(scope, "travel", null).items.single().show.title)
            assertTrue(db.searchGuide(scope, "\"*", null).items.isEmpty())
        }
    }

    @Test fun manualGuideAndOffsetSurviveRefreshWithoutChangingOtherPlaylists() {
        val alternate = fixtureGuide("regional", now + 3600)
        library().use { db ->
            db.publish(PlaylistTarget("First"), m3u.byteInputStream(), {}, {})
            val list = db.playlists().single()
            db.publish(PlaylistTarget("Second"), m3u.byteInputStream(), {}, {})
            val media = db.library(Filter()).items.single().id
            assertThrows(InvalidGuide::class.java) { db.importGuide(list, alternate.inputStream(), {}, {}) }
            assertEquals(ImportSummary(3, 0), db.importGuide(list, alternate.inputStream(), {}, {}, true))
            val editor = db.guideSettings(list.id, media, "REG")
            assertEquals("one", editor.provider)
            assertEquals(listOf("regional"), editor.ids.items)
            assertNull(editor.channel)
            assertTrue(db.guideSettings(list.id, media, "", "regional").ids.items.isEmpty())
            assertThrows(IllegalArgumentException::class.java) {
                db.saveGuideSettings(list.id, media, editor.revision, "regional", 1441)
            }
            db.saveGuideSettings(list.id, media, editor.revision, "regional", -60)
            assertThrows(ServerError::class.java) {
                db.saveGuideSettings(list.id, media, editor.revision, null, 0)
            }
            val scope = GuideRequest(now, playlist = list.id)
            val shows = db.timeline(scope).items.single().guide
            assertEquals(now - 60, shows.first().start)
            assertEquals(now + 60, shows.first().stop)
            assertEquals(shows, db.home().recent.single().guide)
            assertEquals(shows, db.library(Filter()).items.single().guide)
            assertEquals("Forecast", db.timeline(scope.copy(start = now + 60)).items.single().guide.single().title)
            val hit = db.searchGuide(scope, "News", null).items.single()
            assertEquals(now - 60, hit.show.start)
            assertTrue(db.searchGuide(scope, "News", hit.cursor).items.isEmpty())
            val second = scope.copy(playlist = db.playlists().first().id)
            assertTrue(db.timeline(second).items.single().guide.isEmpty())
            assertTrue(db.searchGuide(second, "news", null).items.isEmpty())
            assertEquals(2, db.importGuide(db.playlists().last(), alternate.inputStream(), {}, {}).processed)
            db.publish(PlaylistTarget("First", db.playlists().last()),
                m3u.replace("one", "updated").byteInputStream(), {}, {})
        }
        library().use { db ->
            val list = db.playlists().last()
            val item = db.library(Filter()).items.single()
            assertEquals(now - 60, item.guide.first().start)
            val saved = db.guideSettings(list.id, item.id)
            assertEquals("updated", saved.provider)
            assertEquals("regional", saved.channel)
            assertEquals(-60, saved.minutes)
            db.saveGuideSettings(list.id, item.id, list.revision, null, 0)
            assertTrue(db.library(Filter()).items.single().guide.isEmpty())
            assertTrue(db.searchGuide(GuideRequest(now), "News", null).items.isEmpty())
            db.saveGuideSettings(list.id, item.id, list.revision + 1, "regional", 90)
            assertEquals(now + 9000 - 60, db.library(Filter()).items.single().guide.single().start)
            db.publish(PlaylistTarget(list.name, db.playlists().last()),
                m3u.replace("/1", "/2").byteInputStream(), {}, {})
            db.readableDatabase.rawQuery("SELECT * FROM guide_settings", null).use { assertEquals(0, it.count) }
        }
    }

    @Test fun pendingAssignmentMatchesFirstImportAndOffsetCanUseAutomaticId() {
        library().use { db ->
            db.importPlaylist(m3u.byteInputStream(), {}, {})
            val list = db.playlists().single()
            val id = db.library(Filter()).items.single().id
            db.saveGuideSettings(list.id, id, list.revision, "alias", 0)
            db.importGuide(db.playlists().single(), fixtureGuide("alias", now).inputStream(), {}, {})
            assertEquals(now - 60, db.home().recent.single().guide.first().start)
            db.saveGuideSettings(list.id, id, db.playlists().single().revision, null, 60)
            db.importGuide(db.playlists().single(), fixtureGuide("one", now - 3600).inputStream(), {}, {})
            assertEquals(now - 60, db.home().recent.single().guide.first().start)
            db.changePlaylist(db.playlists().single(), null, false)
            db.readableDatabase.rawQuery("SELECT * FROM guide_settings", null).use { assertEquals(0, it.count) }
        }
    }

    @Test fun dayPickerPreservesLocalClockAcrossSpringForward() {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            val before = time.parse("2026-03-28 15:10")!!.time / 1000
            val tomorrow = guideDays(before)[8]
            assertEquals("2026-03-29 15:10", time.format(Date(tomorrow * 1000)))
            assertEquals(23 * 3600L, tomorrow - before)
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test fun conventionalDeclarationAndUtcTimesWithoutSeconds() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE tv SYSTEM "xmltv.dtd">
            <tv><programme channel="one" start="202601010000" stop="202601010100 -0200">
              <title>New year</title></programme></tv>"""
        assertEquals(1, readGuide(xml.byteInputStream(), {}, {}) { _, show, _ ->
            assertEquals(1767225600L, show.start)
            assertEquals(10800L, show.stop - show.start)
        })
    }

    @Test fun schemaTwoUpgradePreservesPlaylistsAndAllowsGuideImport() {
        library().use { db ->
            db.importPlaylist(m3u.byteInputStream(), {}, {})
            db.writableDatabase.execSQL("DROP TABLE guide_settings")
            db.writableDatabase.execSQL("DROP TABLE programme_search")
            db.writableDatabase.execSQL("DROP INDEX source_groups")
            db.writableDatabase.execSQL("DROP INDEX guide_groups")
            db.writableDatabase.execSQL("DROP TABLE programmes")
            db.writableDatabase.execSQL("DROP INDEX live_providers")
            legacyPlaylists(db.writableDatabase)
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
                    val icon = if (i % 10 == 0) """<icon src="https://images.invalid/$i.png"/>""" else ""
                    out.append("""<programme channel="one" start="$start" stop="$stop"><title>Show $i</title>$icon</programme>""")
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
            val samples = List(50) { index ->
                val request = GuideRequest(now - (size - index * 13) * 60L + 30)
                val started = System.nanoTime()
                val shows = db.timeline(request).items.single().guide
                val elapsed = System.nanoTime() - started
                assertEquals(GUIDE_SHOWS, shows.size)
                assertEquals("Show ${index * 13}", shows.first().title)
                assertEquals(index * 13 % 10 == 0, shows.first().hasArtwork)
                elapsed
            }.sorted()
            println("SQLite guide p95 ${samples[47] / 1000000.0} ms")
            val started = System.nanoTime()
            val found = db.searchGuide(GuideRequest(now), "show ${size - 1}", null)
            println("SQLite guide search ${(System.nanoTime() - started) / 1000000.0} ms")
            assertEquals("Show ${size - 1}", found.items.single().show.title)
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
            assertThrows(CancellationException::class.java) { db.importGuide(row, guide.inputStream(), {}, { throw CancellationException() }) }
            assertThrows(PlaylistTooLarge::class.java) { readGuide(guide.inputStream(), {}, {}, 150) { _, _, _ -> } }
            assertEquals(row, db.playlists().single())
            assertEquals(2, db.home().recent.single().guide.size)
        }
    }
}
