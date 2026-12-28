package dev.nuvora.player

import android.app.Application
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TvRowsTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val series = Film("tt1234567","Harbour",true,2024)
    private val first = Installment("tt1234567:1:1",1,1,"Morning tide","","","",null)
    private val partial = ContinueItem(CatalogPlay(series,first),42,duration = 82)
    private val episode = CatalogPlay(series,first.copy(id = "tt1234567:1:2",number = 2))
    private val movie = CatalogPlay(Film("tt1234568","Summit",false),null)

    @Test fun combinedPrefersProgressAndDoesNotRestoreHiddenCheckpoints() {
        val hidden = ContinueItem(movie,21)
        val local = Title(98,"Unmatched movie","Local","vod",33.0,false,167)
        val activity = ActivityRows(listOf(hidden,partial),listOf(partial),listOf(local))
        val next = CatalogPlay(Film("tt1234569","Forest",true),first.copy(id = "tt1234569:1:1"))
        val rows = tvRows(TvRow.entries.toSet(),activity,listOf(episode,next),
            listOf(Card(VideoKind.MOVIE,movie.film.id,movie.film.title)))
        assertEquals(4,rows.size)
        val progress = rows.getValue(TvRow.CONTINUE)
        assertEquals(listOf(42L,33L),progress.map { it.seconds })
        assertEquals(listOf(82L,167L),progress.map { it.duration })
        assertEquals(TvTarget.Legacy(local),progress.last().target)
        assertEquals(listOf(episode,next),rows.getValue(TvRow.NEXT).map { it.play })
        assertEquals(progress + TvListing.catalog(next),rows.getValue(TvRow.COMBINED))
        assertEquals(movie,rows.getValue(TvRow.WATCHLIST).single().play)
        assertTrue(tvRows(emptySet(),activity,listOf(episode),emptyList()).isEmpty())
    }

    @Test fun publishOnlySelectedRowsWithBoundedUniqueEntries() {
        val cards = List(40) { Card(VideoKind.MOVIE,"name:film:$it","Film $it") }
        val rows = tvRows(setOf(TvRow.WATCHLIST),ActivityRows(),listOf(episode),cards.flatMap { listOf(it,it) })
        assertEquals(setOf(TvRow.WATCHLIST),rows.keys)
        assertEquals(cards.take(16).map { TvTarget.Saved(it) },rows.values.single().map { it.target })
        assertEquals("Test … extra", "Test https://example.com/a?token=secret extra".tvLabel())
    }

    @Test fun rejectForeignChangedAndReplayedLinksAndKeepOptInPerProfile() {
        val choices = TvChoices(app)
        val managed = "a".repeat(64)+"-77"
        val local = "local-233c49f0-6b58-41e2-a732-0f7a7e247852"
        val row = TvRow.NEXT
        val item = TvListing.catalog(episode)
        assertNull(choices.owner)
        assertTrue(choices.selected(managed).isEmpty())
        choices.activate(managed)
        choices.choose(managed,row,true)
        val token = choices.token(row,item)
        val launch = app.previewIntent(token)
        val encoded = launch.toUri(Intent.URI_INTENT_SCHEME)
        assertFalse(encoded.contains(managed) || encoded.contains(series.id) || encoded.contains(series.title))
        assertNull(choices.request(launch))
        choices.published(managed,row,listOf(TvEntry(item,token,null)))
        assertEquals("77", TvChoices(app).request(Intent.parseUri(encoded,Intent.URI_INTENT_SCHEME))?.viewer)
        assertNull(choices.request(Intent(launch).setAction(Intent.ACTION_MAIN)))
        assertNull(choices.request(Intent(launch).setData(launch.data?.buildUpon()?.appendQueryParameter("play","true")?.build())))
        assertNull(choices.request(Intent(launch).setData(launch.data?.buildUpon()?.authority("other")?.build())))
        assertNull(choices.request(app.previewIntent("1".repeat(64))))
        choices.activate(null)
        assertTrue(choices.cleanupPending)
        assertNull(choices.request(launch))
        choices.cleaned()
        choices.activate(local)
        assertTrue(choices.selected(local).isEmpty())
        assertFalse(choices.cleanupPending)
        choices.choose(local,row,true)
        val other = choices.token(row,item)
        assertNotEquals(token,other)
        choices.published(local,row,listOf(TvEntry(item,other,null)))
        assertEquals(local,choices.request(app.previewIntent(other))?.viewer)
        assertNull(choices.request(launch))
        choices.choose(local,row,false)
        assertNull(choices.request(app.previewIntent(other)))
        choices.activate(managed)
        assertTrue(row in choices.selected(managed))
        assertNotEquals(token,choices.token(row,item))
        assertNull(choices.request(launch))
    }

    @Test fun launcherDismissalIsPrivateToRowEpisodeAndProfile() {
        val choices = TvChoices(app)
        val scope = "local"
        val row = TvRow.COMBINED
        choices.activate(scope)
        choices.choose(scope,row,true)
        val item = TvListing.catalog(episode)
        val token = choices.token(row,item)
        choices.published(scope,row,listOf(TvEntry(item,token,null)))
        assertFalse(choices.dismiss(TvRow.NEXT,token))
        assertFalse(choices.dismiss(row,"spoof"))
        assertTrue(choices.dismiss(row,token))
        assertNull(choices.request(app.previewIntent(token)))
        val previous = TvListing.catalog(partial.play)
        val all = listOf(previous,item)
        choices.activate(null)
        val reloaded = TvChoices(app)
        assertEquals(listOf(previous),reloaded.visible(scope,row,all))
        assertEquals(all,reloaded.visible(scope,TvRow.NEXT,all))
        assertEquals(all,reloaded.visible("another-profile",row,all))
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun activityArtIsAlwaysWideAndOnlyEpisodesHaveBadges() {
        val art = TvArtwork(app)
        val poster = android.graphics.Bitmap.createBitmap(320,480,android.graphics.Bitmap.Config.ARGB_8888)
        poster.eraseColor(android.graphics.Color.GREEN)
        val wide = art.wideCard(poster,first)
        val plain = art.wideCard(poster,null)
        assertEquals(640,wide.width)
        assertEquals(360,wide.height)
        assertEquals(android.graphics.Color.GREEN,wide.getPixel(320,15))
        // A portrait-only fallback fills the landscape frame without side bars.
        assertEquals(android.graphics.Color.GREEN,wide.getPixel(16,15))
        assertEquals(android.graphics.Color.GREEN,plain.getPixel(620,345))
        assertNotEquals(wide.getPixel(32,300),plain.getPixel(32,300))
        assertEquals(plain.getPixel(240,300),wide.getPixel(240,300))
        assertEquals(plain.getPixel(320,350),wide.getPixel(320,350))
        assertNotEquals(TvListing.catalog(movie).coverKey,TvListing.saved(movie.film.card()).coverKey)
        assertTrue(TvListing.catalog(movie).wide)
        assertFalse(TvListing.saved(movie.film.card()).wide)
        val fallback = art.wideCard(null,first)
        assertEquals(640,fallback.width)
        assertEquals(360,fallback.height)
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun offlineWideFallbackCanBePublishedAndRetriedWithoutAffectingWatchlist() {
        val art = TvArtwork(app)
        val entry = TvListing.catalog(episode)
        val first = requireNotNull(art.cached(entry,"local"))
        assertFalse(first.portrait)
        assertTrue(first.provisional)
        assertEquals(first,art.cached(entry,"local"))
        assertNotEquals(first,art.cached(entry,"another"))
        assertNull(art.cached(TvListing.saved(movie.film.card()),"local"))
        val noSource = TvListing.legacy(Title(11,"Local title","Local","vod",33.0,false,187))
        assertFalse(requireNotNull(art.cached(noSource,"local")).provisional)
        art.retain(emptySet())
    }

    @Test fun mobileNeverExposesPreviewSettings() {
        assertFalse(app.supportsTvRows())
    }
}
