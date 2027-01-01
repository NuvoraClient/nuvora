package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.isEmpty
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import kotlinx.coroutines.*
import androidx.lifecycle.viewModelScope

internal data class CinemaRoute(val page:String="Home",val query:String="",val genre:String="",val year:Int?=null,
    val offset:Int=0,val shelf:String?=null,val sort:String="Popular",val film:Film?=null,val season:Int?=null,val episodeId:String?=null,val focus:String?=null,val feed:String?=null,val filters:Map<String,String> = emptyMap(),
    val savedList: DiscoveryPage? = null)

internal class CinemaPane(private val d:Design,private val model:LibraryModel,private val home:Screen.Home,
    private val pages:LinearLayout,private val dashboard:LinearLayout,private val catalog:LinearLayout,
    private val pinned:LinearLayout,private val scroll:ContentScroll,private val gridBox:FrameLayout,private val scenery:FrameLayout,
    private val titleDetails: (Title) -> Unit, private val startup: BrowseStartup?) {
    var focusRail:()->Boolean={ false }
    private var openSearch = false
    private var keepRail=d.tv && model.homeFocus in setOf("nav-${R.string.live_tv}","nav-${R.string.settings}")
    var onDestination:(String)->Unit={}
    private val lifetime=MainScope()
    // Open the profile index while the rest of the first screen is being
    // constructed. Network work still waits for an attached, active page.
    private val initialCinema = lifetime.async(start = if (startup == null) CoroutineStart.LAZY else CoroutineStart.UNDISPATCHED) {
        model.cinema(home)
    }
    private var jobs=BrowseJobs()
    // Retain at most one Home while its detail is open. The snapshot
    // belongs to this Screen.Home, never to a ViewModel or another profile.
    private data class Landing(val scope: BrowseJobs, val focus: View?, val y: Int,
        val backdrop: View?, val height: Int, val pinned: Boolean, val list: (() -> Unit)?)
    private var landingState: Landing? = null

    private fun forgetLanding() {
        landingState?.scope?.cancel()
        landingState = null
    }

    private fun saveLanding(): Boolean {
        if (dashboard.parent !== pages || !dashboard.isShown ||
            d.options.optString("performance") == "Low memory" || !CinemaNetwork.canRetainHome ||
            !jobs.hide()) return false
        val backdrop = scenery.getChildAt(0)
        landingState = Landing(jobs, dashboard.findFocus(), scroll.scrollY, backdrop,
            scenery.layoutParams.height, scenery.isActivated, refreshList)
        dashboard.isVisible = false
        pinned.isVisible = false
        backdrop?.isVisible = false
        return true
    }

    private fun restoreLanding(saved: Landing) {
        landingState = null
        jobs = saved.scope
        jobs.show()
        refreshList = saved.list
        while (pages.childCount > 1) pages.removeViewAt(1)
        while (scenery.childCount > (if (saved.backdrop == null) 0 else 1))
            scenery.removeViewAt(scenery.childCount - 1)
        saved.backdrop?.isVisible = true
        scenery.isActivated = saved.pinned
        scenery.layoutParams = scenery.layoutParams.apply { height = saved.height }
        scenery.translationY = if (saved.pinned) 0f else -saved.y.toFloat()
        pinned.isVisible = true
        dashboard.isVisible = true
        scroll.viewport.recheckMissing()
        dashboard.post {
            if (jobs === saved.scope && dashboard.isShown) {
                if (!dashboard.isInTouchMode) saved.focus?.requestFocus()
                scroll.scrollTo(0, saved.y)
            }
        }
    }
    private lateinit var cinema:Cinema
    private var refreshList:(()->Unit)?=null
    private var activity = ActivityRows()
    private val resume get() = activity.all
    private suspend fun refreshActivity() {
        activity = withContext(Dispatchers.IO) { cinema.index.activityRows(home.shelves.ongoing) }
    }
    private val movieBars=mutableMapOf<String,Float>()
    private val indexed = mutableMapOf<String,Card>()

    private suspend fun loadMovieBars(films:List<Film>, owner: BrowseJobs? = null) {
        val ids=films.filterNot { it.series }.map { it.id }
        if(ids.isEmpty())return
        val saved=withContext(Dispatchers.IO) {
            runCatching { cinema.index.movieProgress(ids) }.getOrDefault(emptyMap())
        }
        owner?.awaitVisible()
        ids.forEach { movieBars.remove(it) }
        movieBars.putAll(saved)
    }

    private fun movieFraction(film:Film):Float? {
        if(film.series)return null
        return resume.firstOrNull { it.play.film.id==film.id }?.fraction ?: movieBars[film.id]
    }

    private fun LinearLayout.bindProgress(title:String,fraction:Float?) {
        getChildAt(1).showFraction(fraction)
        d.showWatched(getChildAt(2) as TextView,fraction)
        contentDescription=title+fraction.watchLabel()
    }
    private val route get()=model.cinemaRoute
    private val year=java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
    private val hero get()=if(d.tv) pinned else catalog
    private val back:()->Boolean={
        when {
            route.film!=null -> {
                val saved = route.savedList
                if (saved != null) model.returnToSaved(home,saved)
                else show(route.copy(film=null,season=null,episodeId=null), returning = true)
                true
            }
            d.tv && focusRail() -> true
            route.page!="Home" -> { go("Home"); true }
            else -> false
        }
    }

    fun attach() {
        pages.doOnAttach {
            pages.doOnDetach {
                jobs.cancel()
                forgetLanding()
                lifetime.cancel()
                if(model.cinemaBack===back) model.cinemaBack=null
            }
            model.cinemaBack=back
            if (model.screen.value !is Screen.Home) return@doOnAttach
            if (startup?.active != true) with(d) { catalog.stack(skeleton(hero=true),0) }
            lifetime.launch {
                try {
                    cinema=initialCinema.await()
                    refreshActivity()
                    route.film?.let { loadMovieBars(listOf(it)) }
                    show(route)
                    model.recovery?.let { request ->
                        model.recovery = null
                        val party = model.partyPicker
                        model.partyPicker = null
                        if (model.screen.value === home && request.scope == recordingScope(home.origin,home.member))
                            watch(request.play.film,request.play.episode,preferred=party?.play?.provider,
                                manual=request.manual,started=request.started,party=party)
                        else party?.close()
                    }
                } catch (_:Exception) {
                    ensureActive()
                    model.partyPicker?.let {
                        it.close()
                        model.partyPicker = null
                        model.recovery = null
                    }
                    startup?.finish()
                    with(d) { catalog.removeAllViews(); catalog.stack(text("Catalog unavailable · Live TV is still available")) }
                }
            }
        }
    }

    fun joinParty() {
        if (!::cinema.isInitialized || model.screen.value !== home) return
        d.joinParty(pages, model, { cinema.details(it) }) { ticket ->
            watch(ticket.play.film, ticket.play.episode, manual = true, party = ticket)
        }
    }

    private fun party(play: CatalogPlay) {
        d.hostParty(pages, model, play) { ticket ->
            watch(play.film, play.episode, manual = true, party = ticket)
        }
    }

    fun openCatalog(ref:String) {
        lifetime.launch {
            val view=runCatching { model.cinema(home).sourcesFor("addon",model).firstOrNull { it.id==ref || it.parentRef==ref }?.addon }.getOrNull()
            ensureActive()
            if(view==null)Toast.makeText(d.context,"Addon catalog unavailable",Toast.LENGTH_SHORT).show()
            else model.openAddonShelf(view)
        }
    }
    fun go(page:String) {
        if(page=="Home") {
            model.homeOffset=0
            if(d.tv)scroll.enterHome(dashboard)
        }
        openSearch = page == "Search"
        keepRail=false
        if(!::cinema.isInitialized){ model.cinemaRoute=CinemaRoute(page); return }
        show(CinemaRoute(page))
    }

    private fun show(target:CinemaRoute, returning: Boolean = false) {
        if(target.film!=null || target.page!="Home")scroll.leaveEntry()
        val entering = target.film != null && route.film == null && route.page == "Home"
        if(::cinema.isInitialized && target!=route) keepRail=false
        if (target.film != null || target.page == "Search") startup?.finish()
        if(target.film==null || entering) {
            model.pendingEpisode=null
        }
        if(target.page!=route.page || target.film?.id!=route.film?.id)d.reveal(pages, back = route.film != null && target.film == null)
        model.cinemaRoute=target
        if(model.resumeHomeUpdates(home)) return
        onDestination(target.page)
        if(!::cinema.isInitialized) return
        val retain = entering && saveLanding()
        if (!retain) jobs.cancel()
        refreshList=null
        val saved = landingState
        if (returning && saved != null && target.page == "Home") {
            restoreLanding(saved)
            return
        }
        jobs=BrowseJobs()
        gridBox.removeAllViews()
        gridBox.isVisible=false
        scroll.layoutParams=LinearLayout.LayoutParams(MATCH,0,1f)
        (pages.findFocus() as? EditText)?.hideKeyboard()
        if (!retain) {
            forgetLanding()
            pages.removeAllViews()
            pinned.removeAllViews()
            pinned.isVisible = true
            dashboard.isVisible = true
            scenery.removeAllViews()
            catalog.removeAllViews()
            indexed.clear()
        }
        scroll.scrollTo(0,0)
        with(d) {
            if(target.film==null && target.page=="Home") {
                pages.stack(dashboard,0)
                landing()
            } else {
                val bar=row()
                val up=action("Back",R.drawable.ic_back) { back() }
                bar.addView(up)
                if (target.film == null) {
                    bar.flex(text(target.page,if (wide) 26 else 23,true).apply {
                        maxLines=1
                        ellipsize=TextUtils.TruncateAt.END
                    },gap=14)
                    if (!wide) {
                        if (target.page != "Search") bar.addView(action("Search",R.drawable.ic_search) { go("Search") }.apply {
                            background=control(Color.TRANSPARENT)
                        })
                        bar.addView(action("Settings",R.drawable.ic_settings) { model.settings("") }.apply {
                            background=control(Color.TRANSPARENT)
                        })
                    }
                }
                pages.stack(bar,0)
                if (!keepRail && tv && (target.page!="Search" || target.film!=null)) up.post { if(up.isAttachedToWindow) up.requestFocus() }
                when {
                    target.film!=null -> detail(target.film)
                    else -> browse(target,bar)
                }
            }
        }
    }

    private fun load(box:LinearLayout, owner: BrowseJobs? = null, action:suspend ()->Unit) =
        (owner?.previews ?: jobs).launch {
            try { action() }
            catch (e:CancellationException) { throw e }
            catch (_:Exception) {
                ensureActive()
                owner?.awaitVisible()
                with(d) { box.stack(button("Couldn’t load · Retry") { show(route) }) }
            }
        }

    private fun image(view: ArtworkView, url: String, size: Int, fallback: String = "", wide: Boolean = false) {
        (view.tag as? Job)?.cancel()
        view.tag = null
        fun display(bitmap: android.graphics.Bitmap) {
            view.bind(bitmap,if (wide && bitmap.width <= bitmap.height) ImageView.ScaleType.FIT_CENTER
                else ImageView.ScaleType.CENTER_CROP)
        }
        val address = url.ifBlank { fallback }
        val cached = cinema.net.cachedImage(address,size)
        if (address.isBlank() || cached != null) {
            if (cached != null) display(cached)
            startup?.card(view)
            return
        }
        val owner = jobs
        val request = owner.previews.launch {
            val result = runCatching { cinema.net.image(address,size) }.getOrNull()
                ?: fallback.takeIf { it.isNotBlank() && it != address }?.let {
                    ensureActive()
                    runCatching { cinema.net.image(it,size) }.getOrNull()
                } ?: (if (wide) {
                    delay(1200)
                    owner.awaitVisible()
                    runCatching { cinema.net.image(address,size) }.getOrNull()
                } else null) ?: return@launch
            ensureActive()
            owner.awaitVisible()
            owner.frames.next()
            display(result)
        }
        view.tag = request
        startup?.card(view,request)
    }

    private fun posterUrl(film: Film, shape: String = d.options.optString("aspect")): String =
        film.background.takeIf { shape == "Landscape" && it.isNotBlank() } ?:
            film.poster.ifBlank { if (film.id.imdb) "https://images.metahub.space/poster/small/${film.id}/img" else "" }

    private fun prefetch(owner: BrowseJobs, url: String, size: Int = 480): Job? {
        if (url.isBlank() || cinema.net.cachedImage(url,size) != null) return null
        return owner.previews.launch {
            owner.awaitVisible()
            runCatching { cinema.net.image(url,size,ArtPriority.NEARBY) }
        }
    }

    private fun poster(card:LinearLayout,film:Film,search:Boolean=false)=with(d) {
        val artwork=card.getChildAt(0) as ArtworkView
        if(card.tag==film) return@with
        card.tag=film
        card.bindProgress(film.title,movieFraction(film))
        (card.getChildAt(2) as TextView).text=film.title
        if(search) (card.getChildAt(3) as TextView).text=listOfNotNull(
            if(film.series) "Series" else "Movie",film.year).joinToString(" · ")
        artwork.scaleType=ImageView.ScaleType.CENTER
        artwork.setImageDrawable(icon(if(film.series) R.drawable.ic_episode else R.drawable.ic_movie,secondary,28))
        if (!film.id.startsWith("library:")) image(artwork,posterUrl(film),480)
        else startup?.card(artwork)
    }

    private fun card(width:Int,search:Boolean=false,shape:String=d.options.optString("aspect","Poster")) = with(d) {
        column().apply {
            foreground=control(Color.TRANSPARENT)
            setPadding(dp(9),dp(9),dp(9),dp(9))
            addView(ArtworkView(context).apply {
                artworkMotion()
                background=panel(radius=9)
                clipToOutline=true
            },MATCH,when(shape){"Landscape" -> width*9/16; "Square" -> width; else -> width*3/2})
            // Overlay the lower edge so recycled posters keep the same height.
            addView(watchMeter(null),LinearLayout.LayoutParams(MATCH,dp(4)).apply {
                if(shape!="Compact")topMargin=-dp(4)
            })
            stack(text("",13,true).apply { maxLines=1; ellipsize=TextUtils.TruncateAt.END },0)
            if(search) stack(text("",12).apply { maxLines=1; setPadding(0,0,0,0) },0)
        }
    }

    // A browsing header is passive. Keep its work separate from playback and
    // list membership, which are needed only after the viewer opens a title.
    private fun banner(box: LinearLayout, initial: Film, detail: Boolean, compact: Boolean = false,
                       resolved: Deferred<Result<Film>>? = null): (Film) -> Unit = with(d) {
        val words = TitleCaption(d,detail,compact)
        val art = TitleArtwork(d,words)
        val overlay = column().apply {
            val inset = if (wide) dp(9) else 0
            setPadding(inset, dp(if (wide) 8 else if (detail) 145 else 158), inset, dp(if (wide) 12 else 14))
            gravity = Gravity.BOTTOM
            minimumHeight = when {
                // Reserve the complete slot from the first frame. An enriched
                // synopsis or a clear logo must not push the grid away.
                compact -> maxOf(dp(if (tv) 143 else 158),words.compactHeight)
                detail && tv -> dp(195)
                detail && wide -> dp(225)
                else -> heroHeight
            }
            stack(words.view,0)
        }
        val stage = FrameLayout(context)
        scenery.isActivated = tv && !detail
        scenery.translationY = if (scenery.isActivated) 0f else -scroll.scrollY.toFloat()
        scenery.addView(art.view, MATCH, MATCH)
        stage.addView(overlay, FrameLayout.LayoutParams(
            if (wide) dp(478).coerceAtMost(context.resources.displayMetrics.widthPixels - dp(124)) else MATCH,
            WRAP, Gravity.BOTTOM))
        box.stack(stage, 0)
        stage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (art.view.parent === scenery) {
                val height = stage.height + pageInset + dp(if (compact) 106 else if (tv && !detail) 68 else 72)
                if (scenery.layoutParams.height != height) scenery.layoutParams = scenery.layoutParams.apply { this.height = height }
            }
        }
        val controls = if (detail && !initial.series) movieActions(overlay, initial) else null
        startup?.expectHeader()
        val preview = TitlePreview(d,jobs.previews,cinema,scroll) { frame ->
            art.bind(frame)
            startup?.headerReady()
        }
        fun select(film: Film) {
            controls?.invoke(film)
            val rail = if (detail) null else pages.rootView.findFocus()?.parent as? ShelfRail<*>
            preview.select(film,rail,startup?.remaining ?: 500L,resolved)
        }
        select(initial)
        ::select
    }

    private fun movieActions(overlay: LinearLayout, initial: Film): (Film) -> Unit = with(d) {
        var current = initial
        val primary = button("Play", true) { watch(current, null) }
        val sources = button("Sources") { watch(current, null, manual = true) }
        val more = action("More actions", R.drawable.ic_more) { titleMenu(primary, current) }
        val save = IconAction(d)
        save.setOnClickListener {
            val card = current.card()
            load(overlay) {
                val enabled = withContext(Dispatchers.IO) {
                    val store = cinema.index.discover
                    val value = WATCHLIST !in store.membership(card)
                    store.set(card, WATCHLIST, value)
                    value
                }
                model.syncNow()
                model.tvChannels.changed()
                forgetLanding()
                refreshList?.invoke()
                Toast.makeText(context, if (enabled) "Saved to My list on Home" else "Removed from My list",
                    Toast.LENGTH_SHORT).show()
                if (current.card() == card) save.saved(enabled)
            }
        }
        val meter = watchMeter(null)
        overlay.addView(meter, LinearLayout.LayoutParams(MATCH, dp(4)).apply { topMargin = dp(9) })
        val compact = !wide || context.resources.configuration.fontScale * fontScale > 1.15f
        overlay.stack(ActionRow(context).apply {
            if (compact) flex(primary) else addView(primary)
            if (!compact) addView(sources, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(8) })
            addView(save, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(8) })
            addView(more, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(8) })
        }, 12)
        if (compact) overlay.stack(sources, 6)
        fun update() {
            val point = resume.firstOrNull { it.play.film.id == current.id }
            primary.text = point?.action ?: "Play"
            val glyph = if (wide || primary.text.length < 10) icon(R.drawable.ic_play, primary.currentTextColor, 18) else null
            primary.setCompoundDrawablesRelative(glyph, null, null, null)
            primary.compoundDrawablePadding = dp(7)
            val fraction = point?.fraction ?: movieFraction(current)
            meter.showFraction(fraction)
            primary.contentDescription = primary.text.toString() + fraction.watchLabel()
            showWatched(primary, fraction)
        }
        primary.setOnLongClickListener { titleMenu(it, current) }
        save.saved(false)
        jobs.launch {
            val saved = runCatching { withContext(Dispatchers.IO) { cinema.index.discover.membership(initial.card()) } }.getOrNull()
            if (saved?.contains(WATCHLIST) == true) save.saved(true)
        }
        if (!keepRail && tv) primary.post {
            if (primary.isAttachedToWindow && primary.isEnabled &&
                (pages.findFocus() == null || pages.findFocus()?.contentDescription == "Back")) primary.requestFocus()
        }
        return@with { film: Film -> current = film; update() }
    }

    private fun View.browseFocus(enter: () -> Unit) {
        setOnFocusChangeListener { _, focused -> if (focused) enter() }
        setOnHoverListener { _, event ->
            if (event.actionMasked == android.view.MotionEvent.ACTION_HOVER_ENTER &&
                context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)?.isTouchExplorationEnabled != true)
                enter()
            false
        }
    }

    private fun initialFocus(tile: View) {
        if (!d.tv || keepRail || route.focus != null) return
        tile.post {
            if (!keepRail && tile.isShown && tile.isAttachedToWindow && route.page == "Home" && route.film == null &&
                route.focus == null && !pages.hasFocus() &&
                (model.homeFocus == null || model.homeFocus == "nav-${R.string.home}")) {
                tile.requestFocus()
            }
        }
    }

    private fun strip(box:LinearLayout,title:String,initial:CinemaNetwork.CatalogPage,select:((Film)->Unit)?,
                      step:Int,open:((Film)->Unit)?=null,more:suspend (Int)->CinemaNetwork.CatalogPage) = with(d) {
        if(initial.films.isEmpty()) return@with
        val owner = jobs
        val heading=text(title,18,true)
        box.stack(heading,14)
        val width=(dp(if(tv) 112 else if(wide) 123 else 106)*options.factor("posterSize")).toInt()
        val seen=mutableSetOf<String>()
        val rail=ShelfRail<Film>(heading,width+dp(18),dp(12),{ card(width) },{ tile,film,offset ->
            tile.tag=null
            val library = indexed[film.id]
            tile.setOnClickListener {
                when {
                    open != null -> open(film)
                    library != null -> model.openCard(library)
                    else -> show(route.copy(film=film,focus=film.id,offset=offset,shelf=title))
                }
            }
            if (library != null) tile.setOnLongClickListener {
                it.indexedTitleMenu(d,model,library,model::redrawHome) { model.openCard(library) }
            } else if (open == null) tile.setOnLongClickListener {
                titleMenu(it, film, from = route.copy(focus=film.id,offset=offset,shelf=title))
            }
            tile.browseFocus {
                model.cinemaRoute=route.copy(focus=film.id,offset=offset,shelf=title)
                select?.invoke(film)
            }
            tile.bindProgress(film.title,movieFraction(film))
            (tile.getChildAt(2) as TextView).text=film.title
        }) { tile,film ->
            tile.tag=null
            poster(tile,film)
            initialFocus(tile)
        }
        rail.prefetch = { prefetch(owner,posterUrl(it)) }
        box.stack(rail,0)
        fun append(page:CinemaNetwork.CatalogPage,offset:Int) {
            val films=page.films.filter { seen.add(it.id) }
            if(films.isEmpty())return
            val focus=if(!keepRail && tv && route.shelf==title)films.indexOfFirst { it.id==route.focus } else -1
            fun advance() {
                load(box,owner) {
                    val next=more(offset+step)
                    owner.awaitVisible()
                    loadMovieBars(next.films,owner)
                    append(next,offset+step)
                }
            }
            val restoring=route.shelf==title && route.focus !in seen && offset<route.offset
            rail.append(films,offset,focus,if(page.more && !restoring)::advance else null)
            if(page.more && restoring)advance()
        }
        append(initial,0)
    }

    private fun nextShelf(box:LinearLayout, select:(Film)->Unit)=with(d) {
        val slot=column()
        box.stack(slot,0)
        val page = jobs
        page.previews.launch {
            val plays=runCatching { cinema.nextUp() }.getOrDefault(emptyList())
            page.awaitVisible()
            if(plays.isNotEmpty()) activityShelf(slot,plays.map { ContinueItem(it,0) },emptyList(),true,select)
        }
    }

    private fun continueShelf(box:LinearLayout, select:(Film)->Unit)=with(d) {
        if (activity.visible.isEmpty() && activity.unmatched.isEmpty()) return@with
        activityShelf(box,activity.visible,activity.unmatched,false,select)
    }

    private fun activityShelf(box:LinearLayout, items:List<ContinueItem>, unmatched:List<Title>, next:Boolean,
                              select:(Film)->Unit)=with(d) {
        val row=row()
        val owner = jobs
        val width=dp(if(wide) 236 else 194)
        val heading=text(if(next)"Next up" else "Continue watching",18,true)
        box.stack(heading,8)
        box.stack(carousel(heading).apply {
            isHorizontalScrollBarEnabled=false
            addView(row,WRAP,WRAP)
        },0)
        fun add(point:ContinueItem?,legacy:Title?=null) {
            val art=ArtworkView(context).apply {
                setImageDrawable(icon(if(legacy?.kind=="episode" || point?.play?.episode!=null)
                    R.drawable.ic_episode else R.drawable.ic_movie,secondary,28))
                scaleType=ImageView.ScaleType.CENTER
            }
            val meter=watchMeter(legacy?.let { watchFraction(it.seconds,it.duration?.toLong() ?: 0) })
            val label=text(legacy?.title.orEmpty(),15,true)
            val sub=text(legacy?.let { android.text.format.DateUtils.formatElapsedTime(it.seconds.toLong()) }.orEmpty(),13)
            val badge=text("",12,true).apply {
                setTextColor(context.getColor(R.color.text))
                background=GradientDrawable().apply { setColor(0xe009090f.toInt()); cornerRadius=dp(6).toFloat() }
                setPadding(dp(7),dp(3),dp(7),dp(3))
                isVisible=false
            }
            val tile=column().apply {
                isFocusable=true
                foreground=control(Color.TRANSPARENT)
                setPadding(dp(8),dp(8),dp(8),dp(7))
                addView(FrameLayout(context).apply {
                    artworkMotion()
                    background=GradientDrawable().apply { setColor(surface); cornerRadius=dp(9).toFloat() }
                    clipToOutline=true
                    addView(art,MATCH,MATCH)
                    addView(badge,FrameLayout.LayoutParams(WRAP,WRAP,Gravity.START or Gravity.BOTTOM).apply {
                        marginStart=dp(8); bottomMargin=dp(10)
                    })
                    addView(meter,FrameLayout.LayoutParams(MATCH,dp(4),Gravity.BOTTOM))
                },MATCH,(width-dp(16))*9/16)
                for(caption in listOf(label,sub)) stack(caption.apply {
                    maxLines=1
                    ellipsize=TextUtils.TruncateAt.END
                    setPadding(dp(1),0,dp(1),0)
                },if(caption===label)6 else 1)
                if(legacy!=null) {
                    setOnClickListener { titleDetails(legacy) }
                    setOnLongClickListener { it.libraryTitleMenu(d,model,legacy) { titleDetails(legacy) } }
                }
            }
            row.addView(tile,LinearLayout.LayoutParams(width,WRAP).apply { marginEnd=dp(6) })
            fun bind(value:ContinueItem) {
                val (film,episode)=value.play
                val key=if(next) "next-"+episode?.id else "resume-"+film.id
                label.text=film.title
                badge.isVisible=episode!=null
                badge.text=episode?.let { "S${it.season} E${it.number}" }
                sub.text=if(next)episode?.title else value.remaining
                meter.showFraction(value.fraction)
                tile.contentDescription=value.play.label+if(next) " · Next up" else " · "+value.elapsed+value.fraction.watchLabel()
                tile.setOnLongClickListener {
                    titleMenu(it,film,episode,route.copy(focus=key))
                }
                tile.setOnClickListener {
                    show(route.copy(film=film, focus=key, season=episode?.season, episodeId=episode?.id))
                }
                tile.browseFocus { model.cinemaRoute = route.copy(focus = key); select(film) }
                initialFocus(tile)
                if(tv && !keepRail && route.focus==key) tile.post { tile.requestFocus() }
                if(tile.hasFocus()) select(film)
                val source = if (episode != null) value.play.stillUrl() else film.background
                tile.whenInViewport({ prefetch(owner,source,if (episode == null) 480 else 640) },art::releaseArtwork,
                    { art.drawable==null && (art.tag as? Job)?.isActive!=true }) {
                    val landscape = source.ifBlank { cinema.net.preview(film)?.background.orEmpty() }
                    if (episode != null) {
                        val request = owner.previews.launch {
                            val still = cinema.episodeArtwork(value.play,640,ArtPriority.VISIBLE) ?: run {
                                delay(1200)
                                owner.awaitVisible()
                                cinema.episodeArtwork(value.play,640,ArtPriority.VISIBLE)
                            } ?: return@launch
                            owner.awaitVisible()
                            owner.frames.next()
                            art.bind(still.bitmap,ImageView.ScaleType.CENTER_CROP)
                        }
                        art.tag = request
                        startup?.card(art,request)
                    } else if (landscape.isNotBlank()) {
                        val alternate = film.background.takeUnless { it.isBlank() || it == landscape } ?: film.poster
                        image(art,landscape,480,alternate,wide=true)
                    } else {
                        // Resolve old checkpoints before choosing one stable fallback.
                        val request = owner.previews.launch {
                            val detail = runCatching { cinema.details(film) }.getOrDefault(film)
                            owner.awaitVisible()
                            art.tag = null
                            image(art,detail.background,480,
                                detail.poster.ifBlank { film.poster },wide=true)
                        }
                        art.tag = request
                        startup?.card(art,request)
                    }
                }
            }
            if(point!=null) bind(point)
            else if(legacy!=null) tile.whenVisible {
                jobs.launch {
                    val value=runCatching { cinema.recover(legacy) }.getOrNull() ?: return@launch
                    ensureActive()
                    if(value.seconds<=0 || resume.any { it.play.film.id==value.play.film.id }) {
                        row.removeView(tile)
                        return@launch
                    }
                    if (withContext(Dispatchers.IO) { cinema.index.dismissed(ResumeKey.of(value)) }) {
                        row.removeView(tile)
                        return@launch
                    }
                    activity=activity.copy(all=resume+value,visible=activity.visible+value)
                    bind(value)
                }
            }
        }
        items.forEach { add(it) }
        unmatched.forEach { add(null,it) }
    }

    private fun episodes(anchor: View, series: ProviderShow) {
        if (model.screen.value !== home) return
        anchor.titleLookup(model,{ withContext(Dispatchers.IO) { cinema.open(series) } }) {
            model.openEpisodes(home,series)
        }
    }

    private fun providerActions(anchor: View, tile: ShelfTile): Boolean {
        if (tile.choices.isNotEmpty()) {
            AlertDialog.Builder(d.context).setTitle("Choose source")
                .setItems(tile.choices.map { it.detail }.toTypedArray()) { _, i ->
                    if (model.screen.value === home) providerActions(anchor,tile.choices[i])
                }.setNegativeButton(android.R.string.cancel,null).show().ownedBy(anchor)
            return true
        }
        tile.server?.let { return it.show(anchor,d,model) }
        val series = tile.show ?: return false
        // A raw provider show is a folder until its episodes have been
        // requested. Holding or hovering must never import a whole series.
        val menu = TitleMenu(d,model,anchor,series.title,series.category)
        menu.option("View details",R.drawable.ic_discover) {
            AlertDialog.Builder(d.context).setTitle(series.title)
                .setMessage(series.category.ifBlank { null })
                .setPositiveButton("Choose episode") { _,_ ->
                    episodes(anchor,series)
                }.setNegativeButton(android.R.string.cancel,null).show().ownedBy(anchor)
        }
        menu.option("Choose episode",R.drawable.ic_episode) { episodes(anchor,series) }
        return menu.show()
    }

    // Both Home layouts keep their header in a stable slot. On touch
    // screens this avoids detaching the rows when the first page arrives.
    private inner class HomePreview {
        val enabled = d.options.optBoolean("hero",true)
        private val slot = with(d) {
            val column = column()
            if (enabled) {
                if (hero === catalog) catalog.addView(column,0) else hero.stack(column,0)
            }
            column
        }
        private var update: ((Film) -> Unit)? = null
        val empty get() = update == null

        fun show(film: Film) {
            if (!enabled) return
            val select = update
            if (select == null) update = banner(slot,film,false) else select(film)
        }
    }

    private fun customLanding(box: LinearLayout, preview: HomePreview) = with(d) {
        val owner = jobs
        val rows=(options.optJSONArray("shelves") ?: model.defaultRows()).objectsList().filterNot { it.optBoolean("hidden") }
        val featured=options.optString("heroRow").takeIf { id->rows.any { it.optString("id")==id } }
        if(options.optBoolean("continueRow",true)) {
            continueShelf(box,preview::show)
            if(featured==null) activity.visible.firstOrNull()?.play?.film?.let(preview::show)
        }
        if(options.optJSONArray("shelves")?.objectsList().orEmpty().none { it.optString("source")=="next" }) nextShelf(box,preview::show)
        val addonBox=column()
        if(rows.isEmpty() && box.isEmpty())box.stack(text("Add rows in Settings → Home screen"))
        val listReloads=mutableListOf<()->Unit>()
        refreshList={ listReloads.forEach { it() } }
        for(row in rows) {
            val id=row.getString("id")
            val title=row.getString("title")
            val slot=column()
            box.stack(slot,0)
            var running:Job?=null
            fun start() {
                running?.cancel()
                slot.removeAllViews()
                val feed=ShelfFeed(row,cinema,model,home)
                val heading=text(title,18,true)
                val shape=row.optString("style","Auto").takeUnless { it=="Auto" } ?: options.optString("aspect","Poster")
                val width=if(row.has("count")) ((box.width.takeIf { it>0 } ?: context.resources.displayMetrics.widthPixels)/row.optInt("count",5).coerceIn(1,12)-dp(30)).coerceAtLeast(dp(76))
                    else (dp(if(shape=="Landscape" || shape=="Compact")195 else 112)*row.factor("size")*options.factor("posterSize")).toInt()
                val viewport=ShelfRail<ShelfTile>(heading,width+dp(18),dp(12),{ card(width,true,shape) },{ tile,item,page ->
                    val film=item.film
                    val station=item.station
                    val art=tile.getChildAt(0) as ArtworkView
                    if(shape=="Compact")art.visibility=View.GONE
                    (tile.getChildAt(2) as TextView).text=item.title
                    val badge=if(options.optBoolean("quality",true))Regex("(?i)\\b(4K|2160p|1080p|720p|UHD)\\b").find(item.title)?.value else null
                    (tile.getChildAt(3) as TextView).text=listOfNotNull(
                        "✓".takeIf { station?.watched==true && options.optBoolean("watched",true) },
                        badge,film?.rating?.takeIf { it.isNotBlank() && options.optBoolean("ratings",true) }?.let { "★ $it" },
                        film?.year?.toString(),item.detail.takeIf(String::isNotBlank)).joinToString(" · ")
                    tile.bindProgress(item.title,film?.let(::movieFraction) ?: station?.movieFraction)
                    val target=route.copy(focus=item.id,shelf=id,offset=page)
                    if (film != null) tile.setOnLongClickListener { titleMenu(it,film,item.episode,target) }
                    else if (item.indexed != null) tile.setOnLongClickListener {
                        it.indexedTitleMenu(d,model,item.indexed,model::redrawHome) { tile.performClick() }
                    }
                    else if (item.server != null || item.show != null)
                        tile.setOnLongClickListener { providerActions(it,item) }
                    else if (station != null && station.id > 0 && station.canResume)
                        tile.setOnLongClickListener { it.libraryTitleMenu(d,model,station) { titleDetails(station) } }
                    tile.setOnClickListener {
                        when {
                            item.choices.isNotEmpty() -> AlertDialog.Builder(context).setTitle(item.title)
                                .setItems(item.choices.map { it.detail }.toTypedArray()) { _,i ->
                                    if(model.screen.value===home)item.choices[i].click?.invoke()
                                }.setNegativeButton("Cancel",null).show().ownedBy(tile)
                            station != null && station.id > 0 && station.kind != "live" -> titleDetails(station)
                            item.show != null -> episodes(tile,item.show)
                            item.click!=null -> item.click.invoke()
                            film!=null -> show(target.copy(film=film,season=item.episode?.season,episodeId=item.episode?.id))
                        }
                    }
                    tile.browseFocus {
                        model.cinemaRoute=target
                        if(film!=null)preview.show(film)
                    }
                }) { tile,item ->
                    startup?.card(tile)
                    initialFocus(tile)
                    if(shape!="Compact") {
                        val art=tile.getChildAt(0) as ArtworkView
                        val film=item.film
                        val station=item.station
                        art.setImageDrawable(icon(if(station?.kind=="live") R.drawable.ic_live else R.drawable.ic_movie,secondary,28))
                        val link=item.art?.takeIf(String::isNotBlank) ?: film?.let { posterUrl(it,shape) }
                        if(link!=null && Cinemeta.art(link).isNotBlank())image(art,link,480)
                        else if(station!=null && station.id>0) art.tag=owner.previews.launch {
                            val bitmap=runCatching {
                                station.logo ?: model.artwork(home,listOf(station),null)[station.id]?.let { downloadArtwork(it,320) }
                            }.getOrNull()
                            if (bitmap != null) {
                                owner.awaitVisible()
                                owner.frames.next()
                                art.setImageBitmap(bitmap)
                            }
                        }.also { startup?.card(art,it) }
                    }
                }
                if (shape != "Compact") viewport.prefetch = { item ->
                    val link = item.art?.takeIf(String::isNotBlank) ?: item.film?.let { posterUrl(it,shape) }
                    link?.let { prefetch(owner,it) }
                }
                val waiting=skeleton()
                slot.stack(waiting)
                fun loadPage(page:Int) {
                    running=owner.previews.launch {
                        val batch=try { feed.next() } catch(e:CancellationException){throw e}
                            catch(_:Exception) {
                                owner.awaitVisible()
                                slot.removeView(waiting)
                                slot.stack(button("$title · Source unavailable · Retry") { start() })
                                return@launch
                            }
                        owner.awaitVisible()
                        loadMovieBars(batch.tiles.mapNotNull { it.film },owner)
                        if(page==0) {
                            slot.removeView(waiting)
                            if(batch.tiles.isEmpty() && !batch.more) {
                                if(rows.size==1)slot.stack(text("No matching titles in $title"))
                                return@launch
                            }
                            slot.stack(heading,14)
                            slot.stack(viewport,0)
                        }
                        if(batch.tiles.isEmpty() && batch.more) {
                            if(page<5)loadPage(page+1)
                            else slot.stack(text("No matching titles in $title"))
                            return@launch
                        }
                        if (preview.empty && (featured == null || id == featured))
                            batch.tiles.firstNotNullOfOrNull { it.film }?.let(preview::show)
                        val focus=if(!keepRail && tv && route.shelf==id)batch.tiles.indexOfFirst { it.id==route.focus } else -1
                        val restoring=route.shelf==id && page<route.offset
                        val next:(()->Unit)?=if(batch.more && !restoring)({ loadPage(page+1) }) else null
                        viewport.append(batch.tiles,page,focus,next)
                        if(batch.more && restoring)loadPage(page+1)
                    }
                }
                loadPage(0)
            }
            if(row.optString("source")=="list")listReloads.add(::start)
            slot.stack(skeleton(),0)
            if(row===rows.firstOrNull() || id==featured || route.shelf==id)start() else {
                var started = false
                fun once() { if (!started) { started = true; start() } }
                slot.whenInViewport({ once(); null },load=::once)
            }
        }
        box.stack(addonBox,0)
        addonRows(addonBox,preview::show)
    }

    private fun addonRows(box:LinearLayout,select:(Film)->Unit) = with(d) {
        val used=options.optJSONArray("shelves")?.objectsList().orEmpty().filter { it.optString("source")=="addon" }
        val owner = jobs
        owner.previews.launch {
            val feeds=runCatching { cinema.catalogs() }.getOrDefault(emptyList())
            owner.awaitVisible()
            if(used.any { it.references().isEmpty() })return@launch
            val refs=used.flatMap { it.references() }
            val assigned=if(refs.isEmpty())emptyList() else cinema.sourcesFor("addon",model)
            owner.awaitVisible()
            for(feed in feeds) {
                val c=feed.catalog
                if("home" in feed.source.hidden || !c.defaultRow)continue
                if(assigned.any { it.id in refs && it.addon?.source?.identity==feed.source.identity && it.addon.catalog?.key==c.key })continue
                val slot=column()
                box.stack(slot,0)
                owner.previews.launch {
                    var skip=0
                    val entries=mutableMapOf<String,Pair<AddonBrowser,AddonItem>>()
                    suspend fun fetch():CinemaNetwork.CatalogPage {
                        val page=feed.load(skip,emptyMap())
                        val tiles=cinema.catalogTiles(feed,page,skip,emptyMap(),entries)
                        skip+=page.count
                        return CinemaNetwork.CatalogPage(tiles,c.pages && page.count>0)
                    }
                    val page=runCatching { fetch() }.getOrElse { ensureActive();return@launch }
                    owner.awaitVisible()
                    loadMovieBars(page.films,owner)
                    val open:((Film)->Unit)?=if(c.standard)null else { film ->
                        entries[film.id]?.let { model.openAddonShelf(it.first,it.second) }
                    }
                    strip(slot,feed.label,page,select.takeIf { c.standard },1,open) { fetch() }
                }
            }
        }
    }

    private fun landing() = with(d) {
        val box=column()
        catalog.stack(box,0)
        val preview = HomePreview()
        if(options.has("shelves") || options.has("heroRow")) {
            customLanding(box,preview)
            return@with
        }
        val slots=List(5) { column() }
        val fields=homeRows.keys.toList()
        val order = model.order("rows")
        order.forEach { box.stack(slots[fields.indexOf(it)],0) }
        val owner = jobs
        // An existing checkpoint can fill the header before a public page
        // arrives. Keep the rows attached when that first response is late.
        val resumeTitle = activity.visible.firstOrNull()?.play?.film?.takeIf { options.optBoolean("continueRow",true) }
        val loading = if (startup?.active == true) loadingCircle().apply { minimumHeight=dp(80) }
            else skeleton(hero = resumeTitle == null && preview.enabled)
        box.stack(loading,0)
        resumeTitle?.let(preview::show)
        var firstRow = resumeTitle == null
        suspend fun shelf(slot:Int,title:String,page:CinemaNetwork.CatalogPage,step:Int,
                  more:suspend (Int)->CinemaNetwork.CatalogPage) {
            if(page.films.isEmpty()) return
            owner.awaitVisible()
            if (firstRow) {
                firstRow = false
                if (preview.empty) preview.show(page.films.first())
                if (startup?.active == true) {
                    // Overlap the first images with the progress query and
                    // RecyclerView layout. Actual visible bindings take priority.
                    val cardWidth = dp(if(tv) 112 else if(wide) 123 else 106)*options.factor("posterSize") + dp(30)
                    val count = (scroll.width / cardWidth).toInt().coerceIn(1,7)
                    for (film in page.films.take(count)) prefetch(owner,posterUrl(film))
                }
            }
            loadMovieBars(page.films,owner)
            box.removeView(loading)
            strip(slots[slot],title,page,preview::show,step,more=more)
        }
        val progress=column()
        box.addView(progress,0)
        if(options.optBoolean("continueRow",true))continueShelf(progress,preview::show)
        nextShelf(progress,preview::show)
        addonRows(box,preview::show)
        var remaining=4
        var hasCatalog = false
        val first = order.firstOrNull { it != "list" }?.let(fields::indexOf)
        for(i in 0..3) load(slots[i+1],owner) {
            // Give the configured top row a short head start. A slow source
            // cannot hold up the next ready row.
            if (startup?.active == true && i+1 != first) delay(64)
            suspend fun feed(offset:Int)=cinema.net.page(i%2==1,year=year.takeIf { i>=2 },offset=offset)
            val page=runCatching { feed(0) }.getOrNull()
            owner.awaitVisible()
            if (page != null && page.films.isNotEmpty()) {
                hasCatalog = true
                shelf(i+1,listOf("Popular movies","Popular series","New movies","New series")[i],page,50,::feed)
            }
            if(--remaining==0 && !hasCatalog) {
                box.removeView(loading)
                if (preview.empty && activity.visible.isEmpty()) startup?.finish()
                box.stack(button("Catalog unavailable · Retry") { go("Home") })
            }
        }
        var listing:Job?=null
        fun reload() {
            listing?.cancel()
            listing=load(slots[0],owner) {
                suspend fun saved(offset:Int):CinemaNetwork.CatalogPage {
                    val cards=withContext(Dispatchers.IO) { cinema.index.discover.picks(WATCHLIST,offset) }
                    val list=cards.take(12).mapShelf { card ->
                        val seed=card.catalogFilm()
                        if (seed == null) Film("library:"+card.id,card.title,card.kind!=VideoKind.MOVIE,card.year)
                        else runCatching { cinema.details(seed) }.getOrDefault(seed)
                    }
                    owner.awaitVisible()
                    list.forEachIndexed { index,film -> if (film.id.startsWith("library:")) indexed[film.id]=cards[index] }
                    return CinemaNetwork.CatalogPage(list,cards.size>12)
                }
                val page=saved(0)
                slots[0].removeAllViews()
                shelf(0,"My list",page,12,::saved)
            }
        }
        refreshList=::reload
        reload()
    }

    private fun choices(title:String,options:List<String>,pick:(String)->Unit) {
        val dialog=AlertDialog.Builder(d.context).setTitle(title).setItems(options.toTypedArray()) { _,i -> pick(options[i]) }.show()
        dialog.dismissOnDetach(pages)
    }

    private fun addonFilters(feed:CatalogFeed,done:(Map<String,String>)->Unit) {
        val fields=feed.catalog.extra.filter { it.name!="skip" }
        val values=mutableMapOf<String,String>()
        fun choose(i:Int) {
            val field=fields.getOrNull(i) ?: return done(values)
            val name=field.name+if(field.required)" *" else ""
            val dialog=AlertDialog.Builder(d.context).setTitle(name).setNegativeButton(android.R.string.cancel,null)
            val text = if (field.options.isEmpty()) KeyboardInput(d.context) else null
            if(text != null) {
                dialog.setView(text).setPositiveButton("Next"){_,_->
                    val v=text.text.toString().trim()
                    if(v.isNotEmpty())values[field.name]=v
                    if(v.isNotEmpty()||!field.required)choose(i+1)
                }
            }else{
                val picks=linkedSetOf<String>()
                dialog.setMultiChoiceItems(field.options.toTypedArray(),null as BooleanArray?) { window,index,on->
                    if(!on)picks.remove(field.options[index])else {
                        if(picks.size>=field.limit) {
                            val old=picks.first()
                            picks.remove(old)
                            (window as AlertDialog).listView.setItemChecked(field.options.indexOf(old),false)
                        }
                        picks.add(field.options[index])
                    }
                }.setPositiveButton("Next"){_,_->
                    if(picks.isNotEmpty())values[field.name]=picks.joinToString(",")
                    if(picks.isNotEmpty()||!field.required)choose(i+1)
                }
            }
            val prompt = dialog.show()
            if (text != null) prompt.editFields(text)
        }
        choose(0)
    }

    private fun LinearLayout.inlineTools(tools: View, width: Int) = with(d) {
        // Leave the right of the backdrop clear. Keep the toolbar independent
        // of the preview so focus changes never move the controls.
        val heading = this@inlineTools.getChildAt(1) as TextView
        heading.maxWidth = dp(154)
        heading.layoutParams = (heading.layoutParams as LinearLayout.LayoutParams).apply {
            this.width = WRAP
            weight = 0f
        }
        addView(tools,LinearLayout.LayoutParams(minOf(dp(width),context.resources.displayMetrics.widthPixels/2),WRAP)
            .apply { marginStart=dp(24) })
    }

    private fun filterMenu(target: CinemaRoute) {
        val builtIn = target.feed == null
        val options = buildList {
            add(if (builtIn) "Catalog · Popular" else "Catalog · Addon")
            if (builtIn) {
                add("Genre · " + target.genre.ifBlank { "Any" })
                add("Year · " + (target.year ?: "Any"))
            }
            add("Sort · " + target.sort)
            if (target.activeFilters > 0) add("Reset filters")
        }
        choices("Filters",options) { option ->
            val first = target.copy(offset=0,focus=null)
            when (option.substringBefore(" · ")) {
                "Catalog" -> jobs.launch {
                    val type = if (target.page=="Movies") "movie" else "series"
                    val feeds = cinema.catalogs().filter { it.catalog.type==type }
                    val labels = feeds.map { it.label }
                    choices("Catalog",listOf("Popular")+labels) { name ->
                        val feed = feeds.getOrNull(labels.indexOf(name))
                        if (feed == null) show(CinemaRoute(target.page))
                        else addonFilters(feed) { show(CinemaRoute(target.page,feed=feed.key,filters=it)) }
                    }
                }
                // Cinemeta exposes separate genre and year catalogs.
                "Genre" -> choices("Genre",listOf("Any","Action","Adventure","Animation","Comedy","Crime","Documentary",
                    "Drama","Family","Fantasy","History","Horror","Mystery","Romance","Sci-Fi","Thriller","War","Western")) {
                    show(first.copy(genre=if (it=="Any") "" else it,year=null))
                }
                "Year" -> choices("Year",listOf("Any")+(year downTo 1900).map(Int::toString)) {
                    show(first.copy(year=it.toIntOrNull(),genre=""))
                }
                "Sort" -> choices("Sort results",listOf("Popular","Rating","Newest","A–Z")) { show(first.copy(sort=it)) }
                "Reset filters" -> show(CinemaRoute(target.page))
            }
        }
    }

    private val CinemaRoute.activeFilters get() =
        listOf(feed != null,genre.isNotEmpty(),year != null,sort != "Popular").count { it }

    private fun filterButton(target: CinemaRoute, inline: Boolean): View = with(d) {
        val count = target.activeFilters
        val label = if (count == 0) "Filters" else "Filters · $count"
        val tint = if (count == 0) textColor else focusInk
        val open = { filterMenu(target) }
        val filter = if (inline) button(label,click=open).apply {
            textSize = 14f * fontScale
            setTextColor(tint)
            setCompoundDrawablesRelative(icon(R.drawable.ic_filters,tint,18),null,null,null)
            compoundDrawablePadding = dp(8)
        } else action(label,R.drawable.ic_filters,open)
        filter.contentDescription = label
        filter.background = control(if (count==0) surface else androidx.core.graphics.ColorUtils.blendARGB(surface,accent,.22f))
        filter
    }

    private fun browse(target:CinemaRoute, bar:LinearLayout) = with(d) {
        val config = context.resources.configuration
        val contentWidth = context.resources.displayMetrics.widthPixels - sidebarWidth - 3 * pageInset
        val inline = wide && config.screenWidthDp >= 800 && config.fontScale * fontScale <= 1.25f &&
            contentWidth >= dp(622)
        val search=target.page=="Search"
        var enterResults: View? = null
        fun connect(control: View, beforeDown: () -> Unit = {}) {
            if (!wide) return
            control.setOnKeyListener { _,code,event ->
                if (code != KeyEvent.KEYCODE_DPAD_DOWN) return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    beforeDown()
                    val grid = gridBox.getChildAt(0) as? PosterGrid
                    val target = grid ?: pages.findViewWithTag<View>("catalog-retry")
                    enterResults = if (target == null) control else null
                    target?.requestFocus()
                }
                true
            }
        }
        fun displayResults(current: CinemaRoute, control: View) {
            results(current,control) {
                val pending = enterResults
                enterResults = null
                pending?.hasFocus() == true
            }
        }
        if(search) {
            val field=input(R.string.search_movies_series,limit=120).apply {
                setCompoundDrawablesRelative(icon(R.drawable.ic_search,secondary,19),null,null,null)
                compoundDrawablePadding=dp(10)
                setText(target.query)
                setSelection(text.length)
                imeOptions=EditorInfo.IME_ACTION_SEARCH
            }
            val clear = action("Clear search",R.drawable.ic_close) {
                field.text?.clear()
                field.requestFocus()
            }
            clear.isVisible = !field.text.isNullOrEmpty()
            field.doAfterTextChanged {
                enterResults = null
                clear.isVisible = !it.isNullOrEmpty()
            }
            val searchBar = row().apply {
                flex(field)
                addView(clear,LinearLayout.LayoutParams(WRAP,WRAP).apply { marginStart=dp(6) })
            }
            if (inline) bar.inlineTools(searchBar,400)
            else pages.stack(searchBar)
            val controls = pages.childCount
            fun submit(query:String) {
                if(query==route.query) return
                jobs.cancel()
                jobs=BrowseJobs()
                gridBox.removeAllViews()
                gridBox.isVisible=false
                scroll.layoutParams=LinearLayout.LayoutParams(MATCH,0,1f)
                scenery.removeAllViews()
                while(pages.childCount>controls) pages.removeViewAt(controls)
                model.cinemaRoute=CinemaRoute("Search",query)
                if(query.isNotBlank()) displayResults(route,field)
            }
            for (control in listOf(field,clear)) connect(control) {
                field.hideKeyboard()
                submit(field.text.toString().trim())
            }
            field.searchOnPause(::submit)
            field.editorAction(EditorInfo.IME_ACTION_SEARCH) {
                field.hideKeyboard()
                submit(field.text.toString().trim())
            }
            if (openSearch) field.beginEditing()
            else if (!keepRail && target.focus == null) field.post { field.requestFocus() }
            openSearch = false
            if (target.query.isNotBlank()) displayResults(target,field)
        } else {
            val filter = filterButton(target,inline)
            if (inline) bar.inlineTools(filter,if (target.activeFilters == 0) 104 else 128)
            else bar.addView(filter,2)
            connect(filter)
            displayResults(target,filter)
        }
    }

    // Keep only the most recent grid per destination. No views, bitmaps or profile data
    // survive the enclosing Home screen. Back can bind a grid before the next frame.
    private data class GridPage(val key:CinemaRoute,val films:MutableList<Film>,val offsets:MutableList<Int>,
        val offset:Int,val cursors:Map<String,Int>,val entries:MutableMap<String,Pair<AddonBrowser,AddonItem>>,var selected:Int=0,var top:Int=0)
    private val grids=mutableMapOf<String,GridPage>()

    private fun results(target:CinemaRoute, toolbar: View, awaitingDown: () -> Boolean) = with(d) {
        val search=target.page=="Search"
        val results=column()
        pages.stack(results,0)
        val config = context.resources.configuration
        val preview = if (wide && config.screenWidthDp >= 800 && config.screenHeightDp >= 470 &&
            config.fontScale * fontScale <= 1.25f && options.optBoolean("hero",true)) column() else null
        var changePreview: ((Film) -> Unit)? = null
        fun highlight(item: Film) { changePreview?.invoke(item) }
        val seen=mutableSetOf<String>()
        val key=target.copy(offset=0,focus=null)
        val saved=grids[target.page]?.takeIf { it.key==key }
        val entries=saved?.entries ?: mutableMapOf<String,Pair<AddonBrowser,AddonItem>>()
        var committedCursors=saved?.cursors
        val films=saved?.films ?: mutableListOf<Film>()
        val offsets=saved?.offsets ?: mutableListOf<Int>()
        var offset=saved?.offset ?: 0
        if(saved!=null) films.mapTo(seen) { it.id }
        val width=(dp(if(tv) 112 else if(wide) 122 else 96)*options.factor("posterSize")/options.factor("density")).toInt()
        val six=tv || (wide && context.resources.configuration.screenWidthDp>=800)
        val grid=PosterGrid(d).apply {
            columnWidth=width+dp(18)
            numColumns=when {
                six -> 6
                search -> GridView.AUTO_FIT
                !wide && context.resources.configuration.screenWidthDp<600 ->
                    if(context.resources.configuration.screenWidthDp>=375 && fontScale * context.resources.configuration.fontScale <= 1.15f && options.optString("posterSize")!="Large") 3 else 2
                else -> GridView.AUTO_FIT
            }
            horizontalSpacing=dp(12)
            verticalSpacing=dp(12)
            stretchMode=GridView.STRETCH_COLUMN_WIDTH
            isVerticalScrollBarEnabled=false
            if (wide) setOnKeyListener { _,code,event ->
                code == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN &&
                    selectedItemPosition in 0 until numColumns.coerceAtLeast(1) && toolbar.requestFocus()
            }
            selector=control(Color.TRANSPARENT)
            setDrawSelectorOnTop(true)
            setRecyclerListener { view ->
                val art=(view as LinearLayout).getChildAt(0) as ImageView
                (art.tag as? Job)?.cancel()
                art.tag=null
                art.setImageDrawable(null)
                view.tag=null
            }
            adapter=object:BaseAdapter() {
                override fun getCount()=films.size
                override fun getItem(position:Int)=films[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int,recycled:View?,parent:ViewGroup):View {
                    val artWidth=if(columnWidth>dp(18)) (this@apply.columnWidth-dp(18)).coerceAtLeast(dp(48)) else width
                    val tile=recycled as? LinearLayout ?: card(artWidth,search).apply { foreground=null }
                    if(columnWidth>dp(18)) tile.getChildAt(0).layoutParams.height=when(options.optString("aspect")){
                        "Landscape" -> artWidth*9/16
                        "Square" -> artWidth
                        else -> artWidth*3/2
                    }
                    val film = films[position]
                    poster(tile,film,search)
                    if (preview != null) tile.setOnHoverListener { _,event ->
                        if (event.actionMasked == android.view.MotionEvent.ACTION_HOVER_ENTER) highlight(film)
                        false
                    }
                    return tile
                }
            }
            if (preview != null) onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>) = Unit
                override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                    films.getOrNull(position)?.let(::highlight)
                }
            }
            setOnItemLongClickListener { _,tile,index,_ ->
                val film=films[index]
                if (film.id in entries) return@setOnItemLongClickListener false
                grids[target.page]?.takeIf { it.key == key }?.apply {
                    selected=index
                    top=getChildAt(index-firstVisiblePosition)?.top ?: 0
                }
                titleMenu(tile,film,from=target.copy(focus=film.id,offset=offsets[index]))
            }
            setOnItemClickListener { _,_,index,_ ->
                val film=films[index]
                grids[target.page]?.takeIf { it.key == key }?.apply {
                    selected=index
                    top=getChildAt(index-firstVisiblePosition)?.top ?: 0
                }
                val entry=entries[film.id]
                if(entry!=null)model.openAddonShelf(entry.first,entry.second)
                else show(target.copy(film=film,focus=film.id,offset=offsets[index]))
            }
        }
        fun display() {
            if (grid.parent != null) {
                (grid.adapter as BaseAdapter).notifyDataSetChanged()
                return
            }
            val index=saved?.selected ?: films.indexOfFirst { it.id==target.focus }
            if (preview != null) {
                results.stack(preview,0)
                changePreview = banner(preview,films.getOrElse(index) { films.first() },false,compact=true)
                val artwork = scenery.getChildAt(0)
                // Keep enough room for results when a software keyboard reduces the window.
                grid.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ ->
                    val available = grid.height + if (preview.isVisible) preview.height else 0
                    val visible = available >= dp(305)
                    preview.isVisible = visible
                    artwork?.isVisible = visible
                }
            }
            scroll.layoutParams=LinearLayout.LayoutParams(MATCH,WRAP)
            gridBox.isVisible=true
            gridBox.addView(grid,MATCH,MATCH)
            grid.post { if (grid.isAttachedToWindow && awaitingDown()) grid.requestFocus() }
            (grid.adapter as BaseAdapter).notifyDataSetChanged()
            if (index < 0 && tv && !keepRail && !search) grid.post {
                if (grid.isAttachedToWindow && pages.findFocus() is IconAction) grid.requestFocus()
            }
            if(index>=0) grid.post {
                if (!grid.isAttachedToWindow) return@post
                // A cached query can also reappear while typing. Only restore
                // TV focus when returning from details or entering a catalog.
                if(tv && !keepRail && (!search || target.focus != null)) grid.requestFocus()
                if(saved==null)grid.setSelection(index)
                else grid.setSelectionFromTop(index,saved.top)
            }
        }

        suspend fun batch() {
            val wait=if(offset==0) skeleton() else null
            if(wait!=null) results.stack(wait)
            val early = search && target.focus==null && offset==0
            val cursors = mutableMapOf<String,Int>()
            val collected = mutableListOf<Film>()
            val additions = mutableMapOf<String,Pair<AddonBrowser,AddonItem>>()
            var succeeded = false
            fun append(added: List<Film>) {
                films.addAll(added)
                repeat(added.size) { offsets.add(offset) }
            }
            cinema.gridPages(target,committedCursors).collect { part ->
                if (part.failed) return@collect
                succeeded = true
                val list = part.films.filter { seen.add(it.id) }
                if (part.next != null && (list.isNotEmpty() || offset == 0)) cursors[part.source]=part.next
                if (list.isEmpty()) return@collect
                val added = when (target.sort) {
                    "Rating" -> list.sortedByDescending { it.rating.toDoubleOrNull() }
                    "Newest" -> list.sortedByDescending { it.year }
                    "A–Z" -> list.sortedBy { it.title }
                    else -> list
                }
                loadMovieBars(added)
                currentCoroutineContext().ensureActive()
                if (early) {
                    results.removeView(wait)
                    entries.putAll(part.entries)
                    append(added)
                    display()
                } else {
                    collected += added
                    additions += part.entries
                }
            }
            if(wait!=null) results.removeView(wait)
            if (!succeeded && films.isEmpty()) {
                val retry = button("Catalog unavailable · Retry") { show(target) }.apply { tag="catalog-retry" }
                results.stack(retry)
                retry.post { if (retry.isAttachedToWindow && awaitingDown()) retry.requestFocus() }
            }
            // Pagination and Back see only complete batches. Never commit the
            // next cursor before its matching cards and addon entries.
            entries.putAll(additions)
            append(collected)
            committedCursors=cursors
            offset+=50
            if(films.isNotEmpty())grids[target.page]=GridPage(key,films,offsets,offset,cursors,entries)
        }
        fun more() = !committedCursors.isNullOrEmpty()
        load(results) {
            if(saved==null)do { batch() } while(more() && (offset<=target.offset || films.isEmpty()))
            if(films.isEmpty()) {
                startup?.finish()
                if(results.isEmpty()) results.stack(text(context.getString(R.string.no_titles)))
                return@load
            }
            if (grid.parent == null) display()
            var lastFirst = -1
            var nearby: Job? = null
            val owner = jobs
            grid.loadOnScroll(::more, viewport = { first,count ->
                if (count > 0 && first != lastFirst) {
                    val columns = grid.numColumns.coerceIn(1,8)
                    val start = if (first > lastFirst) first + count else first - columns
                    lastFirst = first
                    nearby?.cancel()
                    nearby = owner.previews.launch {
                        delay(120)
                        for (index in start until start + columns) {
                            val film = films.getOrNull(index) ?: continue
                            val address = posterUrl(film)
                            if (address.isNotBlank()) runCatching { cinema.net.image(address,480,ArtPriority.NEARBY) }
                            ensureActive()
                        }
                    }
                }
            }) {
                val count=films.size
                do { batch() } while(more() && films.size==count)
            }
        }
    }

    private fun titleMenu(anchor: View, film: Film, episode: Installment? = null,
                          from: CinemaRoute = route): Boolean {
        val saved = resume.firstOrNull { it.play.film.id == film.id }
        val selected = episode ?: saved?.play?.episode
        val progress = saved?.takeIf { it.play.episode?.id == selected?.id }
        val caption = selected?.let { "S${it.season} E${it.number}  ·  ${it.title}" }
            ?: film.year?.toString().orEmpty()
        val menu = TitleMenu(d, model, anchor, film.title, caption)
        fun open() {
            if (from.film == null) show(from.copy(film=film,season=selected?.season,episodeId=selected?.id))
        }
        fun withEpisode(action: (Film, Installment?) -> Unit) {
            if (!film.series) {
                action(film, null)
                return
            }
            menu.resolveSeries(film,selected,action,details={
                if (from.film != null && film.episodes.isNotEmpty()) film else cinema.details(film)
            },missing=::open)
        }
        menu.option("View details",R.drawable.ic_discover,::open)
        menu.option(progress?.action ?: "Play",R.drawable.ic_play) {
            withEpisode { title, ep -> watch(title,ep) }
        }
        menu.option("Choose source",R.drawable.ic_tracks) {
            withEpisode { title, ep -> watch(title,ep,manual=true) }
        }
        if (film.id.imdb && model.partyApi != null) menu.option(d.context.getString(R.string.party_start), R.drawable.ic_party) {
            withEpisode { title, ep -> party(CatalogPlay(title, ep)) }
        }
        menu.lists(film.card(), changed = {
            forgetLanding()
            if (route.film != null) show(route)
            else refreshList?.invoke()
        })
        fun refresh() {
            val activityCard = route.focus?.let { it.startsWith("resume-") || it.startsWith("next-") } == true
            show(if (activityCard && route.film == null) route.copy(focus=null,shelf=null,offset=0) else route)
        }
        if (!film.series) {
            val watched = movieFraction(film) == 1f
            menu.option(if (watched) "Mark unwatched" else "Mark watched",R.drawable.ic_check) {
                mark(listOf(CatalogPlay(film,null)),!watched) {
                    if (watched) movieBars.remove(film.id) else movieBars[film.id] = 1f
                    refresh()
                }
            }
        } else {
            menu.episodeActions({ action ->
                withEpisode { title,ep -> action(title,requireNotNull(ep)) }
            }) { plays,watched -> mark(plays,watched,::refresh) }
        }
        if (progress != null) menu.visibility({ ResumeKey.of(progress) },progress !in activity.visible) {
            jobs.launch {
                refreshActivity()
                forgetLanding()
                refresh()
            }
        }
        return menu.show()
    }

    private fun mark(plays:List<CatalogPlay>,watched:Boolean,done:()->Unit) {
        jobs.launch {
            try {
                withContext(Dispatchers.IO) { cinema.index.mark(plays,watched) }
                refreshActivity()
                forgetLanding()
                model.syncNow()
                model.tvChannels.changed()
                done()
            } catch(e:Exception) {
                ensureActive()
                Toast.makeText(d.context,"Couldn’t save watched status",Toast.LENGTH_SHORT).show()
            }
        }
    }

    // The episode row already has the resolved season. Never resolve a different
    // episode from the latest series checkpoint when handling an explicit hold.
    private fun episodeMenu(anchor: View, film: Film, ep: Installment, fraction: Float?,
                            season: List<Installment>, change: (List<Installment>, Boolean) -> Unit): Boolean {
        val item = CatalogPlay(film, ep)
        val point = resume.firstOrNull { it.play.film.id == film.id && it.play.episode?.id == ep.id }
        val menu = TitleMenu(d, model, anchor, film.title, "S${ep.season} E${ep.number}  ·  ${ep.title}")
        val play = menu.option(point?.action ?: if (fraction != null && fraction < 1f) "Resume" else "Play",
            R.drawable.ic_play) { watch(film, ep) }
        if (point == null && fraction != 1f) {
            menu.data(read = { position(item) }) { old ->
                if (old != null && !old.watched && old.seconds > 0)
                    play.text = ContinueItem(item, old.seconds.toLong()).action
            }
        }
        menu.option("Choose source", R.drawable.ic_tracks) { watch(film, ep, manual = true) }
        if (film.id.imdb && model.partyApi != null) menu.option(d.context.getString(R.string.party_start), R.drawable.ic_party) { party(item) }
        menu.lists(film.card(), changed = ::forgetLanding)
        val watched = fraction == 1f
        menu.option(d.context.getString(if (watched) R.string.mark_unwatched else R.string.mark_watched),
            R.drawable.ic_check) { change(listOf(ep), !watched) }
        menu.option("Season watched status", R.drawable.ic_episode) {
            anchor.seasonMenu(ep.season, season.size) { change(season, it) }
        }
        if (point != null) menu.visibility(point) {
            forgetLanding()
            jobs.launch { refreshActivity() }
        }
        return menu.show()
    }

    private fun detail(seed:Film) = with(d) {
        val box=column()
        pages.stack(box,0)
        val resolved = jobs.async { runCatching { cinema.details(seed) } }
        val select = banner(box,seed,true,resolved=resolved)
        val waiting=skeleton(lines=true)
        box.stack(waiting)
        load(box) {
            val film=try { resolved.await().getOrThrow() } finally { box.removeView(waiting) }
            if(film.credits.isNotBlank()) box.stack(text(film.credits))
            if(!film.series) { select(film); return@load }
            val history=runCatching { model.episodeProgress(film) }.getOrDefault(emptyMap()).toMutableMap()
            currentCoroutineContext().ensureActive()
            val seasons=film.episodes.map { it.season }.filter { it>0 }.distinct()
            if (seasons.isEmpty()) {
                select(film)
                box.stack(text("No episode information available"))
                box.stack(button("Manage series") {
                    val menu = TitleMenu(d, model, box, film.title)
                    menu.lists(film.card(), changed = ::forgetLanding)
                    menu.show()
                })
                return@load
            }
            val tabs=ActionRow(d.context)
            val count=text("",13,true)
            val seasonBar=carousel().apply { addView(tabs,WRAP,WRAP) }
            if(wide && context.resources.configuration.fontScale * fontScale <= 1.25f) {
                pages.stack(row().apply {
                    flex(seasonBar)
                    count.setPadding(dp(10),0,dp(10),0)
                    addView(count)
                },10)
            } else {
                pages.stack(count,10)
                pages.stack(seasonBar,6)
            }
            val cards=row().apply { gravity=Gravity.TOP }
            val episodeBar=carousel(seasonBar).apply { addView(cards,WRAP,WRAP) }
            pages.stack(episodeBar,10)
            val saved=resume.firstOrNull { it.play.film.id==film.id }?.play?.episode
            var visibleSeason:Int?=null
            fun updateCount(season: Int, episodes: List<Installment>) {
                count.text=context.getString(R.string.season_progress,season,episodes.count { history[it.id]==1f },episodes.size)
            }
            fun changeStatus(changed: List<Installment>, watched: Boolean) {
                val season = changed.first().season
                mark(changed.map { CatalogPlay(film,it) },watched) {
                    val affected = changed.associateBy { it.id }
                    for (id in affected.keys) if (watched) history[id] = 1f else history.remove(id)
                    if (visibleSeason != season) return@mark
                    // Refresh just the affected cards without moving the scroll or focus.
                    for (i in 0 until cards.childCount) {
                        val tile = cards.getChildAt(i) as LinearLayout
                        val ep = affected[tile.tag as String] ?: continue
                        tile.bindProgress("Episode ${ep.number} · ${ep.title}",history[ep.id])
                        (tile.getChildAt(3) as TextView).apply {
                            text=ep.date
                            isVisible=ep.date.isNotBlank()
                            setTextColor(secondary)
                        }
                    }
                    updateCount(season,film.episodes.filter { it.season == season })
                }
            }
            fun selectSeason(season:Int) {
                if(visibleSeason==season)return
                visibleSeason=season
                val restore = route.episodeId.takeIf { route.season == season }
                model.cinemaRoute=route.copy(season=season,episodeId=restore)
                for(i in seasons.indices) {
                    val tab=tabs.getChildAt(i) as Button
                    val active=seasons[i]==season
                    val fill=if(active) color("accent",context.getColor(R.color.violet)) else surface
                    tab.setTextColor(contrast(if(active) context.getColor(R.color.text) else textColor,fill))
                    tab.background=control(fill)
                    tab.isSelected=active
                    if(active && !tab.hasFocus()) tab.post {
                        if(tab.isSelected) (tabs.parent as HorizontalScrollView).scrollTo(tab.left,0)
                    }
                }
                cards.removeAllViews()
                episodeBar.scrollTo(0,0)
                val episodes=film.episodes.filter { it.season==season }
                val selected=tabs.getChildAt(seasons.indexOf(season))
                val initial = episodes.indexOfFirst { it.id == (restore ?: saved?.id) }.coerceAtLeast(0)
                fun selectEpisode(ep: Installment) {
                    model.cinemaRoute=route.copy(episodeId=ep.id)
                }
                updateCount(season,episodes)
                val width=dp(if(tv) 212 else if(wide) 240 else 208)
                fun chunk(start:Int, prepend:Boolean=false) {
                    val batch = episodes.subList(start,minOf(start+16,episodes.size))
                    for(ep in if(prepend) batch.asReversed() else batch) {
                        val still=ArtworkView(context).apply {
                            artworkMotion()
                            scaleType=ImageView.ScaleType.CENTER_CROP
                            background=panel(radius=9)
                            clipToOutline=true
                        }
                        val point=resume.firstOrNull { it.play.film.id==film.id && it.play.episode?.id==ep.id }
                        val fraction=history[ep.id] ?: point?.fraction
                        val artHeight=(width-dp(18))*9/16
                        val tile=column().apply {
                            id=View.generateViewId()
                            tag=ep.id
                            nextFocusUpId=selected.id
                            foreground=control(Color.TRANSPARENT)
                            contentDescription="Episode ${ep.number} · ${ep.title}"+fraction.watchLabel()
                            isFocusable=true
                            setOnFocusChangeListener { _,yes -> if(yes) selectEpisode(ep) }
                            setOnClickListener { selectEpisode(ep); watch(film,ep) }
                            setPadding(dp(9),dp(9),dp(9),dp(9))
                            addView(still,MATCH,artHeight)
                            addView(watchMeter(fraction),LinearLayout.LayoutParams(MATCH,dp(4)).apply { topMargin=-dp(4) })
                            stack(text("${ep.number}   ${ep.title}",15,true).apply {
                                maxLines=1; ellipsize=TextUtils.TruncateAt.END
                                setPadding(0,dp(5),0,0)
                                showWatched(this,fraction)
                            },4)
                            stack(text(point?.let { "Resume · ${it.elapsed}" } ?: ep.date,13).apply {
                                if(point!=null) setTextColor(accent)
                                maxLines=1
                                setPadding(0,dp(2),0,dp(6))
                                isVisible=text.isNotBlank()
                            },0)
                            if(ep.description.isNotBlank()) stack(text(ep.description,13).apply {
                                maxLines=2; ellipsize=TextUtils.TruncateAt.END
                            },0)
                        }
                        tile.setOnLongClickListener {
                            selectEpisode(ep)
                            episodeMenu(it, film, ep, history[ep.id], episodes, ::changeStatus)
                        }
                        cards.addView(tile,if(prepend) 0 else -1,LinearLayout.LayoutParams(width,WRAP).apply { marginEnd=dp(14) })
                        val address = ep.image.ifBlank { film.background }
                        tile.whenInViewport({ prefetch(jobs,address) },still::releaseArtwork) { image(still,address,480,film.poster,wide=true) }
                    }
                    if(!prepend && start+16<episodes.size)
                        cards.getChildAt(cards.childCount-2).whenVisible { chunk(start+16) }
                    if(start>0 && (prepend || start==initial/16*16)) {
                        cards.getChildAt(0).whenVisible {
                            val x=episodeBar.scrollX
                            chunk(start-16,true)
                            episodeBar.post { episodeBar.scrollTo(x+16*(width+dp(14)),0) }
                        }
                    }
                }
                val start=initial/16*16
                chunk(start)
                cards.getChildAt(initial-start)?.let { target ->
                    target.post {
                        if (target.parent === cards) {
                            episodeBar.scrollTo(target.left,0)
                            val focused = pages.rootView.findFocus()
                            if (tv && !keepRail && !tabs.hasFocus() &&
                                (focused == null || focused.contentDescription == "Back" || focused === target)) {
                                target.requestFocus()
                            }
                        }
                    }
                }
            }
            for(season in seasons) tabs.addView(button("Season $season") { selectSeason(season) }.apply {
                id=View.generateViewId()
                setOnFocusChangeListener { _,focused -> if(focused && !isInTouchMode)selectSeason(season) }
                setOnLongClickListener { tab ->
                    val episodes=film.episodes.filter { it.season==season }
                    tab.seasonMenu(season,episodes.size) { watched -> changeStatus(episodes,watched) }
                }
            },
                LinearLayout.LayoutParams(WRAP,WRAP).apply { marginEnd=dp(8) })
            selectSeason((route.season ?: saved?.season)?.takeIf { it in seasons } ?: seasons.first())
            select(film)
            model.pendingEpisode?.let { request ->
                model.pendingEpisode=null
                film.episodes.find { it.id==request.episode.id }?.let {
                    watch(film,it,request.preferred,request.manual,request.started)
                }
            }
        }
    }

    private fun watch(film:Film,ep:Installment?,preferred:EpisodeSource?=null,manual:Boolean=false,
                      started:Long=android.os.SystemClock.elapsedRealtime(),refresh:Boolean=false,restoreTab:String?=null,
                      party: PartyTicket? = null):Unit=with(d) {
        if (party?.closed == true) {
            Toast.makeText(context, R.string.party_ended, Toast.LENGTH_SHORT).show()
            return@with
        }
        var handedOff = false
        val manageSources: (() -> Unit)? = if (home.member.canImport) {
            { model.settings(context.getString(R.string.settings_sources)) }
        } else null
        val rules = cinema.preferences.rules(model.trackDefaults().audio)
        val previous = preferred.takeUnless { manual || rules.mode == SourceRules.ASK }
        val auto = !manual && previous == null && rules.mode != SourceRules.ASK
        val picker = SourcePicker(d, CatalogPlay(film,ep).label, manageSources.takeIf { party == null }, cinema.preferences,
            waiting=previous!=null, automatic=auto, started=started, rules=rules,
            restoreTab=restoreTab,canStart={ pages.isAttachedToWindow && model.screen.value === home && party?.closed != true }) {
                handedOff = true
                watch(film, ep, manual=true,refresh=true,restoreTab=it,party=party)
            }
        picker.onChoice = {
            handedOff = true
            model.partyOpening = party
        }
        val dialog=picker.dialog
        party?.pickerExpired = {
            dialog.dismiss()
            Toast.makeText(context, R.string.party_ended, Toast.LENGTH_SHORT).show()
        }
        // The resolver batches results before crossing to the main thread.
        picker.resolve {
            cinema.watch(film,ep,preferred=previous,rules=rules,refresh=refresh,checks=picker.episodes,automatic=if(!auto) null else { choice, first ->
                withContext(Dispatchers.Main) {
                    if (pages.isAttachedToWindow && model.screen.value === home) picker.candidate(choice, first)
                }
            },matched={ choice ->
                withContext(Dispatchers.Main) { picker.playMatch(choice) }
            },unmatched={
                withContext(Dispatchers.Main) { picker.reveal() }
            },order={ tabs -> withContext(Dispatchers.Main) { picker.order(tabs) } },status={ step,state ->
                withContext(Dispatchers.Main) { picker.status(step,state) }
            }) { choices ->
                withContext(Dispatchers.Main) {
                    if(dialog.isShowing) picker.show(choices)
                }
            }
        }
        val closed = model.sourcePickerOpened(home)
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = dialog.dismiss()
        }
        pages.addOnAttachStateChangeListener(detach)
        picker.onDismiss = {
            if (!handedOff) party?.close()
            else if (model.partyOpening === party) party?.pickerExpired = null
            pages.removeOnAttachStateChangeListener(detach)
            closed()
        }
    }
}
