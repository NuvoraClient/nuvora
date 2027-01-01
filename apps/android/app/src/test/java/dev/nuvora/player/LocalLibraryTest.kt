package dev.nuvora.player

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Button
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

// Rebuild the old table because the test engine predates DROP COLUMN.
internal fun removeArtwork(db: SQLiteDatabase) {
    db.execSQL("DROP VIEW IF EXISTS active_items")
    db.execSQL("DROP TRIGGER IF EXISTS delete_lineup")
    for (table in listOf("lineup","lineup_selection","playlist_shows")) db.execSQL("DROP TABLE IF EXISTS $table")
    db.execSQL("DROP INDEX episode_sequence")
    db.execSQL("DROP TRIGGER delete_completion")
    db.execSQL("DROP TABLE completed")
    rebuildItems(db, keepLogo = true)
    db.execSQL("DROP TRIGGER IF EXISTS delete_programme_artwork")
    db.execSQL("DROP TABLE programme_artwork")
}

internal fun removeLiveHistory(db: SQLiteDatabase) {
    removeArtwork(db)
    db.execSQL("DROP TRIGGER delete_live_history")
    db.execSQL("DROP TABLE live_history")
}

internal fun removeLogos(db: SQLiteDatabase) {
    removeLiveHistory(db)
    db.execSQL("DROP TRIGGER delete_channel_logo")
    db.execSQL("DROP TABLE channel_logos")
    rebuildItems(db, keepLogo = false)
}

private fun rebuildItems(db: SQLiteDatabase, keepLogo: Boolean) {
    val logo = if (keepLogo) ",logo" else ""
    val indexes = db.rawQuery("""SELECT sql FROM sqlite_master WHERE tbl_name='playlist_items'
        AND type='index' AND sql IS NOT NULL""", null).use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }
    db.execSQL("""CREATE TABLE legacy_items(playlist INTEGER NOT NULL, media INTEGER NOT NULL,
        title TEXT,kind TEXT,category TEXT,provider TEXT,duration INTEGER${if (keepLogo) ",logo BLOB" else ""},PRIMARY KEY(playlist,media))""")
    db.execSQL("INSERT INTO legacy_items SELECT playlist,media,title,kind,category,provider,duration$logo FROM playlist_items")
    db.execSQL("DROP TABLE playlist_items")
    db.execSQL("ALTER TABLE legacy_items RENAME TO playlist_items")
    indexes.forEach { db.execSQL(it) }
}

internal fun removeChannelOrder(db: SQLiteDatabase) {
    removeLogos(db)
    val statements = db.rawQuery("""SELECT sql FROM sqlite_master WHERE tbl_name='media'
        AND type IN ('trigger','index') AND sql IS NOT NULL AND name NOT IN ('channel_order','live_channel_order','moved_channels')""", null).use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }
    db.execSQL("""CREATE TABLE legacy_media(
        id INTEGER PRIMARY KEY, fingerprint TEXT NOT NULL UNIQUE, address BLOB NOT NULL,
        title TEXT NOT NULL, category TEXT NOT NULL, provider TEXT NOT NULL, kind TEXT NOT NULL,
        duration INTEGER, favorite INTEGER NOT NULL DEFAULT 0, seconds REAL NOT NULL DEFAULT 0,
        revision INTEGER NOT NULL DEFAULT 0, watched INTEGER NOT NULL DEFAULT 0, visible INTEGER NOT NULL DEFAULT 1)""")
    db.execSQL("""INSERT INTO legacy_media SELECT id,fingerprint,address,title,category,provider,
        kind,duration,favorite,seconds,revision,watched,visible FROM media""")
    db.execSQL("DROP TABLE media")
    db.execSQL("ALTER TABLE legacy_media RENAME TO media")
    statements.forEach { db.execSQL(it) }
}

internal fun removeHiddenChannels(db: SQLiteDatabase) {
    removeChannelOrder(db)
    db.execSQL("DROP TRIGGER delete_hidden_channel")
    db.execSQL("DROP TABLE hidden_channels")
}

internal fun removeChannelLabels(db: SQLiteDatabase) {
    removeHiddenChannels(db)
    db.execSQL("DROP TRIGGER delete_channel_label")
    db.execSQL("DROP TRIGGER replace_title")
    db.execSQL("DROP TABLE channel_labels")
}

internal fun removeChannelGroups(db: SQLiteDatabase) {
    removeChannelLabels(db)
    db.execSQL("DROP TABLE media_sequence")
    db.execSQL("DROP TRIGGER delete_channel_memberships")
    db.execSQL("DROP TABLE channel_groups")
    db.execSQL("DROP TABLE channel_group_members")
}

