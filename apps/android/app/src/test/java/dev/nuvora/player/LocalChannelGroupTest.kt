package dev.nuvora.player

import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalChannelGroupTest {
    private val now = System.currentTimeMillis() / 1000
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private fun library() = LocalLibrary(RuntimeEnvironment.getApplication()) { key }
    private fun station(number: Int = 1, category: String = "Regional") =
        "#EXTINF:-1 tvg-id=\"one\" group-title=\"$category\",Station $number\nhttps://media.invalid/$number"

    private fun rejected(status: Int, block: () -> Unit) {
        assertEquals(status, assertThrows(ServerError::class.java) { block() }.status)
    }

    @Test fun orderedGuideAndLiveLibrarySurviveUpgradeRefreshAndSearchJumps() {
        val data = (1..55).joinToString("\n") { station(it) }
        val global = GuideRequest(now)
        val playlist = library().use { db ->
            db.publish(PlaylistTarget("Stations"), data.byteInputStream(), {}, {})
            db.importGuide(db.playlists().single(), fixtureGuide("one", now).inputStream(), {}, {})
            val saved=db.playlists().single()
            removeChannelOrder(db.writableDatabase)
            db.writableDatabase.version = 9
            saved
        }
        val scope = global.copy(playlist = playlist.id)
        library().use { db ->
            val start = db.timeline(scope)
            assertEquals((1..12).toList(), start.items.map { it.id })
            val first = start.items.first()
            val last = db.timeline(scope.copy(anchor = 55)).items.single()
            db.favorite(first.id, true)
            db.favorite(last.id, true)
            db.moveChannel(last, first, playlist.id)
            rejected(409) { db.moveChannel(last, first) }
            val moved = db.timeline(scope)
            assertEquals(listOf(55) + (1..11), moved.items.map { it.id })
            assertEquals(12, moved.next)
            val next = db.timeline(global.copy(after = moved.next!!))
            assertEquals(12, next.items.first().id)
            assertEquals(0, next.previous)
            assertEquals(listOf(55,1), db.timeline(global.copy(favorites = true)).items.map { it.id })
            assertEquals((1..12).toList(), moved.items.map { it.channelPosition })
            val live = db.library(Filter("live"))
            assertEquals(50, live.next)
            assertEquals((50..54).toList(), db.library(Filter("live", after = live.next!!)).items.map { it.id })
            assertEquals(1, db.library(Filter()).items.first().id)
            db.hideChannel(1)
            rejected(409) { db.moveChannel(moved.items[0], moved.items[1]) }
            db.restoreHidden(db.hiddenEntries().items.single().id)
            db.publish(PlaylistTarget(playlist.name, playlist), (data + "\n" + station(56)).byteInputStream(), {}, {})
        }
        library().use { db ->
            val first = db.timeline(scope).items.first()
            assertEquals(55, first.id)
            val hit = db.searchGuide(scope, "News", null).items.first()
            assertEquals(1, hit.id)
            val jumped = db.timeline(GuidePosition().locate(hit).request)
            assertEquals(1, jumped.items.first().id)
            assertEquals(0, jumped.previous)
            val reminder = Reminder("local", playlist.id, first.id, first.title, first.guide.first())
            assertEquals(55, db.timeline(reminder.position.request).items.first().id)
            val new = db.timeline(scope.copy(after = 55)).items.single()
            assertEquals(56, new.id)
            db.moveChannel(first, new)
            assertEquals(listOf(56,55), db.timeline(global.copy(after = 54)).items.map { it.id })
            assertEquals(55, db.timeline(reminder.position.request).items.single().id)
            assertEquals(55, db.timeline(scope.copy(after = 55)).items.single().id)
        }
    }

    @Test fun hiddenEntriesUpgradeAndPreserveFavoritesGuideLabelsAndMembershipThroughRefresh() {
        val scope = GuideRequest(now)
        val media = library().use { db ->
            db.publish(PlaylistTarget("Live"), station().byteInputStream(), {}, {})
            db.importGuide(db.playlists().single(), fixtureGuide("one", now).inputStream(), {}, {})
            val id = db.timeline(scope).items.single().id
            db.saveChannelLabel(id, null, db.channelLabel(id, null).copy(name = "North", number = 6))
            db.favorite(id, true)
            db.createChannelGroup("Weekend", id)
            removeHiddenChannels(db.writableDatabase)
            db.writableDatabase.version = 8
            id
        }
        library().use { db ->
            assertEquals(21, db.readableDatabase.version)
            assertTrue(db.hiddenEntries().items.isEmpty())
            rejected(409) { db.hideChannel(media, group = "Obsolete") }
            db.hideChannel(media)
            rejected(409) { db.hideChannel(media) }
            db.publish(PlaylistTarget("Live", db.playlists().single()), (station() + "\n" + station(2)).byteInputStream(), {}, {})
            val other = db.timeline(scope).items.single().id
            assertNotEquals(media, other)
            db.hideChannel(other, group = "Regional")
            db.publish(PlaylistTarget("Live", db.playlists().single()),
                (station() + "\n" + station(2) + "\n" + station(3)).byteInputStream(), {}, {})
        }
        library().use { db ->
            val playlist = db.playlists().single()
            val custom = scope.copy(favorites = true, customGroup = db.channelGroups().single().id)
            val (group, channel) = db.hiddenEntries().items
            assertNull(group.media)
            assertEquals("Regional", group.name)
            assertEquals("6 · North", channel.name)
            for (request in listOf(scope, scope.copy(playlist = playlist.id), custom)) {
                assertTrue(db.timeline(request).items.isEmpty())
                assertTrue(db.guideGroups(request, null).items.isEmpty())
                assertTrue(db.searchGuide(request, "News", null).items.isEmpty())
                assertNull(db.timeline(request.copy(after = 100)).previous)
                assertTrue(db.library(Filter("live", "North", playlist = request.playlist)).items.isEmpty())
            }
            assertTrue(db.home().recent.isEmpty())
            assertTrue(db.home().favorites.isEmpty())
            db.restoreHidden(group.id)
            assertEquals(2, db.timeline(scope).items.size)
            assertTrue(db.timeline(custom).items.isEmpty())
            db.changePlaylist(playlist, "Live", false)
            rejected(404) { db.hideChannel(media) }
            assertEquals(channel, db.hiddenEntries().items.single())
            db.changePlaylist(db.playlists().single(), "Live", true)
            db.restoreHidden(channel.id)
            val restored = db.timeline(custom).items.single()
            assertEquals(media, restored.id)
            assertEquals(2, restored.guide.size)
            assertEquals("6 · North", restored.title)
            assertEquals(media, db.searchGuide(custom, "News", null).items.single().id)
            assertEquals(media, db.home().favorites.single().id)
            db.hideChannel(media)
            rejected(404) { db.restoreHidden(channel.id) }
            db.changePlaylist(db.playlists().single(), null, false)
            assertTrue(db.hiddenEntries().items.isEmpty())
        }
    }

    @Test fun blankProviderGroupAndIndividualChannelUseTheDisplayedLiveSource() {
        library().use { db ->
            db.publish(PlaylistTarget("Global"), station().byteInputStream(), {}, {})
            db.publish(PlaylistTarget("Blank"), station(category = "").byteInputStream(), {}, {})
            val scoped = GuideRequest(now, playlist = db.playlists().first().id)
            db.publish(PlaylistTarget("Films"), station(category = "").replace(":-1", ":90").byteInputStream(), {}, {})
            val films = Filter("vod", "", playlist = db.playlists().first().id)
            val id = db.timeline(scoped).items.single().id
            rejected(404) { db.hideChannel(id, films.playlist) }
            db.hideChannel(id, scoped.playlist, "")
            assertTrue(db.timeline(scoped).items.isEmpty())
            assertEquals(id, db.timeline(GuideRequest(now)).items.single().id)
            assertEquals("", db.hiddenEntries().items.single().name)
            db.hideChannel(id)
            db.restoreHidden(db.hiddenEntries().items.last().id)
            assertTrue(db.timeline(scoped).items.isEmpty())
            assertTrue(db.timeline(GuideRequest(now)).items.isEmpty())
            assertEquals(id, db.library(films).items.single().id)
        }
    }

    @Test fun hiddenPagesUseStableIdsAndKeepGroupChoicesWhileEmpty() {
        library().use { db ->
            val data = (1..52).joinToString("\n") { station(it) }
            db.publish(PlaylistTarget("Live"), data.byteInputStream(), {}, {})
            for (id in 1..51) db.hideChannel(id)
            val first = db.hiddenEntries()
            assertEquals(50, first.items.size)
            assertTrue(first.more)
            db.hideChannel(52, group = "Regional")
            val second = db.hiddenEntries(first.items.last().id)
            assertEquals(1, second.items.single().media)
            assertFalse(second.more)
            db.changePlaylist(db.playlists().single(), null, false)
            assertEquals("Regional", db.hiddenEntries().items.single().name)
            db.importPlaylist(station(80).byteInputStream(), {}, {})
            assertTrue(db.timeline(GuideRequest(now)).items.isEmpty())
            db.restoreHidden(db.hiddenEntries().items.single().id)
            assertEquals("Station 80", db.timeline(GuideRequest(now)).items.single().title)
        }
    }

    @Test fun upgradeFromSixPreservesPlaylistOrderAndSharedMembershipSurvivesRefresh() {
        val original = library().use { db ->
            db.publish(PlaylistTarget("First"), station().byteInputStream(), {}, {})
            db.publish(PlaylistTarget("Second"), station(category = "World").byteInputStream(), {}, {})
            val ids = db.playlists().map { it.id }
            db.reorderPlaylists(ids, ids.reversed())
            db.importGuide(db.playlists().first(), fixtureGuide("one", now).inputStream(), {}, {})
            db.favorite(db.timeline(GuideRequest(now)).items.single().id, true)
            val saved=db.playlists()
            removeChannelGroups(db.writableDatabase)
            db.writableDatabase.version = 6
            saved
        }
        val media = library().use { db ->
            assertEquals(21, db.readableDatabase.version)
            assertEquals(original, db.playlists())
            assertTrue(db.channelGroups().isEmpty())
            val item = db.timeline(GuideRequest(now, favorites = true)).items.single()
            assertEquals("Regional", item.group)
            assertEquals(2, item.guide.size)
            db.createChannelGroup("Personal", item.id)
            db.publish(PlaylistTarget("First", original.first()), station(category = "Local").byteInputStream(), {}, {})
            item.id
        }
        library().use { db ->
            val group = db.channelGroups(media).single()
            assertTrue(group.member)
            val scope = GuideRequest(now, favorites = true, customGroup = group.id)
            assertEquals("Local", db.timeline(scope).items.single().group)
            assertEquals(media, db.searchGuide(scope, "News", null).items.single().id)
            db.changePlaylist(db.playlists().first(), null, false)
            assertEquals("World", db.timeline(scope).items.single().group)
            db.changePlaylist(db.playlists().single(), "Second", false)
            assertTrue(db.timeline(scope).items.isEmpty())
            assertEquals(group, db.channelGroups(media).single())
            db.changePlaylist(db.playlists().single(), "Second", true)
            assertEquals(media, db.timeline(scope).items.single().id)
            db.changePlaylist(db.playlists().single(), null, false)
            assertFalse(db.channelGroups(media).single().member)
            db.importPlaylist(station(2).byteInputStream(), {}, {})
            assertTrue(db.timeline(GuideRequest(now)).items.single().id > media)
            assertTrue(db.timeline(scope.copy(favorites = false)).items.isEmpty())
        }
    }

    @Test fun staleEditorCannotAddAnUnrelatedStreamAfterTwoRefreshes() {
        library().use { db ->
            val original = station() + "\n" + station(2)
            db.publish(PlaylistTarget("News"), original.byteInputStream(), {}, {})
            val reviewed = db.timeline(GuideRequest(now)).items.last().id
            db.createChannelGroup("Today", null)
            val group = db.channelGroups(reviewed).single()
            for (file in listOf(station(), station() + "\n" + station(3))) {
                library().use { worker ->
                    val target = PlaylistTarget("News", worker.playlists().single(), automatic = true)
                    worker.publish(target, file.byteInputStream(), {}, {})
                }
            }
            val replacement = db.timeline(GuideRequest(now)).items.last().id
            assertTrue(replacement > reviewed)
            rejected(409) { db.setChannelGroup(group, reviewed, true) }
            rejected(409) { db.createChannelGroup("Breaking", reviewed) }
            assertEquals(listOf(group), db.channelGroups(replacement))
        }
    }

    @Test fun exhaustedMediaIdsRollBackTheBatchAndAllowUpdates() {
        library().use { db ->
            db.writableDatabase.execSQL("UPDATE media_sequence SET last_id=?", arrayOf(Int.MAX_VALUE - 1))
            val file = station() + "\n" + station(2)
            assertThrows(PlaylistTooLarge::class.java) { db.importPlaylist(file.byteInputStream(), {}, {}) }
            assertTrue(db.playlists().isEmpty())
            db.importPlaylist(station().byteInputStream(), {}, {})
            db.importPlaylist(station(category = "New").byteInputStream(), {}, {})
            val item = db.timeline(GuideRequest(now)).items.single()
            assertEquals(Int.MAX_VALUE, item.id)
            assertEquals("New", item.group)
        }
    }

    @Test fun revisionsPreventStaleEditsAndDeletingAGroupKeepsTheChannel() {
        library().use { db ->
            db.importPlaylist(station().byteInputStream(), {}, {})
            val media = db.timeline(GuideRequest(now)).items.single().id
            val id = db.createChannelGroup("  News  ", media)
            val second = db.createChannelGroup("news", null)
            val initial = ChannelGroup(id, "News", 1, true)
            assertEquals(listOf(initial, ChannelGroup(second, "news", 1, false)), db.channelGroups(media))
            assertTrue(db.channelGroups().none { it.member })
            assertTrue(db.channelGroups(media + 1).none { it.member })
            rejected(409) { db.createChannelGroup("News", null) }
            rejected(409) { db.changeChannelGroup(initial, "news") }
            rejected(400) { db.changeChannelGroup(initial, "bad/name") }
            library().use { other -> other.changeChannelGroup(initial, "Today") }
            rejected(409) { db.changeChannelGroup(initial, null) }
            rejected(409) { db.changeChannelGroup(initial, "Stale") }
            rejected(409) { db.setChannelGroup(initial, media, false) }
            val renamed = db.channelGroups(media).first()
            assertEquals(ChannelGroup(id, "Today", 2, true), renamed)
            db.setChannelGroup(renamed, media, true)
            val updated = db.channelGroups(media).first()
            assertEquals(renamed.copy(revision = 3), updated)
            db.changeChannelGroup(updated, null)
            db.changeChannelGroup(db.channelGroups().single(), null)
            assertTrue(db.createChannelGroup("Today", null) > second)
            assertTrue(db.timeline(GuideRequest(now, customGroup = id)).items.isEmpty())
            assertEquals(media, db.timeline(GuideRequest(now)).items.single().id)
        }
    }

    @Test fun onlyEnabledLiveSourcesCanBeAddedEvenWhenTheDefaultSourceIsVod() {
        library().use { db ->
            val film = station().replace(":-1", ":90")
            db.publish(PlaylistTarget("Film"), film.byteInputStream(), {}, {})
            val media = db.library(Filter("vod")).items.single().id
            rejected(409) { db.createChannelGroup("First", media) }
            assertTrue(db.channelGroups().isEmpty())
            db.publish(PlaylistTarget("Live"), station().byteInputStream(), {}, {})
            val playlist = db.playlists().first()
            val id = db.createChannelGroup("First", media)
            val scope = GuideRequest(now, customGroup = id)
            assertTrue(db.timeline(scope).items.isEmpty())
            assertEquals(media, db.timeline(scope.copy(playlist = playlist.id)).items.single().id)
            db.changePlaylist(playlist, "Live", false)
            val before = db.channelGroups(media).single()
            rejected(409) { db.setChannelGroup(before, media, true) }
            rejected(409) { db.setChannelGroup(before, media + 1, false) }
            rejected(400) { db.setChannelGroup(before, 0, true) }
            assertEquals(before, db.channelGroups(media).single())
            db.setChannelGroup(before, media, false)
            assertEquals(before.copy(member = false, revision = 2), db.channelGroups(media).single())
        }
    }

    @Test fun groupLimitAndNamesAreValidatedBeforeWriting() {
        library().use { db ->
            for (name in listOf(" ", "-bad", "A".repeat(49))) {
                rejected(400) { db.createChannelGroup(name, null) }
            }
            db.createChannelGroup("A".repeat(48), null)
            for (i in 2..MAX_CHANNEL_GROUPS) db.createChannelGroup("Group $i", null)
            rejected(409) { db.createChannelGroup("Too many", null) }
            assertEquals(MAX_CHANNEL_GROUPS, db.channelGroups().size)
        }
    }

    @Test fun membershipIntersectsPlaylistCategoryAndFavoritesBeforeBothGuideCursorsAndSearch() {
        library().use { db ->
            val stations = (1..106).joinToString("\n") { station(it, if (it == 106) "Other" else "Local") }
            db.importPlaylist(stations.byteInputStream(), {}, {})
            val list = db.playlists().single()
            db.importGuide(list, fixtureGuide("one", now).inputStream(), {}, {})
            val id = db.createChannelGroup("Selected", null)
            val all = db.searchGuide(GuideRequest(now), "News", null)
            val second = db.searchGuide(GuideRequest(now), "News", all.items.last().cursor)
            val last = db.searchGuide(GuideRequest(now), "News", second.items.last().cursor)
            val hits = all.items + second.items + last.items
            hits.forEachIndexed { index, hit ->
                if (index % 2 == 1) db.setChannelGroup(db.channelGroups().single(), hit.id, true)
                if (index != 103) db.favorite(hit.id, true)
            }
            val scope = GuideRequest(now, favorites = true, playlist = list.id, group = "Local", customGroup = id)
            val expected = hits.filterIndexed { index, _ -> index % 2 == 1 && index < 103 }
            val channels=db.searchChannels(scope,"STATION",0)
            assertTrue(channels.more)
            val more=db.searchChannels(scope,"station",channels.items.last().id)
            assertFalse(more.more)
            assertEquals(expected.map { it.id },(channels.items+more.items).map { it.id })
            val first = db.searchGuide(scope, "News", null)
            assertTrue(first.more)
            val next = db.searchGuide(scope, "News", first.items.last().cursor)
            assertFalse(next.more)
            assertEquals(expected, first.items + next.items)
            val page = db.timeline(scope.copy(after = expected[23].id))
            assertEquals(expected[11].id, page.previous)
            assertEquals(expected.slice(24..35).map { it.id }, page.items.map { it.id })
            val missing = scope.copy(customGroup = id + 1, after = expected.last().id)
            assertTrue(db.searchGuide(missing, "News", null).items.isEmpty())
            assertNull(db.timeline(missing).previous)
            assertTrue(db.timeline(missing).items.isEmpty())
        }
    }
}
