package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.view.isEmpty
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import kotlinx.coroutines.*

internal data class CinemaRoute(val page:String="Home",val query:String="",val genre:String="",val year:Int?=null,
    val offset:Int=0,val shelf:String?=null,val sort:String="Popular",val film:Film?=null,val season:Int?=null,val episodeId:String?=null,val focus:String?=null,val feed:String?=null,val filters:Map<String,String> = emptyMap())

internal class CinemaPane(private val d:Design,private val model:LibraryModel,private val home:Screen.Home,
    private val pages:LinearLayout,private val dashboard:LinearLayout,private val catalog:LinearLayout,
    private val pinned:LinearLayout,private val scroll:ScrollView,private val gridBox:FrameLayout,private val scenery:FrameLayout) {
    var homeId=View.NO_ID
    var focusRail:()->Boolean={ false }
    private var episodesTarget:View?=null
    private var selectedEpisode: Installment? = null
    private var episodeActions: (() -> Unit)? = null
    private var openSearch = false
    private var keepRail=d.tv && model.homeFocus in setOf("nav-${R.string.live_tv}","nav-${R.string.settings}")
    var onDestination:(String)->Unit={}
    private val lifetime=MainScope()
    private var jobs=MainScope()
    private lateinit var cinema:Cinema
    private var spotlight:Job?=null
    private var refreshList:(()->Unit)?=null
    private var resume=emptyList<ContinueItem>()
    private var linked=emptySet<Int>()
    private val movieBars=mutableMapOf<String,Float>()

    private suspend fun loadMovieBars(films:List<Film>) {
        val ids=films.filterNot { it.series }.map { it.id }
        if(ids.isEmpty())return
        val saved=withContext(Dispatchers.IO) {
            runCatching { cinema.index.movieProgress(ids) }.getOrDefault(emptyMap())
        }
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
            route.film!=null -> { show(route.copy(film=null,season=null,episodeId=null)); true }
            d.tv && focusRail() -> true
            route.page!="Home" -> { go("Home"); true }
            else -> false
        }
    }

    fun attach() {
        pages.doOnAttach {
            pages.doOnDetach {
                jobs.cancel()
                lifetime.cancel()
                if(model.cinemaBack===back) model.cinemaBack=null
            }
            model.cinemaBack=back
            if (model.screen.value !is Screen.Home) return@doOnAttach
            with(d) { catalog.stack(skeleton(hero=true),0) }
            lifetime.launch {
                try {
                    cinema=model.cinema(home)
                    val points=withContext(Dispatchers.IO) {
                        cinema.index.continuing() to home.shelves.ongoing.filter { cinema.index.linked(it.id)!=null }.map { it.id }.toSet()
                    }
                    resume=points.first
                    linked=points.second
                    route.film?.let { loadMovieBars(listOf(it)) }
                    show(route)
                    model.recovery?.let { request ->
                        model.recovery = null
                        if (model.screen.value === home && request.scope == recordingScope(home.origin,home.member))
                            watch(request.play.film,request.play.episode,manual=request.manual,started=request.started)
                    }
                } catch (_:Exception) {
                    ensureActive()
                    with(d) { catalog.removeAllViews(); catalog.stack(text("Catalog unavailable · Live TV is still available")) }
                }
            }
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
        openSearch = page == "Search"
        keepRail=false
        if(!::cinema.isInitialized){ model.cinemaRoute=CinemaRoute(page); return }
        show(CinemaRoute(page))
    }

    private fun show(target:CinemaRoute) {
        if(::cinema.isInitialized && target!=route) keepRail=false
        if(target.film==null) {
            model.pendingEpisode=null
        }
        if(target.page!=route.page || target.film?.id!=route.film?.id)d.reveal(pages)
        model.cinemaRoute=target
        if(model.resumeHomeUpdates(home)) return
        onDestination(target.page)
        if(!::cinema.isInitialized) return
        jobs.cancel()
        jobs=MainScope()
        refreshList=null
        episodesTarget=null
        selectedEpisode=null
        episodeActions=null
        gridBox.removeAllViews()
        gridBox.isVisible=false
        setSearchSplit(false)
        (pages.findFocus() as? EditText)?.hideKeyboard()
        pages.removeAllViews()
        pinned.removeAllViews()
        scenery.removeAllViews()
        catalog.removeAllViews()
        scroll.scrollTo(0,0)
        with(d) {
            if(target.film==null && target.page=="Home") {
                pages.stack(dashboard,0)
                landing()
            } else {
                val bar=row()
                val up=action("Back",R.drawable.ic_back) { back() }
                bar.addView(up)
                bar.flex(text(target.film?.title ?: target.page,20,true).apply { maxLines=1 },gap=14)
                pages.stack(bar,0)
                if (!keepRail && tv && (target.page!="Search" || target.film!=null)) up.post { if(up.isAttachedToWindow) up.requestFocus() }
                when {
                    target.film!=null -> detail(target.film)
                    else -> browse(target)
                }
            }
        }
    }

    private fun load(box:LinearLayout,action:suspend ()->Unit)=jobs.launch {
        try { action() }
        catch (e:CancellationException) { throw e }
        catch (_:Exception) {
            ensureActive()
            with(d) { box.stack(button("Couldn’t load · Retry") { show(route) }) }
        }
    }

    private fun image(view:ImageView,url:String,size:Int,fallback:String="",rail:ShelfRail<*>?=null) {
        (view.tag as? Job)?.cancel()
        view.tag=null
        if(url.isBlank()) return
        view.tag=jobs.launch {
            val result=runCatching { cinema.net.image(url,size) { rail?.awaitIdle() } }.getOrNull()
                ?: fallback.takeIf { it.isNotBlank() && it!=url }?.let {
                    ensureActive()
                    runCatching { cinema.net.image(it,size) }.getOrNull()
                }
            ensureActive()
            if(result!=null) {
                view.scaleType=ImageView.ScaleType.CENTER_CROP
                view.setImageBitmap(result)
            }
        }
    }

    private fun poster(card:LinearLayout,film:Film,search:Boolean=false)=with(d) {
        val artwork=card.getChildAt(0) as ImageView
        if(card.tag==film) return@with
        card.tag=film
        card.bindProgress(film.title,movieFraction(film))
        (card.getChildAt(2) as TextView).text=film.title
        if(search) (card.getChildAt(3) as TextView).text=listOfNotNull(
            if(film.series) "Series" else "Movie",film.year).joinToString(" · ")
        artwork.scaleType=ImageView.ScaleType.CENTER
        artwork.setImageDrawable(icon(if(film.series) R.drawable.ic_episode else R.drawable.ic_movie,secondary,28))
        val link=film.background.takeIf { options.optString("aspect")=="Landscape" && it.isNotBlank() } ?: film.poster.ifBlank { "https://images.metahub.space/poster/small/${film.id}/img" }
        image(artwork,link,480)
    }

    private fun card(width:Int,search:Boolean=false,shape:String=d.options.optString("aspect","Poster")) = with(d) {
        column().apply {
            foreground=control(Color.TRANSPARENT)
            setPadding(dp(9),dp(9),dp(9),dp(9))
            addView(ImageView(context).apply {
                artworkMotion()
                background=control()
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

    private fun banner(box:LinearLayout,initial:Film,detail:Boolean): (Film)->Unit = with(d) {
        val backdrop=ImageView(context).apply { scaleType=ImageView.ScaleType.CENTER_CROP }
        val ink=background
        val paper=textColor
        fun copy(size:Int,lines:Int,bold:Boolean=false)=text("",size,bold).apply {
            maxLines=lines
            ellipsize=TextUtils.TruncateAt.END
            setTextColor(paper)
            setPadding(0,dp(3),0,dp(3))
        }
        val logo=ImageView(context).apply { scaleType=ImageView.ScaleType.FIT_START; isVisible=false }
        val heading=copy(if(wide) 38 else 29,if(tv && !detail) 1 else 2,true)
        val specs=copy(14,if(tv && !detail) 1 else 2,true).apply { setTextColor(contrast(accent,ink)) }
        val plot=copy(15,if(detail) 3 else 2)
        if (detail) {
            plot.isFocusable = true
            plot.background = control(Color.TRANSPARENT)
            plot.setOnClickListener { plot.maxLines = if (plot.maxLines == 3) Int.MAX_VALUE else 3 }
        }
        val meter=watchMeter(null)
        var current=initial
        fun followUp()=if(detail) null else current.episodes.firstOrNull {
            route.focus=="next-"+it.id || route.focus==it.id
        }
        fun progress()=resume.firstOrNull { it.play.film.id==current.id }
        val primary=button("Play",true) {
            val episode=followUp() ?: progress()?.play?.episode
                ?: if(detail) current.episodes.firstOrNull { it.season>0 } else null
            when {
                episode!=null && current.episodes.isEmpty() && !detail -> {
                    // Resume cards store a single episode. Load the series before starting
                    // so the in-player picker can offer its other seasons.
                    model.pendingEpisode=LibraryModel.PendingEpisode(episode)
                    show(route.copy(film=current,season=episode.season))
                }
                episode!=null -> watch(current,current.episodes.find { it.id==episode.id } ?: episode)
                current.series && detail -> focusEpisode()
                current.series -> show(route.copy(film=current))
                else -> watch(current,null)
            }
        }
        if(tv && !detail && options.optString("side")!="Right") primary.nextFocusLeftId=homeId
        val sources = button("Sources") {
            val ep = followUp() ?: selectedEpisode ?: progress()?.play?.episode
                ?: current.episodes.firstOrNull { it.season>0 }
            if (!current.series || ep != null) watch(current,ep,manual=true)
        }
        val more = action("More actions", R.drawable.ic_more) {
            if (current.series) episodeActions?.invoke()
            else movieMenu(primary,current) { show(route) }
        }
        val save=IconAction(d)
        save.setOnClickListener {
            val card=current.card()
            load(box) {
                val enabled=withContext(Dispatchers.IO) {
                    val store=cinema.index.discover
                    val value=WATCHLIST !in store.membership(card)
                    store.set(card,WATCHLIST,value)
                    value
                }
                model.syncNow()
                refreshList?.invoke()
                android.widget.Toast.makeText(context,if(enabled) "Saved to My list on Home" else "Removed from My list",
                    android.widget.Toast.LENGTH_SHORT).show()
                if(current.card()==card) save.saved(enabled)
            }
        }
        val overlay=column().apply {
            val inset=dp(if(wide) 12 else 10)
            setPadding(inset,if(wide) inset else dp(126),inset,inset)
            gravity=Gravity.BOTTOM
            minimumHeight=if (detail && wide) dp(228) else heroHeight
            addView(logo,MATCH,dp(52))
            stack(heading,0)
            stack(specs,0)
            stack(plot,2)
            addView(meter,LinearLayout.LayoutParams(MATCH,dp(4)).apply { topMargin=dp(6) })
            val compact = (!wide && context.resources.configuration.screenWidthDp < 400) ||
                context.resources.configuration.fontScale * fontScale > 1.15f
            stack(ActionRow(d.context).apply {
                if(wide && !compact) addView(primary) else flex(primary)
                if(!compact) addView(sources,LinearLayout.LayoutParams(WRAP,WRAP).apply { marginStart=dp(8) })
                addView(save,LinearLayout.LayoutParams(WRAP,WRAP).apply { marginStart=dp(8) })
                if (detail) addView(more,LinearLayout.LayoutParams(WRAP,WRAP).apply { marginStart=dp(8) })
            },10)
            if (compact) stack(sources,6)
        }
        val art = FrameLayout(context).apply {
            addView(Panorama(context),MATCH,MATCH)
            addView(backdrop,MATCH,MATCH)
            fun shade(direction: GradientDrawable.Orientation, vararg colors: Int) =
                addView(View(context).apply { background=GradientDrawable(direction, colors) },MATCH,MATCH)
            val transparent = ink and 0xffffff
            val shadow = androidx.core.graphics.ColorUtils.setAlphaComponent(ink, 218)
            if(wide) shade(GradientDrawable.Orientation.LEFT_RIGHT, ink, shadow, transparent)
            shade(GradientDrawable.Orientation.BOTTOM_TOP, ink, if(wide) transparent else shadow, transparent)
            if (tv && options.optString("side") == "Right") {
                shade(GradientDrawable.Orientation.RIGHT_LEFT, ink, transparent, transparent, transparent)
            }
        }
        // Measure the backdrop against its copy. A nested MATCH_PARENT frame can
        // collapse to zero height in a wrap-content ScrollView on tablets.
        val stage = if (tv && !detail) {
            scenery.addView(art,MATCH,MATCH)
            FrameLayout(context)
        } else art
        stage.addView(overlay,FrameLayout.LayoutParams(if(wide) dp(460).coerceAtMost(
            context.resources.displayMetrics.widthPixels - dp(128)) else MATCH,WRAP,Gravity.BOTTOM))
        box.stack(stage,0)
        var artworkUrl:String?=null
        var enrichment:Job?=null
        var logoRequest:Job?=null
        fun select(film:Film, hydrate:Boolean=true) {
            current=film
            heading.text=film.title
            val rail=if(detail)null else box.rootView.findFocus()?.parent as? ShelfRail<*>
            logoRequest?.cancel()
            logo.setImageDrawable(null)
            logo.isVisible=false
            heading.isVisible=true
            if(options.optBoolean("logos") && film.logo.isNotEmpty()) logoRequest=jobs.launch {
                val bitmap=runCatching { cinema.net.image(film.logo,480) { rail?.awaitIdle() } }.getOrNull()
                ensureActive()
                if(current==film && bitmap!=null){
                    logo.contentDescription=film.title
                    logo.setImageBitmap(bitmap)
                    logo.isVisible=true
                    heading.isVisible=false
                }
            }
            specs.text=listOfNotNull(film.year?.toString(),film.rating.takeIf { it.isNotBlank() && options.optBoolean("ratings",true) }?.let { "★ $it" },
                film.runtime,film.genres).filter(String::isNotBlank).joinToString("   ·   ")
            plot.text=film.description
            plot.isVisible=film.description.isNotBlank() && (detail || !tv || context.resources.configuration.fontScale*fontScale <= 1.25f)
            sources.isVisible = !film.series || (detail && film.episodes.any { it.season>0 }) || progress()?.play?.episode != null || followUp()!=null
            more.isVisible = !film.series || episodeActions!=null
            val next=followUp()
            primary.text=next?.let { "Play S${it.season}E${it.number}" } ?: progress()?.action
                ?: if(film.series) {
                    if(detail) film.episodes.firstOrNull { it.season>0 }?.let { "Play S${it.season}E${it.number}" } ?: "Episodes"
                    else "Episodes"
                } else "Play"
            val wasLoading = !primary.isEnabled
            primary.isEnabled = !detail || !film.series || film.episodes.any { it.season>0 } || progress()!=null
            if (wasLoading && primary.isEnabled && tv && !keepRail &&
                pages.findFocus()?.contentDescription=="Back") primary.requestFocus()
            if(wide || primary.text.length < 10) {
                primary.setCompoundDrawablesRelative(icon(if(primary.text=="Episodes") R.drawable.ic_episode else R.drawable.ic_play, primary.currentTextColor,18),null,null,null)
                primary.compoundDrawablePadding=dp(7)
            } else primary.setCompoundDrawablesRelative(null,null,null,null)
            val fraction=if(next!=null) null else progress()?.fraction ?: movieFraction(film)
            meter.showFraction(fraction)
            primary.contentDescription=primary.text.toString()+fraction.watchLabel()
            val poster=film.poster.ifBlank { "https://images.metahub.space/poster/medium/${film.id}/img" }
            val url=film.background.ifBlank { poster }
            if(artworkUrl!=url) {
                backdrop.setImageDrawable(null)
                image(backdrop,url,1200,poster,rail)
                artworkUrl=url
            }
            if(hydrate) {
                enrichment?.cancel()
                if(!detail && next==null && progress()!=null) enrichment=jobs.launch {
                    // Synced checkpoints deliberately omit artwork and synopsis.
                    val full=runCatching { cinema.details(film) }.getOrNull() ?: return@launch
                    ensureActive()
                    if(current.id==film.id) select(full.copy(background=full.background.ifBlank { film.background },
                        poster=full.poster.ifBlank { film.poster }),false)
                }
            }
            showWatched(primary,fraction)
            primary.setOnLongClickListener(null)
            primary.isLongClickable=false
            if(!film.series) primary.setOnLongClickListener { view ->
                movieMenu(view,film) { if(detail) select(current) else show(route) }
            }
            save.saved(false)
            spotlight?.cancel()
            spotlight=jobs.launch {
                val saved=runCatching { withContext(Dispatchers.IO) { cinema.index.discover.membership(film.card()) } }.getOrNull()
                if(current==film && saved?.contains(WATCHLIST)==true) save.saved(true)
            }
        }
        select(initial)
        if(!keepRail && tv && (detail || route.focus==null)) primary.post {
            if(primary.isAttachedToWindow && (detail || model.homeFocus==null ||
                    model.homeFocus=="nav-${R.string.home}")) primary.requestFocus()
        }
        return@with { film:Film -> select(film) }
    }

    private fun strip(box:LinearLayout,title:String,initial:CinemaNetwork.CatalogPage,select:((Film)->Unit)?,
                      step:Int,open:((Film)->Unit)?=null,more:suspend (Int)->CinemaNetwork.CatalogPage) = with(d) {
        if(initial.films.isEmpty()) return@with
        val heading=text(title,18,true)
        box.stack(heading,14)
        val width=(dp(if(tv) 112 else if(wide) 123 else 106)*options.factor("posterSize")).toInt()
        val seen=mutableSetOf<String>()
        val rail=ShelfRail<Film>(heading,width+dp(18),dp(12),{ card(width) },{ tile,film,offset ->
            tile.tag=null
            tile.setOnClickListener {
                if(open!=null)open(film) else show(route.copy(film=film,focus=film.id,offset=offset,shelf=title))
            }
            if(open==null && !film.series) tile.setOnLongClickListener { movieMenu(it,film) { show(route) } }
            tile.setOnFocusChangeListener { _,focused ->
                if(focused) {
                    model.cinemaRoute=route.copy(focus=film.id,offset=offset,shelf=title)
                    select?.invoke(film)
                }
            }
            tile.bindProgress(film.title,movieFraction(film))
            (tile.getChildAt(2) as TextView).text=film.title
        }) { tile,film ->
            tile.tag=null
            poster(tile,film)
        }
        box.stack(rail,0)
        fun append(page:CinemaNetwork.CatalogPage,offset:Int) {
            val films=page.films.filter { seen.add(it.id) }
            if(films.isEmpty())return
            val focus=if(!keepRail && tv && route.shelf==title)films.indexOfFirst { it.id==route.focus } else -1
            fun advance() {
                load(box) {
                    val next=more(offset+step)
                    loadMovieBars(next.films)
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
        jobs.launch {
            val plays=runCatching { cinema.nextUp() }.getOrDefault(emptyList())
            ensureActive()
            if(plays.isNotEmpty()) activityShelf(slot,plays.map { ContinueItem(it,0) },emptyList(),true,select)
        }
    }

    private fun continueShelf(box:LinearLayout, select:(Film)->Unit)=with(d) {
        val shows=resume.mapNotNull { item ->
            val film=item.play.film
            if(film.series && film.year!=null) MediaMatch.identify("${film.title} (${film.year})",false) else null
        }.toMutableSet()
        val unmatched=home.shelves.ongoing.filter { item ->
            if(!item.canResume || item.id in linked || resume.any { it.media==item.id ||
                (item.kind=="vod" && it.play.episode==null && item.movieId==it.play.film.id) }) return@filter false
            if(item.kind=="vod") {
                val key=MediaMatch.identify(item.title,false)
                if(key!=null && resume.any { !it.play.film.series && key in it.play.film.matches(null) })return@filter false
                return@filter shows.add("movie:"+(item.movieId ?: key ?: item.id))
            }
            val key=MediaMatch.identify(item.title,true)
            key==null || !key.startsWith("name:") || shows.add(key.substringBeforeLast(':').substringBeforeLast(':'))
        }
        if(resume.isEmpty() && unmatched.isEmpty()) return@with
        activityShelf(box,resume,unmatched,false,select)
    }

    private fun activityShelf(box:LinearLayout, items:List<ContinueItem>, unmatched:List<Title>, next:Boolean,
                              select:(Film)->Unit)=with(d) {
        val row=row()
        val width=dp(if(wide) 236 else 194)
        val heading=text(if(next)"Next up" else "Continue watching",18,true)
        box.stack(heading,8)
        box.stack(carousel(heading).apply {
            isHorizontalScrollBarEnabled=false
            addView(row,WRAP,WRAP)
        },0)
        fun add(point:ContinueItem?,legacy:Title?=null) {
            val art=ImageView(context).apply {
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
                    setOnClickListener { model.play(legacy) }
                    enableWatchedMenu(legacy,model)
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
                tile.contentDescription=value.play.label+if(next) " · Play next" else " · "+value.elapsed+value.fraction.watchLabel()
                tile.setOnLongClickListener { view ->
                    if(episode==null) movieMenu(view,film) { show(route) }
                    else view.watchedMenu(value.play.label,false, sources={ watch(film,episode,manual=true) }) { watched ->
                        mark(listOf(value.play),watched) { show(route) }
                    }
                }
                tile.setOnClickListener {
                    if (episode == null) watch(film,null)
                    else {
                        model.pendingEpisode=LibraryModel.PendingEpisode(episode)
                        show(route.copy(film=film,focus=key,season=episode.season))
                    }
                }
                tile.setOnFocusChangeListener { _,focused ->
                    if(focused) { model.cinemaRoute=route.copy(focus=key); select(film) }
                }
                if(tv && !keepRail && route.focus==key) tile.post { tile.requestFocus() }
                if(tile.hasFocus()) select(film)
                tile.whenVisible {
                    val source=episode?.image?.takeIf(String::isNotBlank) ?: film.background.ifBlank { film.poster }
                    if(source.isNotBlank())image(art,source,480,film.background.ifBlank { film.poster })
                    else jobs.launch {
                        val detail=runCatching { cinema.details(film) }.getOrNull() ?: return@launch
                        ensureActive()
                        val still=detail.episodes.find { it.id==episode?.id }?.image.orEmpty()
                        image(art,still.ifBlank { detail.background.ifBlank { detail.poster } },480,detail.background.ifBlank { detail.poster })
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
                    resume=resume+value
                    bind(value)
                }
            }
        }
        items.forEach { add(it) }
        unmatched.forEach { add(null,it) }
    }

    private fun customLanding(box:LinearLayout)=with(d) {
        val rows=(options.optJSONArray("shelves") ?: model.defaultRows()).objectsList().filterNot { it.optBoolean("hidden") }
        val featured=options.optString("heroRow").takeIf { id->rows.any { it.optString("id")==id } }
        var update:((Film)->Unit)?=null
        val bannerBox=column()
        if(options.optBoolean("hero",true)) {
            if(hero===catalog)catalog.addView(bannerBox,0) else hero.stack(bannerBox,0)
        }
        fun feature(film:Film) {
            if(!options.optBoolean("hero",true))return
            val change=update
            if(change==null)update=banner(bannerBox,film,false) else change(film)
        }
        if(options.optBoolean("continueRow",true)) {
            continueShelf(box,::feature)
            if(featured==null) resume.firstOrNull()?.play?.film?.let(::feature)
        }
        if(options.optJSONArray("shelves")?.objectsList().orEmpty().none { it.optString("source")=="next" }) nextShelf(box,::feature)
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
                    val art=tile.getChildAt(0) as ImageView
                    if(shape=="Compact")art.visibility=View.GONE
                    (tile.getChildAt(2) as TextView).text=item.title
                    val badge=if(options.optBoolean("quality",true))Regex("(?i)\\b(4K|2160p|1080p|720p|UHD)\\b").find(item.title)?.value else null
                    (tile.getChildAt(3) as TextView).text=listOfNotNull(
                        "✓".takeIf { station?.watched==true && options.optBoolean("watched",true) },
                        badge,film?.rating?.takeIf { it.isNotBlank() && options.optBoolean("ratings",true) }?.let { "★ $it" },
                        film?.year?.toString(),item.detail.takeIf(String::isNotBlank)).joinToString(" · ")
                    tile.bindProgress(item.title,film?.let(::movieFraction) ?: station?.movieFraction)
                    val target=route.copy(focus=item.id,shelf=id,offset=page)
                    if(film!=null && !film.series) tile.setOnLongClickListener { movieMenu(it,film) { show(route) } }
                    tile.setOnClickListener {
                        when {
                            item.choices.isNotEmpty() -> AlertDialog.Builder(context).setTitle(item.title)
                                .setItems(item.choices.map { it.detail }.toTypedArray()) { _,i ->
                                    if(model.screen.value===home)item.choices[i].click?.invoke()
                                }.setNegativeButton("Cancel",null).show()
                            item.click!=null -> item.click.invoke()
                            film!=null -> show(target.copy(film=film))
                        }
                    }
                    tile.setOnFocusChangeListener { _,yes ->
                        if(yes) {
                            model.cinemaRoute=target
                            if(film!=null)feature(film)
                        }
                    }
                }) { tile,item ->
                    if(shape!="Compact") {
                        val art=tile.getChildAt(0) as ImageView
                        val film=item.film
                        val station=item.station
                        art.setImageDrawable(icon(if(station?.kind=="live") R.drawable.ic_live else R.drawable.ic_movie,secondary,28))
                        val link=item.art?.takeIf(String::isNotBlank) ?: film?.let {
                            (if(shape=="Landscape")it.background else "").ifBlank { it.poster }.ifBlank { "https://images.metahub.space/poster/small/${it.id}/img" }
                        }
                        if(link!=null && Cinemeta.art(link).isNotBlank())image(art,link,480)
                        else if(station!=null && station.id>0) art.tag=jobs.launch {
                            val bitmap=runCatching {
                                station.logo ?: model.artwork(home,listOf(station),null)[station.id]?.let { downloadArtwork(it,320) }
                            }.getOrNull()
                            ensureActive()
                            if(bitmap!=null)art.setImageBitmap(bitmap)
                        }
                    }
                }
                val waiting=skeleton()
                slot.stack(waiting)
                fun loadPage(page:Int) {
                    running=jobs.launch {
                        val batch=try { feed.next() } catch(e:CancellationException){throw e}
                            catch(_:Exception) {
                                slot.removeView(waiting)
                                slot.stack(button("$title · Source unavailable · Retry") { start() })
                                return@launch
                            }
                        ensureActive()
                        loadMovieBars(batch.tiles.mapNotNull { it.film })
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
                        if(update==null && (featured==null || id==featured))batch.tiles.firstNotNullOfOrNull { it.film }?.let(::feature)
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
            if(row===rows.firstOrNull() || id==featured || route.shelf==id)start() else slot.whenVisible { start() }
        }
        box.stack(addonBox,0)
        addonRows(addonBox,::feature)
    }

    private fun addonRows(box:LinearLayout,select:(Film)->Unit) = with(d) {
        val used=options.optJSONArray("shelves")?.objectsList().orEmpty().filter { it.optString("source")=="addon" }
        jobs.launch {
            val feeds=runCatching { cinema.catalogs() }.getOrDefault(emptyList())
            ensureActive()
            if(used.any { it.references().isEmpty() })return@launch
            val refs=used.flatMap { it.references() }
            val assigned=if(refs.isEmpty())emptyList() else cinema.sourcesFor("addon",model)
            for(feed in feeds) {
                val c=feed.catalog
                if("home" in feed.source.hidden || !c.defaultRow)continue
                if(assigned.any { it.id in refs && it.addon?.source?.identity==feed.source.identity && it.addon.catalog?.key==c.key })continue
                val slot=column()
                box.stack(slot,0)
                jobs.launch {
                    var skip=0
                    val entries=mutableMapOf<String,Pair<AddonBrowser,AddonItem>>()
                    suspend fun fetch():CinemaNetwork.CatalogPage {
                        val page=feed.load(skip,emptyMap())
                        val tiles=cinema.catalogTiles(feed,page,skip,emptyMap(),entries)
                        skip+=page.count
                        return CinemaNetwork.CatalogPage(tiles,c.pages && page.count>0)
                    }
                    val page=runCatching { fetch() }.getOrElse { ensureActive();return@launch }
                    loadMovieBars(page.films)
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
        if(options.has("shelves") || options.has("heroRow")) {
            customLanding(box)
            return@with
        }
        val slots=List(5) { column() }
        val fields=homeRows.keys.toList()
        model.order("rows").forEach { box.stack(slots[fields.indexOf(it)],0) }
        val loading=skeleton(hero=true)
        box.stack(loading,0)
        var select:((Film)->Unit)?=null
        var featured=resume.firstOrNull()?.play?.film?.takeIf { options.optBoolean("continueRow",true) }
        fun feature(film:Film) {
            featured=film
            select?.invoke(film)
        }
        suspend fun shelf(slot:Int,title:String,page:CinemaNetwork.CatalogPage,step:Int,
                  more:suspend (Int)->CinemaNetwork.CatalogPage) {
            if(page.films.isEmpty()) return
            loadMovieBars(page.films)
            if(select==null) {
                box.removeView(loading)
                select=if(options.optBoolean("hero",true)) banner(hero,featured ?: page.films.first(),false) else ({ _:Film -> })
                if(hero==catalog) { catalog.removeView(box); catalog.stack(box,0) }
            }
            strip(slots[slot],title,page,select,step,more=more)
        }
        val progress=column()
        box.addView(progress,0)
        if(options.optBoolean("continueRow",true))continueShelf(progress,::feature)
        nextShelf(progress,::feature)
        addonRows(box,::feature)
        var remaining=4
        for(i in 0..3) load(slots[i+1]) {
            suspend fun feed(offset:Int)=cinema.net.page(i%2==1,year=year.takeIf { i>=2 },offset=offset)
            val page=runCatching { feed(0) }.getOrNull()
            currentCoroutineContext().ensureActive()
            if(page!=null) shelf(i+1,listOf("Popular movies","Popular series","New movies","New series")[i],page,50,::feed)
            if(--remaining==0 && select==null) {
                box.removeView(loading)
                box.stack(button("Catalog unavailable · Retry") { go("Home") })
            }
        }
        var listing:Job?=null
        fun reload() {
            listing?.cancel()
            listing=load(slots[0]) {
                suspend fun saved(offset:Int):CinemaNetwork.CatalogPage {
                    val cards=withContext(Dispatchers.IO) { cinema.index.discover.picks(WATCHLIST,offset) }
                    val list=cards.take(12).filter { (it.match.imdb || it.match.startsWith("addon:")) &&
                        it.kind in setOf(VideoKind.MOVIE,VideoKind.SHOW) }.mapShelf {
                        val seed=Film(it.match,it.title,it.kind==VideoKind.SHOW,it.year)
                        runCatching { cinema.details(seed) }.getOrDefault(seed)
                    }
                    currentCoroutineContext().ensureActive()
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

    private fun setSearchSplit(split: Boolean) {
        val area = gridBox.parent as LinearLayout
        area.orientation = if (split) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        scroll.layoutParams = if (split) LinearLayout.LayoutParams(0,MATCH,.28f)
            else LinearLayout.LayoutParams(MATCH,0,1f)
        gridBox.layoutParams = if (split) LinearLayout.LayoutParams(0,MATCH,.72f).apply { marginStart=d.dp(16) }
            else LinearLayout.LayoutParams(MATCH,0,1f)
    }

    private fun browse(target:CinemaRoute) = with(d) {
        val search=target.page=="Search"
        if(search) {
            val field=input(R.string.search_movies_series,limit=120).apply {
                setText(target.query)
                setSelection(text.length)
                imeOptions=EditorInfo.IME_ACTION_SEARCH
            }
            fun submit(query:String) {
                if(query==route.query) return
                jobs.cancel()
                jobs=MainScope()
                gridBox.removeAllViews()
                gridBox.isVisible=false
                setSearchSplit(false)
                while(pages.childCount>2) pages.removeViewAt(2)
                model.cinemaRoute=CinemaRoute("Search",query)
                if(query.isNotBlank()) results(route)
            }
            field.searchOnPause(::submit)
            field.editorAction(EditorInfo.IME_ACTION_SEARCH) {
                field.hideKeyboard()
                submit(field.text.toString().trim())
            }
            pages.stack(field)
            if (openSearch) field.beginEditing()
            else if (!keepRail && target.focus == null) field.post { field.requestFocus() }
            openSearch = false
            if(target.query.isBlank()) {
                pages.stack(text("Search for a movie or series. Find channels and programmes in Live TV.", 15))
                return@with
            }
        } else {
            pages.stack(ActionRow(d.context).apply {
                val selector=button(if (target.feed == null) "Catalog" else "Addon") {
                    jobs.launch {
                        val feeds=cinema.catalogs().filter { it.catalog.type==if(target.page=="Movies")"movie" else "series" }
                        val labels=feeds.map { it.label }
                        choices("Catalog",listOf("Popular")+labels) { name->
                            val feed=feeds.getOrNull(labels.indexOf(name))
                            if(feed==null)show(CinemaRoute(target.page))
                            else addonFilters(feed) { show(CinemaRoute(target.page,feed=feed.key,filters=it)) }
                        }
                    }
                }
                flex(selector)
                if(target.feed==null)flex(button(target.genre.ifBlank { "Genre" }) {
                    choices("Genre",listOf("Any","Action","Adventure","Animation","Comedy","Crime","Documentary",
                        "Drama","Family","Fantasy","History","Horror","Mystery","Romance","Sci-Fi","Thriller","War","Western")) {
                        show(target.copy(genre=if(it=="Any") "" else it,offset=0,focus=null))
                    }
                })
                if(target.feed==null)flex(button(target.year?.toString() ?: "Year") {
                    choices("Year",listOf("Any")+(year downTo 1900).map(Int::toString)) {
                        show(target.copy(year=it.toIntOrNull(),offset=0,focus=null))
                    }
                },gap=6)
                flex(button(target.sort) {
                    choices("Sort results",listOf("Popular","Rating","Newest","A–Z")) {
                        show(target.copy(sort=it,offset=0,focus=null))
                    }
                },gap=6)
            })
        }
        results(target)
    }

    // Keep only the most recent grid per destination. No views, bitmaps or profile data
    // survive the enclosing Home screen. Back can bind a grid before the next frame.
    private data class GridPage(val key:CinemaRoute,val films:MutableList<Film>,val offsets:MutableList<Int>,
        val pending:Set<Boolean>,val offset:Int,val cursors:Map<String,Int>,val entries:MutableMap<String,Pair<AddonBrowser,AddonItem>>,var selected:Int=0,var top:Int=0)
    private val grids=mutableMapOf<String,GridPage>()

    private fun results(target:CinemaRoute) = with(d) {
        val search=target.page=="Search"
        val series=target.page=="Series"
        val results=column()
        pages.stack(results,0)
        val seen=mutableSetOf<String>()
        val key=target.copy(offset=0,focus=null)
        val saved=grids[target.page]?.takeIf { it.key==key }
        val entries=saved?.entries ?: mutableMapOf<String,Pair<AddonBrowser,AddonItem>>()
        var committedCursors=saved?.cursors.orEmpty()
        val pending=if(search) mutableSetOf(false,true) else mutableSetOf(series)
        val films=saved?.films ?: mutableListOf<Film>()
        val offsets=saved?.offsets ?: mutableListOf<Int>()
        var offset=saved?.offset ?: 0
        if(saved!=null) {
            films.mapTo(seen) { it.id }
            pending.retainAll(saved.pending)
        }
        val width=(dp(if(tv) 112 else if(wide) 122 else 96)*options.factor("posterSize")/options.factor("density")).toInt()
        val six=tv || (wide && context.resources.configuration.screenWidthDp>=800)
        val grid=PosterGrid(d).apply {
            columnWidth=width+dp(18)
            numColumns=when {
                six -> 6
                !wide && context.resources.configuration.screenWidthDp<600 ->
                    if(context.resources.configuration.screenWidthDp>=375 && fontScale * context.resources.configuration.fontScale <= 1.15f && options.optString("posterSize")!="Large") 3 else 2
                else -> GridView.AUTO_FIT
            }
            horizontalSpacing=dp(12)
            verticalSpacing=dp(12)
            stretchMode=GridView.STRETCH_COLUMN_WIDTH
            isVerticalScrollBarEnabled=false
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
                    val tile=recycled as? LinearLayout ?: card(artWidth,search)
                    if(columnWidth>dp(18)) tile.getChildAt(0).layoutParams.height=when(options.optString("aspect")){
                        "Landscape" -> artWidth*9/16
                        "Square" -> artWidth
                        else -> artWidth*3/2
                    }
                    poster(tile,films[position],search)
                    return tile
                }
            }
            setOnItemLongClickListener { _,tile,index,_ ->
                val film=films[index]
                film.id !in entries && !film.series && movieMenu(tile,film) {
                    if(tile.tag==film) (tile as LinearLayout).bindProgress(film.title,movieFraction(film))
                }
            }
            setOnItemClickListener { _,_,index,_ ->
                val film=films[index]
                grids[target.page]?.apply {
                    selected=index
                    top=getChildAt(index-firstVisiblePosition)?.top ?: 0
                }
                val entry=entries[film.id]
                if(entry!=null)model.openAddonShelf(entry.first,entry.second)
                else show(target.copy(film=film,focus=film.id,offset=offsets[index]))
            }
        }
        suspend fun batch() {
            val wait=if(offset==0) skeleton() else null
            if(wait!=null) results.stack(wait)
            // The converter suspends. Back must never see a cursor whose
            // page was cancelled before the corresponding films were added.
            val cursors=committedCursors.toMutableMap()
            val added=mutableListOf<Film>()
            var catalogs:List<CatalogFeed>?=null
            for(isShow in pending.toList()) {
                val page=try {
                    val list=if(search||target.feed!=null)(catalogs ?: cinema.catalogs().also { catalogs=it }).filter { feed->
                        (feed.catalog.type=="series")==isShow && (if(search)
                            "search" !in feed.source.hidden && feed.catalog.searchable
                            else feed.key==target.feed && feed.catalog.standard)
                    } else emptyList()
                    val builtin=if(target.feed==null)runCatching { cinema.net.page(isShow,target.query,target.genre,target.year,offset) }.getOrElse {
                        currentCoroutineContext().ensureActive()
                        if(list.isEmpty())throw it
                        null
                    } else null
                    val extra=coroutineScope { list.map { feed->async {
                        val skip=cursors[feed.key] ?: 0
                        if(skip<0)return@async emptyList<Film>()
                        val result=runCatching { feed.load(skip,if(search)mapOf("search" to target.query)else target.filters) }.getOrElse {
                            ensureActive()
                            if(!search)throw it
                            null
                        }
                        cursors[feed.key]=if(result!=null&&result.count>0&&feed.catalog.pages)skip+result.count else -1
                        if(result==null)emptyList() else cinema.catalogTiles(feed,result,skip,
                            if(search)mapOf("search" to target.query)else target.filters,entries)
                    } }.awaitAll().flatten() }
                    CinemaNetwork.CatalogPage(builtin?.films.orEmpty()+extra,builtin?.more==true||list.any { (cursors[it.key]?:-1)>=0 })
                }
                catch (e:CancellationException) { throw e }
                catch (_:Exception) {
                    results.stack(button("Catalog unavailable · Retry") { show(target) })
                    pending.remove(isShow)
                    continue
                }
                currentCoroutineContext().ensureActive()
                val list=page.films.filter { seen.add(it.id) }
                added+=when(target.sort) {
                    "Rating" -> list.sortedByDescending { it.rating.toDoubleOrNull() }
                    "Newest" -> list.sortedByDescending { it.year }
                    "A–Z" -> list.sortedBy { it.title }
                    else -> list
                }
                if(!page.more || list.isEmpty() && page.films.isNotEmpty()) pending.remove(isShow)
            }
            loadMovieBars(added)
            if(wait!=null) results.removeView(wait)
            films.addAll(added)
            repeat(added.size) { offsets.add(offset) }
            committedCursors=cursors
            offset+=50
            if(films.isNotEmpty())grids[target.page]=GridPage(key,films,offsets,pending.toSet(),offset,cursors,entries)
        }
        load(results) {
            if(saved==null)do { batch() } while(pending.isNotEmpty() && (offset<=target.offset || films.isEmpty()))
            if(films.isEmpty()) {
                if(results.isEmpty()) results.stack(text(context.getString(R.string.no_titles)))
                return@load
            }
            if (search && wide && context.resources.configuration.screenWidthDp >= 900) {
                setSearchSplit(true)
                val preview=column()
                results.stack(preview,16)
                fun previewFilm(film:Film) {
                    preview.removeAllViews()
                    preview.stack(text(film.title,22,true).apply { maxLines=3; ellipsize=TextUtils.TruncateAt.END },0)
                    preview.stack(text(listOfNotNull(if(film.series)"Series" else "Movie",film.year,
                        film.rating.takeIf { options.optBoolean("ratings",true) && it.isNotBlank() }?.let { "★ $it" }
                    ).joinToString("   ·   "),14,true).apply { setTextColor(accent) },0)
                    if(film.description.isNotBlank())preview.stack(text(film.description,15).apply {
                        maxLines=6
                        ellipsize=TextUtils.TruncateAt.END
                    },4)
                }
                previewFilm(films.getOrElse(saved?.selected ?: 0) { films.first() })
                grid.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent:AdapterView<*>,view:View?,position:Int,id:Long) {
                        films.getOrNull(position)?.let(::previewFilm)
                    }
                    override fun onNothingSelected(parent:AdapterView<*>)=Unit
                }
            } else scroll.layoutParams=LinearLayout.LayoutParams(MATCH,WRAP)
            gridBox.isVisible=true
            gridBox.addView(grid,MATCH,MATCH)
            (grid.adapter as BaseAdapter).notifyDataSetChanged()
            grid.loadOnScroll({ pending.isNotEmpty() }) {
                val count=films.size
                do { batch() } while(pending.isNotEmpty() && films.size==count)
            }
            val index=saved?.selected ?: films.indexOfFirst { it.id==target.focus }
            if(index>=0) grid.post {
                if(tv && !keepRail) grid.requestFocus()
                if(saved==null)grid.setSelection(index)
                else grid.setSelectionFromTop(index,saved.top)
            }
        }
    }

    private fun movieMenu(anchor:View,film:Film,done:()->Unit) =
        anchor.watchedMenu(film.title,movieFraction(film)==1f) { value ->
            mark(listOf(CatalogPlay(film,null)),value) {
                if(value)movieBars[film.id]=1f else movieBars.remove(film.id)
                done()
            }
        }

    private fun mark(plays:List<CatalogPlay>,watched:Boolean,done:()->Unit) {
        jobs.launch {
            try {
                resume=withContext(Dispatchers.IO) {
                    cinema.index.mark(plays,watched)
                    cinema.index.continuing()
                }
                model.syncNow()
                done()
            } catch(e:Exception) {
                ensureActive()
                Toast.makeText(d.context,"Couldn’t save watched status",Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun focusEpisode() {
        episodesTarget?.let { first ->
            if(first.isInTouchMode) first.requestFocusFromTouch() else first.requestFocus()
            first.requestRectangleOnScreen(android.graphics.Rect(0,0,first.width,first.height),true)
        }
    }

    private fun detail(seed:Film) = with(d) {
        val box=column()
        pages.stack(box,0)
        val select=banner(box,seed,true)
        val waiting=skeleton(lines=true)
        box.stack(waiting)
        load(box) {
            val film=try { cinema.details(seed) } finally { box.removeView(waiting) }
            if(film.credits.isNotBlank()) box.stack(text(film.credits))
            if(!film.series) { select(film); return@load }
            val history=runCatching { model.episodeProgress(film) }.getOrDefault(emptyMap()).toMutableMap()
            currentCoroutineContext().ensureActive()
            val seasons=film.episodes.map { it.season }.filter { it>0 }.distinct()
            if(seasons.isEmpty()) { select(film); box.stack(text("No episode information available")); return@load }
            val tabs=ActionRow(d.context)
            val count=text("",13,true).apply { setPadding(dp(10),0,dp(10),0) }
            pages.stack(row().apply {
                addView(button("Episodes",click=::focusEpisode))
                flex(carousel().apply { addView(tabs,WRAP,WRAP) },gap=8)
                if(wide) addView(count)
            },10)
            if(!wide) pages.stack(count,4)
            val cards=row().apply { gravity=Gravity.TOP }
            val episodeBar=carousel().apply { addView(cards,WRAP,WRAP) }
            pages.stack(episodeBar,10)
            val saved=resume.firstOrNull { it.play.film.id==film.id }?.play?.episode
            var visibleSeason:Int?=null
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
                selectedEpisode=episodes.firstOrNull { it.id==restore }
                    ?: episodes.firstOrNull { it.id==saved?.id } ?: episodes.firstOrNull()
                val initial = episodes.indexOf(selectedEpisode).coerceAtLeast(0)
                fun selectEpisode(ep: Installment) {
                    selectedEpisode=ep
                    model.cinemaRoute=route.copy(episodeId=ep.id)
                }
                episodeActions = {
                    val ep = selectedEpisode
                    if (ep != null) AlertDialog.Builder(context).setTitle("Episode ${ep.number} · ${ep.title}")
                        .setItems(arrayOf("Play", "Sources", "Watched status", "Season status")) { _, action ->
                            val tile = cards.findViewWithTag<View>(ep.id)
                            when(action) {
                                0 -> watch(film, ep)
                                1 -> watch(film, ep, manual=true)
                                2 -> tile?.performLongClick()
                                3 -> selected.performLongClick()
                            }
                        }.show()
                }
                fun updateCount() {
                    count.text=context.getString(R.string.season_progress,season,episodes.count { history[it.id]==1f },episodes.size)
                }
                updateCount()
                val width=dp(if(wide) 240 else 208)
                fun chunk(start:Int, prepend:Boolean=false) {
                    val batch = episodes.subList(start,minOf(start+16,episodes.size))
                    for(ep in if(prepend) batch.asReversed() else batch) {
                        val still=ImageView(context).apply {
                            artworkMotion()
                            scaleType=ImageView.ScaleType.CENTER_CROP
                            background=control()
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
                            val title="Episode ${ep.number} · ${ep.title}"
                            it.watchedMenu(title,history[ep.id]==1f, sources={ watch(film,ep,manual=true) }) { watched ->
                                mark(listOf(CatalogPlay(film,ep)),watched) {
                                    if(watched)history[ep.id]=1f else history.remove(ep.id)
                                    tile.bindProgress(title,history[ep.id])
                                    (tile.getChildAt(3) as TextView).apply {
                                        text=ep.date
                                        isVisible=ep.date.isNotBlank()
                                        setTextColor(secondary)
                                    }
                                    if(visibleSeason==season) updateCount()
                                    select(film)
                                }
                            }
                        }
                        cards.addView(tile,if(prepend) 0 else -1,LinearLayout.LayoutParams(width,WRAP).apply { marginEnd=dp(14) })
                        tile.whenVisible { image(still,ep.image.ifBlank { film.background },480,film.poster) }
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
                episodesTarget=cards.getChildAt(initial-start)
                episodesTarget?.let { target ->
                    target.post {
                        if (target.parent === cards) {
                            episodeBar.scrollTo(target.left,0)
                            if (restore != null && !tabs.hasFocus() && !target.isInTouchMode) target.requestFocus()
                        }
                    }
                }
            }
            for(season in seasons) tabs.addView(button("Season $season") { selectSeason(season) }.apply {
                id=View.generateViewId()
                setOnFocusChangeListener { _,focused -> if(focused && !isInTouchMode)selectSeason(season) }
                setOnLongClickListener { tab ->
                    val episodes=film.episodes.filter { it.season==season }
                    tab.seasonMenu(season,episodes.size) { watched ->
                        mark(episodes.map { CatalogPlay(film,it) },watched) {
                            for(ep in episodes) if(watched)history[ep.id]=1f else history.remove(ep.id)
                            select(film)
                            if(visibleSeason==season) {
                                visibleSeason=null
                                selectSeason(season)
                                if(!tab.isInTouchMode)tab.requestFocus()
                            }
                        }
                    }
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
                      started:Long=android.os.SystemClock.elapsedRealtime()):Unit=with(d) {
        val manageSources: (() -> Unit)? = if (home.member.canImport) {
            { model.settings(context.getString(R.string.settings_sources)) }
        } else null
        val auto = !manual && preferred==null
        val picker = SourcePicker(d, CatalogPlay(film,ep).label, manageSources, cinema.preferences,
            waiting=preferred!=null, automatic=auto, started=started,
            canStart={ pages.isAttachedToWindow && model.screen.value === home }) { watch(film, ep, manual=true) }
        val dialog=picker.dialog
        // The resolver batches results before crossing to the main thread.
        val job=jobs.launch {
            val request=launch(Dispatchers.IO) {
                val result=try {
                    cinema.watch(film,ep,preferred=preferred,automatic=if(!auto) null else { choice, first ->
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
                } catch (_:Exception) { ensureActive(); WatchResult(emptyList(),true) }
                withContext(Dispatchers.Main) { if(dialog.isShowing)picker.finish(result.partial) }
            }
            request.join()
        }
        val closed = model.sourcePickerOpened(home)
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = dialog.dismiss()
        }
        pages.addOnAttachStateChangeListener(detach)
        picker.onDismiss = {
            pages.removeOnAttachStateChangeListener(detach)
            job.cancel()
            closed()
        }
    }
}
