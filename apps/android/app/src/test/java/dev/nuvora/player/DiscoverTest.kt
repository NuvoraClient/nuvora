package dev.nuvora.player

import android.app.Activity
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import androidx.core.view.descendants
import javax.crypto.KeyGenerator
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiscoverTest {
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private fun store() = UnifiedStore(RuntimeEnvironment.getApplication()) { key }
    private val view = UnifiedBrowser(Member("Viewer","dark",false,true),"local")
    private fun movie(i: Int, name: String) = playlistVersion(i,name,"Cinema","vod","",null,null)

    @Test fun returningToAPagedWatchlistRechecksMembershipAndKeepsTheNextCursor() = runBlocking {
        store().use {
            val library = it.library("local")
            val cards = List(57) { i -> movie(i+1,"Harbour $i (2024)").card() }.reversed()
            for (card in cards.reversed()) library.discover.set(card,WATCHLIST,true)
            val previous = DiscoveryPage(Section.SAVED,items=cards.take(49),offset=24,focus=cards[40].id,scroll=160)
            library.discover.set(cards[2],WATCHLIST,false)
            val restored = requireNotNull(library.discover(view,previous).discovery)
            assertEquals(previous.focus,restored.focus)
            assertEquals(160,restored.scroll)
            assertEquals(cards.filterIndexed { index,_ -> index != 2 }.take(49),restored.items)
            val next = library.discover(view,previous.copy(items=emptyList(),offset=48)).discovery!!
            assertEquals(restored.items.last(),next.items.first())
            assertEquals(cards.last(),next.items.last())
        }
    }

    @Test fun seasonOrderSpecialsPagingAndIndependentShowIdentifiers() {
        store().use {
            val library = it.library("local")
            fun add(id: Int, s: Int, n: Int, series: String) =
                library.save(playlistVersion(id,"Part $n","Series","episode","",s,n,series))
            add(1,10,1,"first")
            add(2,2,7,"other")
            add(3,0,1,"first")
            repeat(30) { n -> add(n+4,2,30-n,"first") }
            val shows = library.browse(Criteria(kind=VideoKind.SHOW),0)
            assertEquals(2,shows.size)
            val seasons = library.browse(Criteria(),0,shows.first())
            assertEquals(listOf(0,2,10),seasons.map { it.season })
            val first = library.browse(Criteria(),0,seasons[1])
            val next = library.browse(Criteria(),24,seasons[1])
            assertEquals((1..25).toList(),first.map { it.number })
            assertEquals(first.last(),next.first())
            assertEquals(30,next.last().number)
            assertEquals(1,library.browse(Criteria(),0,shows.last()).size)
            val a = playlistVersion(101,"Bay (2024) S01E05","Shows","episode","",null,null)
            val b = playlistVersion(102,"Bay (2024) S02E03","Shows","episode","",null,null)
            library.save(a)
            library.save(b)
            val bay = library.browse(Criteria("bay",VideoKind.SHOW),0).single()
            assertEquals("name:bay:2024",bay.match)
            assertEquals(2,library.browse(Criteria(),0,bay).size)
            library.cache(bay.id,JSONObject("""{"cast":"Rose"}"""))
            assertEquals(bay,library.browse(Criteria("rose",VideoKind.SHOW),0).single())
            library.correct(b,"tmdb:77:0:1")
            assertEquals(1,library.browse(Criteria(),0,bay).size)
        }
    }

    @Test fun searchCombinesTermsFiltersAndCreditsAcrossVersions() {
        store().use { store ->
            val library = store.library("local")
            val a = movie(1,"Écho (2024) 720p")
            val b = movie(2,"Écho (2024) 1080p")
            listOf(a,b,movie(3,"Echo 1961"),movie(4,"Other 2024")).forEach(library::save)
            library.cache(a.group,JSONObject("""{"cast":"Luna River","genres":"Drama","crew":"Robin (Writer)"}"""))
            val filter = Criteria("ECHO river writer drama",VideoKind.MOVIE,2024,1080,Origin.PLAYLIST)
            assertEquals(b.group,library.browse(filter,0).single().id)
            assertTrue(library.browse(filter.copy(quality=2160),0).isEmpty())
            assertTrue(library.browse(filter.copy(source=Origin.SERVER),0).isEmpty())
            assertEquals(listOf(2024,1961),library.browse(Criteria("écho",newest=true),0).map { it.year })
            assertTrue(store.library("other").browse(filter,0).isEmpty())
            library.save(movie(3,"Clouds 1961"))
            assertEquals(1,library.browse(Criteria("echo"),0).size)
            library.configure(JSONObject())
            assertTrue(library.browse(filter,0).isEmpty())
            assertEquals(1,library.browse(Criteria("cinema echo"),0).size)
            library.replace(Origin.PLAYLIST,"playlist") {}
            assertTrue(library.browse(Criteria("cinema"),0).isEmpty())
        }
    }

    @Test fun watchlistAndCollectionsSurviveLossOfSourceWithoutGrantingPlayback() = runBlocking {
        val a = movie(1,"Écho (2024) 720p")
        val b = movie(2,"Sundown (2024)")
        val c = movie(3,"Starlight (1997)")
        val list = store().use { store ->
            val library = store.library("local")
            val data = library.discover
            listOf(a,b,c).forEach(library::save)
            val list = data.name("Family picks")
            data.set(a.card(),WATCHLIST,true)
            data.set(a.card(),list,true)
            data.set(a.card(),list,true)
            assertThrows(IllegalArgumentException::class.java) { data.name("family picks") }
            data.name("Winter",list)
            assertEquals(b.group,library.browse(Criteria(),0,recommend=true).single().id)
            library.cache(a.group,JSONObject("""{"title":"","description":"","credit":"","genres":"Drama"}"""))
            library.cache(c.group,JSONObject("""{"title":"","description":"","credit":"","genres":"Drama"}"""))
            assertEquals(listOf(c.group,b.group),library.browse(Criteria(),0,recommend=true).map { it.id })
            library.remove(a)
            val other = store.library("connect").discover
            assertTrue(other.picks(WATCHLIST,0).isEmpty())
            assertTrue(other.collections().isEmpty())
            assertThrows(IllegalArgumentException::class.java) { other.set(a.card(),list,true) }
            list
        }
        store().use { store ->
            val library = store.library("local")
            val data = library.discover
            assertEquals("Winter",data.collections().single().name)
            val card = data.picks(list,0).single()
            val destination = DiscoveryPage(Section.DETAILS,title=card)
            assertTrue(library.discover(view,destination).versions.isEmpty())
            library.save(a)
            assertEquals(a.id,library.discover(view,destination).versions.single().id)
            data.deleteList(list)
            assertTrue(data.picks(list,0).isEmpty())
            assertEquals(card,data.picks(WATCHLIST,0).single())
            data.set(card,WATCHLIST,false)
            assertTrue(data.membership(card).isEmpty())
        }
    }

    @Test fun chartsAreExplicitAndOnlyExactIdsSelectPlayableSources() = runBlocking {
        store().use { store ->
            val library = store.library("chart")
            library.configure(JSONObject("""{"tmdb":"token"}"""))
            val page = library.discover(view,DiscoveryPage(Section.CHART,chart=Chart.TRENDING_MOVIES)) { request ->
                assertEquals("/3/trending/movie/week?language=en-US",request.path)
                assertEquals(mapOf("Authorization" to "Bearer token"),request.headers)
                JSONObject("""{"results":[{"id":42,"title":"Echo","release_date":"2024-01-03"},
                    {"id":42,"title":"Duplicate"},{"id":3.4,"title":"Bad ID"},{"id":0,"title":"Invalid"},{"id":2,"title":"Adult","adult":true},{}]}""")
            }.discovery!!
            val hit = page.items.single()
            assertEquals(2024,hit.year)
            val detail = DiscoveryPage(Section.DETAILS,title=hit)
            val row = movie(1,"Echo (2024)")
            library.save(row)
            assertTrue(library.discover(view,detail).versions.isEmpty())
            library.correct(row,"tmdb:42")
            assertEquals(row.id,library.discover(view,detail).versions.single().id)
            assertEquals(page.items,library.discover(view,page) { error("Back must reuse chart") }.discovery!!.items)
        }
    }

    @Test fun partialCreditsAndOnlySafeTrailersForEveryKind() {
        val provider = MetadataProviders(JSONObject("""{"tmdb":"secret"}""")) { request ->
            assertTrue(request.path.endsWith("?append_to_response=credits,videos&language=en-US"))
            JSONObject("""{"name":"Pilot","title":"Movie","id":9,"season_number":1,"episode_number":3,
                "credits":{"cast":[{},{"name":"Amy"}],"crew":[{"job":"Director","name":"Ray"}]},
                "videos":{"results":[{"type":"Trailer","site":"YouTube","key":"../unsafe"},
                {"type":"Trailer","site":"Other","key":"aaaaaaaaaaa"},
                {"type":"Trailer","site":"YouTube","key":"abcd-ef_123"}]}}""")
        }
        for (result in listOf(provider.series("tmdb:9",null),provider.series("tmdb:9",1),
            provider.lookup("tmdb:9",false),provider.lookup("tmdb:9:1:3",true))) {
            assertEquals("Amy",result.fields.getString("cast"))
            assertEquals("Ray (Director)",result.fields.getString("crew"))
            assertEquals("abcd-ef_123",result.fields.getString("trailer"))
            assertTrue(result.images.isEmpty())
        }
        assertNull(Discovery.trailerId("abcdefghijk?x=1"))
        assertFalse(JSONObject().richFields().has("trailer"))
        assertThrows(IllegalArgumentException::class.java) { provider.series("tmdb:8",null) }
        val mismatch = MetadataProviders(JSONObject("""{"tmdb":"token"}""")) {
            JSONObject("""{"show_id":10,"name":"Pilot","season_number":1,"episode_number":3}""")
        }
        assertThrows(IllegalArgumentException::class.java) { mismatch.lookup("tmdb:9:1:3",true) }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phoneSearchCollectionAndRemovedSourceRestoreSelection() {
        val app = RuntimeEnvironment.getApplication()
        val model = LibraryModel(app,SessionStore(app,key),localKey={key},playlistKey={key},metadataKey={key},
            folderKey={key},cloudKey={key},addonKey={key})
        fun await(done: (Screen) -> Boolean) {
            repeat(500) {
                shadowOf(Looper.getMainLooper()).idleFor(40,java.util.concurrent.TimeUnit.MILLISECONDS)
                if (done(model.screen.value)) return
                Thread.sleep(10)
            }
            error("Unexpected screen ${model.screen.value.javaClass.simpleName}")
        }
        await { it is Screen.Welcome }
        LocalLibrary(app) { key }.use { library ->
            library.publish(PlaylistTarget("Cinema"), (1..30).joinToString("\n") {
                "#EXTINF:30,Harbour $it (2023) 1080p\nhttps://media.invalid/$it.mp4"
            }.byteInputStream(),{}, {})
            model.openLocal()
            await { it is Screen.Home }
            model.openDiscover()
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                fun current(): UnifiedBrowser {
                    await { it is Screen.Unified && !it.loading }
                    return (model.screen.value as Screen.Unified).browser
                }
                fun render(): ViewGroup {
                    val tree = unifiedView(Design(activity),Screen.Unified(current()),model) as ViewGroup
                    activity.setContentView(tree)
                    shadowOf(Looper.getMainLooper()).idle()
                    return tree
                }
                fun ViewGroup.click(label: String) {
                    assertTrue(descendants.filterIsInstance<Button>().single { it.text == label }.performClick())
                }
                render().click("Refresh")
                render().click("Advanced search")
                val form = render()
                form.descendants.filterIsInstance<EditText>().first().setText("Harbour")
                form.click("Type · Any")
                form.click("Search")
                // A form stays on screen until the write or query succeeds.
                await { it is Screen.Unified && it.browser.discovery?.section == Section.RESULTS }
                val results = render()
                val scroll = results.descendants.filterIsInstance<android.widget.ScrollView>().single()
                shadowOf(Looper.getMainLooper()).idleFor(100,java.util.concurrent.TimeUnit.MILLISECONDS)
                scroll.scrollTo(0,scroll.getChildAt(0).height)
                await { it is Screen.Unified && it.browser.discovery?.offset==24 }
                assertEquals(30,current().discovery!!.items.size)
                val page = current().discovery!!
                assertEquals(24,page.offset)
                val selected = page.items.last()
                render().click(selected.title)
                render().click("Add to collection")
                val panel = render()
                panel.descendants.filterIsInstance<EditText>().single().setText("Travel")
                panel.click("Create and add title")
                await { it is Screen.Unified && it.browser.discovery?.saved?.isNotEmpty() == true }
                assertEquals("Travel",current().discovery!!.lists.single().name)
                model.unifiedBack()
                assertEquals(selected.id,current().versions.single().group)
                library.changePlaylist(library.playlists().single(),null,false)
                render().click("Play automatically")
                assertEquals(R.string.version_unavailable,current().notice)
                model.unifiedBack()
                val restored = current().discovery!!
                assertEquals(page.offset,restored.offset)
                assertEquals(selected.id,restored.focus)
                model.unifiedBack()
                assertEquals("Harbour",render().descendants.filterIsInstance<EditText>().first().text.toString())
                model.unifiedBack()
                render().click("Refresh")
                render().click("Collections")
                render().click("Travel")
                render().click(selected.title)
                assertTrue(current().versions.isEmpty())
            }
        }
    }

    @Test fun upgradeBackfillsEachLibraryOnItsFirstOpen() {
        store().use {
            it.library("local").save(movie(1,"Echo 2024"))
            it.library("server").save(movie(2,"Summer 2020"))
            val db = it.writableDatabase
            db.execSQL("DROP TRIGGER forget_version")
            db.execSQL("DROP TRIGGER forget_details")
            for (name in listOf("catalog","words","collections","picks","pending_catalog")) db.execSQL("DROP TABLE $name")
            db.version = 1
        }
        store().use {
            assertEquals("Echo 2024",it.library("local").browse(Criteria("echo"),0).single().title)
            assertEquals(1,android.database.DatabaseUtils.queryNumEntries(it.readableDatabase,"pending_catalog").toInt())
            assertEquals("Summer 2020",it.library("server").browse(Criteria("summer"),0).single().title)
        }
    }
}