// The SQLite build used by these upgrade fixtures predates ALTER TABLE DROP COLUMN.
internal fun legacyPlaylists(db: SQLiteDatabase) {
    removeChannelGroups(db)
    db.execSQL("ALTER TABLE playlists RENAME TO ranked_playlists")
    db.execSQL("""CREATE TABLE playlists(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL,
        enabled INTEGER NOT NULL DEFAULT 1, revision INTEGER NOT NULL DEFAULT 1,
        quick INTEGER NOT NULL DEFAULT 0, handle TEXT NOT NULL)""")
    db.execSQL("INSERT INTO playlists SELECT id,name,enabled,revision,quick,handle FROM ranked_playlists")
    db.execSQL("DROP TABLE ranked_playlists")
    db.execSQL("CREATE UNIQUE INDEX quick_import ON playlists(quick) WHERE quick=1")
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalLibraryTest {
    @Test fun exitingSourceLookupStopsAfterAnAlreadyAcceptedEpisodeImport() = runBlocking {
        val matches = (1..55).map { ProviderShow(1, "$it", "Westward", "1", "Series") }
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val checks=EpisodeChecks()
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val lookup = launch(kotlinx.coroutines.Dispatchers.IO) {
            checks.initial(WatchTab(Origin.PLAYLIST),matches,Film("test","Westward",true),null,SourceRules()) { show,_ ->
                requests.add(show.ref)
                started.countDown()
                // Simulate a blocking server call that succeeds after dismissal.
                check(finish.await(5, TimeUnit.SECONDS))
            }
        }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            lookup.cancel()
        } finally {
            finish.countDown()
        }
        lookup.join()
        assertTrue(requests.size in 1..2)
        assertTrue(requests.all { it in listOf("1","2") })
    }

    @Test fun directRevisionReleasesOnlyTheReplacedDatabase() {
        val catalog = DirectCatalog(app, { secret }, DebridTransport())
        val first = catalog.library("a", 1, "direct-first")
        val database = first.readableDatabase
        val other = catalog.library("b", 1, "direct-other").readableDatabase
        assertSame(first, catalog.library("a", 1, "direct-first"))
        val next = catalog.library("a", 1, "direct-second").readableDatabase
        assertFalse(database.isOpen)
        assertTrue(other.isOpen)
        assertTrue(next.isOpen)
        catalog.close()
        assertFalse(other.isOpen)
        assertFalse(next.isOpen)
    }

    @Test fun offlineProfilesKeepPinsAndLibrariesSeparateAcrossRestarts() {
        val profiles = LocalProfiles(app)
        profiles.save(null, "Den", "0432")
        val viewer = LocalProfiles(app).list().single { it.name == "Den" }
        assertTrue(viewer.protected)
        assertFalse(profiles.unlock(viewer.id, "4320"))
        assertTrue(profiles.unlock(viewer.id, "0432"))
        LocalLibrary(app, viewer.id) { secret }.use {
            it.importPlaylist(one.byteInputStream(), {}, {})
        }
        library().use { assertTrue(it.playlists().isEmpty()) }
        LocalLibrary(app, viewer.id) { secret }.use { assertEquals(1, it.playlists().size) }
        profiles.save(viewer.id, "Den renamed", null)
        assertFalse(profiles.unlock(viewer.id, ""))
        profiles.save(viewer.id, "Den renamed", "")
        assertTrue(LocalProfiles(app).unlock(viewer.id, ""))
    }

    @Test fun deletingOfflineProfilesClearsOnlyTheirOwnDataAndNeverRecreatesTheDefault() = runBlocking {
        val profiles=LocalProfiles(app)
        profiles.save(null,"Kitchen","4321")
        val kept=profiles.list().single { it.id!="local" }.id
        val prefs=app.getSharedPreferences("addons",0)
        UnifiedStore(app){secret}.use { catalog ->
            FolderStore(app){secret}.use { folders ->
                for(scope in listOf("local",kept)) {
                    prefs.edit().putString(scope,"saved").commit()
                    LocalLibrary(app,scope){secret}.use { it.importPlaylist(one.byteInputStream(), {}, {}) }
                    catalog.library(scope).discover.name("Saved")
                }
                val backups=OfflineBackups(app)
                val dir=java.io.File(app.noBackupFilesDir,"archives").apply { mkdirs() }
                java.io.File(dir,"sample.nuvora").writeText("fixture")
                java.io.File(dir,"other.nuvora").writeText("fixture")
                assertTrue(runCatching{backups.delete("../other.nuvora")}.isFailure)
                backups.delete("sample.nuvora")
                assertEquals(listOf("other.nuvora"),backups.names())
                profiles.remove("local",catalog,folders)
                assertFalse(dir.exists())
                assertFalse(prefs.contains("local"))
                assertTrue(prefs.contains(kept))
                assertFalse(app.getDatabasePath(offlineDatabase("local")).exists())
                assertEquals(1,catalog.library(kept).discover.collections().size)
                assertEquals(0,catalog.library("local").discover.collections().size)
                assertTrue(profiles.unlock(kept,"4321"))
                LocalLibrary(app,kept){secret}.use { assertEquals(1,it.playlists().size) }
                assertTrue(runCatching{profiles.remove("local",catalog,folders)}.isFailure)
                profiles.remove(kept,catalog,folders)
                assertTrue(LocalProfiles(app).list().isEmpty())
                profiles.save(null,"New",null)
                assertFalse(profiles.list().single().id in listOf("local",kept))
            }
        }
    }

    @Test fun seriesMatchesAcrossPagesByIdOrUniqueBareTitleWithoutGuessingRemakes() {
        library().use { db ->
            val rows=(1..51).map { "#EXTINF:-1,A Garden $it\nnuvora-show:$it" }+
                listOf("#EXTINF:-1,Garden\nnuvora-show:52",
                    "#EXTINF:-1 tvg-id=\"tmdb:459\",Another name\nnuvora-show:53",
                    "#EXTINF:-1,Island (1990)\nnuvora-show:54",
                    "#EXTINF:-1,Island\nnuvora-show:55")
            db.publish(PlaylistTarget("Series",parts=4),rows.joinToString("\n").replace("#EXTINF:-1","#EXTINF:-1 nuvora-category=\"10\"").byteInputStream(),{},{})
            val id=db.playlists().single().id
            val film=Film("tt1234567","Garden",true,2019)
            assertEquals("52",db.matchingShows(id,film) {}.single().ref)
            assertEquals("53",db.matchingShows(id,film.copy(tmdb=459)) {}.single().ref)
            assertTrue(db.matchingShows(id,film.copy(title="Island")) {}.isEmpty())
            assertTrue(db.shows(id,"Not present",0).isEmpty())
        }
    }

    @Test fun wholePlaylistSelectsGroupsAndCachesShowsSeparately() {
        library().use { db ->
            fun load(groups: List<String>) {
                val rows=groups.mapIndexed { i,g -> "#EXTINF:-1 group-title=\"$g\",Station\nhttps://media.invalid/live/${i.coerceAtLeast(1)}" }
                val data=rows.joinToString("\n")+"\n#EXTINF:-1 nuvora-category=\"12\" group-title=\"Drama\",Show\nnuvora-show:10\n#EXTINF:42,Movie\n$url"
                db.publish(PlaylistTarget("TV",db.playlists().firstOrNull(),parts=5),data.byteInputStream(),{},{})
            }
            load(listOf("A","B"))
            val row=db.playlists().single()
            assertEquals(2,db.sections(row.id,"live","",0).items.size)
            assertEquals("10",db.shows(row.id,"Show",0).single().ref)
            val item=db.library(Filter()).items.single()
            db.favorite(item.id,true)
            var revision=db.chooseGroup(row.id,row.revision,"live","n:A",false)
            assertTrue(db.library(Filter()).items.single().favorite)
            db.chooseGroup(row.id,revision,"live","n:B",false)
            assertTrue(db.library(Filter()).items.isEmpty())
            load(listOf("A","B","C"))
            assertTrue(db.library(Filter()).items.isEmpty())
            revision=db.playlists().single().revision
            db.chooseGroup(row.id,revision,"live",null,true)
            assertEquals(2,db.library(Filter()).items.size)
            assertTrue(db.library(Filter()).items.first { it.id==item.id }.favorite)
        }
    }

    @Test fun changingGroupsAndDeletingAPlaylistPreservesSharedStations() {
        library().use { db ->
            fun add(name:String,extra:String="") {
                val line="#EXTINF:-1 group-title=\"News\",$name\nhttps://media.invalid/live/shared"
                db.publish(PlaylistTarget(name),(line+extra).byteInputStream(),{}, {})
            }
            add("First","\n#EXTINF:-1 group-title=\"Local\",Other\nhttps://media.invalid/live/only")
            add("Second")
            val first=db.playlists().single { it.name=="First" }
            val station=db.library(Filter()).items.first()
            db.favorite(station.id,true)
            val revision=db.chooseGroup(first.id,first.revision,"live","n:News",false)
            assertEquals(listOf("Second","Other"),db.library(Filter()).items.map { it.title })
            db.chooseGroup(first.id,revision,"live",null,true)
            assertEquals("First",db.library(Filter()).items.first().title)
            db.changePlaylist(db.playlists().single { it.id==first.id },null,false)
            val last=db.library(Filter()).items.single()
            assertTrue(last.favorite)
            assertEquals("Second",last.title)
            assertEquals(station.id,last.id)
        }
    }

    private val app get() = RuntimeEnvironment.getApplication()
    private val secret = KeyGenerator.getInstance("AES").generateKey()
    private fun library() = LocalLibrary(app) { secret }
    private val url = "https://media.invalid/movie/1?token=synthetic-secret"
    private val one = "#EXTM3U\n#EXTINF:25 group-title=\"Classics\",Northern Lights\n$url"
    private fun many(count: Int) = buildString {
        repeat(count) {
            appendLine("#EXTINF:30,Movie $it")
            appendLine("https://media.invalid/movie/$it")
        }
    }

    @Test fun episodeOrderSurvivesRestartAndRechecksMembershipAndWatchedState() {
        fun episode(season: Int, number: Int, show: String = "7", host: String = "media") =
            """#EXTINF:60 series-id="$show" season="$season" episode="$number",Part $number
                |https://$host.invalid/series/$show/$season/$number.mp4""".trimMargin()
        val first = listOf(episode(2, 10), episode(2, 3), episode(2, 5, "8"),
            episode(2, 4, host = "other"), episode(2, -1)).joinToString("\n")
        val ten = library().use { local ->
            local.importPlaylist(first.byteInputStream(), {}, {})
            local.publish(PlaylistTarget("Final"), episode(10, 1).byteInputStream(), {}, {})
            val items = local.library(Filter("episode")).items
            assertNull(local.episode(items[4], null).episodes!!.next)
            val item = items.first()
            val order = local.episode(item, null).episodes!!
            assertEquals(items[1].id, order.previous!!.id)
            assertEquals(listOf(2 to 3,2 to 10,10 to 1),
                local.episodes(item.id,order.playlist,0).map { it.season to it.episode })
            assertEquals(10, order.next!!.season)
            assertEquals(1, order.next.episode)
            assertEquals(412, assertThrows(ServerError::class.java) {
                local.episode(item.copy(title = "Stale"), null)
            }.status)
            local.save(item.id, Position(3.0, 0))
            assertEquals(.05f, local.episodes(item.id,order.playlist,0).single { it.id==item.id }.fraction)
            local.save(item.id, Position(0.0, 1, true))
            assertEquals(1f, local.episodes(item.id,order.playlist,0).single { it.id==item.id }.fraction)
            item
        }
        library().use { local ->
            val list = local.library(Filter("episode")).items
            val order = local.episode(list.first(), null).episodes!!
            val step = EpisodeStep(ten.id, order.playlist, true)
            val last = list.last()
            assertTrue(list.first().watched)
            assertTrue(local.home().ongoing.isEmpty())
            assertEquals(Position(0.0, 2, true), local.stream(ten.id).position)
            assertThrows(IllegalStateException::class.java) { local.save(ten.id, Position(7.0, 1)) }
            assertNull(local.episode(last, order.next!!.playlist, step).episodes!!.next)
            local.save(ten.id, Position(0.0, 2))
            assertFalse(local.library(Filter()).items.first().watched)
            local.importPlaylist(episode(3, 1).byteInputStream(), {}, {})
            assertEquals(412, assertThrows(ServerError::class.java) {
                local.episode(last, order.next.playlist, step)
            }.status)
            val row = local.playlists().single { it.name == "Final" }
            local.changePlaylist(row, row.name, false)
            assertThrows(ServerError::class.java) { local.episode(last, row.id) }
            local.save(ten.id, Position(0.0, 3, true))
            local.clearHistory()
            assertEquals(Position(0.0, 5), local.stream(ten.id).position)
        }
    }

    @Test fun liveHistoryUpgradesPagesAndClearsHiddenVisitsWithoutChangingMovieProgress() {
        val stations = (1..52).joinToString("\n") { "#EXTINF:-1,Station $it\nhttps://media.invalid/tv/$it" }
        library().use { local ->
            local.importPlaylist("$one\n$stations".byteInputStream(), {}, {})
            local.played(1)
            local.save(1, Position(8.5, 0))
            local.favorite(2, true)
            local.played(2)
            removeLiveHistory(local.writableDatabase)
            local.writableDatabase.version = 11
        }
        library().use { local ->
            assertEquals(2, local.home().liveHistory.single().id)
            for (id in 3..53) local.played(id, live = true)
            local.played(2, live = true)
        }
        library().use { local ->
            val filter = Filter("liveHistory")
            val recent = local.home().liveHistory
            assertEquals(10, recent.size)
            assertEquals(listOf(2, 53), recent.take(2).map { it.id })
            val first = local.library(filter)
            val last = local.library(filter.copy(after = requireNotNull(first.next)))
            assertEquals(listOf(2) + (53 downTo 3), (first.items + last.items).map { it.id })
            assertNull(last.next)
            assertEquals(2, local.library(filter.copy(query = "Station", playlist = local.playlists().single().id)).items.first().id)
            local.hideChannel(2, null, null)
            assertEquals(53, local.home().liveHistory.first().id)
            local.clearLiveHistory()
            local.restoreHidden(local.hiddenEntries().items.single().id)
            assertTrue(local.library(filter).items.isEmpty())
            assertEquals(2, local.home().favorites.single().id)
            val movie = local.home().history.single()
            assertEquals(8.5, movie.seconds, 0.001)
            assertEquals(movie, local.home().ongoing.single())
            local.played(3, live = true)
            local.clearHistory()
            assertTrue(local.home().liveHistory.isEmpty())
        }
    }

    @Test fun mergeKeepsIdentityFavoritesProgressAndThemeAcrossReopens() {
        library().use { local ->
            assertNull(local.home().featured)
            assertNull(local.origin)
            local.importPlaylist(one.byteInputStream(), {}, {})
            val item = local.library(Filter("vod","nOrTh cla")).items.single()
            assertTrue(local.home().history.isEmpty())
            local.favorite(item.id, true)
            local.played(item.id)
            local.save(item.id, Position(8.5, 0))
            local.setTheme("oled")
        }
        library().use { local ->
            assertEquals("oled", local.me().theme)
            val rename = one.replace("Northern Lights", "Aurora").replace(":25 ",":40 ")
            local.importPlaylist(rename.byteInputStream(), {}, {})
            val movie = local.library(Filter()).items.single()
            assertEquals("Aurora", movie.title)
            assertEquals(40, movie.duration)
            assertEquals(movie, local.home().favorites.single())
            assertEquals(movie, local.home().ongoing.single())
            assertEquals(movie, local.home().history.single())
            assertTrue(local.library(Filter(query = "Northern")).items.isEmpty())
            assertEquals(movie, local.library(Filter(query = "Aur")).items.single())
            assertTrue(local.library(Filter(query = "!!!")).items.isEmpty())
            assertEquals(Position(8.5, 1), local.stream(movie.id).position)
            assertEquals(url, local.stream(movie.id).url)
            assertThrows(IllegalStateException::class.java) { local.save(movie.id, Position(0.0, 0)) }
            local.save(movie.id, Position(0.0, 1))
            assertTrue(local.home().ongoing.isEmpty())
            assertEquals(1, local.home().history.size)
        }
        assertFalse(app.getDatabasePath("standalone.db").readBytes().toString(Charsets.ISO_8859_1)
            .contains("synthetic-secret"))
    }

    @Test fun encryptedAddressesCannotBeSwappedBetweenTitles() {
        library().use { local ->
            local.importPlaylist(many(2).byteInputStream(), {}, {})
            local.writableDatabase.execSQL("UPDATE media SET address=(SELECT address FROM media WHERE id=2) WHERE id=1")
            assertThrows(java.security.GeneralSecurityException::class.java) { local.stream(1) }
        }
        LocalLibrary(app) { KeyGenerator.getInstance("AES").generateKey() }.use { other ->
            assertThrows(java.security.GeneralSecurityException::class.java) { other.stream(2) }
        }
    }

    @Test fun cancellationPreservesOnlyCompleteBatchesAndPagingIsStable() {
        library().use { local ->
            var committed = 0
            val data = many(525)
            assertThrows(CancellationException::class.java) {
                local.importPlaylist(data.byteInputStream(), { committed = it }) {
                    if (committed >= 250) throw CancellationException()
                }
            }
            assertEquals(250, committed)
            assertEquals("Movie 249", local.home().recent.first().title)
            assertEquals(ImportSummary(525, 0), local.importPlaylist(data.byteInputStream(), {}, {}))
            var page = local.library(Filter("vod"))
            val ids = mutableSetOf<Int>()
            while (true) {
                assertTrue(page.items.size <= 50)
                for (title in page.items) assertTrue(ids.add(title.id))
                page = local.library(Filter("vod", after = page.next ?: break))
            }
            assertEquals(525, ids.size)
            ids.take(51).forEach { local.played(it) }
            val latest = local.library(Filter("history"))
            assertEquals(51, latest.items.first().id)
            val last = local.library(Filter("history", after = requireNotNull(latest.next)))
            assertEquals(1, last.items.single().id)
        }
    }

    @Test fun namedRefreshWritesOnlyChangedMediaAndKeepsTheLastDuplicate() {
        library().use { local ->
            val other = one.replace("Northern Lights", "Unchanged").replace("/movie/1", "/movie/2")
            fun publish(data: String) {
                val target = PlaylistTarget("Catalog", local.playlists().singleOrNull())
                local.publish(target, data.byteInputStream(), {}, {})
            }
            publish("$one\n$other")
            val original = local.library(Filter()).items
            local.writableDatabase.execSQL("""CREATE TEMP TRIGGER reject_update BEFORE UPDATE ON media
                WHEN old.title='Unchanged' BEGIN SELECT RAISE(ABORT,'unchanged media rewritten'); END""")
            val revised = one.replace("Northern Lights", "Revised").replace(":25", ":42")
            publish("$one\n$other\n$revised")
            val items = local.library(Filter()).items
            assertEquals(original.map { it.id }, items.map { it.id })
            assertEquals(original.last(), items.last())
            assertEquals("Revised", items.first().title)
            assertEquals(42, items.first().duration)
            assertEquals(items.first().id, local.library(Filter(query = "Revised")).items.single().id)
        }
    }

    @Test fun namedSourcesSurviveFailedRefreshAndShareOnlyMatchingUrls() {
        library().use { local ->
            val first = PlaylistTarget("First")
            local.publish(first, one.byteInputStream(), {}, {})
            val item = local.home().featured!!
            local.favorite(item.id, true)
            local.played(item.id)
            local.save(item.id, Position(8.0, 0))
            val original = local.playlists().single()
            val refresh = first.copy(previous = original)
            assertThrows(InvalidPlaylist::class.java) {
                local.publish(refresh, (many(260) + "#EXT-X-VERSION:4").byteInputStream(), {}, {})
            }
            assertEquals(original, local.playlists().single())
            assertEquals(1, local.library(Filter()).items.size)
            local.changePlaylist(original, "Hidden", false)
            assertNull(local.home().featured)
            assertThrows(IllegalStateException::class.java) { local.stream(item.id) }
            val hidden = local.playlists().single()
            local.publish(PlaylistTarget("Second"), one.replace("Northern Lights", "South").byteInputStream(), {}, {})
            assertEquals("South", local.home().favorites.single().title)
            assertTrue(local.library(Filter(playlist = hidden.id)).items.isEmpty())
            local.changePlaylist(hidden, hidden.name, true)
            val second = local.playlists().first()
            assertEquals("Northern Lights", local.home().favorites.single().title)
            assertEquals("South", local.library(Filter("favorites", "South", playlist = second.id)).items.single().title)
            local.changePlaylist(local.playlists().last(), hidden.name, false)
            assertEquals(8.0, local.home().featured!!.seconds, 0.001)
            assertThrows(ServerError::class.java) { local.changePlaylist(original, null, false) }
            local.publish(PlaylistTarget(hidden.name, local.playlists().last()), many(3).byteInputStream(), {}, {})
            assertEquals(1, local.library(Filter()).items.size)
            val updated = local.playlists().last()
            assertNotEquals(hidden.handle, updated.handle)
            local.changePlaylist(updated, "New", true)
            assertEquals(4, local.library(Filter()).items.size)
            local.changePlaylist(local.playlists().last(), null, false)
            assertEquals(item.id, local.home().history.single().id)
            local.changePlaylist(local.playlists().single(), null, false)
            assertNull(local.home().featured)
            assertTrue(local.library(Filter(query="South")).items.isEmpty())
        }
    }

    @Test fun personalChannelLabelSurvivesUpgradeRefreshAndPlaybackWithoutChangingGuideData() {
        val now = System.currentTimeMillis() / 1000
        val source = "#EXTINF:-1 tvg-id=\"one\" group-title=\"News\",Station\nhttps://media.invalid/local"
        val request = GuideRequest(now)
        val before = library().use { local ->
            local.publish(PlaylistTarget("TV"), source.byteInputStream(), {}, {})
            local.importGuide(local.playlists().single(), fixtureGuide("one", now).inputStream(), {}, {})
            val item = local.timeline(request).items.single()
            local.favorite(item.id, true)
            local.createChannelGroup("Weekend", item.id)
            removeChannelLabels(local.writableDatabase)
            local.writableDatabase.version = 7
            item.copy(favorite = true)
        }
        val id = before.id
        val title = "718 · Nord & Süd"
        library().use { local ->
            val playlist = local.playlists().single()
            val old = local.channelLabel(id, playlist.id)
            assertEquals(ChannelLabel("Station", null, null, 0), old)
            local.saveChannelLabel(id, playlist.id, old.copy(name = "Nord & Süd", number = 718))
            assertEquals(before.copy(title = title), local.timeline(request).items.single())
            assertEquals(playlist, local.playlists().single())
            local.publish(PlaylistTarget("TV", playlist), source.replace("Station", "Regional").byteInputStream(), {}, {})
        }
        library().use { local ->
            val custom = request.copy(customGroup = local.channelGroups().single().id, favorites = true)
            val item = local.timeline(custom).items.single()
            assertEquals(before.copy(title = title), item)
            assertEquals(title, local.searchGuide(custom, "News", null).items.single().channel)
            assertEquals(title, local.home().favorites.single().title)
            for (list in listOf(null, local.playlists().single().id)) {
                for (term in listOf("718", "Regional", "Nord News")) {
                    assertEquals(title, local.library(Filter("live", term, playlist = list)).items.single().title)
                }
            }
            assertEquals("https://media.invalid/local", local.stream(id).url)
            assertTrue(Reminder("local", null, id, before.title, before.guide.first()).matches(item, before.guide.first().start))
            val saved = local.channelLabel(id, null)
            assertEquals(ChannelLabel("Regional", "Nord & Süd", 718, 1), saved)
            local.saveChannelLabel(id, null, saved.copy(name = null, number = null))
            assertEquals("Regional", local.home().favorites.single().title)
            assertTrue(local.library(Filter("live", "Nord")).items.isEmpty())
            assertEquals(2, local.channelLabel(id, null).revision)
        }
    }

    @Test fun channelEditsRejectStaleRevisionsDuplicateNumbersAndHiddenSources() {
        val live = "#EXTINF:-1,Station\nhttps://media.invalid/live"
        library().use { local ->
            local.publish(PlaylistTarget("Films"), live.replace(":-1", ":90").byteInputStream(), {}, {})
            local.publish(PlaylistTarget("TV"), (live + "\n" + live.replace("/live", "/second")).byteInputStream(), {}, {})
            val list = local.playlists().first()
            val request = GuideRequest(0, playlist = list.id)
            val (first, second) = local.timeline(request).items
            val old = local.channelLabel(first.id, list.id)
            fun rejected(code: Int, block: () -> Unit) {
                assertEquals(code, assertThrows(ServerError::class.java) { block() }.status)
            }
            rejected(404) { local.channelLabel(first.id, null) }
            for (bad in listOf(old.copy(name = "bad\nname"), old.copy(name = " "), old.copy(number = 0),
                old.copy(number = 1000000), old.copy(name = "b".repeat(81)))) {
                rejected(400) { local.saveChannelLabel(first.id, list.id, bad) }
            }
            val assigned = old.copy(number = 17)
            local.saveChannelLabel(first.id, list.id, assigned)
            rejected(409) { local.saveChannelLabel(first.id, list.id, old) }
            rejected(409) { local.saveChannelLabel(second.id, list.id, assigned) }
            assertEquals(old, local.channelLabel(second.id, list.id))
            assertEquals("17 · Station", local.timeline(request).items.first().title)
            assertEquals(first.id, local.channelByNumber(request, 17)?.id)
            assertNull(local.channelByNumber(request.copy(playlist = null), 17))
            assertNull(local.channelByNumber(request.copy(group = "Sports"), 17))
            assertNull(local.channelByNumber(request.copy(favorites = true), 17))
            assertNull(local.channelByNumber(request, 1))
            assertEquals("Station", local.library(Filter("vod")).items.single().title)
            assertTrue(local.library(Filter("vod", "17")).items.isEmpty())
            local.changePlaylist(list, "TV", false)
            assertNull(local.channelByNumber(request, 17))
            rejected(404) { local.channelLabel(first.id, list.id) }
            local.changePlaylist(local.playlists().first(), "TV", true)
            assertEquals(17, local.channelLabel(first.id, list.id).number)
            local.changePlaylist(local.playlists().first(), null, false)
            local.changePlaylist(local.playlists().single(), null, false)
            local.importPlaylist(live.byteInputStream(), {}, {})
            val id = local.timeline(GuideRequest(0)).items.single().id
            assertEquals(old, local.channelLabel(id, null))
            local.saveChannelLabel(id, null, assigned)
        }
    }

    @Test fun playlistOrderUpgradesFromFiveAndSurvivesRefreshAndNewImports() {
        val original = library().use { local ->
            local.importPlaylist(one.byteInputStream(), {}, {})
            local.publish(PlaylistTarget("Second"), one.byteInputStream(), {}, {})
            local.publish(PlaylistTarget("Hidden"), one.byteInputStream(), {}, {})
            local.changePlaylist(local.playlists().first(), "Hidden", false)
            val rows = local.playlists()
            legacyPlaylists(local.writableDatabase)
            local.writableDatabase.version = 5
            rows
        }
        val moved = listOf(original.last(), original.first(), original[1])
        library().use { local ->
            assertEquals(original, local.playlists())
            assertEquals(22, local.readableDatabase.version)
            local.reorderPlaylists(original.map { it.id }, moved.map { it.id })
        }
        library().use { local ->
            assertEquals(moved, local.playlists())
            local.importPlaylist(many(2).byteInputStream(), {}, {})
            assertEquals(3, local.playlists().first().entries)
            local.publish(PlaylistTarget("Second", moved.last()), many(1).byteInputStream(), {}, {})
            local.publish(PlaylistTarget("New"), one.byteInputStream(), {}, {})
            assertEquals(listOf("New", "Imported files", "Hidden", "Second"), local.playlists().map { it.name })
            assertEquals(moved.map { it.id }, local.playlists().drop(1).map { it.id })
            local.changePlaylist(moved[1], null, false)
            assertEquals(listOf("New", "Imported files", "Second"), local.playlists().map { it.name })
        }
    }

    @Test fun movingPlaylistsPreservesSharedMetadataViewingStateAndGuideCorrections() {
        val now = System.currentTimeMillis() / 1000
        val station = "#EXTINF:-1 tvg-id=\"station\",News\nhttps://media.invalid/news"
        library().use { local ->
            local.publish(PlaylistTarget("First"), "$one\n$station".byteInputStream(), {}, {})
            val first = local.playlists().single()
            val live = local.library(Filter("live")).items.single().id
            local.saveGuideSettings(first.id, live, first.revision, "regional", -60)
            local.importGuide(local.playlists().single(), fixtureGuide("regional", now + 3600).inputStream(), {}, {})
            val second = one.replace("Northern Lights", "Aurora")
            local.publish(PlaylistTarget("Second"), "$second\n$station".byteInputStream(), {}, {})
            val movie = local.library(Filter("vod")).items.single()
            local.favorite(movie.id, true)
            local.played(movie.id)
            local.save(movie.id, Position(8.5, 0))
            val rows = local.playlists()
            val ids = rows.map { it.id }
            val shelves = local.home()
            val guide = local.timeline(GuideRequest(now)).items.single().guide
            assertEquals(2, guide.size)
            local.reorderPlaylists(ids, ids.reversed())
            assertEquals(rows.reversed(), local.playlists())
            assertEquals(shelves, local.home())
            assertEquals(guide, local.timeline(GuideRequest(now)).items.single().guide)
            assertEquals(-60, local.guideSettings(first.id, live).minutes)
            assertEquals("Northern Lights", local.home().favorites.single().title)
            assertEquals(Position(8.5, 1), local.stream(movie.id).position)
        }
    }

    @Test fun playlistOrderRejectsInvalidAndStaleSnapshotsWithoutPartialChanges() {
        library().use { local ->
            local.importPlaylist(one.byteInputStream(), {}, {})
            local.publish(PlaylistTarget("Second"), one.byteInputStream(), {}, {})
            val ids = local.playlists().map { it.id }
            fun rejected(expected: List<Int>, order: List<Int>, status: Int) {
                val before = local.playlists()
                assertEquals(status, assertThrows(ServerError::class.java) {
                    local.reorderPlaylists(expected, order)
                }.status)
                assertEquals(before, local.playlists())
            }
            rejected(emptyList(), emptyList(), 400)
            rejected(ids, ids.dropLast(1), 400)
            rejected(ids, listOf(ids[0], ids[0]), 400)
            rejected(ids + ids[0], ids + ids[0], 400)
            rejected(ids, listOf(ids[0], 999), 400)
            rejected(listOf(0), listOf(0), 400)
            val oversized = (1..10001).toList()
            rejected(oversized, oversized, 400)
            library().use { other -> other.reorderPlaylists(ids, ids.reversed()) }
            rejected(ids, ids, 409)
            local.publish(PlaylistTarget("Added"), one.byteInputStream(), {}, {})
            rejected(ids.reversed(), ids, 409)
            val current = local.playlists().map { it.id }
            local.changePlaylist(local.playlists().first(), null, false)
            rejected(current, current.reversed(), 409)
        }
    }

    @Test fun playlistOrderRollsBackOnAnInterruptedWrite() {
        library().use { local ->
            local.importPlaylist(one.byteInputStream(), {}, {})
            local.publish(PlaylistTarget("Second"), one.byteInputStream(), {}, {})
            val ids = local.playlists().map { it.id }
            local.writableDatabase.execSQL("""CREATE TRIGGER stop_reorder BEFORE UPDATE OF display_position
                ON playlists WHEN new.display_position=2 BEGIN SELECT RAISE(ABORT,'test failure'); END""")
            assertThrows(android.database.sqlite.SQLiteException::class.java) {
                local.reorderPlaylists(ids, ids.reversed())
            }
            assertEquals(0, local.readableDatabase.compileStatement(
                "SELECT count(display_position) FROM playlists").use { it.simpleQueryForLong() })
        }
    }

    @Test fun standaloneUpgradeCreatesQuickListWithoutLosingProgress() {
        library().use { local ->
            local.importPlaylist(one.byteInputStream(), {}, {})
            local.save(local.home().featured!!.id, Position(2.0,0))
            // Recreate the v1 column layout and preserve its encrypted settings and address.
            val db = local.writableDatabase
            removeChannelGroups(db)
            db.execSQL("DROP TABLE guide_settings")
            db.execSQL("DROP TABLE programme_search")
            db.execSQL("DROP TABLE programmes")
            db.execSQL("DROP TRIGGER delete_title")
            db.execSQL("DROP TABLE playlist_items")
            db.execSQL("DROP TABLE playlists")
            db.execSQL("""CREATE TABLE previous AS SELECT id,fingerprint,address,title,category,provider,
                kind,duration,favorite,seconds,revision,watched FROM media""")
            db.execSQL("DROP TABLE media")
            db.execSQL("ALTER TABLE previous RENAME TO media")
            db.version = 1
        }
        library().use { local ->
            val quick = local.playlists().single()
            assertEquals(1, quick.entries)
            assertEquals(2.0, local.home().featured!!.seconds, 0.001)
            local.changePlaylist(quick, null, false)
            assertNull(local.home().featured)
        }
    }

    @Test fun portalRegistrationAndReferencesAreDeviceAndPlaylistScoped() {
        val endpoint = "https://media.invalid/stalker_portal/server/load.php"
        val mac = "02:00:00:00:01:02"
        for (invalid in listOf("ftp://media.invalid/portal.php", "https://a:b@media.invalid/portal.php",
            "$endpoint?token=bad", "$endpoint#bad", "https://media.invalid/../portal.php")) {
            assertThrows(invalid, Exception::class.java) { Portal(invalid, mac) }
        }
        for (bad in listOf("invalid", "00:00:00:00:00:00", "01:00:00:00:00:00", "$mac; extra")) {
            assertThrows(IllegalArgumentException::class.java) { Portal(endpoint, bad) }
        }
        val category = Choice(Catalog.LIVE, "News", "1")
        val portal = Portal(endpoint, mac)
        val store = PlaylistLinks(app, null, "local") { secret }
        val row = Playlist(9, "News", true, 1, "portal-test", 1)
        store.save(row.handle, portal.serialized(category), portal = true)
        val saved = store.list(listOf(row)).single()
        assertTrue(saved.portal && !saved.xtream)
        assertFalse(saved.toString().contains(mac))
        val (restored, selection) = store.account(saved)
        assertEquals(category, selection)
        assertEquals(portal.serialized(category), restored.serialized(selection))
        assertNotEquals(portal.serialized(category), store.account(saved, fresh = true).first.serialized(selection))
        val ref = "nuvora-portal:1234567890abcdef1234567890abcdef:77"
        assertThrows(PortalUnavailable::class.java) { store.resolve(row.handle, ref) }
        assertThrows(PortalUnavailable::class.java) {
            PlaylistLinks(app, "https://example.invalid", "viewer") { secret }.resolve(row.handle, ref)
        }
        val text = "#EXTINF:-1 tvg-id=\"demo\" group-title=\"News\",Portal News\n$ref"
        library().use { local ->
            assertThrows(InvalidPlaylist::class.java) { local.importPlaylist(text.byteInputStream(), {}, {}) }
            local.publish(PlaylistTarget("News", portal = true), text.byteInputStream(), {}, {})
            val item = local.library(Filter()).items.single()
            assertEquals("live", item.kind)
            assertThrows(PortalUnavailable::class.java) { local.stream(item.id) }
            val stream = local.stream(item.id) { handle, reference ->
                assertEquals(ref, reference)
                assertEquals(local.playlists().single().handle, handle)
                "https://media.invalid/live/77"
            }
            assertEquals("https://media.invalid/live/77", stream.url)
        }
    }

    @Test fun radioDiscoveryStreamsLargeCatalogAndHonorsCancellation() {
        val count = if (System.getenv("NUVORA_LOCAL_BENCH") == "1") 100_000 else 1000
        fun catalog() = android.util.JsonReader(PlaylistStream(sequence {
            yield("[".toByteArray())
            for (n in 1..count) {
                val kind = if (n % 100 == 0) "radio_streams" else "live"
                val comma = if (n == 1) "" else ","
                yield("""$comma{"stream_id":$n,"category_id":${n % 700},"stream_type":"$kind",
                    "stream_icon":"https://ignored.invalid/image.png","name":"Radio TV"}""".toByteArray())
            }
            yield("]".toByteArray())
        }.iterator()).reader())
        val start = System.nanoTime()
        var reads = 0
        val ids = catalog().use { radioCategories(it) { reads++ } }
        println("Radio discovery in $count live entries took ${(System.nanoTime() - start) / 1000000} ms")
        assertEquals(count, reads)
        assertEquals(setOf("0", "100", "200", "300", "400", "500", "600"), ids)
        assertThrows(CancellationException::class.java) {
            catalog().use { radioCategories(it) { throw CancellationException() } }
        }
        fun scan(input: String) = android.util.JsonReader(input.reader()).use { radioCategories(it) {} }
        assertTrue(scan("""[{"stream_type":"live","name":"Radio","category_id":"3","stream_id":4}]""").isEmpty())
        assertThrows(InvalidPlaylist::class.java) { scan("[null]") }
    }

    @Test fun stationRefreshPreservesFavoritesAndNeverCreatesChannelVisitsOrResumePoints() {
        val file = """#EXTINF:-1 radio="true" tvg-id="81" catchup="xc" catchup-days="3" group-title="Music",Night FM
            |https://radio.invalid/live/demo/secret/81.m3u8""".trimMargin()
        library().use { local ->
            local.publish(PlaylistTarget("Stations"), file.byteInputStream(), {}, {})
            val item = local.library(Filter("radio", "Night")).items.single()
            assertFalse(item.canResume)
            local.favorite(item.id, true)
            local.played(item.id)
            assertTrue(local.home().liveHistory.isEmpty())
            assertTrue(local.timeline(GuideRequest(0)).items.isEmpty())
            assertThrows(IllegalStateException::class.java) { local.save(item.id, Position(5.0, 0)) }
        }
        library().use { local ->
            val playlist = local.playlists().single()
            assertTrue(playlist.radioOnly)
            val target = PlaylistTarget(playlist.name, playlist)
            assertThrows(InvalidPlaylist::class.java) {
                local.publish(target, "".byteInputStream(), {}, {})
            }
            assertEquals(playlist, local.playlists().single())
            val mixed = file.replace("Night", "Late") + "\n#EXTINF:-1,Radio TV\nhttps://radio.invalid/live/demo/secret/82.ts"
            local.publish(target, mixed.byteInputStream(), {}, {})
            assertFalse(local.playlists().single().radioOnly)
            val radio = local.library(Filter("radio")).items.single()
            assertTrue(radio.favorite)
            assertEquals("Late FM", radio.title)
            assertEquals("Radio TV", local.timeline(GuideRequest(0)).items.single().title)
        }
    }

    @Test fun xtreamCredentialsStayBoundToTheSelectedSource() {
        val account = Xtream("https://fixture.invalid", "viewer", "fixture-password")
        val item = Choice(Catalog.MOVIES, "Cinema", "1")
        val store = PlaylistLinks(app, null, "local") { secret }
        val row = Playlist(1, "Cinema", true, 1, "version-one", 5)
        store.save(row.handle, account.serialized(item), xtream = true)
        val listed = store.list(listOf(row)).single()
        assertTrue(listed.xtream)
        assertFalse(listed.toString().contains("fixture-password"))
        assertFalse(account.toString().contains("fixture-password"))
        assertEquals(item, Xtream.restore(store.read(row.handle)).second)
        assertFalse(store.list(listOf(row.copy(handle = "new-version"))).single().linked)
        assertThrows(IllegalArgumentException::class.java) { store.read(row.handle) }
        assertThrows(IllegalArgumentException::class.java) { Xtream("ftp://bad.invalid", "user", "password") }
        assertThrows(IllegalArgumentException::class.java) { Xtream("https://bad.invalid", "..", "password") }
    }

    @Test fun remoteLinksAreEncryptedAndBoundToTheDeviceLibrary() {
        val store = PlaylistLinks(app, null, "local") { secret }
        val server = PlaylistLinks(app, "https://example.invalid", "viewer") { secret }
        val row = Playlist(1, "TV", true, 1, "opaque", 5)
        store.save(row.handle, url)
        assertTrue(store.list(listOf(row)).single().linked)
        assertFalse(server.list(listOf(row)).single().linked)
        assertEquals(url, store.read(row.handle))
        store.list(emptyList())
        assertThrows(IllegalArgumentException::class.java) { store.read(row.handle) }
        assertEquals("http://server.invalid/test", playlistUrl("http://server.invalid/test"))
        assertThrows(UnsupportedStream::class.java) { playlistUrl("https://a:b@server.invalid/test") }
    }

    @Test fun namedImportPublishesUniqueChannelsWithoutRebuildingUnrelatedGroups() {
        val count=if(System.getenv("NUVORA_LOCAL_BENCH")=="1") 100_000 else 1000
        fun stations()=PlaylistStream(sequence {
            for(n in 1..count) yield(("#EXTINF:-1 tvg-id=\"$n\" group-title=\"Group ${n%100}\",Station $n\n"+
                "https://media.invalid/live/$n\n").toByteArray())
        }.iterator())
        library().use { local ->
            val start=System.nanoTime()
            val result=local.publish(PlaylistTarget("Stations"),stations(),{}, {})
            val elapsed=(System.nanoTime()-start)/1000000
            println("Named playlist with $count unique channels imported in $elapsed ms")
            assertEquals(ImportSummary(count,0),result.result)
            val row=local.playlists().single()
            assertEquals(count,row.entries)
            val request=GuideRequest(System.currentTimeMillis()/1000,playlist=row.id)
            assertEquals("Group 1",local.guideGroups(request,null).items.first())
            assertEquals("Station $count",local.timeline(request.copy(anchor=count)).items.first().title)
        }
    }

    @Test fun streamLargeLibraryAndSearchTheFinalBatch() {
        val count = if (System.getenv("NUVORA_LOCAL_BENCH") == "1") 100_000 else 1000
        val chunks = object : java.util.Enumeration<java.io.InputStream> {
            private var index = 0
            override fun hasMoreElements() = index < count
            override fun nextElement(): java.io.InputStream {
                val n = ++index
                return "#EXTINF:-1,Station $n\nhttps://media.invalid/live/$n\n".byteInputStream()
            }
        }
        library().use { local ->
            val start = System.nanoTime()
            val summary = java.io.SequenceInputStream(chunks).use {
                local.importPlaylist(it, {}, {})
            }
            val imported = System.nanoTime()
            assertEquals(ImportSummary(count, 0), summary)
            assertEquals(count, local.home().recent.first().id)
            assertEquals(count, local.library(Filter("live", "Station $count")).items.single().id)
            val read = System.nanoTime()
            if (count == 100_000) {
                val samples = List(100) { page ->
                    val before = System.nanoTime()
                    val items = local.library(Filter(kind="live", after=page*50)).items
                    val elapsed = System.nanoTime() - before
                    assertEquals(50, items.size)
                    assertTrue(items.all { it.guide.isEmpty() })
                    assertEquals((page+1)*50, items.last().id)
                    elapsed
                }.sorted()
                println("Empty guide pages median ${samples[49]/1000} us, p95 ${samples[94]/1000} us")
            }
            val group = local.createChannelGroup("Last station", count)
            val filter = GuideRequest(System.currentTimeMillis() / 1000, customGroup = group)
            val startGroup = System.nanoTime()
            assertEquals(count, local.timeline(filter).items.single().id)
            println("Single channel group in $count titles: ${(System.nanoTime() - startGroup)/1000000} ms")
            val channel = local.channelLabel(count, null)
            local.saveChannelLabel(count, null, channel.copy(name = "Mountain TV", number = 918273))
            val search = System.nanoTime()
            assertEquals(count, local.library(Filter("live", "Mountain")).items.single().id)
            assertEquals(count, local.library(Filter("live", "918273")).items.single().id)
            println("Personal name and number searches in $count titles: ${(System.nanoTime() - search)/1000000} ms")
            val lookup = System.nanoTime()
            assertEquals(count, local.channelByNumber(GuideRequest(0), 918273)?.id)
            assertEquals(count, local.channelByNumber(filter, 918273)?.id)
            assertNull(local.channelByNumber(filter, 91827))
            println("Three exact number lookups in $count titles took ${(System.nanoTime() - lookup)/1000} us")
            local.played(count, live = true)
            val infoStart = System.nanoTime()
            assertEquals(count, local.channelInfo(filter, count)?.id)
            assertNull(local.channelInfo(filter, count - 1))
            println("Two scoped channel info reads in $count titles took ${(System.nanoTime() - infoStart)/1000} us")
            val historyStart = System.nanoTime()
            val history = local.library(Filter("liveHistory"))
            val duration = (System.nanoTime() - historyStart)/1000
            assertEquals(count, history.items.single().id)
            println("One recent channel in $count titles took $duration us")
            val startMove = System.nanoTime()
            val last = local.timeline(filter).items.single()
            val live = GuideRequest(0)
            local.moveChannel(last, local.timeline(live).items.first())
            val moved = System.nanoTime()
            assertEquals(count, local.timeline(live).items.first().id)
            assertEquals(count - 1, local.timeline(live.copy(anchor = count - 1)).items.first().id)
            println("Move last of $count to first: ${(moved - startMove)/1000000} ms, read first and anchored pages: ${(System.nanoTime() - moved)/1000000} ms")
            assertEquals(count, local.channelByNumber(live, 918273)?.id)
            local.hideChannel(count)
            assertNull(local.channelByNumber(live, 918273))
            assertTrue(local.library(Filter("liveHistory")).items.isEmpty())
            val hide = System.nanoTime()
            assertTrue(local.timeline(filter).items.isEmpty())
            assertTrue(local.library(Filter("live", "Mountain")).items.isEmpty())
            assertEquals(count, local.hiddenEntries().items.single().media)
            println("Hidden group member, search and review in $count titles: ${(System.nanoTime() - hide)/1000000} ms")
            if (count >= 1025) {
                local.writableDatabase.execSQL("""INSERT INTO channel_logos(media,revision,pixels)
                    SELECT id,1,zeroblob(24576) FROM media WHERE id<=1024""")
                val image = logoBitmap(ByteArray(24576))
                val error = assertThrows(ServerError::class.java) {
                    local.saveLogo(1025, null, ChannelLogo(0, image, null))
                }
                assertEquals(422, error.status)
                val before = System.nanoTime()
                val titles = local.library(Filter("live")).items
                assertEquals(50, titles.count { it.logo != null })
                println("Read 50 logos in $count channels: ${(System.nanoTime() - before)/1000000} ms")
                local.saveLogo(1, null, ChannelLogo(1, image, null))
                local.saveLogo(1, null, ChannelLogo(2, null, null))
                local.saveLogo(1025, null, ChannelLogo(0, image, null))
            }
            println("Local titles $count, import ${(imported - start)/1000000} ms, Home and search ${(read - imported)/1000000} ms")
        }
    }

    @Test fun failedTimeshiftReleasesTheOnlySlotAndAllowsOrdinaryPlayback() {
        val station = "#EXTINF:-1 nuvora-connections=\"1\",Station\nhttps://media.invalid/live/test.m3u8"
        val item = library().use {
            it.importPlaylist(station.byteInputStream(), {}, {})
            it.library(Filter()).items.single()
        }
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        await<Screen.Welcome>(model)
        model.openLocal()
        await<Screen.Home>(model)
        model.play(item)
        model.shift(await<Screen.Playing>(model))
        val buffer = await<Screen.Playing>(model)
        assertTrue(buffer.timeshift)
        model.timeshiftFailed(buffer, RecordingStatus.FULL)
        assertEquals(R.string.rec_full, await<Screen.Tuning>(model).error)
        model.play(item)
        val ordinary = await<Screen.Playing>(model)
        assertFalse(ordinary.timeshift)
        model.timeshiftFailed(buffer, RecordingStatus.INTERRUPTED)
        assertSame(ordinary, model.screen.value)
        model.reload()
        await<Screen.Home>(model)
        model.exitLocal()
    }

    private inline fun <reified T : Screen> await(model: LibraryModel): T {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            val screen = model.screen.value
            if (screen is T) return screen
            Thread.sleep(10)
        }
        error("Unexpected state " + model.screen.value.javaClass.simpleName)
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun imagePickerPreviewsAndSavesOnlyForTheOriginalEditor() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        library().use { it.importPlaylist("https://media.invalid/live/1".byteInputStream(), {}, {}) }
        Robolectric.buildActivity(MainActivity::class.java).create().use { controller ->
            val activity = controller.get()
            ViewModelProvider(activity, viewModelFactory { initializer { model } })[LibraryModel::class.java]
            controller.start().resume().visible()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            fun click(label: String) {
                shadowOf(Looper.getMainLooper()).idle()
                root.descendants.filterIsInstance<Button>().single { it.text == label }.performClick()
            }
            await<Screen.Welcome>(model)
            model.openLocal()
            await<Screen.Home>(model)
            model.openGuide()
            val first = await<Screen.Timeline>(model).page.items.single()
            model.editLogo(first)
            await<Screen.LogoEditor>(model)
            click("Choose image")
            val request = shadowOf(activity).nextStartedActivityForResult.intent
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.action)
            val uri = Uri.parse("content://fixture/selected.png")
            shadowOf(activity.contentResolver).registerInputStream(uri, logoDocument().inputStream())
            shadowOf(activity).receiveResult(request, Activity.RESULT_OK, Intent().setData(uri))
            for (attempt in 1..300) {
                shadowOf(Looper.getMainLooper()).idle()
                if ((model.screen.value as? Screen.LogoEditor)?.changed == true) break
                Thread.sleep(10)
            }
            assertTrue(await<Screen.LogoEditor>(model).changed)
            library().use { assertNull(it.channelLogo(first.id, null).image) }
            click("Save")
            val saved = await<Screen.Timeline>(model).page.items.single()
            assertNotNull(saved.logo)
            val withLogo = await<Screen.Timeline>(model)
            runBlocking { model.refreshGuide(withLogo) { true } }
            assertSame(withLogo, model.screen.value)
            model.editLogo(saved)
            await<Screen.LogoEditor>(model)
            assertTrue(model.startLogoPick())
            model.cancelLogo()
            model.finishLogoPick { error("stale image opened") }
            assertEquals(saved, await<Screen.Timeline>(model).page.items.single())
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun subtitleActionOpensSystemPickerAndHandlesCancellationAndUnreadableFiles() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        library().use { it.importPlaylist(one.byteInputStream(), {}, {}) }
        Robolectric.buildActivity(MainActivity::class.java).create().use { controller ->
            val activity = controller.get()
            ViewModelProvider(activity, viewModelFactory { initializer { model } })[LibraryModel::class.java]
            controller.start().resume().visible()
            await<Screen.Welcome>(model)
            model.openLocal()
            await<Screen.Home>(model)
            model.search("vod", "")
            val library = await<Screen.Library>(model)
            fun select(): Intent {
                shadowOf(Looper.getMainLooper()).idle()
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                val list = root.descendants.filterIsInstance<android.widget.ListView>().single()
                list.performItemClick(list.getChildAt(0), 0, 0)
                val dialog = ShadowAlertDialog.getLatestAlertDialog()
                val view = dialog.window!!.decorView as ViewGroup
                view.descendants.filterIsInstance<Button>().single { it.text == "Play with subtitle file" }.performClick()
                val intent = shadowOf(activity).nextStartedActivityForResult.intent
                assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
                return intent
            }
            val request = select()
            controller.pause().stop().restart().start().resume()
            shadowOf(activity).receiveResult(request, Activity.RESULT_CANCELED, Intent())
            assertSame(library, await<Screen.Library>(model))
            val uri = Uri.parse("content://fixture/selected.srt")
            shadowOf(activity.contentResolver).registerInputStream(uri, "invalid".byteInputStream())
            shadowOf(activity).receiveResult(select(), Activity.RESULT_OK, Intent().setData(uri))
            assertSame(library, await<Screen.Library>(model))
            assertEquals(activity.getString(R.string.subtitle_invalid),
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
            assertTrue(activity.contentResolver.persistedUriPermissions.isEmpty())
        }
    }

    @Test fun stoppingWhileReadingSubtitlesCancelsPlaybackAndClosesTheStream() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        library().use { it.importPlaylist(one.byteInputStream(), {}, {}) }
        await<Screen.Welcome>(model)
        model.openLocal()
        val movie = await<Screen.Home>(model).shelves.recent.single()
        assertFalse(model.startSubtitlePick(movie.copy(id = 123)))
        assertTrue(model.startSubtitlePick(movie))
        val reading = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val closed = CountDownLatch(1)
        model.finishSubtitlePick {
            object : java.io.ByteArrayInputStream("1\n00:00:00,000 --> 00:00:10,000\nHello".toByteArray()) {
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    reading.countDown()
                    resume.await(5, TimeUnit.SECONDS)
                    return super.read(bytes, offset, length)
                }
                override fun close() { closed.countDown() }
            }
        }
        try {
            await<Screen.OpeningPlayback>(model)
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            model.stopPlayer()
            await<Screen.Home>(model)
        } finally {
            resume.countDown()
        }
        assertTrue(closed.await(5, TimeUnit.SECONDS))
        assertEquals(movie, await<Screen.Home>(model).shelves.recent.single())
        model.exitLocal()
    }

    @Test fun subtitleResultsStayWithTheOriginalEpisodeAndLibrary() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        val entries = "$one\n#EXTINF:60,Episode\nhttps://media.invalid/series/2"
        library().use {
            it.importPlaylist(entries.byteInputStream(), {}, {})
            it.save(2, Position(8.5, 0))
        }
        await<Screen.Welcome>(model)
        model.openLocal()
        val episode = await<Screen.Home>(model).shelves.ongoing.single()
        assertEquals("episode", episode.kind)
        for (kind in listOf("live", "radio", "replay")) {
            assertFalse(model.startSubtitlePick(episode.copy(kind = kind)))
        }
        assertTrue(model.startSubtitlePick(episode))
        assertFalse(model.startSubtitlePick(episode))
        var closed = false
        model.finishSubtitlePick {
            object : java.io.ByteArrayInputStream("WEBVTT\n\n00:01.000 --> 00:45.000\nHello".toByteArray()) {
                override fun close() { closed = true; super.close() }
            }
        }
        val playing = await<Screen.Playing>(model)
        assertTrue(closed)
        assertEquals(episode.id, playing.title?.id)
        assertEquals(8.5, playing.stream.position.seconds, 0.0)
        assertNotNull(playing.subtitle)
        model.resume()
        assertSame(playing.subtitle, await<Screen.Playing>(model).subtitle)
        model.home()
        assertTrue(model.startSubtitlePick(await<Screen.Home>(model).shelves.ongoing.single()))
        model.search("vod", "")
        val movie = await<Screen.Library>(model).page.items.single()
        model.finishSubtitlePick { error("stale result opened") }
        model.play(movie)
        assertNull(await<Screen.Playing>(model).subtitle)
        model.home()
        assertTrue(model.startSubtitlePick(await<Screen.Home>(model).shelves.ongoing.single()))
        model.exitLocal()
        model.openLocal()
        val fresh = await<Screen.Home>(model)
        model.finishSubtitlePick { error("opened file after switching libraries") }
        assertSame(fresh, model.screen.value)
        model.exitLocal()
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun localFilePickerReadsTheSelectedDocumentAndHistoryNeedsConfirmation() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        Robolectric.buildActivity(MainActivity::class.java).create().use { controller ->
            val activity = controller.get()
            ViewModelProvider(activity, viewModelFactory { initializer { model } })[LibraryModel::class.java]
            controller.start().resume().visible()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            fun idle() = shadowOf(Looper.getMainLooper()).idle()
            fun click(text: String) {
                idle()
                root.descendants.filterIsInstance<Button>().single { it.text == text }.performClick()
                idle()
            }
            fun respond(button: Int) {
                ShadowAlertDialog.getLatestAlertDialog().getButton(button).performClick()
                idle()
            }
            fun openSettings() {
                idle()
                val member = (model.screen.value as Screen.Home).member
                val label = activity.getString(R.string.account_menu,member.profileName ?: member.name)
                val icon = root.descendants.filterIsInstance<Button>().single { it.contentDescription == label }
                assertTrue(icon.isShown)
                assertTrue(icon.performClick())
                idle()
            }
            await<Screen.Welcome>(model)
            click("Offline mode")
            await<Screen.Home>(model)
            openSettings()
            assertFalse(root.descendants.filterIsInstance<Button>().any { it.text in listOf("Import M3U","Collections","Radio") })
            root.descendants.single { it.contentDescription=="Live TV" }.performClick()
            click("Playlists")
            await<Screen.Playlists>(model)
            click("Import M3U")
            respond(DialogInterface.BUTTON_POSITIVE)
            val request = shadowOf(activity).nextStartedActivityForResult.intent
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.action)
            val uri = Uri.parse("content://fixture/playlist.m3u")
            shadowOf(activity.contentResolver).registerInputStream(uri, one.byteInputStream())
            shadowOf(activity).receiveResult(request, Activity.RESULT_OK, Intent().setData(uri))
            assertEquals(ImportSummary(1,0), await<Screen.Imported>(model).result)
            click("Reload")
            val title = requireNotNull(await<Screen.Home>(model).shelves.featured)
            library().use { local ->
                local.favorite(title.id, true)
                local.played(title.id)
                local.save(title.id, Position(4.5, 0))
                local.importPlaylist("https://media.invalid/tv/1".byteInputStream(), {}, {})
                local.played(local.library(Filter("live")).items.single().id, live = true)
            }
            model.home()
            assertEquals(1, await<Screen.Home>(model).shelves.liveHistory.size)
            idle()
            root.descendants.filterIsInstance<Button>().single {
                it.contentDescription == "See all Recent channels"
            }.performClick()
            assertEquals(1, await<Screen.Library>(model).page.items.size)
            click("Clear live history")
            respond(DialogInterface.BUTTON_NEGATIVE)
            assertEquals(1, await<Screen.Library>(model).page.items.size)
            click("Clear live history")
            respond(DialogInterface.BUTTON_POSITIVE)
            assertTrue(await<Screen.Library>(model).page.items.isEmpty())
            model.home()
            assertTrue(await<Screen.Home>(model).shelves.history.single().favorite)
            fun clear(button: Int) {
                if((model.screen.value as Screen.Home).settingsPage==null){
                    openSettings()
                    root.descendants.single { it.contentDescription=="System" }.performClick()
                }
                click("Clear history")
                respond(button)
            }
            clear(DialogInterface.BUTTON_NEGATIVE)
            assertEquals(1, await<Screen.Home>(model).shelves.ongoing.size)
            clear(DialogInterface.BUTTON_POSITIVE)
            val shelves = await<Screen.Home>(model).shelves
            assertTrue(shelves.ongoing.isEmpty() && shelves.history.isEmpty())
            assertEquals(0.0, shelves.favorites.single().seconds, 0.001)
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvChannelEditorRestoresGridFocusAndHandlesReservedNumbers() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        library().use { local ->
            val playlist = "#EXTINF:-1,One\nhttps://media.invalid/1\n#EXTINF:-1,Two\nhttps://media.invalid/2"
            local.importPlaylist(playlist.byteInputStream(), {}, {})
            local.saveChannelLabel(2, null, local.channelLabel(2, null).copy(number = 2))
        }
        Robolectric.buildActivity(MainActivity::class.java).create().use { controller ->
            val activity = controller.get()
            ViewModelProvider(activity, viewModelFactory { initializer { model } })[LibraryModel::class.java]
            controller.start().resume().visible()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            fun idle() = shadowOf(Looper.getMainLooper()).idleFor(80, java.util.concurrent.TimeUnit.MILLISECONDS)
            fun grid() = root.descendants.filterIsInstance<GuideGrid>().single()
            fun edit() {
                assertTrue(grid().performLongClick())
                idle()
                val details = ShadowAlertDialog.getLatestAlertDialog().window!!.decorView as ViewGroup
                details.descendants.filterIsInstance<Button>().single { it.text == "Edit channel" }.performClick()
                await<Screen.ChannelEditor>(model)
                idle()
            }
            await<Screen.Welcome>(model)
            model.openLocal()
            await<Screen.Home>(model)
            model.openGuide()
            await<Screen.Timeline>(model)
            idle()
            edit()
            val name = root.descendants.filterIsInstance<EditText>().first()
            assertTrue(name.hasFocus())
            name.setText("Evening")
            val number = name.focusSearch(View.FOCUS_DOWN) as EditText
            number.requestFocus()
            number.setText("2")
            val save = number.focusSearch(View.FOCUS_DOWN) as Button
            assertEquals("Save", save.text)
            save.performClick()
            for (attempt in 1..300) {
                idle()
                if ((model.screen.value as? Screen.ChannelEditor)?.notice != null) break
                Thread.sleep(10)
            }
            assertEquals(R.string.number_in_use, (model.screen.value as Screen.ChannelEditor).notice)
            idle()
            val retry = root.descendants.filterIsInstance<EditText>().last()
            assertTrue(retry.hasFocus())
            assertEquals("2", retry.text.toString())
            retry.setText("718")
            retry.focusSearch(View.FOCUS_DOWN).performClick()
            assertEquals("718 · Evening", await<Screen.Timeline>(model).page.items.first().title)
            idle()
            assertTrue(grid().hasFocus())
            edit()
            root.descendants.filterIsInstance<Button>().single { it.text == "Reset" }.performClick()
            root.descendants.filterIsInstance<Button>().single { it.hasFocus() }.performClick()
            assertEquals("One", await<Screen.Timeline>(model).page.items.first().title)
        }
    }

    @Test fun backgroundGuideReadsRespectNavigationAndCheckSelectionBeforePlayback() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        await<Screen.Welcome>(model)
        library().use { writer ->
            val playlist = (1..15).joinToString("\n") {
                "#EXTINF:-1 tvg-id=\"id$it\" group-title=\"News\",Station $it\nhttps://media.invalid/$it"
            }
            writer.importPlaylist(playlist.byteInputStream(), {}, {})
            model.openLocal()
            await<Screen.Home>(model)
            model.openGuide()
            val first = await<Screen.Timeline>(model)
            val chosen = first.page.items[2]
            first.position.apply { row = 2; channel = chosen.id }
            val now = first.position.time
            fun refresh(visible: Screen.Timeline) = runBlocking { model.refreshGuide(visible) { true } }
            refresh(first)
            assertSame(first, model.screen.value)
            val list = writer.playlists().single()
            writer.importGuide(list, fixtureGuide("id3", now).inputStream(), {}, {})
            runBlocking {
                // Both the grid and the model run on the caller thread. Move before dispatch resumes.
                launch(start = CoroutineStart.UNDISPATCHED) { model.refreshGuide(first) { true } }
                first.position.time += 60
            }
            assertSame(first, model.screen.value)
            var checks = 0
            runBlocking { model.refreshGuide(first) { ++checks == 1 } }
            assertEquals(2, checks)
            assertSame(first, model.screen.value)
            refresh(first)
            val updated = model.screen.value as Screen.Timeline
            assertEquals("Forecast", updated.page.items[2].programmeAt(updated.position.time)?.title)
            assertEquals(chosen.id, updated.position.channel)
            val last = writer.timeline(updated.position.request.copy(after = 12)).items.last()
            writer.moveChannel(updated.page.items[2], last)
            refresh(updated)
            val moved = model.screen.value as Screen.Timeline
            assertEquals(chosen.id, moved.page.items.single().id)
            assertEquals(chosen.id, moved.position.channel)
            assertEquals(now + 60, moved.position.time)
            assertNull(moved.notice)
            writer.hideChannel(chosen.id)
            model.play(moved.page.items.single())
            refresh(moved)
            val lost = await<Screen.Timeline>(model)
            assertEquals(R.string.guide_selection_lost, lost.notice)
            assertTrue(lost.page.items.isNotEmpty())
            assertTrue(lost.page.items.none { it.id == chosen.id })
            assertEquals(now + 60, lost.position.time)
            refresh(lost)
            assertSame(lost, model.screen.value)
            model.home()
            val home = await<Screen.Home>(model)
            refresh(lost)
            assertSame(home, model.screen.value)
            assertTrue(home.shelves.liveHistory.isEmpty())
        }
    }

    @Test fun removedStationCannotFallThroughToAnotherPlaylistOrStartItsNeighbour() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        await<Screen.Welcome>(model)
        library().use { writer ->
            val one = "#EXTINF:-1,One\nhttps://media.invalid/one"
            val two = "#EXTINF:-1,Two\nhttps://media.invalid/two"
            writer.publish(PlaylistTarget("Both"), "$one\n$two".byteInputStream(), {}, {})
            writer.publish(PlaylistTarget("Other"), one.byteInputStream(), {}, {})
            model.openLocal()
            await<Screen.Home>(model)
            model.playlists()
            val both = await<Screen.Playlists>(model).rows.single { it.name == "Both" }
            model.openGuide(both)
            val original = await<Screen.Timeline>(model)
            val channel = original.page.items.first()
            original.position.channel = channel.id
            writer.publish(PlaylistTarget("Both", both), two.byteInputStream(), {}, {})
            assertNotNull(writer.channelInfo(GuideRequest(0), channel.id))
            model.play(channel)
            val updated = await<Screen.Timeline>(model)
            assertEquals(R.string.guide_selection_lost, updated.notice)
            assertEquals("Two", updated.page.items.single().title)
            assertEquals(both.id, updated.position.playlist)
            assertNull(updated.position.channel)
        }
    }

    @Test fun filteredRefreshNeverWidensAnEmptySelectionAndFindsNewMatches() {
        library().use { local ->
            local.importPlaylist((1..2).joinToString("\n") {
                "#EXTINF:-1 group-title=\"News\",Station $it\nhttps://media.invalid/$it"
            }.byteInputStream(), {}, {})
            local.createChannelGroup("Evening", null)
            local.setChannelGroup(local.channelGroups(1).single(), 1, true)
            local.favorite(1, true)
            local.favorite(2, true)
            val position = GuidePosition(playlist = local.playlists().single().id, group = "News",
                favorites = true, custom = local.channelGroups(null).single(), channel = 1)
            val member = local.me()
            assertEquals(1, local.guidePage(position, member).page.items.single().id)
            local.favorite(1, false)
            val lost = local.guidePage(position, member)
            assertTrue(lost.page.items.isEmpty())
            assertEquals(position.copy(channel = null), lost.position)
            assertEquals(R.string.guide_selection_lost, lost.notice)
            local.setChannelGroup(local.channelGroups(2).single(), 2, true)
            val recovered = local.guidePage(lost.position, member)
            assertEquals(2, recovered.page.items.single().id)
            assertNull(recovered.notice)
        }
    }

    @Test fun typingInPlaylistSearchKeepsEditorAndCursorAcrossEmptyAndMatchingPages() {
        library().use { it.importPlaylist(many(20).byteInputStream(), {}, {}) }
        val model = LibraryModel(app, SessionStore(app,secret), {secret}, {secret})
        await<Screen.Welcome>(model)
        model.openLocal()
        await<Screen.Home>(model)
        model.search("vod","")
        val screen=await<Screen.Library>(model)
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity=controller.get()
            val root=Screens(activity,model) {}.library(screen,Design(activity)) as ViewGroup
            activity.setContentView(root)
            val main=shadowOf(Looper.getMainLooper())
            main.idle()
            val field=root.descendants.filterIsInstance<KeyboardInput>().single()
            val list=root.descendants.filterIsInstance<android.widget.ListView>().single()
            field.beginEditing()
            main.idle()
            fun type(query:String, expected:Int) {
                field.setText(query)
                field.setSelection(2)
                main.idleFor(450,java.util.concurrent.TimeUnit.MILLISECONDS)
                for(i in 0..300) {
                    main.idle()
                    if(screen.filter.query==query) break
                    Thread.sleep(5)
                }
                assertSame(screen,model.screen.value)
                assertEquals(query,screen.filter.query)
                assertTrue(field.hasFocus())
                assertEquals(2,field.selectionStart)
                assertEquals(expected,list.adapter.count)
                assertEquals(expected>0,list.isShown)
            }
            type("missing",0)
            type("Movie 17",1)
        }
        model.exitLocal()
    }

    @Test fun guidePickerAndBoundaryReloadStayWithTheVisiblePlaylist() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        await<Screen.Welcome>(model)
        model.openLocal()
        await<Screen.Home>(model)
        model.playlists()
        await<Screen.Playlists>(model)
        model.publishPlaylist(PlaylistTarget("Stations"), file = {
            "#EXTINF:-1 tvg-id=\"one\",News\nhttps://media.invalid/live/1".byteInputStream()
        })
        val list = await<Screen.Playlists>(model).rows.single()
        val now = System.currentTimeMillis() / 1000
        assertTrue(model.startPick(PlaylistTarget(list.name, list, guide = true)))
        model.finishPick { fixtureGuide("one", now).inputStream() }
        val saved = await<Screen.Playlists>(model)
        assertTrue(saved.guide)
        assertEquals(ImportSummary(2, 1), saved.result)
        model.openPlaylist(saved.rows.single())
        val visible = await<Screen.Library>(model)
        assertEquals("News & sport", visible.page.items.single().guide.first().title)
        library().use { local ->
            local.importGuide(saved.rows.single(), fixtureGuide("one", now - 80).inputStream(), {}, {})
        }
        val refreshed = kotlinx.coroutines.runBlocking { model.updatedGuide(visible) }
        assertEquals("Forecast", refreshed!!.single().guide.single().title)
        model.libraryBack()
        await<Screen.Playlists>(model)
        assertNull(kotlinx.coroutines.runBlocking { model.updatedGuide(visible) })
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun liveSwitchingUsesFilteredOrderAndReturnsToTheLastSuccessfulChannel() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        await<Screen.Welcome>(model)
        val group = library().use { local ->
            val playlist = (1..36).joinToString("\n") {
                "#EXTINF:-1 tvg-id=\"id$it\" group-title=\"News\",Station $it\nhttps://media.invalid/$it"
            }
            local.importPlaylist(playlist.byteInputStream(), {}, {})
            val guide = fixtureGuide("id24", System.currentTimeMillis() / 1000)
            local.importGuide(local.playlists().single(), guide.inputStream(), {}, {})
            for (id in listOf(24, 25, 26, 30, 32, 34, 36)) {
                local.saveChannelLabel(id, null, local.channelLabel(id, null).copy(number = 900 + id))
            }
            local.hideChannel(30, null, null)
            local.createChannelGroup("Evening", null)
            for (id in 1..36) {
                if (id % 2 == 0) local.favorite(id, true)
                if (id != 32) local.setChannelGroup(local.channelGroups(id).single(), id, true)
            }
            local.channelGroups(null).single()
        }
        model.openLocal()
        await<Screen.Home>(model)
        model.openGuide()
        val guide = await<Screen.Timeline>(model)
        val pos = guide.position.jump(guide.position.time + 86400).copy(favorites = true, custom = group)
        model.moveGuide(pos)
        val main = shadowOf(Looper.getMainLooper())
        fun advance() = main.idleFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
        fun playing(id: Int): Screen.Playing {
            repeat(500) {
                main.idle()
                val visible = model.screen.value as? Screen.Playing
                if (visible?.title?.id == id) return visible
                Thread.sleep(10)
            }
            error("Expected station $id")
        }
        for (i in 1..500) {
            main.idle()
            if (model.screen.value !== guide) break
            Thread.sleep(5)
        }
        val first = await<Screen.Timeline>(model).page.items.last()
        assertEquals(24, first.id)
        model.play(first)
        val initial = playing(24)
        model.markPlayed(initial)
        assertTrue(first.guide.isEmpty())
        kotlinx.coroutines.runBlocking {
            val page = requireNotNull(model.miniGuidePage(initial))
            assertEquals(listOf(24, 26, 28, 34, 36), page.items.map { it.id })
            assertEquals(listOf("News & sport", "Forecast"), page.items.first().guide.map { it.title })
            assertTrue(page.items.last().guide.isEmpty())
            assertEquals(page.items.first(), model.channelInfo(initial))
            library().use {
                it.hideChannel(24)
                assertNull(model.channelInfo(initial))
                it.restoreHidden(it.hiddenEntries().items.first { row -> row.media == 24 }.id)
            }
            assertTrue(model.selectLiveChannel(initial, 24))
            library().use { it.hideChannel(36, null, null) }
            assertFalse(model.selectLiveChannel(initial, 36))
            assertFalse(model.selectLiveChannel(initial, 32))
            for (number in listOf(25, 925, 930, 932, 936))
                assertEquals(R.string.tune_missing, model.tuneNumber(initial, number))
            assertEquals(R.string.tune_invalid, model.tuneNumber(initial, 0))
            assertEquals(R.string.tune_invalid, model.tuneNumber(initial, 1000000))
            assertNull(model.tuneNumber(initial, 924))
            assertSame(initial, model.screen.value)
        }
        repeat(3) { model.switchChannel(ChannelAction.UP) }
        advance()
        val next = playing(34)
        assertNull(next.stream.playbackId)
        model.markPlayed(next)
        kotlinx.coroutines.runBlocking {
            assertNull(model.miniGuidePage(initial))
            assertNull(model.channelInfo(initial))
            assertFalse(model.selectLiveChannel(initial, 26))
            assertTrue(model.selectLiveChannel(next, 28))
        }
        model.liveFailed(playing(28))
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val error = await<Screen.Tuning>(model)
            val view = tuningView(Design(activity), error, model) {}
            activity.setContentView(view)
            advance()
            val previous = view.descendants.filterIsInstance<Button>().single { it.text == "Previous channel" }
            assertTrue(previous.hasFocus())
            previous.performClick()
        }
        model.markPlayed(playing(34))
        model.switchChannel(ChannelAction.LAST)
        model.markPlayed(playing(24))
        model.switchChannel(ChannelAction.LAST)
        val active = playing(34)
        model.markPlayed(active)
        kotlinx.coroutines.runBlocking {
            assertNotNull(model.tuneNumber(initial, 926))
            assertSame(active, model.screen.value)
            assertNull(model.tuneNumber(active, 926))
        }
        model.markPlayed(playing(26))
        model.switchChannel(ChannelAction.LAST)
        model.markPlayed(playing(34))
        model.switchChannel(ChannelAction.DOWN)
        model.reload()
        advance()
        val returned = await<Screen.Timeline>(model)
        assertEquals(34, returned.position.channel)
        assertEquals(34, returned.page.items.first().id)
        assertEquals(pos.time, returned.position.time)
        assertEquals(group, returned.position.custom)
        assertTrue(returned.position.favorites)
        assertFalse(model.hasLast(first))
        model.home()
        assertEquals(listOf(34, 26, 24), await<Screen.Home>(model).shelves.liveHistory.map { it.id })
        model.search("liveHistory", "")
        val history = await<Screen.Library>(model)
        model.clearLiveHistory(history)
        assertTrue(await<Screen.Library>(model).page.items.isEmpty())
    }

    @Test fun standaloneDoesNotAuthenticateUploadOrAcceptLatePickerResults() {
        val store = SessionStore(app, secret)
        val model = LibraryModel(app, store, { secret }, { secret })
        await<Screen.Welcome>(model)
        model.openLocal()
        assertNull(await<Screen.Home>(model).origin)
        model.authenticate { error("must not sign in while using the local library") }
        assertTrue(model.startPick())
        model.finishPick { "file:///unavailable".byteInputStream() }
        assertEquals(R.string.invalid_playlist, await<Screen.Problem>(model).message)
        model.reload()
        await<Screen.Home>(model)
        assertTrue(model.startPick())
        model.finishPick { one.byteInputStream() }
        assertEquals(1, await<Screen.Imported>(model).result.processed)
        model.reload()
        val item = requireNotNull(await<Screen.Home>(model).shelves.featured)
        model.play(item)
        val playing = await<Screen.Playing>(model)
        assertNull(playing.stream.playbackId)
        model.markPlayed(playing)
        model.checkpoint(6000)
        model.reload()
        assertEquals(6.0, await<Screen.Home>(model).shelves.ongoing.single().seconds, 0.001)
        assertTrue(model.startPick())
        model.exitLocal()
        model.finishPick { error("old picker was reopened") }
        await<Screen.Welcome>(model)
        assertNull(store.restore())
        assertFalse(model.standalone)
    }

    @Test fun independentOneSlotPlaylistsShareAHostWithoutBlockingEachOther() {
        library().use { local ->
            for (name in listOf("First","Second")) {
                local.publish(PlaylistTarget(name), ("#EXTINF:-1 nuvora-connections=\"1\",Station\n" +
                    "https://media.invalid/live/$name").byteInputStream(), {}, {})
            }
            val streams = local.playlists().filter { it.name in setOf("First","Second") }.map { playlist ->
                val id = local.library(Filter("live",playlist=playlist.id)).items.single().id
                local.liveStream(id, playlist.id) { _, _ -> error("Unexpected portal") }
            }
            assertEquals(2,streams.size)
            val (one,two) = streams
            assertFalse(one.canShareWith(one))
            assertTrue(one.canShareWith(two))
            try {
                LocalStreams.acquire(one)
                LocalStreams.acquire(two)
            } finally {
                LocalStreams.release(one)
                LocalStreams.release(two)
            }
        }
    }

    @Test fun connectionLimitsPersistAndRespectTheMostRestrictiveEnabledMembership() {
        val link = "https://media.invalid/live/1"
        val shared = "#EXTINF:-1 nuvora-connections=\"2\",Station\n$link"
        val id = library().use { local ->
            local.importPlaylist(shared.byteInputStream(), {}, {})
            local.publish(PlaylistTarget("Limited"), shared.replace("\"2\"", "\"1\"").byteInputStream(), {}, {})
            local.library(Filter("live")).items.single().id
        }
        library().use { local ->
            val limited = local.stream(id)
            assertEquals(1, limited.connections)
            val second = Stream("https://MEDIA.invalid:443/live/2", Position(0.0, 0), connections = 2)
            assertFalse(limited.canShareWith(second))
            val playlist = local.playlists().single { it.name == "Limited" }
            local.changePlaylist(playlist, playlist.name, false)
            assertTrue(local.stream(id).canShareWith(second))
            assertFalse(local.stream(id).canShareWith(Stream(link, Position(0.0, 0))))
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phoneHomeEditorAppliesCancelsAndResets() = checkHomeEditor()

    @Test @Config(qualifiers="w1160dp-h768dp-land")
    fun tabletHomeEditorAppliesCancelsAndResets() = checkHomeEditor()

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun televisionHomeEditorAppliesCancelsAndResets() = checkHomeEditor()

    private fun checkHomeEditor() {
        val model=LibraryModel(app,SessionStore(app,secret),{ secret },{ secret },metadataKey={secret})
        await<Screen.Welcome>(model)
        model.openLocal()
        val home=await<Screen.Home>(model)
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            var dialog:android.app.AlertDialog?=null
            fun open()=CustomizationEditor(Design(controller.get()),model,home) { builder ->
                dialog?.dismiss()
                builder.show().also { dialog=it }
            }.homeRows()
            fun click(label:String) {
                val list=requireNotNull(dialog).listView
                val index=(0 until list.count).single { list.getItemAtPosition(it).toString().startsWith(label) }
                assertTrue(list.performItemClick(null,index,index.toLong()))
                shadowOf(Looper.getMainLooper()).idle()
            }
            fun button(which:Int) {
                requireNotNull(dialog).getButton(which).performClick()
                shadowOf(Looper.getMainLooper()).idle()
            }
            open()
            click("Featured backdrop")
            button(DialogInterface.BUTTON_NEGATIVE)
            assertFalse(model.style.has("hero"))
            open()
            click("Featured backdrop")
            click("Add row")
            click("History")
            button(DialogInterface.BUTTON_POSITIVE)
            assertFalse(model.style.getBoolean("hero"))
            assertEquals("history",model.style.itemsFor("shelves").last().getString("source"))
            assertEquals(model.defaultRows().length()+1,model.style.itemsFor("shelves").size)
            open()
            button(DialogInterface.BUTTON_NEUTRAL)
            button(DialogInterface.BUTTON_POSITIVE)
            assertFalse(model.style.has("hero"))
            assertFalse(model.style.has("shelves"))
        }
        model.exitLocal()
    }

    @Test fun customPlaylistRowsMergeSharedMoviesAndRespectDisabledSources() {
        val model=LibraryModel(app,SessionStore(app,secret),{ secret },{ secret },metadataKey={secret})
        await<Screen.Welcome>(model)
        library().use { writer ->
            writer.publish(PlaylistTarget("First"),one.byteInputStream(),{}, {})
            writer.publish(PlaylistTarget("Second"),(one+"\n#EXTINF:30,Another movie\nhttps://media.invalid/movie/2").byteInputStream(),{}, {})
            model.openLocal()
            val home=await<Screen.Home>(model)
            runBlocking {
                val cinema=model.cinema(home)
                val sources=cinema.sourcesFor("vod",model)
                val refs=sources.filter { it.name=="First" || it.name=="Second" }.map { it.id }
                assertEquals(2,refs.size)
                val row=org.json.JSONObject().put("source","vod").put("sort","Title")
                    .put("refs",org.json.JSONArray(refs))
                fun feed()=ShelfFeed(row,cinema,model,home)
                assertFalse(row.toString().contains("synthetic-secret"))
                assertEquals(listOf("Another movie","Northern Lights"),feed().next().tiles.map { it.title })
                writer.changePlaylist(writer.playlists().single { it.name=="Second" },null,false)
                assertEquals(listOf("Northern Lights"),feed().next().tiles.map { it.title })
            }
            model.exitLocal()
        }
    }

    @Test fun liveHistoryWriteFailureDoesNotReplacePlayingWithOfflineModeError() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        await<Screen.Welcome>(model)
        library().use { writer ->
            writer.publish(PlaylistTarget("Live"), "https://media.invalid/live/1".byteInputStream(), {}, {})
            model.openLocal()
            await<Screen.Home>(model)
            model.openGuide()
            model.play(await<Screen.Timeline>(model).page.items.single())
            val playing = await<Screen.Playing>(model)
            writer.writableDatabase.execSQL("""CREATE TRIGGER fail_visit BEFORE INSERT ON live_history
                BEGIN SELECT RAISE(ABORT, 'history write failed'); END""")
            model.markPlayed(playing)
            // Wait behind the history write on the model's serial database dispatcher.
            runBlocking { model.channelInfo(playing) }
            shadowOf(Looper.getMainLooper()).idle()
            val problem = model.screen.value as? Screen.Problem
            assertNull(problem?.let { app.getString(it.message) })
            assertSame(playing, model.screen.value)
            assertTrue(writer.home().liveHistory.isEmpty())
            writer.writableDatabase.execSQL("DROP TRIGGER fail_visit")
            model.markPlayed(playing)
            runBlocking { model.channelInfo(playing) }
            assertEquals(playing.title?.id, writer.home().liveHistory.single().id)
            model.reload()
            await<Screen.Timeline>(model)
            model.exitLocal()
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun liveCardGetsInitialFocusWithoutBlockingTheVideoOrChangingQuietTuning() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        library().use { writer ->
            val list = (1..2).joinToString("\n") {
                "#EXTINF:-1 group-title=\"Sports\",Channel $it\nhttps://media.invalid/live/$it"
            }
            writer.publish(PlaylistTarget("First"), list.byteInputStream(), {}, {})
            writer.publish(PlaylistTarget("Matchday"), list.byteInputStream(), {}, {})
            val unscoped = writer.timeline(GuideRequest(0)).items.first()
            assertEquals("First", unscoped.playlistName)
            assertEquals("First", unscoped.copy(group = "").liveSource(app))
            assertEquals("Sports", unscoped.copy(playlistName = null).liveSource(app))
        }
        Robolectric.buildActivity(MainActivity::class.java).create().use { controller ->
            val activity = controller.get()
            ViewModelProvider(activity, viewModelFactory { initializer { model } })[LibraryModel::class.java]
            controller.start().resume().visible()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            val main = shadowOf(Looper.getMainLooper())
            fun key(code: Int) {
                shadowOf(activity).setCurrentFocus(root.findFocus())
                val handled = root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                if (!handled) {
                    val direction = if (code == KeyEvent.KEYCODE_DPAD_UP) View.FOCUS_UP else View.FOCUS_DOWN
                    root.findFocus()?.focusSearch(direction)?.requestFocus()
                }
                root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                main.idle()
            }
            await<Screen.Welcome>(model)
            model.openLocal()
            await<Screen.Home>(model)
            model.playlists()
            model.openGuide(await<Screen.Playlists>(model).rows.single { it.name == "Matchday" })
            val stations = await<Screen.Timeline>(model).page.items
            model.play(stations.first())
            val playing = await<Screen.Playing>(model)
            main.idleFor(80, TimeUnit.MILLISECONDS)
            assertEquals("Pause", (root.findFocus() as? Button)?.text)
            val surface = root.descendants.filterIsInstance<LiveSurface>().single()
            assertNotEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, (surface.parent as ViewGroup).descendantFocusability)
            assertEquals("Matchday · Sports", root.findViewWithTag<android.widget.TextView>("live-source").text)
            key(KeyEvent.KEYCODE_DPAD_UP)
            assertTrue(root.findViewWithTag<ViewGroup>("player-actions").hasFocus())
            repeat(2) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            key(KeyEvent.KEYCODE_DPAD_UP)
            main.idleFor(200, TimeUnit.MILLISECONDS)
            assertSame(playing, model.screen.value)
            activity.onBackPressedDispatcher.onBackPressed()
            assertTrue(root.findFocus() is LiveSurface)
            key(KeyEvent.KEYCODE_DPAD_UP)
            main.idleFor(200, TimeUnit.MILLISECONDS)
            for (attempt in 1..300) {
                main.idle()
                if (model.screen.value !== playing) break
                Thread.sleep(5)
            }
            assertEquals(stations.last().id, await<Screen.Playing>(model).title?.id)
            assertFalse(root.findViewWithTag<View>("live-source").isShown)
            assertTrue(root.findFocus() is LiveSurface)
            root.findFocus()!!.performClick()
            main.idle()
            assertEquals("Pause", (root.findFocus() as? Button)?.text)
            main.idleFor(4300, TimeUnit.MILLISECONDS)
            assertFalse(root.findViewWithTag<View>("live-source").isShown)
            assertTrue(root.findFocus() is LiveSurface)
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun backupPickerKeepsGroupWithoutRetuning() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        library().use { writer ->
            writer.publish(PlaylistTarget("Main"), "https://media.invalid/live/1".byteInputStream(), {}, {})
            val stations = (1..80).joinToString("\n") {
                "#EXTINF:-1 group-title=\"Group $it\",Spare $it\nhttps://media.invalid/live/other$it"
            }
            writer.publish(PlaylistTarget("Alternates"), stations.byteInputStream(), {}, {})
        }
        Robolectric.buildActivity(MainActivity::class.java).create().use { controller ->
            val activity = controller.get()
            ViewModelProvider(activity, viewModelFactory { initializer { model } })[LibraryModel::class.java]
            controller.start().resume().visible()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            await<Screen.Welcome>(model)
            model.openLocal()
            await<Screen.Home>(model)
            model.playlists()
            val primary = await<Screen.Playlists>(model).rows.single { it.name == "Main" }
            model.openGuide(primary)
            model.play(await<Screen.Timeline>(model).page.items.single())
            val playing = await<Screen.Playing>(model)
            val main = shadowOf(Looper.getMainLooper())
            fun panel() = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing }
            fun button(label: String): Button {
                repeat(300) {
                    main.idle()
                    val dialog = panel()?.window?.decorView as? ViewGroup
                    dialog?.descendants?.filterIsInstance<Button>()?.firstOrNull {
                        it.text == label && it.isEnabled
                    }?.let { return it }
                    Thread.sleep(5)
                }
                error("Missing backup picker button $label")
            }
            fun open() {
                root.descendants.filterIsInstance<Button>().single {
                    it.contentDescription == activity.getString(R.string.player_options)
                }.performClick()
                button("Choose backup stream").performClick()
            }
            open()
            button("Playlists and groups").performClick()
            button("‹  Playlists").performClick()
            button("Alternates").performClick()
            button("Group 74").performClick()
            button("Spare 74").performClick()
            for (attempt in 1..300) {
                main.idle()
                if (panel() == null) break
                Thread.sleep(5)
            }
            assertNotNull(model.backup(playing))
            assertSame(playing, model.screen.value)
            assertEquals(primary.id, model.liveScope().playlist)
            open()
            assertNotNull(button("Spare 74").compoundDrawablesRelative[2])
            button("Alternates · Group 74").performClick()
            val group = button("Group 74")
            main.idle()
            assertTrue(group.hasFocus())
            panel()!!.dismiss()
            main.idle()
            panel()!!.dismiss()
        }
    }

    @Test fun backupRechecksItsOwnPlaylistAndGroupOnlyWhenNeeded() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        await<Screen.Welcome>(model)
        library().use { writer ->
            val primary = "#EXTINF:-1 group-title=\"Sports\",One\nhttps://media.invalid/live/1"
            val other = "#EXTINF:-1 group-title=\"News\",Two\nhttps://media.invalid/live/2"
            writer.publish(PlaylistTarget("Primary"), primary.byteInputStream(), {}, {})
            writer.publish(PlaylistTarget("Spare"), other.byteInputStream(), {}, {})
            writer.publish(PlaylistTarget("Shared"), other.byteInputStream(), {}, {})
            model.openLocal()
            await<Screen.Home>(model)
            model.playlists()
            val lists = await<Screen.Playlists>(model).rows.associateBy { it.name }
            val spare = lists.getValue("Spare")
            val scope = GuideRequest(0, playlist = spare.id, group = "News")
            val backup = writer.timeline(scope).items.single()
            fun watch(): Screen.Playing {
                model.openGuide(lists.getValue("Primary"))
                model.play(await<Screen.Timeline>(model).page.items.single())
                return await(model)
            }
            val original = watch()
            runBlocking {
                assertNull(model.chooseBackup(original, original.title!!.id, GuideRequest(0)))
                assertNull(model.chooseBackup(original, backup.id, null))
                assertNull(model.chooseBackup(original, backup.id, scope.copy(group = "Sports")))
                assertNotNull(model.chooseBackup(original, backup.id, GuideRequest(0)))
                assertNotNull(model.backupSelection(original))
                assertNull(model.backupSelection(original)?.playlist)
                model.setBackup(original, null)
                assertNull(model.backup(original))
                assertNull(model.backupSelection(original))
                assertEquals(backup.id, model.chooseBackup(original, backup.id, scope)?.id)
            }
            assertSame(original, model.screen.value)
            assertEquals(lists.getValue("Primary").id, model.liveScope().playlist)
            model.liveFailed(original)
            val alternate = await<Screen.Playing>(model)
            assertEquals(backup.id, alternate.title?.id)
            assertEquals(spare.id, model.liveScope().playlist)
            assertEquals("News", model.liveScope().group)
            assertEquals(backup.id, runBlocking { model.channelInfo(alternate) }?.id)
            model.reload()
            await<Screen.Timeline>(model)
            model.closeGuide()
            await<Screen.Playlists>(model)
            val again = watch()
            assertEquals(backup.id, model.backup(again))
            assertEquals("News", model.backupSelection(again)?.group)
            writer.changePlaylist(spare, spare.name, false)
            assertNotNull(writer.channelInfo(GuideRequest(0), backup.id))
            assertNull(runBlocking { model.chooseBackup(again, backup.id, scope) })
            model.liveFailed(again)
            for (attempt in 1..200) {
                shadowOf(Looper.getMainLooper()).idle()
                if ((model.screen.value as? Screen.Tuning)?.error != null) break
                Thread.sleep(5)
            }
            assertEquals(R.string.failed, (model.screen.value as? Screen.Tuning)?.error)
            assertEquals(lists.getValue("Primary").id, model.liveScope().playlist)
        }
        model.exitLocal()
    }

    @Test fun fallbackRechecksVisibilityAndCannotCycle() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        library().use { it.importPlaylist("https://media.invalid/live/1\nhttps://media.invalid/live/2".byteInputStream(), {}, {}) }
        await<Screen.Welcome>(model)
        model.openLocal()
        val rows = await<Screen.Home>(model).shelves.recent
        model.play(rows.first())
        val original = await<Screen.Playing>(model)
        model.setBackup(original, rows.last().id)
        model.liveFailed(original)
        val alternate = await<Screen.Playing>(model)
        assertEquals(rows.last().id, alternate.title?.id)
        model.setBackup(alternate, rows.first().id)
        model.liveFailed(alternate)
        assertEquals(R.string.failed, await<Screen.Tuning>(model).error)
        model.play(rows.first())
        val fresh = await<Screen.Playing>(model)
        assertEquals(rows.last().id, model.backup(fresh))
        library().use { it.hideChannel(rows.last().id) }
        model.liveFailed(fresh)
        for (attempt in 1..100) {
            shadowOf(Looper.getMainLooper()).idle()
            if ((model.screen.value as? Screen.Tuning)?.error == R.string.failed) break
            Thread.sleep(5)
        }
        assertEquals(R.string.failed, (model.screen.value as? Screen.Tuning)?.error)
        model.exitLocal()
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun movieRotationRetainsTheSameViewPlayerAndReservationAndClockFollowsControls() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        library().use { it.importPlaylist("#EXTINF:300,Movie\nhttps://media.invalid/movie/a.mp4".byteInputStream(), {}, {}) }
        Robolectric.buildActivity(MainActivity::class.java).create().use { controller ->
            val activity = controller.get()
            ViewModelProvider(activity, viewModelFactory { initializer { model } })[LibraryModel::class.java]
            controller.start().resume().visible()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            await<Screen.Welcome>(model)
            model.openLocal()
            model.play(await<Screen.Home>(model).shelves.recent.first())
            val playing = await<Screen.Playing>(model)
            val view = root.descendants.filterIsInstance<androidx.media3.ui.PlayerView>().single()
            val engine = requireNotNull(view.player)
            val clock = requireNotNull(root.findViewWithTag<android.widget.TextView>("playback-clock"))
            engine.pause()
            view.showController()
            assertTrue(clock.isShown && clock.text.isNotBlank())
            for (wide in listOf(true,false)) {
                controller.configurationChange(android.content.res.Configuration(activity.resources.configuration).apply {
                    screenWidthDp = if (wide) 780 else 375
                    screenHeightDp = if (wide) 375 else 780
                    orientation = if (wide) 2 else 1
                })
                assertSame(activity, controller.get())
                assertSame(engine, view.player)
                assertSame(playing, model.screen.value)
                assertTrue(clock.isShown)
            }
            view.hideController()
            assertFalse(clock.isShown)
            controller.pause().stop()
            assertNull(view.player)
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun pictureInPictureCallbacksRetainThePlayerAndHideControlsUntilExpansion() {
        val model = LibraryModel(app, SessionStore(app, secret), { secret }, { secret })
        library().use { it.importPlaylist("https://media.invalid/live/1".byteInputStream(), {}, {}) }
        Robolectric.buildActivity(MainActivity::class.java).create().use { controller ->
            val activity = controller.get()
            ViewModelProvider(activity, viewModelFactory { initializer { model } })[LibraryModel::class.java]
            controller.start().resume().visible()
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            await<Screen.Welcome>(model)
            model.openLocal()
            model.play(await<Screen.Home>(model).shelves.recent.first())
            val playing = await<Screen.Playing>(model)
            val view = root.descendants.filterIsInstance<androidx.media3.ui.PlayerView>().single()
            val engine = requireNotNull(view.player)
            val header = root.descendants.filterIsInstance<Button>().first { it.text == "Tracks" }
            controller.pause()
            activity.onPictureInPictureModeChanged(true, activity.resources.configuration)
            assertFalse(view.useController)
            assertFalse(header.isShown)
            assertSame(engine, view.player)
            assertSame(playing, model.screen.value)
            activity.onPictureInPictureModeChanged(false, activity.resources.configuration)
            controller.resume()
            assertFalse(view.useController)
            assertTrue(header.isShown)
            assertSame(engine, view.player)
            controller.pause().stop()
            assertNull(view.player)
        }
    }

}
