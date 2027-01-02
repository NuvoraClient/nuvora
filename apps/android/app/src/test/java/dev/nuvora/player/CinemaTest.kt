package dev.nuvora.player

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ViewGroup
import android.view.View
import android.view.KeyEvent
import android.widget.Button
import android.widget.TextView
import androidx.core.view.descendants
import androidx.core.view.ancestors
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CinemaTest {
    @Test fun headingWeightsReuseTheBundledFontAndKeepTheOriginalGlyphs() {
        val context = app
        val words = "Three harbours 0123"
        for ((size, weight) in listOf(18 to 700, 24 to 800)) {
            val original = TextView(context).apply {
                typeface = resources.getFont(R.font.manrope)
                fontVariationSettings = "'wght' $weight"
            }
            val heading = Design(context).text(words, size, true)
            fun render(view: TextView): Bitmap {
                val image = Bitmap.createBitmap(640,80, Bitmap.Config.ARGB_8888)
                val ink = android.graphics.Paint(view.paint).apply {
                    color = android.graphics.Color.WHITE
                    textSize = 40f
                    letterSpacing = 0f
                }
                Canvas(image).drawText(words, 0f, 60f, ink)
                return image
            }
            assertTrue(render(original).sameAs(render(heading)))
            assertSame(heading.typeface, Design(context).text("Next", size, true).typeface)
            val custom = Design(context, options = JSONObject().put("font","monospace"))
            assertNotSame(heading.typeface, custom.text(words, size, true).typeface)
        }
    }

    @Test fun panoramaReusesGeometryAcrossScreensAndRebuildsAfterEviction() {
        val context = app
        val image = Bitmap.createBitmap(640,360, Bitmap.Config.ARGB_8888)
        val shapes = mutableListOf<android.graphics.Path>()
        val canvas = object : Canvas(image) {
            override fun drawPath(path: android.graphics.Path, paint: android.graphics.Paint) {
                shapes.add(path)
                super.drawPath(path, paint)
            }
        }
        fun draw(width: Int): android.graphics.Path {
            shapes.clear()
            image.eraseColor(0)
            Panorama(context).apply { layout(0, 0, width, 360); draw(canvas) }
            return shapes.first()
        }
        val first = draw(640)
        val expected = image.copy(Bitmap.Config.ARGB_8888, false)
        assertSame(first, draw(640))
        for (width in 630..633) assertNotSame(first, draw(width))
        assertNotSame(first, draw(640))
        assertTrue(image.sameAs(expected))
    }

    @Test fun idleSyncReconcilesHomeButPermissionsAndEventsAreImmediate() {
        val reads = HomeReads()
        assertTrue(reads.due(0, false))
        reads.completed(0)
        assertFalse(reads.due(30_000, false))
        assertTrue(reads.due(30_001, true))
        assertFalse(reads.due(119_999, false))
        assertTrue(reads.due(120_000, false))
    }

    private val app:Application=RuntimeEnvironment.getApplication()
    private val key=KeyGenerator.getInstance("AES").generateKey()
    private val model=LibraryModel(app,SessionStore(app,key),localKey={key},playlistKey={key},metadataKey={key},
        folderKey={key},cloudKey={key},addonKey={key})
    private val series="""{"id":"tt1234567","type":"series","name":"Westward","releaseInfo":"2019–2024",
        "imdbRating":"8.6","moviedb_id":459,"description":"A little harbour on the Atlantic coast.",
        "videos":[{"season":0,"episode":1,"title":"Behind the scenes"},{"season":2,"episode":1,"title":"Home again","tvdb_id":78}]}"""
    private fun View.clickSourceRow() {
        val row=ancestors.filterIsInstance<View>().first { it.isClickable }
        assertTrue(row.isShown)
        assertTrue(row.performClick())
    }

    private fun waitFor(condition:()->Boolean) {
        repeat(400) {
            shadowOf(Looper.getMainLooper()).idleFor(40,java.util.concurrent.TimeUnit.MILLISECONDS)
            if(condition()) return
            Thread.sleep(10)
        }
        fail("UI did not reach expected state")
    }
    private fun captureActivity(root:ViewGroup,name:String) {
        System.getenv("NUVORA_SCREENSHOTS")?.let { dir ->
            shadowOf(Looper.getMainLooper()).idleFor(350,java.util.concurrent.TimeUnit.MILLISECONDS)
            val bitmap=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
            val canvas=Canvas(bitmap)
            canvas.drawColor(Design(root.context).background)
            root.draw(canvas)
            File(dir).mkdirs()
            File(dir,"$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        }
    }

    private fun home():Screen.Home {
        waitFor { model.screen.value is Screen.Welcome }
        model.openLocal()
        waitFor { model.screen.value is Screen.Home }
        return model.screen.value as Screen.Home
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun startupCoversTheFirstViewportUntilBothHeaderAndCardsOrTheDeadline() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity,options = JSONObject().put("motion",0))
            val main = shadowOf(Looper.getMainLooper())
            fun step(ms: Long) = main.idleFor(ms,java.util.concurrent.TimeUnit.MILLISECONDS)
            for (slow in listOf(false,true)) {
                val startup = BrowseStartup(design)
                val card = Button(activity)
                val page = startup.cover(card) as ViewGroup
                activity.setContentView(page)
                startup.expectHeader()
                val image = kotlinx.coroutines.Job()
                startup.card(card,image)
                step(40)
                assertTrue(startup.active)
                assertTrue(page.descendants.any { it is android.widget.ProgressBar && it.isShown })
                startup.headerReady()
                step(60)
                assertTrue(startup.active)
                if (slow) {
                    step(1800)
                    assertTrue(startup.active)
                    step(150)
                } else {
                    image.complete()
                    step(40)
                }
                assertFalse(startup.active)
                assertEquals(1,page.childCount)
                assertSame(card,page.getChildAt(0))
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO,card.importantForAccessibility)
                image.cancel()
            }
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun viewportWarmsAheadAndReleasesDistantRowsWithoutLosingTheReturnPath() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity)
            val content = design.column()
            val list = ContentScroll(activity)
            list.addView(content,MATCH,WRAP)
            val counts = IntArray(6)
            val prefetch = mutableMapOf<Int,kotlinx.coroutines.Job>()
            val covers = List(counts.size) { i ->
                val view = ArtworkView(activity)
                content.addView(view,MATCH,200)
                view.whenInViewport({ kotlinx.coroutines.Job().also { prefetch[i] = it } },view::releaseArtwork) {
                    counts[i]++
                    view.setImageDrawable(android.graphics.drawable.ColorDrawable(i))
                }
                view
            }
            val frame = android.widget.FrameLayout(activity)
            frame.addView(list,MATCH,300)
            activity.setContentView(frame)
            val main = shadowOf(Looper.getMainLooper())
            fun settle() = main.idleFor(240,java.util.concurrent.TimeUnit.MILLISECONDS)
            settle()
            assertArrayEquals(intArrayOf(1,1,0,0,0,0),counts)
            assertEquals(setOf(2),prefetch.keys)
            list.scrollTo(0,900)
            settle()
            assertNull(covers[0].drawable)
            assertNull(covers[1].drawable)
            assertTrue(prefetch.getValue(2).isCancelled)
            assertArrayEquals(intArrayOf(1,1,0,0,1,1),counts)
            list.scrollTo(0,0)
            settle()
            assertNotNull(covers[0].drawable)
            assertNull(covers[5].drawable)
            assertArrayEquals(intArrayOf(2,2,0,0,1,1),counts)
            frame.removeView(list)
            frame.addView(list,MATCH,300)
            settle()
            assertNotNull("Visible artwork must rebind after reattachment",covers[0].drawable)
            assertEquals(3,counts[0])
        }
    }

    @Test fun artworkAndTextShareTheSameFractionIncludingFastReversals() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity)
            val words = TitleCaption(design,false,true)
            val art = TitleArtwork(design,words)
            val root = android.widget.FrameLayout(activity)
            root.addView(art.view,MATCH,300)
            root.addView(words.view,MATCH,300)
            activity.setContentView(root)
            val first = PreviewFrame(Film("one","First",false),Bitmap.createBitmap(320,180,Bitmap.Config.ARGB_8888),null)
            val next = PreviewFrame(Film("two","Second",false),Bitmap.createBitmap(320,180,Bitmap.Config.ARGB_8888),null)
            art.bind(first)
            waitFor { words.view.isLaidOut && art.view.isLaidOut }
            val main = shadowOf(Looper.getMainLooper())
            // Step vsync manually. Robolectric normally runs the whole animation on idle.
            org.robolectric.shadows.ShadowChoreographer.setPaused(true)
            org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
            val image = art.view.getChildAt(2)
            for ((index,frame) in listOf(next,first,next).withIndex()) {
                art.bind(frame)
                val label = words.view.getChildAt(1 - index%2)
                val samples = mutableListOf(image.alpha)
                repeat(4) {
                    main.idleFor(25,java.util.concurrent.TimeUnit.MILLISECONDS)
                    samples.add(image.alpha)
                    assertEquals(image.alpha,label.alpha,.001f)
                }
                assertTrue("Frame $index alpha $samples, fade ${design.duration(Motion.BACKDROP)}",image.alpha in .01f..0.99f)
            }
            main.idleFor(300,java.util.concurrent.TimeUnit.MILLISECONDS)
            assertEquals(1f,image.alpha,0f)
            assertNull((art.view.getChildAt(1) as android.widget.ImageView).drawable)
        }
    }

    @Test fun episodeCardsRecoverTheExactStillAndRejectPortraitSeasonArt() {
        CinemaNetwork.clear()
        val cinema = runBlocking { model.cinema(home()) }
        val catalog = cinema.index.sampleCatalog(app,series)
        val row = catalog.first()
        val film = requireNotNull(Cinemeta.parse(row))
        val ep = film.episodes.single()
        val actual = "https://image.tmdb.org/t/p/original/test-still.png"
        val data = java.io.ByteArrayOutputStream()
        Bitmap.createBitmap(640,360,Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.GREEN)
            compress(Bitmap.CompressFormat.PNG,100,data)
            recycle()
        }
        cinema.index.cacheFeed(positionDigest(actual),data.toByteArray())
        row.getJSONArray("videos").getJSONObject(1).put("thumbnail",actual)
        cinema.index.cacheFeed(positionDigest(Cinemeta.details(film)),JSONObject().put("meta",row).toString().toByteArray())
        val seed = film.copy(episodes=emptyList())
        for (image in listOf("",film.background,catalog[1].getString("poster"))) {
            val play = CatalogPlay(seed,ep.copy(image=image))
            val result = runBlocking { cinema.episodeArtwork(play,640,ArtPriority.VISIBLE) }!!
            assertTrue(result.still)
            assertEquals(android.graphics.Color.GREEN,result.bitmap.getPixel(0,0))
            val card = TvArtwork(app).wideCard(result.bitmap,play.episode)
            assertEquals(640,card.width)
            assertEquals(360,card.height)
            assertEquals(android.graphics.Color.GREEN,card.getPixel(24,30))
            card.recycle()
        }
        val other = ep.copy(number=3,id="tt1234567:2:3")
        val fallback = runBlocking { cinema.episodeArtwork(CatalogPlay(seed,other),640,ArtPriority.VISIBLE) }
        assertTrue(fallback?.still == false)
        val unavailable = film.copy(background="",episodes=listOf(ep.copy(image=film.poster)))
        assertNull(runBlocking { cinema.episodeArtwork(CatalogPlay(unavailable,ep),640,ArtPriority.VISIBLE) })
        model.exitLocal()
    }

    @Test fun fixedArtworkKeepsItsParentLaidOutWhenSwitchingFromIconToPoster() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val parent = android.widget.FrameLayout(activity)
            val art = ArtworkView(activity).apply {
                scaleType = android.widget.ImageView.ScaleType.CENTER
                setImageResource(R.drawable.ic_movie)
            }
            parent.addView(art,120,180)
            activity.setContentView(parent)
            waitFor { art.isLaidOut && !parent.isLayoutRequested }
            val bitmap = Bitmap.createBitmap(320,480,Bitmap.Config.ARGB_8888)
            art.bind(bitmap,android.widget.ImageView.ScaleType.CENTER_CROP)
            assertFalse(parent.isLayoutRequested)
            assertSame(bitmap,(art.drawable as android.graphics.drawable.BitmapDrawable).bitmap)
            assertEquals(120,art.width)
            assertEquals(180,art.height)
        }
    }

    @Test fun selectHeldWhileLoadingCannotActivateAnUnseenCard() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val startup = BrowseStartup(Design(activity))
            var selections = 0
            val card = Button(activity).apply {
                setOnClickListener { selections++ }
                setOnLongClickListener { selections++; true }
            }
            val page = startup.cover(card)
            activity.setContentView(page)
            waitFor { card.isLaidOut }
            assertTrue(card.requestFocusFromTouch())
            val key = KeyEvent.KEYCODE_DPAD_CENTER
            assertTrue(page.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,key)))
            assertFalse(startup.active)
            assertTrue(page.dispatchKeyEvent(KeyEvent(0,600,KeyEvent.ACTION_DOWN,key,1)))
            assertTrue(page.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,key)))
            assertEquals(0,selections)
            assertTrue(page.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,key)))
            assertTrue(page.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,key)))
            waitFor { selections == 1 }
        }
    }

    @Test fun previewsCommitOnceAndOnlyUseLateLogosOnRevisit() {
        CinemaNetwork.clear()
        val cinema = runBlocking { model.cinema(home()) }
        val row = cinema.index.sampleCatalog(app,series).first()
        val full = requireNotNull(Cinemeta.parse(row))
        val seed = full.copy(background = "", logo = "", episodes = emptyList())
        val other = Film("library:one","Local film",false)
        val slow = kotlinx.coroutines.CompletableDeferred<Result<Film>>()
        val scope = kotlinx.coroutines.MainScope()
        val main = shadowOf(Looper.getMainLooper())
        val frames = mutableListOf<PreviewFrame>()
        val preview = TitlePreview(Design(app),scope,cinema) { frames.add(it) }
        preview.select(other)
        preview.select(seed,resolved=slow)
        main.idleFor(450,java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf(other),frames.map { it.film })
        main.idleFor(60,java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf(other,seed),frames.map { it.film })
        assertNull(frames.last().logo)
        assertNull(frames.last().landscape)
        slow.complete(Result.success(full))
        val side = CinemaNetwork.backdropSize(app.resources.displayMetrics.widthPixels)
        waitFor { cinema.net.cachedImage(full.logo,800) != null && cinema.net.cachedImage(full.background,side) != null }
        assertEquals(2,frames.size)
        preview.select(other)
        preview.select(seed)
        assertEquals(4,frames.size)
        assertNotNull(frames.last().logo)
        assertNotNull(frames.last().landscape)
        preview.select(seed)
        main.idleFor(600,java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(4,frames.size)
        scope.cancel()
        model.exitLocal()
    }

    @Test fun retainedHomeDefersLateRowsAndCancelsThemWhenThePageIsDiscarded() {
        val page = BrowseJobs()
        val main = shadowOf(Looper.getMainLooper())
        var rows = 0
        fun row() = page.previews.launch {
            page.awaitVisible()
            rows++
        }
        val first = row()
        assertTrue(page.hide())
        main.idle()
        assertEquals(0,rows)
        assertTrue(first.isActive)
        page.show()
        main.idle()
        assertEquals(1,rows)
        val action = page.launch { kotlinx.coroutines.awaitCancellation() }
        assertFalse(page.hide())
        action.cancel()
        main.idle()
        assertTrue(page.hide())
        val second = row()
        main.idle()
        page.cancel()
        main.idle()
        assertTrue(second.isCancelled)
        assertEquals(1,rows)
    }

    @Test fun homeSyncWaitsForTheLastPickerAndKeepsTheLatestShelves() {
        val home = home()
        val first = model.sourcePickerOpened(home)
        val replacement = model.sourcePickerOpened(home)
        val movie = Title(12, "New movie", "", "vod", 0.0, false)
        val updated = home.shelves.copy(recent = listOf(movie))
        model.syncHome(home, home.member, home.shelves, true)
        first()
        model.syncHome(home, home.member, updated, false)
        assertSame(home, model.screen.value)
        replacement()
        assertEquals(home.copy(shelves = updated, layout = home.layout + 1), model.screen.value)
        model.exitLocal()
    }

    @Test fun backgroundEpisodeImportsPreserveHomeUntilProgressChanges() {
        val initial = home()
        val movies = (10 downTo 1).map { Title(it, "Movie $it", "", "vod", 0.0, false) }
        model.syncHome(initial, initial.member, initial.shelves.copy(recent = movies), false)
        val visible = model.screen.value as Screen.Home
        val close = model.sourcePickerOpened(visible)
        var shelves = visible.shelves
        for (id in 11..65) {
            val episode = Title(id, "Episode $id", "", "episode", 0.0, false)
            shelves = shelves.copy(recent = (listOf(episode) + shelves.recent).take(10))
            model.syncHome(visible, visible.member, shelves, false)
            if (id == 11) close()
            assertSame(visible, model.screen.value)
        }
        val updated = shelves.copy(ongoing = listOf(shelves.recent.first().copy(seconds = 64.0)))
        model.syncHome(visible, visible.member, updated, false)
        assertEquals(visible.copy(shelves = updated), model.screen.value)
        model.exitLocal()
    }

    @Test fun sourcePickerCannotDelayOrUndoPermissionChanges() {
        val home = home()
        val close = model.sourcePickerOpened(home)
        model.syncHome(home, home.member, home.shelves, true)
        val changed = home.member.copy(canImport = !home.member.canImport)
        model.syncHome(home, changed, home.shelves, false)
        val current = model.screen.value as Screen.Home
        assertEquals(changed, current.member)
        close()
        model.syncHome(home, home.member, home.shelves, true)
        assertSame(current, model.screen.value)
        model.exitLocal()
    }

    @Test fun liveSwipeIgnoresHorizontalDragsAndPreservesTaps() {
        val actions=mutableListOf<ChannelAction>()
        val surface=LiveSurface(app,60,actions::add)
        var taps=0
        surface.setOnClickListener { taps++ }
        fun drag(x:Float,y:Float) {
            fun event(action:Int,x:Float,y:Float)=android.view.MotionEvent.obtain(0,0,action,x,y,0).also {
                surface.onTouchEvent(it)
                it.recycle()
            }
            event(0,100f,100f)
            event(1,x,y)
        }
        drag(100f,10f)
        drag(90f,200f)
        drag(220f,101f)
        drag(100f,100f)
        assertEquals(listOf(ChannelAction.UP,ChannelAction.DOWN),actions)
        assertEquals(1,taps)
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun typingSearchesBothCatalogsWithoutMovingFocusOrSubmitting() {
        val state=home()
        UnifiedStore(app){ key }.use { store ->
            val index=store.library("local")
            val sample = index.sampleCatalog(app,series).first()
            for(show in listOf(true,false)) index.cacheFeed(positionDigest(Cinemeta.page(show,"West")),
                """{"metas":[$sample]}""".toByteArray())
        }
        model.cinemaRoute=CinemaRoute("Search")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity=controller.get()
            val root=Screens(activity,model) {}.home(state,Design(activity)) as ViewGroup
            activity.setContentView(root)
            fun input()=root.descendants.filterIsInstance<android.widget.EditText>().firstOrNull()
            controller.windowFocusChanged(true)
            val ime=shadowOf(activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java))
            waitFor { input()?.hasFocus()==true }
            assertFalse(ime.isSoftInputVisible)
            val search=root.descendants.filterIsInstance<Button>().first { it.text==activity.getString(R.string.search) }
            search.performClick()
            waitFor { input()?.hasFocus()==true && ime.isSoftInputVisible }
            val field=requireNotNull(input())
            field.setText("We")
            shadowOf(Looper.getMainLooper()).idleFor(160,java.util.concurrent.TimeUnit.MILLISECONDS)
            field.append("st")
            assertEquals("",model.cinemaRoute.query)
            waitFor { root.descendants.any { it.contentDescription=="Westward" } }
            assertEquals(6,root.descendants.filterIsInstance<PosterGrid>().single().numColumns)
            assertEquals(android.widget.LinearLayout.VERTICAL,(field.rootView as ViewGroup).descendants.filterIsInstance<PosterGrid>()
                .single().let { (it.parent.parent as android.widget.LinearLayout).orientation })
            captureActivity(root,"catalog-search-tv")
            assertSame(field,input())
            assertTrue(field.hasFocus() && ime.isSoftInputVisible)
            field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
            assertFalse(ime.isSoftInputVisible)
            val results = root.descendants.filterIsInstance<PosterGrid>().single()
            field.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_DOWN))
            assertTrue(results.hasFocus())
            results.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_UP))
            assertTrue(field.hasFocus())
            field.setText("")
            waitFor { root.descendants.none { it.contentDescription=="Westward" } }
            // Reuse a completed query without stealing the keyboard to focus
            // the first card. Only returning from a title should restore it.
            field.setText("West")
            waitFor { root.descendants.any { it.contentDescription=="Westward" } }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(field.hasFocus())
            val clear = root.descendants.first { it.contentDescription=="Clear search" }
            assertTrue(clear.requestFocus())
            clear.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_DOWN))
            assertTrue(root.findFocus() is PosterGrid)
            assertTrue(field.requestFocus())
            field.setText("")
            waitFor { root.descendants.none { it is PosterGrid } }
            // A Down press before debounce submits the current text and waits
            // for this query's result grid instead of landing on the TV rail.
            field.setText("West")
            field.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_DOWN))
            waitFor { root.findFocus() is PosterGrid }
            assertEquals("West",model.cinemaRoute.query)
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun catalogFiltersStayInOneButtonAndResetTheSelectedSort() {
        val state = home()
        val index = runBlocking { model.cinema(state).index }
        val sample = index.sampleCatalog(app,series).first()
        for (genre in listOf("","Drama")) index.cacheFeed(positionDigest(Cinemeta.page(true,genre=genre)),
            """{"metas":[$sample]}""".toByteArray())
        index.cacheFeed(positionDigest(Cinemeta.details(requireNotNull(Cinemeta.parse(sample)))),
            """{"meta":$sample}""".toByteArray())
        model.cinemaRoute = CinemaRoute("Series")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val root = Screens(activity,model) {}.home(state,Design(activity)) as ViewGroup
            activity.setContentView(root)
            fun filters() = root.descendants.filterIsInstance<Button>().single { it.text.startsWith("Filters") }
            fun choose(label: String) {
                val list = requireNotNull(ShadowAlertDialog.getLatestAlertDialog().listView)
                val index = (0 until list.count).single { list.getItemAtPosition(it) == label }
                list.performItemClick(null,index,index.toLong())
                shadowOf(Looper.getMainLooper()).idle()
            }
            waitFor { root.descendants.any { it.contentDescription=="Westward" } }
            assertTrue(filters().performClick())
            choose("Genre · Any")
            choose("Drama")
            waitFor { filters().text == "Filters · 1" }
            assertEquals("Drama",model.cinemaRoute.genre)
            filters().performClick()
            choose("Sort · Popular")
            choose("Rating")
            waitFor { filters().text == "Filters · 2" }
            assertEquals("Rating",model.cinemaRoute.sort)
            filters().performClick()
            choose("Reset filters")
            waitFor { filters().text == "Filters" }
            assertEquals(CinemaRoute("Series"),model.cinemaRoute)
        }
        model.exitLocal()
    }

    @Test fun nextUpUsesWatchedEpisodesAcrossSeasonsAndSkipsResumableOrFutureEntries() {
        CinemaNetwork.clear()
        val state=home()
        val cinema=runBlocking { model.cinema(state) }
        val fields=JSONObject(series)
        val episodes=fields.getJSONArray("videos")
        for(i in 2..4) episodes.put(JSONObject().put("season",if(i==2)2 else 3).put("episode",i)
            .put("released",if(i==4)"2999-01-01" else "2022-01-01"))
        val film=requireNotNull(Cinemeta.parse(fields))
        cinema.index.cacheFeed(positionDigest(Cinemeta.details(film)),JSONObject().put("meta",fields).toString().toByteArray())
        val plays=film.episodes.map { CatalogPlay(film,it) }
        fun next()=runBlocking { cinema.nextUp().map { it.episode?.id } }
        cinema.index.mark(plays.take(2),true)
        assertEquals(listOf(plays[2].episode!!.id),next())
        cinema.index.progress(ContinueItem(plays[2],20,duration=120))
        assertTrue(next().isEmpty())
        cinema.index.mark(listOf(plays[2]),true)
        assertTrue(next().isEmpty())
        cinema.index.mark(listOf(plays[2]),false)
        assertEquals(listOf(plays[2].episode!!.id),next())
        cinema.index.mark(plays,false)
        assertTrue(next().isEmpty())
        model.exitLocal()
    }

    @Test fun alternateTrackFormatsUseExplicitFieldsAndNeverInventDetails() {
        assertTrue(titleTracks("Westward (2019)").empty)
        assertEquals(TrackLines("1080p · HEVC (H.265)","E-AC-3"), titleTracks("Westward.1080p.x265.EAC3"))
        val streams=JSONObject("""{"streams":[{"codec_type":"video","height":720},{"codec_type":"audio","codec_name":"ac3"}]}""")
        assertEquals(TrackLines("720p","AC-3"),xtreamTrackLines(JSONObject().put("info",streams.toString())))
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun sourceTabRestoresSelectionAndReusesMetadataAfterRecycling() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val picker=SourcePicker(Design(controller.get()),"Westward") {}
            val root=picker.dialog.window!!.decorView as ViewGroup
            val tabs=listOf("Cinema","Library").map { WatchTab(Origin.PLAYLIST,it,it) }
            val requests=java.util.concurrent.atomic.AtomicInteger()
            val tracks=SourceTracks { requests.incrementAndGet(); TrackLines("1080p","AAC") }
            picker.order(tabs)
            picker.show(listOf(WatchOption("Film",Origin.PLAYLIST,tabs.last(),tracks=tracks) {})+
                (1..25).map { WatchOption("Film $it",Origin.PLAYLIST,tabs.first()) {} })
            picker.finish(false)
            val list=root.descendants.filterIsInstance<android.widget.ListView>().single()
            fun tab(name:String)=root.descendants.filterIsInstance<Button>().single { it.text==name }
            shadowOf(Looper.getMainLooper()).idle()
            val card=list.adapter.getView(0,null,list) as ViewGroup
            val labels=card.descendants.filterIsInstance<TextView>().toList()
            assertSame(card,list.adapter.getView(1,card,list))
            assertEquals(labels,card.descendants.filterIsInstance<TextView>().toList())
            assertTrue(labels.any { it.text=="Film 2" })
            tab("Library").requestFocusFromTouch()
            waitFor { list.descendants.filterIsInstance<TextView>().any { it.text=="Audio    AAC" } }
            list.requestFocus()
            val candidates=ArrayList<android.view.View>()
            (tab("All").parent as ActionRow).addFocusables(candidates,android.view.View.FOCUS_UP,0)
            assertEquals(listOf(tab("Library")),candidates)
            tab("Cinema").requestFocus()
            waitFor { list.count==25 && list.descendants.filterIsInstance<TextView>().none { it.text=="Audio    AAC" } }
            tab("Library").requestFocus()
            waitFor { list.descendants.filterIsInstance<TextView>().any { it.text=="Audio    AAC" } }
            assertEquals(1,requests.get())
            picker.dialog.dismiss()
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun lateProvidersKeepTopUntilTheViewerEntersResults() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val picker=SourcePicker(Design(controller.get()),"Westward") {}
            val root=picker.dialog.window!!.decorView as ViewGroup
            val tabs=listOf("First","Second","Last").map { WatchTab(Origin.ADDON,it,it) }
            picker.order(tabs)
            fun group(tab:WatchTab)=(0..35).map { WatchOption("${tab.name} $it",Origin.ADDON,tab) {} }
            val late=group(tabs.last())
            val earlier=group(tabs[1])
            val list=root.descendants.filterIsInstance<android.widget.ListView>().single()
            val all=root.descendants.filterIsInstance<Button>().single { it.text=="All" }
            picker.show(late)
            all.requestFocusFromTouch()
            waitFor { list.childCount>0 }
            assertTrue(all.requestFocusFromTouch())
            assertEquals(0,list.firstVisiblePosition)
            picker.show(late+earlier)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0,list.firstVisiblePosition)
            assertSame(earlier[0],list.getChildAt(0).tag)
            all.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_DOWN))
            waitFor { list.hasFocus() }
            assertEquals(0,list.selectedItemPosition)
            list.setSelectionFromTop(8,0)
            waitFor { list.selectedView?.tag===earlier[8] }
            picker.show(late+earlier+group(tabs.first()))
            picker.finish(false)
            waitFor { list.selectedView?.tag===earlier[8] && list.selectedItemPosition==44 }
            all.requestFocus()
            all.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_DOWN))
            waitFor { list.hasFocus() && list.firstVisiblePosition==0 && list.selectedItemPosition==0 }
            picker.dialog.dismiss()
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun explicitHomeSelectsTheFirstShelfWhenItArrivesAfterTheSecond() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity=controller.get()
            val d=Design(activity)
            val content=d.column()
            val list=d.scroll(content)
            val first=d.column()
            content.addView(first)
            fun row(host:android.widget.LinearLayout,name:String):View {
                val heading=d.text(name,18)
                host.addView(heading)
                val card=d.button(name){}
                host.addView(d.carousel(heading).apply { addView(card,300,200) })
                return card
            }
            val second=row(content,"Popular series")
            activity.setContentView(d.column().apply {addView(list,800,250)})
            second.requestFocusFromTouch()
            val loop=shadowOf(Looper.getMainLooper())
            loop.idle()
            list.enterHome(content)
            val top=row(first,"Popular movies")
            loop.idleFor(500,java.util.concurrent.TimeUnit.MILLISECONDS)
            assertTrue(top.hasFocus())
            assertEquals(0,list.scrollY)
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun movingBetweenHomeRowsSnapsBackToEachHeading() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity=controller.get()
            val design=Design(activity)
            val body=design.column()
            val scroll=design.scroll(body)
            val titles=listOf("Continue watching","Next up","Popular series").map { title ->
                val heading=design.text(title,18,true)
                body.addView(heading)
                val rail=design.carousel(heading)
                rail.addView(design.button(title) {},300,200)
                body.addView(rail)
                heading
            }
            val box=design.column()
            box.addView(scroll,800,250)
            activity.setContentView(box)
            val first=(body.getChildAt(1) as ViewGroup).getChildAt(0)
            first.requestFocusFromTouch()
            val loop=shadowOf(Looper.getMainLooper())
            loop.idle()
            for(i in listOf(1,2,1,0)) {
                val key=if(i*2>body.indexOfChild(scroll.findFocus().parent as View)) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
                box.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,key))
                box.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,key))
                loop.idleFor(400,java.util.concurrent.TimeUnit.MILLISECONDS)
                assertTrue(body.getChildAt(i*2+1).hasFocus())
                val rect=android.graphics.Rect()
                assertTrue(titles[i].getGlobalVisibleRect(rect))
                assertEquals(titles[i].height,rect.height())
                assertEquals(titles[i].top.coerceAtMost(body.height-scroll.height),scroll.scrollY)
            }
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun homeRailReusesTilesRestoresFocusAndLoadsOnceAtTheEdge() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity)
            var loads = 0
            var created = 0
            val rail = ShelfRail<Int>(design.text("Films"), 180, 8, {
                created++
                design.column().apply { addView(android.widget.ImageView(activity), 180, 100) }
            }, { tile, item, _ -> tile.tag = item }) { tile, _ ->
                (tile.getChildAt(0) as android.widget.ImageView).setImageResource(R.drawable.ic_movie)
            }
            val body = design.column()
            body.addView(rail, 800, 120)
            activity.setContentView(body)
            rail.append((0..499).toList(), 0, 250) { loads++ }
            waitFor { rail.findFocus()?.tag == 250 }
            assertEquals(0, loads)
            val first = rail.findFocus() as ViewGroup
            val image = first.getChildAt(0) as android.widget.ImageView
            waitFor { image.drawable != null }
            val download = kotlinx.coroutines.Job()
            image.tag = download
            for (position in 251..259) {
                val next = requireNotNull(rail.findFocus().focusSearch(View.FOCUS_RIGHT))
                assertTrue(next.requestFocus(View.FOCUS_RIGHT))
                shadowOf(Looper.getMainLooper()).idleFor(400, java.util.concurrent.TimeUnit.MILLISECONDS)
                assertEquals(position, rail.findFocus()?.tag)
            }
            rail.clearFocus()
            rail.scrollToPosition(499)
            waitFor { loads == 1 }
            assertTrue(download.isCancelled)
            if (!first.isAttachedToWindow) assertNull(image.drawable)
            rail.scrollToPosition(0)
            waitFor { rail.findViewHolderForAdapterPosition(0) != null }
            rail.clearFocus()
            rail.scrollToPosition(499)
            waitFor { rail.findViewHolderForAdapterPosition(499) != null }
            assertEquals(1, loads)
            assertTrue("Created $created cards", created < 30)
            activity.setContentView(View(activity))
            assertFalse(image.isAttachedToWindow)
        }
    }

    @Test fun shelfMetadataIsBoundedAndRetainsProviderOrder() = runBlocking {
        val active = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        val items = (0..11).toList()
        val results = items.mapShelf { value ->
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            kotlinx.coroutines.delay((12L - value) * 5)
            active.decrementAndGet()
            value
        }
        assertEquals(3, peak.get())
        assertEquals(items, results)
    }

    @Test fun codecUsesActiveFormatOnly() {
        assertEquals("HEVC (H.265)",streamCodec("video/hevc","dvhe.05.06"))
        assertNull(streamCodec("video/dolby-vision",null))
        assertEquals("HEVC (H.265)",streamCodec("video/hevc","hvc1.2.4"))
        assertEquals("AV1",streamCodec(null,"av01.0.08M.08"))
        assertNull(streamCodec(null,null))
    }

    @Test fun activeTracksAndLiveSummaryUseReportedFormats() {
        fun track(mime:String,channels:Int=-1,codecs:String?=null)=androidx.media3.common.Format.Builder()
            .setSampleMimeType(mime).setChannelCount(channels).setCodecs(codecs).build()
        assertEquals("PGS",track("application/pgs").trackDetails())
        assertEquals("SRT",track("application/x-media3-cues",codecs="application/x-subrip").trackDetails())
        assertEquals("DTS-HD MA 7.1",track("audio/vnd.dts.hd",8,"dtsl").trackDetails())
        assertEquals("AC-3 5.1",track("audio/ac3",6).trackDetails())
        assertEquals("AAC 2.0",track("audio/mp4a-latm",2).trackDetails())
        val video=track("video/dolby-vision").buildUpon().setWidth(3840).setHeight(2160).build()
        val info=streamSummary(video,track("audio/eac3-joc",6),true,4.0,25f)
        for(part in listOf("3840×2160","Dolby Vision","E-AC-3 Atmos 5.1","25 fps","≈ 4.00 Mbps"))
            assertTrue(info,info.contains(part))
        assertEquals("Westward  ·  S2E1  ·  Home again",cleanEpisodeName("Westward S2E1 Westward S02E01 - Home again"))
    }

    @Test fun movieCheckpointIsScopedAndRemovedOnCompletion() {
        LocalLibrary(app) { key }.use { library ->
            library.publish(PlaylistTarget("Cinema"),"#EXTINF:90,Westward (2019)\nhttps://example.invalid/a.mp4".byteInputStream(),{}, {})
            val cinema=runBlocking { model.cinema(home()) }
            val film=Film("tt1234567","Westward",false,2019)
            val option=runBlocking { cinema.watch(film,null) }.choices.single()
            assertEquals(Origin.PLAYLIST,option.source)
            option.play()
            waitFor { model.screen.value is Screen.Playing }
            val stream=(model.screen.value as Screen.Playing).stream
            model.checkpoint(35000)
            waitFor { cinema.index.continuing().singleOrNull()?.action=="Resume · 00:35" }
            val ids=listOf(film.id)
            assertEquals(35f/90f,cinema.index.movieProgress(ids)[film.id])
            UnifiedStore(app){ key }.use {
                assertTrue(it.library("other").continuing().isEmpty())
                assertTrue(it.library("other").movieProgress(ids).isEmpty())
            }
            model.checkpoint(0,true)
            waitFor { cinema.index.continuing().isEmpty() }
            UnifiedStore(app){ key }.use {
                val index=it.library("local")
                assertEquals(1f,index.movieProgress(ids)[film.id])
                val point=ContinueItem(CatalogPlay(film,null),20,duration=80)
                index.progress(point)
                assertEquals(.25f,index.movieProgress(ids)[film.id])
                index.progress(point.copy(seconds=0))
                assertTrue(index.movieProgress(ids).isEmpty())
                index.progress(point.copy(duration=0))
                assertTrue(index.movieProgress(ids).isEmpty())
                index.progress(point)
                index.clearProgress()
                assertTrue(index.movieProgress(ids).isEmpty())
            }
            model.exitLocal()
            LocalStreams.acquire(stream)
            LocalStreams.release(stream)
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun homeKeepsLoadedArtworkWhenResumeAndNextUpShareASeries() {
        CinemaNetwork.clear()
        val summary = requireNotNull(Cinemeta.parse(JSONObject(series))).copy(description = "")
        val point = ContinueItem(CatalogPlay(summary, summary.episodes.single()), 65, duration = 130)
        val art = "https://image.tmdb.org/t/p/w780/harbour.png"
        val details = JSONObject(series).put("background", art)
        details.getJSONArray("videos")
            .put(JSONObject("""{"season":2,"episode":2,"title":"Crossing"}"""))
            .put(JSONObject("""{"season":2,"episode":3,"title":"Return"}"""))
        val full = requireNotNull(Cinemeta.parse(details))
        UnifiedStore(app) { key }.use {
            val index = it.library("local")
            index.samplePosterFallback(summary.id)
            index.mark(listOf(CatalogPlay(full, full.episodes[1])), true)
            index.progress(point)
            val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
            for (filter in listOf(null, year)) for (show in listOf(true, false))
                index.cacheFeed(positionDigest(Cinemeta.page(show, year = filter)), """{"metas":[$series]}""".toByteArray())
            val image = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
            val buffer = java.io.ByteArrayOutputStream()
            image.compress(Bitmap.CompressFormat.PNG, 100, buffer)
            index.cacheFeed(positionDigest(art), buffer.toByteArray())
            index.cacheFeed(positionDigest(Cinemeta.details(summary)), JSONObject().put("meta", details).toString().toByteArray())
        }
        val state = home()
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val root = Screens(activity, model) {}.home(state, Design(activity)) as ViewGroup
            activity.setContentView(root)
            fun card(label: String) = root.descendants.firstOrNull { it.contentDescription?.contains(label) == true }
            fun backdrop() = root.descendants.filterIsInstance<android.widget.ImageView>()
                .firstOrNull { it.width >= root.width / 2 &&
                    (it.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.width == 640 }
            fun synopsis() = root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text == full.description }
            waitFor { backdrop() != null && synopsis() && card("Return · Next up") != null }
            assertFalse(root.descendants.filterIsInstance<Button>().any {
                it.text.startsWith("Play") || it.text.startsWith("Resume") || it.text == "Sources"
            })
            assertFalse(root.descendants.filterIsInstance<IconAction>().any {
                it.contentDescription?.toString()?.endsWith("My list") == true
            })
            val resume = requireNotNull(card(point.play.label + " · 01:05"))
            val next = requireNotNull(card("Return · Next up"))
            val hero = requireNotNull(backdrop())
            val drawable = hero.drawable
            repeat(2) {
                for (target in listOf(resume, next)) {
                    assertTrue(target.requestFocus())
                    assertSame(hero, backdrop())
                    assertTrue(synopsis())
                    shadowOf(Looper.getMainLooper()).idleFor(300, java.util.concurrent.TimeUnit.MILLISECONDS)
                    assertSame(drawable, hero.drawable)
                }
            }
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun continueCardOpensSeriesOnSavedSeason() {
        CinemaNetwork.clear()
        val film=requireNotNull(Cinemeta.parse(JSONObject(series)))
        val point=ContinueItem(CatalogPlay(film,film.episodes.single()),65,duration=130)
        UnifiedStore(app){ key }.use {
            val index=it.library("local")
            index.samplePosterFallback(film.id)
            index.progress(point)
            for(year in listOf(null,java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)))
                for(show in listOf(true,false)) index.cacheFeed(positionDigest(Cinemeta.page(show,year=year)),
                    """{"metas":[$series]}""".toByteArray())
            val art="https://image.tmdb.org/t/p/w780/westward.png"
            val image=Bitmap.createBitmap(640,360,Bitmap.Config.ARGB_8888)
            Panorama(app).apply { layout(0,0,640,360); draw(Canvas(image)) }
            val buffer=java.io.ByteArrayOutputStream()
            image.compress(Bitmap.CompressFormat.PNG,100,buffer)
            index.cacheFeed(positionDigest(art),buffer.toByteArray())
            val meta=JSONObject(series).put("background",art)
            meta.getJSONArray("videos").put(JSONObject("""{"season":3,"episode":1,"title":"Second harbour"}"""))
            index.cacheFeed(positionDigest(Cinemeta.details(film)),JSONObject().put("meta",meta).toString().toByteArray())
        }
        val state=home()
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity=controller.get()
            val root=Screens(activity,model) {}.home(state,Design(activity)) as ViewGroup
            activity.setContentView(root)
            fun card()=root.descendants.firstOrNull { it.contentDescription==point.play.label+" · 01:05 · 50% watched" }
            waitFor { card()!=null }
            waitFor { card()!!.width>0 && root.descendants.filterIsInstance<TextView>().any { it.text=="2 min left" } }
            card()!!.requestFocus()
            fun fullBackdrop() = root.descendants.filterIsInstance<android.widget.ImageView>().firstOrNull {
                it.isShown && it.width >= root.width/2 &&
                    (it.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.width == 640
            }
            waitFor { fullBackdrop() != null }
            val backdrop = requireNotNull(fullBackdrop())
            val frame = backdrop.drawable
            val neighbour = root.descendants.filterIsInstance<ShelfRail<*>>().first { it.childCount>0 }.getChildAt(0)
            assertTrue(neighbour.requestFocus())
            // The new image request is still in flight on this frame.
            assertSame(frame,backdrop.drawable)
            card()!!.requestFocus()
            captureActivity(root,"continue")
            assertTrue(card()!!.performLongClick())
            waitFor { menuItem("Add to My list") != null && menuItem("Hide from Continue watching") != null }
            for (label in listOf("View details","Choose source","Collections","Episode watched status",
                "Season watched status","Hide from Continue watching")) assertNotNull(label,menuItem(label))
            captureActivity(requireNotNull(menuWindow()),"menu-tv")
            ShadowAlertDialog.getLatestAlertDialog().dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            card()!!.performClick()
            waitFor { root.descendants.filterIsInstance<TextView>().any { it.text=="Resume · 01:05" } }
            assertEquals(2,model.cinemaRoute.season)
            assertEquals(point.play.episode?.id,model.cinemaRoute.episodeId)
            assertNull(model.pendingEpisode)
            assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true)
            val episode = root.descendants.filterIsInstance<ViewGroup>().single {
                it.contentDescription == "Episode 1 · Home again · 50% watched"
            }
            assertEquals(5000, episode.getChildAt(1).foreground.level)
            waitFor { episode.hasFocus() }
            captureActivity(root,"episode")
            assertFalse(root.descendants.filterIsInstance<Button>().any { it.isShown &&
                (it.text==point.action || it.text=="Sources" || it.contentDescription=="More actions") })
            assertTrue(episode.performLongClick())
            waitFor { menuItem("Add to My list") != null && menuItem("Hide from Continue watching") != null }
            for (label in listOf(point.action,"Choose source","Collections","Mark watched",
                "Season watched status","Hide from Continue watching")) assertNotNull(label,menuItem(label))
            captureActivity(requireNotNull(menuWindow()),"episode-menu-tv")
            menuItem("Add to My list")!!.performClick()
            waitFor { runBlocking { model.cinema(state).index.discover.picks(WATCHLIST,0) }.any { it.title==film.title } }
            assertTrue(episode.hasFocus())
            assertTrue(episode.performLongClick())
            waitFor { menuItem("Remove from My list")!=null }
            menuItem("Remove from My list")!!.performClick()
            waitFor { runBlocking { model.cinema(state).index.discover.picks(WATCHLIST,0) }.isEmpty() }
            assertTrue(episode.hasFocus())
            fun choose(view:View,label:String) {
                assertTrue(view.performLongClick())
                if (view === episode) {
                    waitFor { menuItem(label) != null }
                    menuItem(label)!!.performClick()
                    shadowOf(Looper.getMainLooper()).idle()
                    return
                }
                val dialog=ShadowAlertDialog.getLatestAlertDialog()
                val list=dialog.listView
                val index=(0 until list.count).single { list.getItemAtPosition(it)==label }
                list.performItemClick(null,index,index.toLong())
                shadowOf(Looper.getMainLooper()).idle()
            }
            val index = runBlocking { model.cinema(state).index }
            choose(episode,"Hide from Continue watching")
            waitFor { index.dismissed(ResumeKey.of(point)) }
            assertEquals(65L, index.continuing().single().seconds)
            assertTrue(episode.hasFocus())
            waitFor { index.activityRows(emptyList()).visible.isEmpty() }
            choose(episode,"Show in Continue watching")
            waitFor { !index.dismissed(ResumeKey.of(point)) }
            assertEquals(65L,index.continuing().single().seconds)
            assertTrue(episode.hasFocus())
            choose(episode,"Mark watched")
            waitFor { episode.contentDescription=="Episode 1 · Home again · Watched" }
            assertEquals(View.GONE,episode.getChildAt(1).visibility)
            choose(episode,"Mark unwatched")
            waitFor { episode.contentDescription=="Episode 1 · Home again" }
            val tab=root.descendants.filterIsInstance<Button>().single { it.text=="Season 2" }
            tab.requestFocus()
            choose(tab,"Mark season watched")
            ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            waitFor { root.descendants.any { it.contentDescription=="Episode 1 · Home again · Watched" } }
            assertTrue(tab.hasFocus())
            assertTrue(episode.isAttachedToWindow)
            choose(tab,"Mark season unwatched")
            ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(root.descendants.any { it.contentDescription=="Episode 1 · Home again · Watched" })
            assertTrue(model.cinemaBack!!.invoke())
            waitFor { root.descendants.filterIsInstance<TextView>().any { it.text=="Next up" } }
            assertTrue(root.descendants.any { it.contentDescription?.contains("Second harbour · Next up")==true })
            assertNull(card())
            assertTrue(root.descendants.single {
                it.contentDescription?.contains("Second harbour · Next up") == true
            }.performClick())
            waitFor { root.findFocus()?.contentDescription == "Episode 1 · Second harbour" }
            assertEquals(3,model.cinemaRoute.season)
            assertNull(model.pendingEpisode)
            assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true)
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun holdingAnotherEpisodeChoosesItsOwnSourceAndDoesNotHideTheSavedEpisode() {
        CinemaNetwork.clear()
        val state = home()
        val index = runBlocking { model.cinema(state).index }
        val meta = index.sampleCatalog(app,series).first()
        meta.getJSONArray("videos").put(JSONObject("""{"season":2,"episode":2,"title":"Crossing"}"""))
        val film = requireNotNull(Cinemeta.parse(meta))
        val point = ContinueItem(CatalogPlay(film,film.episodes.first()),39,duration=130)
        val second = CatalogPlay(film,film.episodes.last())
        index.progress(point)
        index.cacheFeed(positionDigest(Cinemeta.details(film)),JSONObject().put("meta",meta).toString().toByteArray())
        model.cinemaRoute = CinemaRoute(film=film)
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val root = Screens(activity,model) {}.home(state,Design(activity)) as ViewGroup
            activity.setContentView(root)
            fun card() = root.descendants.firstOrNull { it.tag == second.episode!!.id }
            waitFor { card()?.isLaidOut == true }
            val target = requireNotNull(card())
            assertTrue(target.performLongClick())
            waitFor { menuItem("Add to My list") != null }
            assertNotNull(menuItem("Play"))
            assertNull(menuItem(point.action))
            assertNull(menuItem("Hide from Continue watching"))
            assertTrue(menuItem("Choose source")!!.performClick())
            waitFor { menuWindow()?.descendants?.filterIsInstance<TextView>()?.any { it.text == second.label } == true }
            assertEquals(second.episode!!.id,model.cinemaRoute.episodeId)
            ShadowAlertDialog.getLatestAlertDialog().dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            assertSame(target,card())
            assertEquals(39L,index.activityRows(emptyList()).visible.single().seconds)
            assertSame(state,model.screen.value)
        }
        model.exitLocal()
    }

    private fun menuWindow() = ShadowAlertDialog.getLatestAlertDialog()?.takeIf { it.isShowing }
        ?.window?.decorView as? ViewGroup

    private fun menuItem(label: String) = menuWindow()?.descendants?.filterIsInstance<Button>()
        ?.firstOrNull { it.text == label && it.isShown }

    @Test fun cancelledAndDetachedTitleLookupsNeverOpenTheResult() {
        val state = home()
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val anchor = Button(activity)
            activity.setContentView(anchor)
            val main = shadowOf(Looper.getMainLooper())
            var results = 0
            val first = kotlinx.coroutines.CompletableDeferred<Unit>()
            anchor.titleLookup(model,{ first.await() }) { results++ }
            waitFor { menuWindow() != null }
            ShadowAlertDialog.getLatestAlertDialog().cancel()
            main.idle()
            first.complete(Unit)
            main.idle()
            assertEquals(0,results)
            val second = kotlinx.coroutines.CompletableDeferred<Unit>()
            anchor.titleLookup(model,{ second.await() }) { results++ }
            main.idle()
            activity.setContentView(View(activity))
            activity.setContentView(anchor)
            second.complete(Unit)
            main.idle()
            assertEquals(0,results)
            anchor.titleLookup(model,{ true }) { results++ }
            main.idle()
            assertEquals(1,results)
            assertSame(state,model.screen.value)
            assertNull(menuWindow())
        }
        model.exitLocal()
    }

    @Test fun openingAProviderSeriesKeepsSameNamedEpisodesInOtherPlaylistsOut() {
        LocalLibrary(app) { key }.use { library ->
            for (provider in listOf("First","Second")) {
                val row = """#EXTINF:90 series-id="series" season="2" episode="1",Westward S2E1 $provider
                    |https://example.invalid/$provider.mp4""".trimMargin()
                library.publish(PlaylistTarget(provider),row.byteInputStream(),{}, {})
            }
            val wanted = library.playlists().single { it.name == "Second" }
            val state = home()
            model.openEpisodes(state,ProviderShow(wanted.id,"12","Westward","i:3","Series"))
            waitFor { model.screen.value is Screen.Library }
            val view = model.screen.value as Screen.Library
            assertEquals(wanted.id,view.filter.playlist)
            assertEquals("Westward S2E1 Second",view.page.items.single().title)
            model.libraryBack()
            waitFor { model.screen.value is Screen.Home }
        }
        model.exitLocal()
    }

    @Test fun directServerHoldsRespectTheProfileAndSaveScannableEditionsWithoutPlaying() {
        val state = home()
        val index = runBlocking { model.cinema(state) }.index
        val account = ServerAccount(MediaSystem.PLEX,"https://films.invalid","Local viewer","id","private-token")
        val library = ServerLibrary("7","Films")
        val video = ServerVideo("32","At sea",false,30000,420000,false,cuts=listOf(
            ServerCut("hd",500,720,"AVC"),ServerCut("full",900,1080,"HEVC")))
        val browser = ServerBrowser(state.member,index.scope,account=account,library=library,rows=ServerPage(listOf(video),false))
        val editions = buildList { video.forEachVersion(account,library,::add) }
        assertEquals(1,editions.map { it.group }.distinct().size)
        assertTrue(editions.none { it.encode().decodeToString().contains(account.token) })
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity)
            val anchor = Button(activity)
            activity.setContentView(anchor)
            fun open(view: ServerBrowser, title: ServerVideo = video) = ServerTitle(view,title).show(anchor,design,model)
            assertFalse(open(browser.copy(scope="other")))
            assertFalse(open(browser,video.copy(id="another")))
            assertTrue(open(browser))
            waitFor { menuItem("Add to My list") != null }
            assertNotNull(menuItem("Resume · 00:30"))
            assertNotNull(menuItem("Choose source"))
            assertNotNull(menuItem("Collections"))
            assertNull(menuItem("Mark watched"))
            menuItem("Add to My list")!!.performClick()
            waitFor { WATCHLIST in index.discover.membership(editions.first().card()) }
            assertEquals(setOf("hd","full"),index.versions(editions.first().group,0,false)
                .map { it.extra.getString("cut") }.toSet())
            assertTrue(model.screen.value is Screen.Home)
            val assigned = ServerAccount(MediaSystem.PLEX,account.origin,"Assigned","id","other",service=5 to 2)
            assertThrows(IllegalArgumentException::class.java) { video.forEachVersion(assigned,library) {} }
            assertTrue(open(browser.copy(account=assigned)))
            waitFor { menuItem("View details") != null }
            assertNull(menuItem("My list"))
            assertNull(menuItem("Collections"))
            activity.setContentView(View(activity))
            waitFor { menuWindow() == null }
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun holdOffersMovieActionsAndHidingKeepsTheCheckpointAcrossRestarts() {
        CinemaNetwork.clear()
        val state = home()
        val index = runBlocking { model.cinema(state) }.index
        val row = index.sampleCatalog(app,series).first().put("type","movie").put("name","Coast")
        val film = requireNotNull(Cinemeta.parse(row))
        val saved = ContinueItem(CatalogPlay(film,null),30,duration=120)
        index.progress(saved)
        index.cacheFeed(positionDigest(Cinemeta.page(false)), """{"metas":[$row]}""".toByteArray())
        index.cacheFeed(positionDigest(Cinemeta.details(film)), """{"meta":$row}""".toByteArray())
        val options = JSONObject("""{"motion":0,"shelves":[{"id":"movies","title":"Films","source":"movies"}]}""")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            fun render() = (Screens(activity,model) {}.home(state,Design(activity,options=options)) as ViewGroup)
                .also { activity.setContentView(it) }
            var root = render()
            fun card() = root.descendants.firstOrNull { it.isShown && it.contentDescription=="Coast · 00:30 · 25% watched" }
            fun poster() = root.descendants.firstOrNull { it.isShown && it.contentDescription=="Coast · 25% watched" }
            waitFor { card() != null && poster() != null }
            assertTrue(card()!!.performLongClick())
            waitFor { menuItem("Add to My list") != null && menuItem("Hide from Continue watching") != null }
            for (label in listOf("View details","Resume · 00:30","Choose source","Collections",
                "Mark watched","Hide from Continue watching")) assertNotNull(label,menuItem(label))
            captureActivity(requireNotNull(menuWindow()),"menu-phone")
            menuItem("Add to My list")!!.performClick()
            waitFor { WATCHLIST in index.discover.membership(film.card()) }
            assertTrue(card()!!.performLongClick())
            waitFor { menuItem("Remove from My list") != null }
            menuItem("Collections")!!.performClick()
            waitFor { ShadowAlertDialog.getLatestAlertDialog().listView?.count == 1 }
            ShadowAlertDialog.getLatestAlertDialog().listView.performItemClick(null,0,0)
            waitFor { menuWindow()?.descendants?.filterIsInstance<KeyboardInput>()?.any() == true }
            menuWindow()!!.descendants.filterIsInstance<KeyboardInput>().single().setText("Weekend")
            ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            waitFor { index.discover.collections().singleOrNull()?.name == "Weekend" }
            assertEquals(2,index.discover.membership(film.card()).size)
            card()!!.performLongClick()
            menuItem("Hide from Continue watching")!!.performClick()
            waitFor { card() == null && poster() != null }
            assertEquals(30.0,index.position(saved.play)!!.seconds,0.0)
            assertEquals(0,index.journal.count())
            root = render()
            waitFor { poster() != null }
            assertNull(card())
            poster()!!.performLongClick()
            waitFor { menuItem("Show in Continue watching") != null }
            menuItem("View details")!!.performClick()
            waitFor { root.descendants.filterIsInstance<Button>().any { it.isShown && it.text=="Resume · 00:30" } }
            assertTrue(model.cinemaBack!!.invoke())
            waitFor { poster() != null }
            assertNull(card())
            poster()!!.performLongClick()
            menuItem("Show in Continue watching")!!.performClick()
            waitFor { card() != null }
            card()!!.performClick()
            waitFor { model.cinemaRoute.film?.id == film.id }
            assertNull(menuWindow())
            assertSame(state,model.screen.value)
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun savedSeriesWithoutAnIndexedCopySupportsActionsAndReturnsToItsUpdatedList() {
        CinemaNetwork.clear()
        val home = home()
        val index = runBlocking { model.cinema(home) }.index
        val sample = index.sampleCatalog(app,series).first()
        val film = requireNotNull(Cinemeta.parse(sample))
        val card = film.card()
        index.cacheFeed(positionDigest(Cinemeta.details(film)), """{"meta":$sample}""".toByteArray())
        index.discover.set(card,WATCHLIST,true)
        model.openDiscover(Section.SAVED)
        fun saved() = (model.screen.value as? Screen.Unified)?.takeUnless { it.loading }
        waitFor { saved()?.browser?.discovery?.items?.contains(card)==true }
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val design = Design(activity)
            fun list() = (unifiedView(design,requireNotNull(saved()),model) as ViewGroup).also { activity.setContentView(it) }
            val rows = list()
            fun item() = rows.descendants.filterIsInstance<Button>().firstOrNull { it.isShown && it.text.startsWith("Westward") }
            waitFor { item()?.hasFocus()==true }
            waitFor { rows.descendants.filterIsInstance<android.widget.ImageView>().any {
                it.isShown && it.contentDescription == "Westward" && it.drawable != null
            } }
            captureActivity(rows,"watchlist-tv")
            assertTrue(item()!!.height >= design.targetSize)
            assertTrue(item()!!.getGlobalVisibleRect(android.graphics.Rect()))
            assertTrue(item()!!.performLongClick())
            waitFor { menuItem("Remove from My list") != null }
            for (label in listOf("View details","Play","Choose source","Collections","Episode watched status",
                "Season watched status")) assertNotNull(label,menuItem(label))
            menuItem("Season watched status")!!.performClick()
            waitFor { ShadowAlertDialog.getLatestAlertDialog()?.listView?.count == 2 }
            assertEquals("Mark season watched",ShadowAlertDialog.getLatestAlertDialog().listView.getItemAtPosition(0))
            ShadowAlertDialog.getLatestAlertDialog().dismiss()
            assertTrue(item()!!.performLongClick())
            waitFor { menuItem("Remove from My list") != null }
            menuItem("View details")!!.performClick()
            waitFor { model.screen.value is Screen.Home }
            val page = model.screen.value as Screen.Home
            assertEquals(card.id,model.cinemaRoute.savedList?.focus)
            val root = Screens(activity,model) {}.home(page,design) as ViewGroup
            activity.setContentView(root)
            waitFor { root.descendants.any { it.isShown && it.contentDescription=="Episode 1 · Home again" } }
            assertNull(menuWindow())
            assertNull(model.recovery)
            assertTrue(model.cinemaBack!!.invoke())
            waitFor { saved()?.browser?.discovery?.focus == card.id }
            val again = list()
            waitFor { (again.findFocus() as? Button)?.text?.startsWith("Westward")==true }
            assertTrue(again.findFocus().performLongClick())
            waitFor { menuItem("Remove from My list") != null }
            menuItem("Remove from My list")!!.performClick()
            waitFor { saved()?.browser?.discovery?.items?.isEmpty() == true }
        }
        model.exitLocal()
    }

    @Test fun dismissalsAreScopedAndNewPlaybackRestoresBothCatalogAndPlaylistCards() {
        val film = Film("tt1234567","Westward",false)
        val point = ContinueItem(CatalogPlay(film,null),44,media=8,duration=100)
        val legacy = Title(9,"Other","Cinema","vod",88.0,false,revision=2)
        val original = legacy.copy(id=8,title=film.title,movieId=film.id)
        val rows = listOf(legacy, original)
        UnifiedStore(app) { key }.use { store ->
            val index = store.library("local")
            index.progress(point)
            index.dismiss(ResumeKey.of(point))
            index.dismiss(ResumeKey.of(legacy))
            assertTrue(index.activityRows(rows).visible.isEmpty())
            assertTrue(index.activityRows(rows).unmatched.isEmpty())
        }
        UnifiedStore(app) { key }.use { store ->
            val index = store.library("local")
            assertEquals(44L,index.activityRows(rows).all.single().seconds)
            assertTrue(index.activityRows(rows).visible.isEmpty())
            val other = store.library("other")
            other.progress(point)
            assertEquals(44L,other.activityRows(rows).visible.single().seconds)
            assertEquals(listOf(legacy),other.activityRows(rows).unmatched)
            val changed = legacy.copy(seconds=89.0,revision=3)
            assertEquals(listOf(changed),index.activityRows(listOf(changed)).unmatched)
            index.progress(point.copy(seconds=45))
            assertEquals(45L,index.activityRows(rows).visible.single().seconds)
            assertFalse(index.dismissed(ResumeKey.of(point)))
            // Before sync v5, a managed device saves locally and queues no
            // unsupported records, even if its settings are read-only.
            val before = other.journal.count()
            other.dismiss(ResumeKey.of(point))
            assertEquals(before,other.journal.count())
            assertTrue(other.activityRows(rows).visible.isEmpty())
        }
    }

    @Test fun parsedCatalogSurvivesNavigationButStillChecksScopeAndConnectivity() = runBlocking {
        UnifiedStore(app){ key }.use { store ->
            val url = positionDigest(Cinemeta.page(true))
            val local = store.library("local")
            local.cacheFeed(url, """{"metas":[$series]}""".toByteArray())
            val first = CinemaNetwork(local, true).page(true)
            assertEquals("Westward", first.films.single().title)
            val another = CinemaNetwork(local, true)
            assertSame(first, another.page(true))
            val blocked = CinemaNetwork(local, false)
            assertTrue(runCatching { blocked.page(true) }.isFailure)
            val account = store.library("other")
            account.cacheFeed(url, """{"metas":[]}""".toByteArray())
            assertTrue(CinemaNetwork(account, true).page(true).films.isEmpty())
            CinemaNetwork.clear()
            assertNotSame(first, another.page(true))
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun pickerReordersProvidersAndKeepsStreamOrderAndProfileIsolation() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity=controller.get()
            val prefs=SourcePreferences(activity,"primary")
            val a=WatchTab(Origin.ADDON,"addon-1","Cinema")
            val b=WatchTab(Origin.PLAYLIST,"connection-2","Main")
            val c=WatchTab(Origin.SERVER,"connection-3","Archive")
            val tabs=listOf(a,b,c)
            val picker=SourcePicker(Design(activity),"Westward",preferences=prefs) {}
            picker.order(tabs)
            val root=picker.dialog.window!!.decorView as ViewGroup
            val choices=(0..35).map {
                val tab=tabs[it%3]
                WatchOption("Result $it",tab.origin,tab) {}
            }
            picker.show(choices)
            picker.finish(false)
            val list=root.descendants.filterIsInstance<android.widget.ListView>().single()
            waitFor { list.childCount>1 }
            root.descendants.first { it.contentDescription=="Reorder sources" }.performClick()
            val dialog=ShadowAlertDialog.getLatestAlertDialog()
            val editor=dialog.window!!.decorView as ViewGroup
            editor.descendants.first { it.contentDescription=="Move up Main" }.performClick()
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            waitFor { list.adapter.getItem(0)===choices[1] }
            assertSame(choices[4],list.adapter.getItem(1))
            assertEquals(listOf(b,a,c),SourcePreferences(activity,"primary").ordered(tabs))
            assertEquals(tabs,SourcePreferences(activity,"another").ordered(tabs))
            prefs.save(listOf(c,b))
            assertEquals(listOf(c,a,b),prefs.ordered(tabs))
            prefs.reset()
            assertEquals(tabs,prefs.ordered(tabs))
            picker.dialog.dismiss()
        }
    }

    @Test fun customCatalogKeepsItsOwnTypeAndPageOutsideGlobalSearch() {
        val state=home()
        val cinema=runBlocking { model.cinema(state) }
        val template=sampleAddon()
        val addon=Addon(template.address,JSONObject(template.raw.toString())
            .put("types",org.json.JSONArray().put("other"))
            .put("catalogs",org.json.JSONArray("""[{"id":"files","type":"other","extra":[{"name":"search"}]}]""")))
        val feed=CatalogFeed(addon,addon.catalogs.single())
        assertTrue(feed.catalog.defaultRow)
        assertFalse(feed.catalog.searchable)
        assertFalse("search" in addon.options())
        assertTrue(addon.options().keys.containsAll(listOf("home","catalog:other:files")))
        val item=JSONObject("""{"type":"other","id":"folder:17","name":"Folder"}""").item(addon,"other",true)
        val entries=mutableMapOf<String,Pair<AddonBrowser,AddonItem>>()
        val tile=runBlocking { cinema.catalogTiles(feed,AddonPage(listOf(item),1),20,mapOf("search" to "Folder"),entries).single() }
        val (view,entry)=entries.getValue(tile.id)
        assertSame(item,entry)
        assertSame(addon,view.source)
        assertEquals(20,view.offsets.last())
        assertSame(item,view.page!!.rows.single())
        assertEquals("other",view.catalog!!.type)
        model.exitLocal()
    }

    @Test fun emptySourcesRespectAccessAndDistinguishIncompleteChecks() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val design = Design(controller.get())
            for (incomplete in listOf(false, true)) {
                val picker = SourcePicker(design, "Westward") {}
                val root = picker.dialog.window!!.decorView as ViewGroup
                picker.finish(incomplete)
                val labels = root.descendants.filterIsInstance<TextView>().map { it.text }.toList()
                assertEquals(!incomplete, design.context.getString(R.string.source_ask_admin) in labels)
                assertFalse(design.context.getString(R.string.source_open_settings) in labels)
                picker.dialog.dismiss()
            }
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun unconfirmedAddonSlotsStayOutOfTabsAndReorderingWithoutMovingLateProviders() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val prefs = SourcePreferences(activity, "eligible")
            val picker = SourcePicker(Design(activity), "Westward", preferences = prefs) {}
            val root = picker.dialog.window!!.decorView as ViewGroup
            val tabs = listOf("Captions", "First", "Last").map { WatchTab(Origin.ADDON, "server-$it", it) }
            val main = WatchTab(Origin.PLAYLIST, "playlist", "Main")
            fun names() = root.descendants.filterIsInstance<Button>().map { it.text.toString() }
                .filter { it in tabs.map { tab -> tab.name } + main.name }.toList()
            picker.order(tabs + main)
            assertEquals(listOf("Main"), names())
            picker.status(WatchStep("Addon · Last", tabs.last()), "Checking…")
            assertEquals(listOf("Last", "Main"), names())
            root.descendants.first { it.contentDescription == "Reorder sources" }.performClick()
            val editor = ShadowAlertDialog.getLatestAlertDialog()
            val panel = editor.window!!.decorView as ViewGroup
            assertFalse(panel.descendants.filterIsInstance<TextView>().any { it.text == "Captions" })
            editor.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick()
            picker.show(listOf(WatchOption("Inline", Origin.ADDON, tabs[1]) {}))
            picker.finish(false)
            assertEquals(listOf("First", "Last", "Main"), names())
            picker.dialog.dismiss()
        }
    }

    @Test fun subtitleOnlyInstallCannotReturnThroughSavedCatalogMatches() = runBlocking {
        val cinema = model.cinema(home())
        val original = sampleAddon("Captions")
        val captions = Addon(original.address, original.raw.put("resources", org.json.JSONArray().put("subtitles")))
        cinema.addons.save("local", listOf(Installation(captions)))
        val film = Film("tt1234567", "Westward", false)
        cinema.index.save(Version(Origin.ADDON, captions.identity, "saved", film.title, captions.name, false, film.id))
        val result = cinema.watch(film, null, order = { assertTrue(it.none { tab -> tab.origin == Origin.ADDON }) })
        assertTrue(result.choices.isEmpty())
        assertFalse(result.partial)
        model.exitLocal()
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun addonTabsKeepIndependentResultsWhileOtherChecksFinish() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val picker = SourcePicker(Design(controller.get()), "Westward · S2E1") {}
            val root = picker.dialog.window!!.decorView as ViewGroup
            val tabs = listOf("Cinema", "Screen", "Archive").map { WatchTab(Origin.ADDON, it, it) }
            val steps = tabs.map { WatchStep("Addon · ${it.name}", it) }
            fun find(value: String) = root.descendants.filterIsInstance<TextView>().single { it.text == value }
            steps.forEach { picker.status(it, "Checking…") }
            var played = -1
            val choices = tabs.take(2).mapIndexed { i, tab ->
                WatchOption("HD $i\nEnglish · 1080p", Origin.ADDON, tab) { played = i }
            }
            picker.show(choices.take(1))
            find("Screen").performClick()
            assertFalse(find("HD 0").isShown)
            picker.show(choices)
            steps.forEach { picker.status(it, "Done") }
            picker.finish(false)
            assertTrue(find("HD 1").isShown)
            find("Archive").performClick()
            assertTrue(find("No matching sources").isShown)
            find("All").performClick()
            assertTrue(find("HD 0").isShown && find("HD 1").isShown)
            shadowOf(Looper.getMainLooper()).idle()
            System.getenv("NUVORA_SCREENSHOTS")?.let { dir ->
                val bitmap=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                File(dir).mkdirs()
                File(dir,"source-tv.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
            }
            find("HD 1").clickSourceRow()
            assertEquals(1, played)
            assertFalse(picker.dialog.isShowing)
        }
    }

    @Test fun upgradingKeepsThePreviousEpisodeWhenAnotherVersionStarts() {
        val film=requireNotNull(Cinemeta.parse(JSONObject(series)))
        val ep=film.episodes.single()
        val point=ContinueItem(CatalogPlay(film,ep),30,12,100)
        UnifiedStore(app){ key }.use { store ->
            store.library("local").progress(point)
            store.writableDatabase.apply {
                execSQL("DROP TABLE play_points")
                execSQL("DROP TABLE play_sources")
                execSQL("DROP TABLE pending_points")
                version=6
            }
        }
        UnifiedStore(app){ key }.use { store ->
            val index=store.library("local")
            val second=CatalogPlay(film,ep.copy(id="tt1234567:2:2",number=2))
            index.progress(ContinueItem(second,16,19,100))
            assertEquals(30.0,index.position(index.linked(12)!!)!!.seconds,0.0)
            index.mark(listOf(second),true)
            assertEquals(ep.id,index.continuing().single().play.episode?.id)
        }
    }

    @Test fun resumeArtworkSurvivesReopenButNeverEntersSyncOrBackups() {
        val url = "https://image.tmdb.org/t/p/original/sample.png"
        val film = requireNotNull(Cinemeta.parse(JSONObject(series))).copy(
            poster=url,background=url,logo=url,runtime="45 min",genres="Drama")
        val episode = film.episodes.single().copy(image=url)
        val point = ContinueItem(CatalogPlay(film,episode),30,media=2,duration=120)
        UnifiedStore(app) { key }.use { store ->
            store.library("local").progress(point)
            store.library("managed").progress(point)
        }
        UnifiedStore(app) { key }.use { store ->
            val offline = store.library("local")
            val local = offline.continuing().single()
            assertEquals(url,local.play.film.logo)
            assertEquals(film.rating,local.play.film.rating)
            assertEquals(film.runtime,local.play.film.runtime)
            assertEquals(film.genres,local.play.film.genres)
            val fromBackup = offline.savedEpisodes().getJSONObject(0).getJSONObject("checkpoint")
            val journal = store.library("managed").journal
            val watch = journal.get("watch:" + syncHash(film.id)) as JSONObject
            val video = journal.get("episode:" + syncHash(episode.id)) as JSONObject
            for (record in listOf(local.portable(),fromBackup,watch,video)) {
                for (field in listOf("poster","art","image","logo","description","rating","runtime","genres"))
                    assertFalse(field,record.has(field))
                assertFalse(record.toString().contains(url))
                val restored = ContinueItem.decode(record)
                assertEquals(episode.id,restored.play.episode?.id)
                assertEquals(point.seconds,restored.seconds)
                assertEquals("",restored.play.film.logo)
            }
            assertEquals("",ContinueItem.decode(point.localValue().put("logo","file:///invalid")).play.film.logo)
        }
    }

    @Test fun sharedProgressPersistsAcrossVersionsAndSeasonResetDoesNotAffectOtherTitles() {
        val film=requireNotNull(Cinemeta.parse(JSONObject(series)))
        val ep=film.episodes.single()
        val first=CatalogPlay(film,ep)
        val second=CatalogPlay(film,ep.copy(id="tt1234567:2:2",number=2))
        val movie=CatalogPlay(Film("tt1234568","Sea",false),null)
        UnifiedStore(app){ key }.use { store ->
            val index=store.library("local")
            index.progress(ContinueItem(first,15,12,100))
            index.progress(ContinueItem(first,30,17,100))
            assertEquals(30L,index.continuing().single().seconds)
            assertEquals(30.0,index.position(index.linked(12)!!)!!.seconds,0.0)
            index.progress(ContinueItem(second,60,21,100))
            index.progress(ContinueItem(movie,10,35,100))
            val backup=index.savedEpisodes()
            index.clearProgress()
            assertNull(index.linked(12))
            index.loadEpisodes(backup)
            assertEquals(30.0,index.position(first)!!.seconds,0.0)
            assertEquals(60.0,index.position(second)!!.seconds,0.0)
            index.mark(listOf(first,second),true)
            assertTrue(index.position(index.linked(17)!!)!!.watched)
            assertEquals(second.episode!!.id,index.completedSeries().single().episode!!.id)
            assertEquals(movie.film.id,index.continuing().single().play.film.id)
            index.mark(listOf(first,second),false)
            assertFalse(index.position(second)!!.watched)
            assertTrue(index.completedSeries().isEmpty())
            assertTrue(index.episodeProgress(film).isEmpty())
            assertEquals(10.0,index.position(index.linked(35)!!)!!.seconds,0.0)
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun largePickerUsesProviderOrderAndFiltersOnFocus() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val picker=SourcePicker(Design(controller.get()),"Westward") {}
            val root=picker.dialog.window!!.decorView as ViewGroup
            val tabs=listOf("First","Last").map { WatchTab(Origin.ADDON,it,it) }
            picker.order(tabs)
            val choices=(0..60).map { i ->
                WatchOption("HD $i\nEnglish\n1080p",Origin.ADDON,if(i<30)tabs.last() else tabs.first()) {}
            }
            picker.show(choices)
            picker.finish(false)
            val list=root.descendants.filterIsInstance<android.widget.ListView>().single()
            assertSame(choices[30],list.adapter.getItem(0))
            assertSame(choices[31],list.adapter.getItem(1))
            val last=root.descendants.filterIsInstance<Button>().single { it.text=="Last" }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(last.requestFocusFromTouch())
            assertEquals(30,list.count)
            assertSame(choices.first(),list.adapter.getItem(0))
            picker.dialog.dismiss()
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun compactPickerFitsMultipleCompleteRowsAndWrapsLongDetails() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val design=Design(controller.get())
            val picker=SourcePicker(design,"Westward · S2E1") {}
            val root=picker.dialog.window!!.decorView as ViewGroup
            val tab=WatchTab(Origin.ADDON,"cinema","Cinema")
            val title="Westward S02E01 · 2160p BluRay"
            val long="Westward.S02E01.The.Journey.Home.2160p.WEB-DL.Dolby.Vision.HEVC.TrueHD.7.1.".repeat(3)+"mkv"
            val options=(1..60).map { i ->
                val detail=if(i==2)long else "English · HDR10 · HEVC · Dolby Atmos 7.1"
                WatchOption("$title $i\n$detail",Origin.ADDON,tab,bytes=8589934592L) {}
            }
            picker.order(listOf(tab))
            picker.show(options)
            picker.finish(false)
            val list=root.descendants.filterIsInstance<android.widget.ListView>().single()
            waitFor { list.childCount>1 }
            val complete=(0 until list.childCount).map { list.getChildAt(it) }.filter { it.bottom<=list.height-list.paddingBottom }
            assertTrue("Expected at least five complete rows, got "+complete.size,complete.size>=5)
            val detail=list.descendants.filterIsInstance<TextView>().single { it.text==long }
            assertTrue(detail.lineCount>1)
            assertEquals(0,detail.layout.getEllipsisCount(detail.lineCount-1))
            assertEquals(long.length,detail.layout.getLineEnd(detail.lineCount-1))
            assertTrue(detail.height>=detail.layout.height)
            val all=root.descendants.filterIsInstance<Button>().single { it.text=="All" }
            all.requestFocusFromTouch()
            all.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_DOWN))
            waitFor { list.hasFocus() }
            System.getenv("NUVORA_SCREENSHOTS")?.let { dir ->
                val bitmap=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                File(dir).mkdirs()
                File(dir,"source-list-tv.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
            }
            list.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_CHANNEL_DOWN))
            waitFor { list.selectedItemPosition>=4 }
            list.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_CHANNEL_UP))
            waitFor { list.selectedItemPosition==0 }
            picker.dialog.dismiss()
        }
    }

    @Test fun episodeBarsSurviveAnotherEpisodeAndCompletionButRespectResetAndScope() {
        val film = requireNotNull(Cinemeta.parse(JSONObject(series)))
        val ep = film.episodes.single()
        val second = ep.copy(id = "tt1234567:2:2", number = 2)
        val firstPoint = ContinueItem(CatalogPlay(film, ep), 30, duration = 120)
        val nextPoint = ContinueItem(CatalogPlay(film, second), 60, duration = 120)
        UnifiedStore(app) { key }.use {
            val index = it.library("local")
            index.progress(firstPoint)
            index.progress(nextPoint)
            assertEquals(second.id, index.continuing().single().play.episode?.id)
            assertTrue(it.library("other").episodeProgress(film).isEmpty())
            assertTrue(index.episodeProgress(film.copy(id = "tt9999999")).isEmpty())
        }
        UnifiedStore(app) { key }.use {
            val index = it.library("local")
            assertEquals(mapOf(ep.id to .25f, second.id to .5f), index.episodeProgress(film))
            index.progress(nextPoint.copy(seconds = 0), watched = true)
            assertEquals(firstPoint.play.episode?.id,index.continuing().single().play.episode?.id)
            assertEquals(mapOf(ep.id to .25f, second.id to 1f), index.episodeProgress(film))
            index.progress(nextPoint.copy(seconds = 0))
            assertEquals(mapOf(ep.id to .25f), index.episodeProgress(film))
            index.clearProgress()
            assertTrue(index.episodeProgress(film).isEmpty())
        }
        assertNull(watchFraction(30.0, -1))
        assertNull(watchFraction(0.0, 100))
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun miniPickerUpdatesPlayingEpisodeWithoutMovingOtherBars() {
        val seed = requireNotNull(Cinemeta.parse(JSONObject(series)))
        val first = seed.episodes.single()
        val second = first.copy(id = "tt1234567:2:2", number = 2, title = "Further")
        val film = seed.copy(episodes = listOf(first, second))
        val cinema = runBlocking { model.cinema(home()) }
        cinema.index.progress(ContinueItem(CatalogPlay(film, first), 15, duration = 60))
        val playing = Screen.Playing(Stream("https://example.invalid/test.mp4", Position(0.0, 0)), null)
            .also { it.catalogPlay = CatalogPlay(film, second) }
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val anchor = android.view.View(activity)
            activity.setContentView(anchor)
            var current = .5f
            Design(activity).episodePicker(anchor, playing, model, {}) { current }
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val root = dialog.window!!.decorView as ViewGroup
            fun level(prefix: String) = root.descendants.filterIsInstance<ViewGroup>()
                .firstOrNull { it.contentDescription?.startsWith(prefix) == true }?.getChildAt(1)?.foreground?.level
            waitFor { level("Now playing") == 5000 }
            assertEquals(2500, level("E1   Home again"))
            current = .75f
            waitFor { level("Now playing") == 7500 }
            assertEquals(2500, level("E1   Home again"))
            dialog.dismiss()
        }
        model.exitLocal()
    }

    @Test fun dismissingEpisodePickerReleasesAnchorBeforePlaybackEnds() {
        val film = requireNotNull(Cinemeta.parse(JSONObject(series)))
        val playing = Screen.Playing(Stream("https://example.invalid/test.mp4", Position(0.0, 0)), null)
            .also { it.catalogPlay = CatalogPlay(film, film.episodes.single()) }
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val callbacks = mutableSetOf<View.OnAttachStateChangeListener>()
            val anchor = object : View(activity) {
                override fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
                    callbacks.add(listener)
                    super.addOnAttachStateChangeListener(listener)
                }
                override fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
                    callbacks.remove(listener)
                    super.removeOnAttachStateChangeListener(listener)
                }
            }
            activity.setContentView(anchor)
            shadowOf(Looper.getMainLooper()).idle()
            val baseline = callbacks.toSet()
            repeat(10) {
                Design(activity).episodePicker(anchor, playing, model, {}) { null }
                val dialog = ShadowAlertDialog.getLatestAlertDialog()
                assertTrue(dialog.isShowing)
                dialog.dismiss()
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(baseline, callbacks)
            }
            Design(activity).episodePicker(anchor, playing, model, {}) { null }
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            activity.setContentView(View(activity))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(dialog.isShowing)
        }
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phoneSourceCards() = sourceCards("phone")

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun televisionSourceCards() = sourceCards("tv")

    private fun sourceCards(device: String) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val picker = SourcePicker(Design(activity), "Westward", preferences = SourcePreferences(activity, "sample")) {}
            val root = picker.dialog.window!!.decorView as ViewGroup
            val lookup = WatchStep("Indexed sources")
            picker.status(lookup, "Checking…")
            fun buttons() = root.descendants.filterIsInstance<Button>().map { it.text.toString() }.toList()
            assertFalse("Playlist" in buttons())
            val archive = WatchTab(Origin.SERVER, "1", "Archive")
            val cinema = WatchTab(Origin.PLAYLIST, "2", "Cinema")
            val details = sourceDetails("jellyfin", "Archive", "Movies", 5040)
            val libraryTracks = SourceTracks(lookup = {
                trackLines(JSONObject("""{"video":{"codec":"hevc","range":"dovi","width":3840,"height":2160,"fps":23.976},
                    "audio":[{"codec":"eac3","channels":6,"language":"eng"},{"codec":"aac","channels":2,"language":"fra"}]}"""))
            })
            val playlistTracks = SourceTracks(lookup = {
                trackLines(JSONObject("""{"video":{"width":1920,"height":1080,"codec_name":"h264"},
                    "audio":{"codec_name":"ac3","channels":6}}"""))
            })
            var played = false
            picker.show(listOf(
                WatchOption("Westward", Origin.SERVER, archive, details, 2147483648L, libraryTracks) {},
                WatchOption("Westward (2019)", Origin.PLAYLIST, cinema,
                    sourceDetails("xtream", "Cinema", "Drama", 5040), tracks = playlistTracks) { played = true }
            ))
            picker.status(lookup, "Done")
            picker.finish(false)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(buttons().containsAll(listOf("Archive", "Cinema")))
            assertFalse("Playlist" in buttons())
            val labels = root.descendants.filterIsInstance<TextView>().toList()
            waitFor { labels.any { it.text.contains("Dolby Vision") } && labels.any { it.text == "Audio    AC-3 5.1" } }
            assertTrue(labels.any { it.text == "Video    3840×2160 · HEVC (H.265) · Dolby Vision · 23.976 fps" })
            assertTrue(labels.any { it.text == "Audio    E-AC-3 5.1 ENG  /  AAC 2.0 FRA" })
            assertTrue(labels.any { it.text == "Video    1920×1080 · H.264" })
            val summary = labels.single { it.text.startsWith(details) }
            assertTrue(summary.text.length > details.length)
            System.getenv("NUVORA_SCREENSHOTS")?.let { dir ->
                val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                File(dir).mkdirs()
                File(dir, "source-tracks-$device.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            labels.single { it.text == "Cinema" }.performClick()
            assertFalse(summary.isShown)
            val group = labels.single { it.text.contains("Drama") }
            assertTrue(group.isShown)
            group.clickSourceRow()
            assertTrue(played)
        }
    }

    @Test fun missingTrackMetadataKeepsTheSourcePlayable() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val picker = SourcePicker(Design(controller.get()), "Westward") {}
            val root = picker.dialog.window!!.decorView as ViewGroup
            var played = false
            val called = java.util.concurrent.atomic.AtomicBoolean()
            val tracks = SourceTracks(TrackLines(video = "1080p")) {
                called.set(true)
                throw ServerError(502)
            }
            picker.show(listOf(WatchOption("Partial", Origin.SERVER, tracks = tracks) { played = true }))
            picker.finish(false)
            waitFor { called.get() }
            val lines = root.descendants.filterIsInstance<TextView>().filter { it.isShown }.toList()
            assertTrue(lines.any { it.text == "Video    1080p" })
            assertFalse(lines.any { it.text.startsWith("Audio") })
            (lines.single { it.text == "Partial" }.parent as ViewGroup).performClick()
            assertTrue(played)
        }
    }

    @Test fun pickerOnlyShowsKnownSourceDetails() {
        assertEquals("Jellyfin · 1h 24m · Movies",
            sourceDetails("jellyfin", "Family", "Movies", 5040))
        assertEquals("1080p · HEVC · AAC · 45m · Drama",
            sourceDetails("plex", "Plex", "Drama", 2700, 1080, "HEVC · AAC"))
        assertEquals("Sports",
            sourceDetails("xtream", "Home", "Sports", 1, 2160))
        assertEquals("", sourceDetails("", "Cinema", "Cinema", 0))
    }

    @Test fun backdropsPreferFullSizeAndScaleToThePixelBudgetWithoutRoundingToHalf() {
        val large = Film("tt1234567", "Ridge", false, background = "https://image.tmdb.org/t/p/w780/ridge.jpg",
            poster = "https://image.tmdb.org/t/p/w500/portrait.jpg")
        assertEquals(listOf("https://image.tmdb.org/t/p/original/ridge.jpg",
            "https://image.tmdb.org/t/p/w1280/ridge.jpg", large.background),
            large.backdropChoices(1920))
        assertEquals("https://image.tmdb.org/t/p/w1280/ridge.jpg", large.backdropChoices(1280).first())
        assertEquals(large.background + "?v=1", large.copy(background = large.background + "?v=1").backdropChoices(1920).first())
        val image = Bitmap.createBitmap(1280,720,Bitmap.Config.ARGB_8888)
        val buffer = java.io.ByteArrayOutputStream()
        image.compress(Bitmap.CompressFormat.PNG,100,buffer)
        val data = buffer.toByteArray()
        assertEquals(640,readImage(data,1200).width)
        assertEquals(1200,decodeArtwork(data,1200,true).width)
        assertEquals(1280,decodeArtwork(data,1920,true).width)
        assertEquals(480,decodeArtwork(data,480,true).width)
    }

    @Test fun exactEpisodeAndAllowlistedArtwork() {
        val film=requireNotNull(Cinemeta.parse(JSONObject(series)))
        val ep=film.episodes.single()
        assertEquals("tt1234567:2:1",ep.id)
        assertEquals(setOf("tt1234567:2:1","tvdb:78","tmdb:459:2:1","name:westward:2019:2:1"),film.matches(ep))
        val keys=film.copy(tmdb=null).matches(ep.copy(tvdb=null))
        assertTrue(MediaMatch.external("tt1234567:02:01",true) in keys)
        assertFalse(MediaMatch.external("tt1234567:2:2",true) in keys)
        assertNull(MediaMatch.external("tt1234567:2:1",false))
        assertEquals("",Cinemeta.art("https://images.metahub.space@elsewhere.invalid/file"))
        val poster="https://images.metahub.space/poster/small/tt1234567/img"
        val live=poster.replace("images.","live.")
        assertEquals(live,Cinemeta.redirect(poster,live))
        val catalog="https://cinemeta-catalogs.strem.io/top/catalog/movie/top.json"
        assertEquals(catalog,Cinemeta.redirect(Cinemeta.page(false),catalog))
        for (invalid in listOf(live+"?other",live.replace("live.","else."),live.replace("https:","http:")))
            assertThrows(IllegalArgumentException::class.java) { Cinemeta.redirect(poster,invalid) }
        assertTrue(Cinemeta.page(false,"One & Two").endsWith("search=One%20%26%20Two.json"))
        assertThrows(IllegalArgumentException::class.java) {
            Cinemeta.redirect(Cinemeta.page(false),"https://elsewhere.invalid/")
        }
    }

    @Test fun nextEpisodeMatchesTheChosenAddonReleaseEvenWhenProviderRankingChanges() = runBlocking {
        val cinema = model.cinema(home())
        val addon = sampleAddon()
        val film = requireNotNull(Cinemeta.parse(JSONObject(series)))
        val first = film.episodes.single()
        val second = first.copy(number=2, id="tt1234567:2:2", title="The crossing")
        fun stream(ep: Installment, tag: String, id: String, group: String? = null, unsupported: String? = null): AddonLink {
            val file = "Westward.S02E0${ep.number}.${ep.title}.$tag.mkv"
            return AddonLink(addon,"https://addon.invalid/$id","Cinema",emptyList(),
                "$file\n${ep.number}.4 GB",JSONObject().put("filename",file).put("bingeGroup",group),unsupported=unsupported)
        }
        val release = "2160p.WEB-DL.HDR.HEVC.DDP5.1-North"
        fun results(ep:Installment, rows:List<AddonLink>) {
            cinema.videoIds[ep.id]=AddonVideoRef(ep.id,addon,rows,film.id)
        }
        results(first,listOf(stream(first,"1080p.WEB-DL.H264-East","a"),stream(first,release,"b")))
        val selected = requireNotNull(cinema.watch(film,first).choices.last().continuation)
        val other = listOf("1080p.WEB-DL.H264-East",release.replace("North","East"),
            release.replace("HDR","SDR"),release.replace("HEVC","H264"),release.replace("DDP5.1","AAC"))
            .mapIndexed { i,tag -> stream(second,tag,"next-$i") }
        val exact = stream(second,release,"fresh")
        val matches = mutableListOf<WatchOption>()
        suspend fun check(rows:List<AddonLink>, expected:Int) {
            results(second,rows)
            matches.clear()
            var misses=0
            val found=cinema.watch(film,second,preferred=selected, matched={ matches.add(it) },unmatched={ misses++ })
            assertEquals(1-expected,misses)
            assertEquals(rows.size,found.choices.size)
            assertEquals(expected,matches.size)
            if (expected==1) assertSame(found.choices.last(),matches.single())
        }
        check(other + exact,1)
        check(other,0)
        check(other + exact + stream(second,release,"duplicate"),0)
        check(other + stream(second,release,"blocked",unsupported="External link"),0)
        check(listOf(stream(second,release,"another-group","different")),0)
        check(emptyList(),0)
        model.exitLocal()
    }

    @Test fun nextEpisodeIgnoresChangingAddonStatsAndEpisodeNamesButKeepsMirrorsAndVariants() {
        val addon = sampleAddon()
        val tab = WatchTab(Origin.ADDON,"server-1")
        fun pick(n:Int, pack:Boolean, tls:Boolean=false, host:String="Mirror", group:String="North"):EpisodeSource? {
            val ep=Installment("id:$n",1,n,if(n==1)"Pilot" else "Rise & Fall","","","",null)
            val marker="S01E0$n"
            val title=if(n==1)"Pilot" else "Rise.and.Fall"
            val release="2160p.ATV.WEB-DL.DDP5.1.Atmos.DV.HDR.H.265-$group"
            val file="Westward.$marker.$title.$release.mkv"
            val rate="~2$n.1Mbps"
            val flags=if(tls)"TLS" else ""
            val hint=if(pack)file else "$file|^|4KMKVHEVCHDR$flags${rate}4kmkvhevchdr$flags$rate.pad-$host"
            val description=if(pack)"Westward.S01.$release $file 👤 5$n 💾 $n.4 GB ⚙ Index"
                else "Westward $marker (2025) • $marker • 4K • MKV • HEVC • HDR • $flags • $rate • Source: $host"
            val json=JSONObject().put("url","https://addon.invalid/$n").put("description",description)
                .put("name","Service 4K • $host").put("behaviorHints",JSONObject().put("filename",hint))
            val link=JSONObject().put("streams",org.json.JSONArray().put(json)).links(addon,false).single()
            return tab.addonSource(ep,link.name,link)
        }
        for(pack in listOf(true,false)) {
            val first=requireNotNull(pick(1,pack))
            assertEquals(first,pick(2,pack))
            assertNotEquals(first,pick(2,pack,group="East"))
            assertNotEquals(first,pick(2,pack,host="Other"))
        }
        assertNotEquals(pick(1,false),pick(2,false,tls=true))
        assertEquals(requireNotNull(pick(1,false,tls=true)),pick(2,false,tls=true))
    }

    @Test fun nextEpisodeMatchesIndexedConnectionsWithoutSeriesIds() {
        fun source(n:Int,kind:String,id:Int=1):EpisodeSource? {
            val ep=Installment("id:$n",1,n,if(n==1)"Pilot" else "Rise & Fall","","","",null)
            val title="Westward (2025) S01E0$n"+if(kind=="xtream")"" else " ${ep.title}"
            val row=playlistVersion(n,title,"TV","episode","",1,n)
            row.extra.put("category","Westward").put("connectionKind",kind).put("connection",id)
            return WatchTab(if(kind=="xtream")Origin.PLAYLIST else Origin.SERVER,"connection-$id").versionSource(ep,row)
        }
        for(kind in listOf("xtream","jellyfin")) {
            val first=requireNotNull(source(1,kind))
            assertEquals(first,source(2,kind))
            assertNotEquals(first,source(2,kind,2))
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun nextEpisodePlaysThenFallsBack() {
        CinemaNetwork.clear()
        val meta=JSONObject(series)
        for(n in 2..3) meta.getJSONArray("videos").put(JSONObject().put("season",2).put("episode",n).put("title","Part $n"))
        val film=requireNotNull(Cinemeta.parse(meta))
        LocalLibrary(app) { key }.use { library ->
            for (provider in listOf("Alternative","Chosen")) {
                val list=buildString {
                    for(n in 1..3) {
                        if(n==3 && provider=="Chosen") continue
                        appendLine("""#EXTINF:90 tvg-id="tt1234567:2:$n" series-id="TV" season="2" episode="$n" group-title="TV",Westward S02E0$n""")
                        appendLine("https://handoff.invalid/$provider/$n.mp4")
                    }
                }
                library.publish(PlaylistTarget(provider),list.byteInputStream(),{}, {})
            }
            val cinema=runBlocking { model.cinema(home()) }
            cinema.index.cacheFeed(positionDigest(Cinemeta.details(film)),JSONObject().put("meta",meta).toString().toByteArray())
            runBlocking {
                repeat(50) {
                    val fresh=cinema.watch(film,film.episodes.first(),refresh=true)
                    assertFalse(fresh.partial)
                    assertEquals(setOf("Alternative","Chosen"),fresh.choices.map { it.tab.name }.toSet())
                    assertEquals(2,fresh.choices.size)
                }
            }
            val chosen=runBlocking { cinema.watch(film,film.episodes.first()) }.choices.single { it.tab.name=="Chosen" }
            chosen.play()
            waitFor { model.screen.value is Screen.Playing }
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity=controller.get()
                fun advance(n:Int) {
                    val playing=model.screen.value as Screen.Playing
                    assertEquals(n-1,playing.catalogPlay?.episode?.number)
                    assertEquals(requireNotNull(chosen.continuation),playing.catalogPlay?.provider)
                    model.advanceCatalog(playing,film.episodes[n-1])
                    waitFor { model.screen.value is Screen.Home }
                    activity.setContentView(Screens(activity,model) {}.home(model.screen.value as Screen.Home,Design(activity)))
                }
                advance(2)
                waitFor { model.screen.value is Screen.Playing }
                advance(3)
                waitFor {
                    val dialog=ShadowAlertDialog.getLatestAlertDialog() ?: return@waitFor false
                    dialog.isShowing && (dialog.window!!.decorView as ViewGroup).descendants.filterIsInstance<TextView>()
                        .any { it.isShown && it.text=="Westward S02E03" }
                }
                ShadowAlertDialog.getLatestAlertDialog().dismiss()
            }
        }
        model.exitLocal()
    }

    @Test fun continuationRequiresAProviderAndAnIdentifiableEdition() {
        val ep = Installment("id",1,1,"Pilot","","","",null)
        val addon = sampleAddon()
        val tab = WatchTab(Origin.ADDON,addon.identity)
        fun source(group:String?,label:String="Cinema", provider:WatchTab=tab):EpisodeSource? {
            val link=AddonLink(addon,"https://addon.invalid/1",label,emptyList(),
                hints=JSONObject().put("bingeGroup",group))
            return provider.addonSource(ep,label,link)
        }
        assertNull(source(null))
        assertNull(source(null,"1080p"))
        assertNull(source(null,"Show.S01E02.1080p.HEVC-GROUP"))
        val chosen=requireNotNull(source("edition-1"))
        assertNotEquals(chosen,source("edition-2"))
        assertNotEquals(source("edition-1","Service A"),source("edition-1","Service B"))
        assertNotEquals(chosen,source("edition-1",provider=tab.copy(addon="server-2")))
        assertNotEquals(source("edition-1","2160p"),source("edition-1","1080p"))
        val server=WatchTab(Origin.SERVER)
        val tracks=TrackLines("HEVC · HDR","English")
        val cut=requireNotNull(server.serverSource("one","TV","show",2160,tracks))
        assertNotEquals(cut,server.serverSource("two","TV","show",2160,tracks))
        assertNotEquals(cut,server.serverSource("one","TV","show",1080,tracks))
        assertNotEquals(cut,server.serverSource("one","TV","show",2160,tracks.copy(audio="French")))
    }

    @Test fun nextEpisodeUsesTheChosenPlaylistAndSeriesAndRemembersNewManualPicks() {
        LocalLibrary(app) { key }.use { library ->
            for (provider in listOf("First","Second")) {
                val list=buildString {
                    for (n in 1..3) for (variant in listOf("HD","UHD")) {
                        if (n==3 && variant=="UHD") continue
                        appendLine("""#EXTINF:90 tvg-id="tt1234567:2:$n" series-id="$variant" season="2" episode="$n" group-title="$variant",Westward S02E0$n""")
                        appendLine("https://example.invalid/$provider/$variant/$n.mp4")
                    }
                }
                library.publish(PlaylistTarget(provider),list.byteInputStream(),{}, {})
            }
            val cinema=runBlocking { model.cinema(home()) }
            val seed=requireNotNull(Cinemeta.parse(JSONObject(series)))
            val episodes=(1..3).map { seed.episodes.single().copy(id="tt1234567:2:$it",number=it) }
            val film=seed.copy(episodes=episodes)
            val chosen=runBlocking { cinema.watch(film,episodes[0]) }.choices.single {
                it.tab.name=="Second" && it.details=="UHD"
            }
            chosen.play()
            waitFor { model.screen.value is Screen.Playing }
            val playing=model.screen.value as Screen.Playing
            model.advanceCatalog(playing,episodes[1])
            waitFor { model.screen.value is Screen.Home }
            val source=requireNotNull(model.pendingEpisode?.preferred)
            assertEquals(chosen.continuation,source)
            val picks=mutableListOf<WatchOption>()
            fun next(ep: Installment, preferred:EpisodeSource) = runBlocking {
                cinema.watch(film,ep,preferred=preferred,matched={picks.add(it)})
            }
            val second=next(episodes[1],source)
            assertEquals("Second",picks.single().tab.name)
            assertEquals("UHD",picks.single().details)
            picks.clear()
            assertEquals(2,next(episodes[2],source).choices.size)
            assertTrue(picks.isEmpty())
            val replacement=second.choices.single { it.tab.name=="First" && it.details=="HD" }
            next(episodes[2],requireNotNull(replacement.continuation))
            assertEquals("First",picks.single().tab.name)
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun movingIntoResultsStopsALateMatchFromTakingOver() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val design=Design(controller.get())
            var played=0
            val choice=WatchOption("Release",Origin.ADDON) { played++ }
            val picker=SourcePicker(design,"Next") {}
            picker.show(listOf(choice))
            shadowOf(Looper.getMainLooper()).idle()
            picker.dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_DOWN))
            picker.playMatch(choice)
            assertTrue(picker.dialog.isShowing)
            assertEquals(0,played)
            picker.dialog.dismiss()
            val waiting=SourcePicker(design,"Next",waiting=true) {}
            waiting.show(listOf(choice))
            val root=waiting.dialog.window!!.decorView as ViewGroup
            fun button(label:String)=root.descendants.filterIsInstance<Button>().firstOrNull { it.text==label && it.isShown }
            assertNull(button("All"))
            requireNotNull(button("Show sources")).performClick()
            waiting.playMatch(choice)
            assertNotNull(button("All"))
            assertTrue(root.descendants.filterIsInstance<TextView>().any { it.text=="Release" && it.isShown })
            assertEquals(0,played)
            waiting.dialog.dismiss()
            val automatic=SourcePicker(design,"Next",waiting=true) {}
            automatic.playMatch(choice)
            automatic.playMatch(choice)
            assertFalse(automatic.dialog.isShowing)
            assertEquals(1,played)
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun tvSourceSettings() = exerciseSourceSettings("tv")

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phoneSourceSettings() = exerciseSourceSettings("phone")

    private fun exerciseSourceSettings(device: String) {
        val home = home()
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val ui = Design(controller.get())
            val prefs = model.sourcePreferences(requireNotNull(model.recordingScope()))
            ui.sourceSettings(home,model) { it.show() }
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val root = dialog.window!!.decorView as ViewGroup
            waitFor { root.width > 0 }
            captureActivity(root, "sources-$device")
            fun field(name: String) = root.descendants.first { it.contentDescription?.startsWith("$name · ") == true }
            fun choose(name: String, index: Int) {
                assertTrue(field(name).performClick())
                val list = ShadowAlertDialog.getLatestAlertDialog().listView
                list.performItemClick(null, index, index.toLong())
                shadowOf(Looper.getMainLooper()).idle()
            }
            fun remux() = root.descendants.filterIsInstance<android.widget.Switch>().single()
            assertFalse(remux().isChecked)
            fun openOrder() : android.app.AlertDialog {
                assertTrue(field("Release type priority").performClick())
                return ShadowAlertDialog.getLatestAlertDialog()
            }
            fun android.app.AlertDialog.down() = (window!!.decorView as ViewGroup).descendants
                .firstOrNull { it.contentDescription == "Move Remux down" }
            openOrder().apply {
                assertNull(down())
                dismiss()
            }
            remux().performClick()
            assertTrue(prefs.rules().includeRemux)
            openOrder().apply {
                requireNotNull(down()).performClick()
                getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1,prefs.rules().rankedTypes.indexOf("Remux"))
            remux().performClick()
            assertFalse("Remux" in prefs.rules().rankedTypes)
            openOrder().getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            choose("Selection",1)
            assertEquals("Best match",prefs.rules().mode)
            root.descendants.filterIsInstance<Button>().first { it.text=="This device" }.performClick()
            choose("Wait time",0)
            choose("Preferred resolution",1)
            assertTrue(field("Preferred resolution").contentDescription.endsWith("Device"))
            field("Maximum file size").performClick()
            val editor = ShadowAlertDialog.getLatestAlertDialog()
            val entry = (editor.window!!.decorView as ViewGroup).descendants.filterIsInstance<android.widget.EditText>().single()
            entry.setText("1001")
            editor.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            assertNotNull(entry.error)
            entry.setText("2.75")
            editor.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals(SourceRules(mode="Best match", quality=2160, waitSeconds=0, maxGB=2.75),prefs.rules())
            root.descendants.filterIsInstance<Button>().first { it.text=="Profile" }.performClick()
            assertEquals(SourceRules(mode="Best match"),prefs.rules())
            dialog.dismiss()
        }
        model.exitLocal()
    }

    @Test fun ranksFreshAddonBatchesWithinAProviderAndKeepsIneligibleFilesManual() = runBlocking {
        val cinema = model.cinema(home())
        val addon = sampleAddon()
        val film = Film("tt1234567","Westward",false,2019)
        fun link(title: String, bytes: Long, unsupported: String? = null) =
            AddonLink(addon, "https://addon.invalid/$bytes",title,emptyList(),
                hints=JSONObject().put("videoSize",bytes), unsupported=unsupported)
        val options = listOf(link("720p x264",100),link("1080p HEVC DV",0),link("1080p HEVC DV",200,"Unavailable"),
            link("1080p HEVC DV",300),link("2160p HEVC DV",400))
        cinema.videoIds[film.id] = AddonVideoRef(film.id,addon,options,film.id)
        val rules=SourceRules(quality=1080,hdr="Dolby Vision",codec="HEVC",maxGB=.01)
        val found = mutableListOf<WatchOption>()
        val results = cinema.watch(film,null,rules=rules,automatic={ choice,_ -> found.add(choice) })
        assertEquals(300L,found.single().bytes)
        assertEquals(5,results.choices.size)
        assertFalse(results.choices[2].playable)
        val manual = cinema.watch(film,null,rules=rules.copy(maxHeight=480),automatic={ _,_ -> fail() })
        assertEquals(5,manual.choices.size)
        model.exitLocal()
    }

    @Test fun lateIneligibleReplyOffersManualSelectionAndFirstMatchStillWaits() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val design = Design(controller.get())
            val main = shadowOf(Looper.getMainLooper())
            val played = mutableListOf<String>()
            fun option(height: Int) = WatchOption("Title ${height}p",Origin.SERVER,height=height) { played.add("$height") }
            fun picker(seconds: Int) = SourcePicker(design,"Test",automatic=true,
                rules=SourceRules(maxHeight=1080,waitSeconds=seconds)) {}
            val timed = picker(1)
            val instant = picker(0)
            main.idleFor(1100,java.util.concurrent.TimeUnit.MILLISECONDS)
            listOf(timed,instant).forEach { it.show(listOf(option(2160))) }
            fun SourcePicker.manual() = (dialog.window!!.decorView as ViewGroup).descendants
                .filterIsInstance<TextView>().any { it.isShown && it.text.startsWith("No verified match") }
            assertTrue(timed.manual())
            assertFalse(instant.manual())
            timed.candidate(option(1080),true)
            assertTrue(played.isEmpty())
            instant.candidate(option(720),true)
            assertEquals(listOf("720"),played)
            timed.dialog.dismiss()
        }
    }

    @Test fun customWaitAndManualFallbackPreventLateAutomaticPlayback() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val ui = Design(controller.get())
            val events = mutableListOf<String>()
            val item = WatchOption("Title",Origin.ADDON) { events.add("play") }
            val start = android.os.SystemClock.elapsedRealtime()
            val picker = SourcePicker(ui,"Title",automatic=true,started=start,rules=SourceRules(waitSeconds=1)) {}
            picker.candidate(item,false)
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(start+999-android.os.SystemClock.elapsedRealtime(),java.util.concurrent.TimeUnit.MILLISECONDS)
            assertTrue(events.isEmpty())
            main.idleFor(1,java.util.concurrent.TimeUnit.MILLISECONDS)
            assertEquals(listOf("play"),events)
            val limit = SourcePicker(ui,"Title",automatic=true,rules=SourceRules(maxGB=1.0,waitSeconds=1)) {}
            limit.show(listOf(item))
            main.idleFor(1100,java.util.concurrent.TimeUnit.MILLISECONDS)
            limit.candidate(item,true)
            limit.finish(false)
            assertEquals(1,events.size)
            val root=limit.dialog.window!!.decorView as ViewGroup
            assertTrue(root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.startsWith("No verified match") })
            limit.dialog.dismiss()
        }
    }

    @Test fun automaticPlaybackHonoursPriorityDeadlineAndManualTakeover() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val design=Design(controller.get())
            val played=mutableListOf<String>()
            fun choice(name:String)=WatchOption(name, Origin.ADDON) { played+=name }
            fun advance(ms:Long)=shadowOf(Looper.getMainLooper()).idleFor(ms,java.util.concurrent.TimeUnit.MILLISECONDS)
            fun picker()=SourcePicker(design,"Title",automatic=true) {}
            val start=android.os.SystemClock.elapsedRealtime()
            val slow=picker()
            slow.candidate(choice("third"),false)
            advance(start+2999-android.os.SystemClock.elapsedRealtime())
            slow.candidate(choice("second"),false)
            assertTrue(played.isEmpty())
            advance(1)
            slow.candidate(choice("late"),true)
            assertEquals(listOf("second"),played)
            picker().candidate(choice("first"),true)
            val manual=picker()
            manual.candidate(choice("fallback"),false)
            manual.reveal()
            manual.candidate(choice("late"),true)
            manual.finish(false)
            assertTrue(manual.dialog.isShowing)
            manual.dialog.dismiss()
            val cancelled=picker()
            cancelled.candidate(choice("cancelled"),false)
            cancelled.dialog.dismiss()
            val late=picker()
            late.candidate(WatchOption("Unavailable",Origin.ADDON,playable=false) { fail() },true)
            advance(3001)
            assertTrue(late.dialog.isShowing)
            late.candidate(choice("available"),false)
            val done=picker()
            done.candidate(choice("only"),false)
            done.finish(false)
            assertEquals(listOf("second","first","available","only"),played)
        }
    }

    @Test fun addonResultsArriveInOneRankedBatchWithoutDuplicates()=runBlocking {
        val cinema=model.cinema(home())
        val addon=sampleAddon()
        val film=Film("tt1234567","Westward",false,2019)
        val links=List(100) { AddonLink(addon,"https://addon.invalid/$it","Link $it",emptyList()) }
        cinema.videoIds[film.id]=AddonVideoRef(film.id,addon,links+links.first(),film.id)
        val batches=mutableListOf<List<String>>()
        val result=cinema.watch(film,null) { choices -> batches.add(choices.map { it.label }) }
        assertEquals(listOf(links.map { it.name }),batches)
        assertEquals(batches.single(),result.choices.map { it.label })
        repeat(50) {
            val current=cinema.watch(film,null,refresh=true)
            assertFalse(current.partial)
            assertEquals(batches.single(),current.choices.map { it.label })
        }
        cinema.videoIds[film.id]=AddonVideoRef(film.id,addon,links.drop(1),film.id)
        assertEquals(99,cinema.watch(film,null,refresh=true).choices.size)
        model.exitLocal()
    }

    @Test fun catalogPlayStartsDirectlyAndChangingSourcesRequiresAnExplicitPick() {
        CinemaNetwork.clear()
        val film=Film("tt1234567","Westward",false,2019)
        LocalLibrary(app) { key }.use { library ->
            library.publish(PlaylistTarget("Cinema"),
                "#EXTINF:90,Westward (2019)\nhttps://example.invalid/film.mp4".byteInputStream(),{}, {})
        }
        UnifiedStore(app){ key }.use { store ->
            store.library("local").cacheFeed(positionDigest(Cinemeta.details(film)),
                """{"meta":{"id":"tt1234567","name":"Westward","type":"movie","releaseInfo":"2019"}}""".toByteArray())
        }
        val state=home()
        model.cinemaRoute=CinemaRoute("Movies",film=film)
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity=controller.get()
            fun display(home:Screen.Home):ViewGroup {
                val root=Screens(activity,model) {}.home(home,Design(activity)) as ViewGroup
                activity.setContentView(root)
                return root
            }
            val root=display(state)
            fun button(label:String)=root.descendants.filterIsInstance<Button>().firstOrNull { it.text==label }
            waitFor { button("Sources")!=null }
            button("Sources")!!.performClick()
            val manual=ShadowAlertDialog.getLatestAlertDialog()
            fun loaded(dialog:android.app.AlertDialog)=dialog.isShowing &&
                (dialog.window!!.decorView as ViewGroup).descendants.filterIsInstance<Button>().any { it.text=="Cinema" }
            waitFor { loaded(manual) }
            assertSame(state,model.screen.value)
            manual.dismiss()
            button("Play")!!.performClick()
            waitFor { model.screen.value is Screen.Playing }
            val playing=model.screen.value as Screen.Playing
            val play=requireNotNull(playing.catalogPlay)
            assertEquals(film.id,play.film.id)
            model.recoverCatalog(playing,play,manual=true)
            waitFor { model.screen.value is Screen.Home }
            display(model.screen.value as Screen.Home)
            waitFor { loaded(ShadowAlertDialog.getLatestAlertDialog()) }
            assertTrue(model.screen.value is Screen.Home)
            ShadowAlertDialog.getLatestAlertDialog().dismiss()
        }
        model.exitLocal()
    }

    @Test fun automaticPlaybackUsesTheProfilesProviderOrderForFreshIndexedResults() = runBlocking {
        LocalLibrary(app) { key }.use { library ->
            for (provider in listOf("Original","Preferred")) {
                library.publish(PlaylistTarget(provider),
                    "#EXTINF:90,Westward (2019)\nhttps://example.invalid/$provider.mp4".byteInputStream(),{}, {})
            }
            val cinema=model.cinema(home())
            val film=Film("tt1234567","Westward",false,2019)
            val tabs=cinema.watch(film,null).choices.map { it.tab }
            assertEquals(2,tabs.size)
            cinema.preferences.save(tabs.sortedBy { it.name!="Preferred" })
            try {
                val choices=mutableListOf<Pair<String,Boolean>>()
                cinema.watch(film,null,automatic={ choice,first -> choices.add(choice.tab.name to first) })
                assertEquals("Preferred" to true,choices.last())
                assertFalse("Original" to true in choices)
            } finally { cinema.preferences.reset() }
        }
        model.exitLocal()
    }

    @Test fun watchChecksIndexedSourcesAndExcludesRemakesAndCorrections()=runBlocking {
        LocalLibrary(app) { key }.use { library ->
            library.publish(PlaylistTarget("Cinema"),"""
                #EXTINF:5400 group-title="Drama",Westward (2019)
                https://example.invalid/a.mp4
                #EXTINF:90,Westward (2024)
                https://example.invalid/b.mp4
            """.trimIndent().byteInputStream(),{}, {})
            val cinema=model.cinema(home())
            val film=Film("tt1234567","Westward",false,2019)
            val progress=java.util.concurrent.ConcurrentHashMap<WatchStep,String>()
            val result=cinema.watch(film,null,status={ source,status -> progress[source]=status })
            assertEquals(setOf("Saved matches","Indexed sources"),progress.keys.map { it.label }.toSet())
            assertTrue(progress.keys.all { it.tab == null })
            assertEquals("Cinema", result.choices.single().tab.name)
            assertEquals("Drama", result.choices.single().details)
            assertTrue(progress.values.all { it=="Done" })
            assertFalse(result.partial)
            assertTrue(result.choices.single().label.contains("2019"))
            repeat(50) {
                val fresh=cinema.watch(film,null,refresh=true,status={step,_->assertNotEquals("Saved matches",step.label)})
                assertFalse(fresh.partial)
                assertEquals(result.choices.single().label,fresh.choices.single().label)
            }
            val version=cinema.index.page(0).single { it.version.title.endsWith("2019)") }.version
            cinema.index.correct(version,"separate")
            assertTrue(cinema.watch(film,null).choices.isEmpty())
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun moviesAppendWithoutReplacingTheGridAndRestoreTheSelectedFilm() {
        val state=home()
        val poster="https://images.metahub.space/poster/small/tt1234567/img"
        UnifiedStore(app){ key }.use { store ->
            val index=store.library("local")
            fun put(url:String,data:String)=index.cacheFeed(positionDigest(url),data.toByteArray())
            fun film(i:Int) = """{"id":"tt${1234567+i}","name":"Movie $i","type":"movie","poster":"$poster"}"""
            index.progress(ContinueItem(CatalogPlay(Film("tt1234567","Movie 0",false),null),0),watched=true)
            index.progress(ContinueItem(CatalogPlay(Film("tt1234617","Movie 50",false),null),30,duration=120))
            put(Cinemeta.page(false),"""{"metas":[${(0..49).joinToString(","){ film(it) }}]}""")
            put(Cinemeta.page(false,offset=50),"""{"metas":[${film(49)},${film(50)}]}""")
            put(Cinemeta.details(Film("tt1234617","Movie 50",false)),"""{"meta":${film(50)}}""")
            val image=Bitmap.createBitmap(60,90,Bitmap.Config.ARGB_8888)
            val bytes=java.io.ByteArrayOutputStream()
            image.compress(Bitmap.CompressFormat.PNG,100,bytes)
            index.cacheFeed(positionDigest(poster),bytes.toByteArray())
        }
        model.cinemaRoute=CinemaRoute("Movies")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity=controller.get()
            val root=Screens(activity,model) {}.home(state,Design(activity)) as ViewGroup
            activity.setContentView(root)
            fun grid()=root.descendants.filterIsInstance<android.widget.GridView>().firstOrNull()
            waitFor { grid()?.count==50 && grid()!!.childCount>0 }
            val list=requireNotNull(grid())
            waitFor { list.descendants.filterIsInstance<android.widget.ImageView>().any {
                it.drawable is android.graphics.drawable.BitmapDrawable
            } }
            assertTrue(root.descendants.filterIsInstance<Button>().none {
                it.text in setOf("In library","Library","Next","Previous")
            })
            assertEquals(6,list.numColumns)
            assertEquals(list.getChildAt(0).top,list.getChildAt(5).top)
            assertTrue(list.getChildAt(6).top>list.getChildAt(5).top)
            val first=list.getChildAt(0) as ViewGroup
            assertEquals("Movie 0 · Watched",first.contentDescription)
            assertEquals(View.GONE,first.getChildAt(1).visibility)
            assertEquals(0,first.getChildAt(1).foreground.level)
            list.requestFocus()
            list.setSelection(49)
            waitFor { list.count==51 }
            assertSame(list,grid())
            assertEquals(49,list.selectedItemPosition)
            list.setSelection(50)
            waitFor { list.lastVisiblePosition==50 }
            val last=list.getChildAt(50-list.firstVisiblePosition) as ViewGroup
            assertEquals("Movie 50 · 25% watched",last.contentDescription)
            assertEquals(2500,last.getChildAt(1).foreground.level)
            val previous=list.getChildAt(49-list.firstVisiblePosition) as ViewGroup
            assertEquals(android.view.View.GONE,previous.getChildAt(1).visibility)
            list.performItemClick(last,50,50L)
            waitFor { model.cinemaRoute.film?.title=="Movie 50" }
            val resume=root.descendants.filterIsInstance<Button>().single { it.text=="Resume · 00:30" }
            assertEquals("Resume · 00:30 · 25% watched",resume.contentDescription)
            val overlay=resume.parent.parent as ViewGroup
            val meter=overlay.getChildAt(overlay.indexOfChild(resume.parent as android.view.View)-1)
            assertEquals(android.view.View.VISIBLE,meter.visibility)
            assertEquals(2500,meter.foreground.level)
            assertTrue(model.cinemaBack!!.invoke())
            waitFor { grid()?.selectedItemPosition==50 }
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w375dp-h780dp-port")
    fun phoneMovieProgressFollowsCustomRowsAndVisibilitySetting() {
        CinemaNetwork.clear()
        val state=home()
        val index=runBlocking { model.cinema(state) }.index
        val metadata=index.sampleCatalog(app,series)[1].put("id","tt3214567").put("type","movie")
            .put("name","Harbour Lights").put("releaseInfo","2024").put("imdbRating","")
        val film=requireNotNull(Cinemeta.parse(metadata))
        index.progress(ContinueItem(CatalogPlay(film,null),30,duration=120))
        index.cacheFeed(positionDigest(Cinemeta.page(false)),"""{"metas":[$metadata]}""".toByteArray())
        index.cacheFeed(positionDigest(Cinemeta.details(film)),"""{"meta":$metadata}""".toByteArray())
        val options=JSONObject("""{"continueRow":false,"shelves":[{"id":"one","title":"Films","source":"movies"}]}""")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity=controller.get()
            for(enabled in listOf(true,false)) {
                model.cinemaRoute=CinemaRoute()
                val design=Design(activity,"dark",options.put("progressBars",enabled))
                val root=Screens(activity,model) {}.home(state,design) as ViewGroup
                activity.setContentView(root)
                fun poster()=root.descendants.filterIsInstance<ViewGroup>().firstOrNull {
                    it.contentDescription=="Harbour Lights · 25% watched"
                }
                waitFor { poster()!=null }
                val tile=requireNotNull(poster())
                val expected=if(enabled)android.view.View.VISIBLE else android.view.View.GONE
                assertEquals(expected,tile.getChildAt(1).visibility)
                tile.performClick()
                waitFor { root.descendants.filterIsInstance<Button>().any { it.text=="Resume · 00:30" && it.width>0 } }
                val resume=root.descendants.filterIsInstance<Button>().single { it.text=="Resume · 00:30" }
                val overlay=resume.parent.parent as ViewGroup
                val bar=overlay.getChildAt(overlay.indexOfChild(resume.parent as android.view.View)-1)
                assertEquals(expected,bar.visibility)
                if(enabled) {
                    assertTrue(bar.width>0 && bar.height>0)
                    assertTrue(bar.bottom<(resume.parent as android.view.View).top)
                    System.getenv("NUVORA_SCREENSHOTS")?.let { dir ->
                        val bitmap=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
                        val canvas=Canvas(bitmap)
                        canvas.drawColor(design.background)
                        root.draw(canvas)
                        File(dir).mkdirs()
                        File(dir,"movie-progress.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
                    }
                }
            }
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun savedEpisodeFillsHomeAndOpensDetailsWhenPublicCatalogsAreEmpty() {
        CinemaNetwork.clear()
        val state = home()
        val index = runBlocking { model.cinema(state) }.index
        val row = index.sampleCatalog(app,series).first()
        val film = requireNotNull(Cinemeta.parse(row))
        val point = ContinueItem(CatalogPlay(film,film.episodes.first()),30,duration=120)
        index.progress(point)
        // No source other than the saved checkpoint knows the title logo.
        row.remove("logo")
        index.cacheFeed(positionDigest(Cinemeta.details(film)), """{"meta":$row}""".toByteArray())
        for (year in listOf(null,java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)))
            for (show in listOf(true,false)) index.cacheFeed(positionDigest(Cinemeta.page(show,year=year)),
                """{"metas":[]}""".toByteArray())
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val options = JSONObject("""{"motion":0}""")
            val root = Screens(activity,model) {}.home(state,Design(activity,options=options)) as ViewGroup
            activity.setContentView(root)
            fun card() = root.descendants.firstOrNull {
                it.isShown && it.contentDescription == point.play.label + " · 00:30 · 25% watched"
            }
            waitFor {
                card() != null && root.descendants.filterIsInstance<Button>().any {
                    it.isShown && it.text == "Catalog unavailable · Retry"
                } && root.descendants.filterIsInstance<android.widget.ImageView>().any {
                    it.isShown && it.contentDescription == "Westward" &&
                        it.drawable is android.graphics.drawable.BitmapDrawable
                }
            }
            captureActivity(root,"local-preview")
            assertTrue(requireNotNull(card()).performClick())
            waitFor { root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text == "Resume · 00:30" } }
            assertEquals(point.play.episode?.id,model.cinemaRoute.episodeId)
            assertNull(model.pendingEpisode)
            assertTrue(model.cinemaBack!!.invoke())
            waitFor { card()?.hasFocus() == true }
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun backReusesTheSettledHomeRowAndTextCanReplaceProviderLogos() {
        // These view tests host Screens directly. Explicitly configure the
        // process-wide caches as MainActivity would for each hardware tier.
        val memory = shadowOf(app.getSystemService(android.app.ActivityManager::class.java))
        memory.setMemoryClass(256)
        memory.setIsLowRamDevice(false)
        CinemaNetwork.configure(app,"Balanced")
        assertTrue(CinemaNetwork.canRetainHome)
        CinemaNetwork.clear()
        val state = home()
        val index = runBlocking { model.cinema(state) }.index
        val row = index.sampleCatalog(app,series).first()
        index.cacheFeed(positionDigest(Cinemeta.page(true)), """{"metas":[$row]}""".toByteArray())
        val film = requireNotNull(Cinemeta.parse(row))
        index.cacheFeed(positionDigest(Cinemeta.details(film)), """{"meta":$row}""".toByteArray())
        val options = JSONObject("""{"logos":false,"motion":0,
            "shelves":[{"id":"series","source":"series","title":"Shows"}]}""")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val root = Screens(activity,model) {}.home(state,Design(activity,options=options)) as ViewGroup
            activity.setContentView(root)
            fun rail() = root.descendants.filterIsInstance<ShelfRail<*>>().firstOrNull { it.isShown }
            waitFor { rail()?.getChildAt(0)?.hasFocus()==true &&
                root.descendants.filterIsInstance<android.widget.ImageView>().count {
                    it.isShown && it.drawable is android.graphics.drawable.BitmapDrawable
                } >= 2 }
            val tile = requireNotNull(rail()?.getChildAt(0))
            assertTrue(root.descendants.filterIsInstance<TextView>().any {
                it.isShown && it.text == "Westward" && it.textSize > 25f
            })
            assertFalse(root.descendants.filterIsInstance<android.widget.ImageView>().any {
                it.isShown && it.contentDescription == "Westward"
            })
            tile.performClick()
            waitFor { model.cinemaRoute.film?.id == film.id && rail() == null }
            assertTrue(model.cinemaBack!!.invoke())
            waitFor { rail()?.hasFocus() == true }
            assertSame(tile,rail()?.findFocus())
            try {
                // On a constrained TV Back must rebuild and still focus the same title.
                memory.setIsLowRamDevice(true)
                CinemaNetwork.configure(app,"Balanced")
                assertFalse(CinemaNetwork.canRetainHome)
                assertTrue(tile.performClick())
                waitFor { model.cinemaRoute.film?.id == film.id && rail() == null }
                assertTrue(model.cinemaBack!!.invoke())
                waitFor { rail()?.hasFocus() == true }
                val restored = requireNotNull(rail()?.findFocus())
                assertNotSame(tile,restored)
                assertEquals(tile.contentDescription,restored.contentDescription)
            } finally {
                memory.setIsLowRamDevice(false)
                CinemaNetwork.configure(app,"Balanced")
            }
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun sidebarIconsAndContentStayAnchoredOnEitherEdgeDuringReversals() {
        val state = home()
        val index = runBlocking { model.cinema(state).index }
        for (show in listOf(true,false)) index.cacheFeed(positionDigest(Cinemeta.page(show)),
            """{"metas":[$series]}""".toByteArray())
        index.cacheFeed(positionDigest(Cinemeta.details(requireNotNull(Cinemeta.parse(JSONObject(series))))),
            """{"meta":$series}""".toByteArray())
        index.samplePosterFallback("tt1234567")
        for (edge in listOf("Left","Right")) {
            val options = JSONObject("""{"side":"$edge","shelves":[{"id":"series","source":"series","title":"Shows"}]}""")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val design = Design(activity,options=options)
                val root = Screens(activity,model) {}.home(state,design) as ViewGroup
                activity.setContentView(root)
                val button = root.descendants.filterIsInstance<Button>().single { it.tag=="destination:home" }
                fun tile() = root.descendants.filterIsInstance<ShelfRail<*>>().firstOrNull()?.getChildAt(0)
                waitFor { tile()?.isLaidOut == true && button.isLaidOut }
                val card = requireNotNull(tile())
                fun x(view: View) = IntArray(2).also { view.getLocationOnScreen(it) }[0]
                val icon = x(button)
                val content = x(card.parent as View)
                val main = shadowOf(Looper.getMainLooper())
                for (delay in listOf(30L,60L,240L)) for (target in listOf(button,card)) {
                    assertTrue(target.requestFocusFromTouch())
                    main.idleFor(delay, java.util.concurrent.TimeUnit.MILLISECONDS)
                    assertEquals(design.sidebarWidth,button.width)
                    if (target === button) {
                        val label = root.descendants.filterIsInstance<TextView>().single {
                            it !is Button && it.text == button.text && it.isShown
                        }
                        assertNull(button.background)
                        assertNotNull(label.background)
                        assertEquals(design.dp(176),label.width)
                        assertTrue(x(button) >= x(label) && x(button)+button.width <= x(label)+label.width)
                        if (delay == 240L) captureActivity(root,"sidebar-$edge")
                    }
                    assertEquals(icon,x(button))
                    assertEquals(content,x(card.parent as View))
                }
            }
        }
        model.exitLocal()
    }

    @Test @Config(qualifiers="w375dp-h780dp-port") fun catalogPhone()=catalog("phone")
    @Test @Config(qualifiers="w960dp-h540dp-land-television") fun catalogTV()=catalog("tv")
    @Test @Config(qualifiers="w1024dp-h768dp-land") fun catalogTablet()=catalog("tablet")

    private fun catalog(layout:String) {
        CinemaNetwork.clear()
        val year=java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        UnifiedStore(app){ key }.use {
            val index=it.library("local")
            fun put(url:String,data:String)=index.cacheFeed(positionDigest(url),data.toByteArray())
            val samples=index.sampleCatalog(app,series)
            for(filter in listOf(year,null)) {
                put(Cinemeta.page(true,year=filter),"""{"metas":[${samples.joinToString()}]}""")
                put(Cinemeta.page(false,year=filter),"""{"metas":[]}""")
            }
            put(Cinemeta.details(requireNotNull(Cinemeta.parse(JSONObject(series)))), """{"meta":${samples.first()}}""")
        }
        val state=home()
        runBlocking { assertEquals("Westward",model.cinema(state).net.titles(true).first().title) }
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity=controller.get()
            val root=Screens(activity,model) {}.home(state,Design(activity)) as ViewGroup
            activity.setContentView(root)
            fun find(label:String)=root.descendants.filterIsInstance<TextView>().firstOrNull { it.text==label && it.isShown }
            waitFor {
                if(find("Couldn’t load · Retry")!=null || find("Catalog offline · Library and Live TV are still available")!=null) fail("Catalog failed")
                find("Popular series")!=null
            }
            assertNull(find("Episodes"))
            assertNull(find("Sources"))
            assertNull(find("SERIES"))
            waitFor { root.descendants.filterIsInstance<android.widget.ImageView>().any {
                it.contentDescription=="Westward" && it.drawable != null && it.isShown
            } }
            waitFor { root.descendants.filterIsInstance<ShelfRail<*>>().any { rail ->
                rail.childCount >= 2 && rail.descendants.filterIsInstance<android.widget.ImageView>()
                    .count { it.drawable is android.graphics.drawable.BitmapDrawable } >= 2
            } }
            shadowOf(Looper.getMainLooper()).idleFor(280,java.util.concurrent.TimeUnit.MILLISECONDS)
            System.getenv("NUVORA_SCREENSHOTS")?.let { dir ->
                val bitmap=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
                val canvas=Canvas(bitmap)
                canvas.drawColor(Design(root.context).background)
                root.draw(canvas)
                File(dir).mkdirs()
                File(dir,"catalog-$layout.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
            }
            (find("Series") as Button).performClick()
            waitFor { root.descendants.any { it.contentDescription=="Filters" } && find("Westward")!=null }
            val grid=root.descendants.filterIsInstance<android.widget.GridView>().single()
            waitFor {
                grid.childCount > 0 && (0 until grid.childCount).all { i ->
                    val card = grid.getChildAt(i) as ViewGroup
                    (card.getChildAt(0) as android.widget.ImageView).drawable is android.graphics.drawable.BitmapDrawable
                }
            }
            captureActivity(root,"grid-$layout")
            if (layout != "phone") {
                val gridTop = grid.top
                assertTrue(grid.requestFocusFromTouch())
                grid.setSelection(1)
                waitFor {
                    root.descendants.filterIsInstance<TextView>().any {
                        it.text=="Afterglow" && it.isShown && it.textSize > 24f
                    }
                }
                assertEquals(gridTop,grid.top)
                for (label in listOf("Play","Sources","Episodes","View details","My list")) assertNull(find(label))
                grid.setSelection(0)
                waitFor { root.descendants.any { it.contentDescription=="Westward" && it is android.widget.ImageView && it.isShown } }
            }
            grid.performItemClick(grid.getChildAt(0),0,0L)
            waitFor { find("1   Home again")!=null }
            assertNull(find("Season 0"))
            assertTrue(find("Season 2")!!.parent.parent is android.widget.HorizontalScrollView)
            val episode=root.descendants.single { it.contentDescription=="Episode 1 · Home again" }
            shadowOf(Looper.getMainLooper()).idleFor(80,java.util.concurrent.TimeUnit.MILLISECONDS)
            val synopsis = requireNotNull(find("A little harbour on the Atlantic coast."))
            assertFalse(synopsis.isFocusable || synopsis.isClickable)
            assertNull(find("Episodes"))
            val season=requireNotNull(find("Season 2"))
            assertFalse(requireNotNull(find("Season 2 · Watched 0/1")).isFocusable)
            assertTrue(season.requestFocusFromTouch())
            assertSame(episode,season.focusSearch(View.FOCUS_DOWN))
            assertTrue(episode.requestFocus())
            assertSame(season,episode.focusSearch(View.FOCUS_UP))
            assertTrue(episode.parent.parent is android.widget.HorizontalScrollView)
            assertNull(find("Mark watched"))
            assertTrue(episode.isLongClickable)
            assertTrue(find("Season 2")!!.isLongClickable)
            waitFor { root.descendants.filterIsInstance<android.widget.ImageView>().any {
                it.contentDescription == "Westward" && it.isShown && it.drawable != null
            } }
            waitFor { (episode as ViewGroup).descendants.filterIsInstance<ArtworkView>().any {
                it.drawable is android.graphics.drawable.BitmapDrawable
            } }
            captureActivity(root,"episode-$layout")
            assertFalse(root.descendants.filterIsInstance<IconAction>().any { it.contentDescription=="Mark watched" })
            if(Design(activity).tv) assertEquals(6,grid.numColumns)
            assertTrue(episode.height>0)
            assertTrue(episode.hasFocus())
            assertNull(find("SERIES"))
            assertNull(find("Sources"))
            assertNull(find("Play S2E1"))
            assertTrue(episode.performLongClick())
            waitFor { menuItem("Play") != null && menuItem("Add to My list") != null }
            assertNotNull(menuItem("Choose source"))
            assertNull(menuItem("Hide from Continue watching"))
            if (layout != "tv") captureActivity(requireNotNull(menuWindow()),"episode-menu-$layout")
            ShadowAlertDialog.getLatestAlertDialog().dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            episode.performClick()
            val dialog=ShadowAlertDialog.getLatestAlertDialog()
            waitFor { (dialog.window!!.decorView as ViewGroup).descendants.filterIsInstance<TextView>()
                .any { it.text=="Unavailable in your sources" } }
            (dialog.window!!.decorView as ViewGroup).descendants.filterIsInstance<Button>()
                .single { it.text == activity.getString(R.string.source_open_settings) }.performClick()
            assertFalse(dialog.isShowing)
            assertEquals("Sources", (model.screen.value as Screen.Home).settingsPage)
            assertTrue(model.settingsBack())
            assertTrue(model.settingsBack())
            assertTrue(model.cinemaBack!!.invoke())
            assertEquals("Series",model.cinemaRoute.page)
        }
        model.exitLocal()
    }
}
