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
    val offset:Int=0,val shelf:String?=null,val sort:String="Popular",val film:Film?=null,val season:Int?=null,val focus:String?=null)

internal class CinemaPane(private val d:Design,private val model:LibraryModel,private val home:Screen.Home,
    private val pages:LinearLayout,private val dashboard:LinearLayout,private val catalog:LinearLayout,
    private val pinned:LinearLayout,private val scroll:ScrollView,private val gridBox:FrameLayout) {
    var homeId=View.NO_ID
    var focusRail:()->Boolean={ false }
    private var episodesTarget:View?=null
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
        contentDescription=title+fraction.watchLabel()
    }
    private val route get()=model.cinemaRoute
    private val year=java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
    private val hero get()=if(d.tv) pinned else catalog
    private val back:()->Boolean={
        when {
            route.film!=null -> { show(route.copy(film=null,season=null)); true }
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
        keepRail=false
        if(!::cinema.isInitialized){ model.cinemaRoute=CinemaRoute(page); return }
        show(CinemaRoute(page))
    }

    private fun show(target:CinemaRoute) {
        if(::cinema.isInitialized && target!=route) keepRail=false
        if(target.film==null) {
            model.requestedEpisode=null
            model.nextProvider=null
        }
        if(target.page!=route.page || target.film?.id!=route.film?.id)d.reveal(pages)
        model.cinemaRoute=target
        onDestination(target.page)
        if(!::cinema.isInitialized) return
        jobs.cancel()
        jobs=MainScope()
        refreshList=null
        episodesTarget=null
        gridBox.removeAllViews()
        gridBox.isVisible=false
        scroll.layoutParams=LinearLayout.LayoutParams(MATCH,0,1f)
        pages.removeAllViews()
        pinned.removeAllViews()
        catalog.removeAllViews()
        scroll.scrollTo(0,0)
        with(d) {
            if(target.film==null && target.page=="Home") {
                pages.stack(dashboard,0)
                landing()
            } else {
                val bar=row()
                val up=button("‹  Back") { back() }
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

    private fun image(view:ImageView,url:String,size:Int) {
        (view.tag as? Job)?.cancel()
        view.tag=null
        if(url.isBlank()) return
        view.tag=jobs.launch {
            val result=runCatching { cinema.net.image(url,size) }.getOrNull()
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
        val ink=context.getColor(R.color.midnight)
        val paper=context.getColor(R.color.text)
        fun copy(size:Int,lines:Int,bold:Boolean=false)=text("",size,bold).apply {
            maxLines=lines
            ellipsize=TextUtils.TruncateAt.END
            setTextColor(paper)
            setPadding(0,dp(3),0,dp(3))
        }
        val logo=ImageView(context).apply { scaleType=ImageView.ScaleType.FIT_START; isVisible=false }
        val heading=copy(if(wide) 32 else 26,if(tv && !detail) 1 else 2,true)
        val specs=copy(13,if(tv && !detail) 1 else 2,true).apply { setTextColor(context.getColor(R.color.highlight)) }
        val plot=copy(14,if(detail) 5 else 2)
        val meter=watchMeter(null)
        var current=initial
        fun progress()=resume.firstOrNull { it.play.film.id==current.id }
        val primary=button("Watch",true) {
            val episode=progress()?.play?.episode
            when {
                episode!=null && current.episodes.isEmpty() && !detail -> {
                    // Resume cards store a single episode. Load the series before starting
                    // so the in-player picker can offer its other seasons.
                    model.requestedEpisode=episode
                    show(route.copy(film=current,season=episode.season))
                }
                episode!=null -> watch(current,current.episodes.find { it.id==episode.id } ?: episode)
                current.series && detail -> {
                    episodesTarget?.let { first ->
                        if(first.isInTouchMode) first.requestFocusFromTouch() else first.requestFocus()
                        first.requestRectangleOnScreen(android.graphics.Rect(0,0,first.width,first.height),true)
                    }
                }
                current.series -> show(route.copy(film=current))
                else -> watch(current,null)
            }
        }
        if(tv && !detail && options.optString("side")!="Right") primary.nextFocusLeftId=homeId
        val save=button(context.getString(R.string.save_short)) {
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
                if(current.card()==card) (primary.parent as LinearLayout).getChildAt(1).let {
                    (it as Button).setText(if(enabled) R.string.saved_short else R.string.save_short)
                }
            }
        }
        val overlay=column().apply {
            val inset=dp(if(wide) 22 else 14)
            setPadding(inset,if(wide) inset else dp(106),inset,inset)
            gravity=Gravity.BOTTOM
            minimumHeight=dp(if(tv) 222 else if(wide) 268 else 330)
            addView(logo,MATCH,dp(52))
            stack(heading,0)
            stack(specs,0)
            stack(plot,2)
            addView(meter,LinearLayout.LayoutParams(MATCH,dp(4)).apply { topMargin=dp(6) })
            stack(row().apply {
                addView(primary)
                addView(save,LinearLayout.LayoutParams(WRAP,WRAP).apply { marginStart=dp(8) })
            },9)
        }
        box.stack(FrameLayout(context).apply {
            background=GradientDrawable().apply { setColor(ink); cornerRadius=dp(16).toFloat() }
            clipToOutline=true
            addView(Panorama(context),MATCH,MATCH)
            addView(backdrop,MATCH,MATCH)
            addView(View(context).apply {
                background=GradientDrawable(if(wide) GradientDrawable.Orientation.LEFT_RIGHT else GradientDrawable.Orientation.BOTTOM_TOP,
                    intArrayOf(ink,0xcf000000.toInt() or (ink and 0xffffff),Color.TRANSPARENT))
            },MATCH,MATCH)
            addView(overlay,FrameLayout.LayoutParams(if(wide) dp(460) else MATCH,WRAP,Gravity.BOTTOM))
        },if(detail) 12 else 0)
        if(tv && !detail) {
            val frame=box.getChildAt(box.childCount-1)
            frame.layoutParams=frame.layoutParams.apply { height=dp(252) }
        }
        var artworkUrl:String?=null
        fun select(film:Film) {
            current=film
            heading.text=film.title
            logo.isVisible=false
            heading.isVisible=true
            if(options.optBoolean("logos") && film.logo.isNotEmpty()) jobs.launch {
                val bitmap=runCatching { cinema.net.image(film.logo,480) }.getOrNull()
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
            primary.text=progress()?.action ?: if(film.series) "Episodes" else "▶  Watch"
            val fraction=movieFraction(film)
            meter.showFraction(fraction)
            primary.contentDescription=primary.text.toString()+fraction.watchLabel()
            val url=film.background.ifBlank { film.poster }
            if(artworkUrl!=url) {
                if(url.isBlank())backdrop.setImageDrawable(null)
                image(backdrop,url,1200)
                artworkUrl=url
            }
            save.setText(R.string.save_short)
            spotlight?.cancel()
            spotlight=jobs.launch {
                val saved=runCatching { withContext(Dispatchers.IO) { cinema.index.discover.membership(film.card()) } }.getOrNull()
                if(current==film && saved?.contains(WATCHLIST)==true) save.setText(R.string.saved_short)
            }
        }
        select(initial)
        if(!keepRail && tv && (detail || route.focus==null)) primary.post {
            if(primary.isAttachedToWindow && (detail || model.homeFocus==null ||
                    model.homeFocus=="nav-${R.string.home}")) primary.requestFocus()
        }
        return@with ::select
    }

    private fun strip(box:LinearLayout,title:String,initial:CinemaNetwork.CatalogPage,select:((Film)->Unit)?,
                      step:Int,more:suspend (Int)->CinemaNetwork.CatalogPage) = with(d) {
        if(initial.films.isEmpty()) return@with
        box.stack(text(title,18,true),14)
        val line=row()
        val width=(dp(if(tv) 112 else if(wide) 123 else 106)*options.factor("posterSize")).toInt()
        val seen=mutableSetOf<String>()
        val viewport=HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled=false
            addView(line,WRAP,WRAP)
        }
        box.stack(viewport,0)
        fun append(items:List<Film>,offset:Int) {
            for(film in items) {
                if(!seen.add(film.id)) continue
                val tile=card(width).apply {
                    isFocusable=true
                    setOnClickListener { show(route.copy(film=film,focus=film.id,offset=offset,shelf=title)) }
                    setOnFocusChangeListener { _,focused ->
                        if(focused) {
                            model.cinemaRoute=route.copy(focus=film.id,offset=offset,shelf=title)
                            select?.invoke(film)
                        }
                    }
                }
                line.addView(tile,LinearLayout.LayoutParams(width+dp(18),WRAP).apply { marginEnd=dp(12) })
                if(!keepRail && tv && route.shelf==title && film.id==route.focus) tile.post { tile.requestFocus() }
                tile.bindProgress(film.title,movieFraction(film))
                (tile.getChildAt(2) as TextView).text=film.title
                tile.whenVisible { poster(tile,film) }
            }
        }
        fun batch(items:List<Film>,offset:Int,hasMore:Boolean) {
            val first=items.take(12)
            val count=seen.size
            append(first,offset)
            if(count==seen.size && items.size<=12) return
            fun advance() {
                if(items.size>12) batch(items.drop(12),offset,hasMore)
                else if(hasMore) load(box) {
                    val page=more(offset+step)
                    loadMovieBars(page.films)
                    batch(page.films,offset+step,page.more)
                }
            }
            if(route.shelf==title && route.focus !in seen && (offset<route.offset || items.any { it.id==route.focus })) advance()
            else line.getChildAt((line.childCount-3).coerceAtLeast(0)).whenVisible { advance() }
        }
        batch(initial.films,0,initial.more)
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
        val row=row()
        val width=dp(if(wide) 206 else 175)
        box.stack(text("Continue watching",18,true),8)
        box.stack(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled=false
            addView(row,WRAP,WRAP)
        },0)
        fun add(point:ContinueItem?,legacy:Title?=null) {
            val art=ImageView(context).apply {
                setImageDrawable(icon(if(legacy?.kind=="episode") R.drawable.ic_episode else R.drawable.ic_movie,secondary))
                scaleType=ImageView.ScaleType.CENTER
            }
            val meter=watchMeter(legacy?.let { watchFraction(it.seconds,it.duration?.toLong() ?: 0) })
            val label=text(legacy?.title.orEmpty(),14,true)
            val sub=text(legacy?.let { android.text.format.DateUtils.formatElapsedTime(it.seconds.toLong()) }.orEmpty(),12)
            val tile=column().apply {
                isFocusable=true
                background=control()
                foreground=control(Color.TRANSPARENT)
                clipToOutline=true
                setPadding(dp(9),dp(9),dp(9),dp(6))
                addView(art,MATCH,(width-dp(18))*9/16)
                addView(meter,MATCH,dp(4))
                for(caption in listOf(label,sub)) stack(caption.apply {
                    maxLines=1
                    ellipsize=TextUtils.TruncateAt.END
                    setPadding(0,dp(4),0,dp(3))
                },0)
                if(legacy!=null) setOnClickListener { model.play(legacy) }
            }
            row.addView(tile,LinearLayout.LayoutParams(width,WRAP).apply { marginEnd=dp(10) })
            fun bind(value:ContinueItem) {
                val (film,episode)=value.play
                val key="resume-"+film.id
                label.text=film.title
                sub.text=listOfNotNull(episode?.let { "S${it.season}E${it.number} · ${it.title}" },value.elapsed).joinToString("   ·   ")
                meter.showFraction(value.fraction)
                tile.contentDescription=value.play.label+" · "+value.elapsed+value.fraction.watchLabel()
                tile.setOnClickListener { show(route.copy(film=film,focus=key,season=episode?.season)) }
                tile.setOnFocusChangeListener { _,focused ->
                    if(focused) { model.cinemaRoute=route.copy(focus=key); select(film) }
                }
                if(tv && !keepRail && route.focus==key) tile.post { tile.requestFocus() }
                tile.whenVisible {
                    val source=episode?.image?.takeIf(String::isNotBlank) ?: film.background.ifBlank { film.poster }
                    if(source.isNotBlank())image(art,source,480)
                    else jobs.launch {
                        val detail=runCatching { cinema.net.details(film) }.getOrNull() ?: return@launch
                        ensureActive()
                        val still=detail.episodes.find { it.id==episode?.id }?.image.orEmpty()
                        image(art,still.ifBlank { detail.background.ifBlank { detail.poster } },480)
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
        resume.forEach { add(it) }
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
        if(options.optBoolean("continueRow",true)) continueShelf(box,::feature)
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
                val rail=d.row()
                val viewport=HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled=false
                    addView(rail,WRAP,WRAP)
                }
                val shape=row.optString("style","Auto").takeUnless { it=="Auto" } ?: options.optString("aspect","Poster")
                val width=if(row.has("count")) ((box.width.takeIf { it>0 } ?: context.resources.displayMetrics.widthPixels)/row.optInt("count",5).coerceIn(1,12)-dp(30)).coerceAtLeast(dp(76))
                    else (dp(if(shape=="Landscape" || shape=="Compact")195 else 112)*row.factor("size")*options.factor("posterSize")).toInt()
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
                            slot.stack(text(title,18,true),14)
                            slot.stack(viewport,0)
                        }
                        if(batch.tiles.isEmpty() && batch.more) {
                            if(page<5)loadPage(page+1)
                            else slot.stack(text("No matching titles in $title"))
                            return@launch
                        }
                        if(update==null && (featured==null || id==featured))batch.tiles.firstNotNullOfOrNull { it.film }?.let(::feature)
                        fun add(from:Int) {
                            for(item in batch.tiles.drop(from).take(12)) {
                                val film=item.film
                                val station=item.station
                                val tile=card(width,true,shape)
                                val art=tile.getChildAt(0) as ImageView
                                if(shape=="Compact")art.visibility=View.GONE
                                (tile.getChildAt(2) as TextView).text=item.title
                                val badge=if(options.optBoolean("quality",true))Regex("(?i)\\b(4K|2160p|1080p|720p|UHD)\\b").find(item.title)?.value else null
                                (tile.getChildAt(3) as TextView).text=listOfNotNull(
                                    "✓".takeIf { station?.watched==true && options.optBoolean("watched",true) },
                                    badge,film?.rating?.takeIf { it.isNotBlank() && options.optBoolean("ratings",true) }?.let { "★ $it" },
                                    film?.year?.toString(),item.detail.takeIf(String::isNotBlank)).joinToString(" · ")
                                tile.bindProgress(item.title,film?.let(::movieFraction) ?: station?.movieFraction)
                                tile.isFocusable=true
                                val target=route.copy(focus=item.id,shelf=id,offset=page)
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
                                rail.addView(tile,LinearLayout.LayoutParams(width+dp(18),WRAP).apply { marginEnd=dp(12) })
                                if(!keepRail && tv && route.shelf==id && route.focus==item.id)tile.post { tile.requestFocus() }
                                if(shape!="Compact")tile.whenVisible {
                                    art.setImageDrawable(icon(if(station?.kind=="live") R.drawable.ic_live else R.drawable.ic_movie,secondary,28))
                                    val link=item.art?.takeIf(String::isNotBlank) ?: film?.let {
                                        (if(shape=="Landscape")it.background else "").ifBlank { it.poster }.ifBlank { "https://images.metahub.space/poster/small/${it.id}/img" }
                                    }
                                    if(link!=null && Cinemeta.art(link).isNotBlank())image(art,link,480)
                                    else if(station!=null && station.id>0) jobs.launch {
                                        val bitmap=runCatching {
                                            station.logo ?: model.artwork(home,listOf(station),null)[station.id]?.let { downloadArtwork(it,320) }
                                        }.getOrNull()
                                        ensureActive()
                                        if(bitmap!=null)art.setImageBitmap(bitmap)
                                    }
                                }
                            }
                            if(rail.isEmpty())return
                            fun next(){
                                if(from+12<batch.tiles.size)add(from+12)
                                else if(batch.more)loadPage(page+1)
                            }
                            if(route.shelf==id && (page<route.offset || batch.tiles.drop(from+12).any { it.id==route.focus }))rail.post { next() }
                            else rail.getChildAt((rail.childCount-3).coerceAtLeast(0)).whenVisible { next() }
                        }
                        add(0)
                    }
                }
                loadPage(0)
            }
            if(row.optString("source")=="list")listReloads.add(::start)
            slot.stack(skeleton(),0)
            if(row===rows.firstOrNull() || id==featured || route.shelf==id)start() else slot.whenVisible { start() }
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
        suspend fun shelf(slot:Int,title:String,page:CinemaNetwork.CatalogPage,step:Int,
                  more:suspend (Int)->CinemaNetwork.CatalogPage) {
            if(page.films.isEmpty()) return
            loadMovieBars(page.films)
            if(select==null) {
                box.removeView(loading)
                select=if(options.optBoolean("hero",true)) banner(hero,resume.firstOrNull()?.play?.film ?: page.films.first(),false) else ({ _:Film -> })
                if(hero==catalog) { catalog.removeView(box); catalog.stack(box,0) }
            }
            strip(slots[slot],title,page,select,step,more)
        }
        val progress=column()
        box.addView(progress,0)
        if(options.optBoolean("continueRow",true))continueShelf(progress) { select?.invoke(it) }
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
                    val list=cards.take(12).filter { it.match.matches(Regex("tt[0-9]{7,10}")) &&
                        it.kind in setOf(VideoKind.MOVIE,VideoKind.SHOW) }.map {
                        val seed=Film(it.match,it.title,it.kind==VideoKind.SHOW,it.year)
                        runCatching { cinema.net.details(seed) }.getOrDefault(seed)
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
        pages.doOnDetach { dialog.dismiss() }
    }

    private fun browse(target:CinemaRoute) = with(d) {
        val search=target.page=="Search"
        if(search) {
            val field=input(R.string.search_hint,limit=120).apply {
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
                scroll.layoutParams=LinearLayout.LayoutParams(MATCH,0,1f)
                while(pages.childCount>2) pages.removeViewAt(2)
                model.cinemaRoute=CinemaRoute("Search",query)
                if(query.isNotBlank()) results(route)
            }
            field.searchOnPause(::submit)
            field.setOnEditorActionListener { _,_,_ ->
                submit(field.text.toString().trim())
                context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(field.windowToken,0)
                true
            }
            pages.stack(field)
            if(!keepRail && target.focus==null) field.post { field.requestFocus() }
            if(target.query.isBlank()) return@with
        } else {
            pages.stack(row().apply {
                flex(button(target.genre.ifBlank { "Genre" }) {
                    choices("Genre",listOf("Any","Action","Adventure","Animation","Comedy","Crime","Documentary",
                        "Drama","Family","Fantasy","History","Horror","Mystery","Romance","Sci-Fi","Thriller","War","Western")) {
                        show(CinemaRoute(target.page,genre=if(it=="Any") "" else it))
                    }
                })
                flex(button(target.year?.toString() ?: "Year") {
                    choices("Year",listOf("Any")+(year downTo 1900).map(Int::toString)) {
                        show(CinemaRoute(target.page,year=it.toIntOrNull(),sort=target.sort))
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
    private data class GridPage(val key:CinemaRoute,val films:List<Film>,val offsets:List<Int>,
        val pending:Set<Boolean>,val offset:Int,var selected:Int=0,var top:Int=0)
    private val grids=mutableMapOf<String,GridPage>()

    private fun results(target:CinemaRoute) = with(d) {
        val search=target.page=="Search"
        val series=target.page=="Series"
        val results=column()
        pages.stack(results,0)
        val seen=mutableSetOf<String>()
        val key=target.copy(offset=0,focus=null)
        val saved=grids[target.page]?.takeIf { it.key==key }
        val pending=if(search) mutableSetOf(false,true) else mutableSetOf(series)
        val films=mutableListOf<Film>()
        val offsets=mutableListOf<Int>()
        var offset=saved?.offset ?: 0
        if(saved!=null) {
            films.addAll(saved.films)
            offsets.addAll(saved.offsets)
            films.mapTo(seen) { it.id }
            pending.retainAll(saved.pending)
        }
        val width=(dp(if(tv) 112 else if(wide) 122 else 96)*options.factor("posterSize")/options.factor("density")).toInt()
        val grid=GridView(context).apply {
            columnWidth=width+dp(18)
            numColumns=GridView.AUTO_FIT
            horizontalSpacing=dp(12)
            verticalSpacing=dp(12)
            stretchMode=GridView.STRETCH_COLUMN_WIDTH
            isVerticalScrollBarEnabled=false
            selector=control(Color.TRANSPARENT)
            setDrawSelectorOnTop(true)
            adapter=object:BaseAdapter() {
                override fun getCount()=films.size
                override fun getItem(position:Int)=films[position]
                override fun getItemId(position:Int)=position.toLong()
                override fun getView(position:Int,recycled:View?,parent:ViewGroup):View {
                    val tile=recycled as? LinearLayout ?: card(width,search)
                    poster(tile,films[position],search)
                    return tile
                }
            }
            setOnItemClickListener { _,_,index,_ ->
                val film=films[index]
                grids[target.page]?.apply {
                    selected=index
                    top=getChildAt(index-firstVisiblePosition)?.top ?: 0
                }
                show(target.copy(film=film,focus=film.id,offset=offsets[index]))
            }
        }
        suspend fun batch() {
            val wait=if(offset==0) skeleton() else null
            if(wait!=null) results.stack(wait)
            val added=mutableListOf<Film>()
            for(isShow in pending.toList()) {
                val page=try { cinema.net.page(isShow,target.query,target.genre,target.year,offset) }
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
            offset+=50
            if(films.isNotEmpty())grids[target.page]=GridPage(key,films,offsets,pending.toSet(),offset)
        }
        load(results) {
            if(saved==null)do { batch() } while(pending.isNotEmpty() && (offset<=target.offset || films.isEmpty()))
            if(films.isEmpty()) {
                if(results.isEmpty()) results.stack(text(context.getString(R.string.no_titles)))
                return@load
            }
            scroll.layoutParams=LinearLayout.LayoutParams(MATCH,WRAP)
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

    private fun detail(seed:Film) = with(d) {
        val box=column()
        pages.stack(box,0)
        val select=banner(box,seed,true)
        if(!seed.series) {
            var watched=movieFraction(seed)==1f
            val change=button(context.getString(if(watched)R.string.mark_unwatched else R.string.mark_watched)) {}
            change.setOnClickListener {
                val value=!watched
                mark(listOf(CatalogPlay(seed,null)),value) {
                    watched=value
                    if(value)movieBars[seed.id]=1f else movieBars.remove(seed.id)
                    change.setText(if(value)R.string.mark_unwatched else R.string.mark_watched)
                    select(route.film ?: seed)
                }
            }
            box.stack(change)
        }
        val waiting=skeleton(lines=true)
        box.stack(waiting)
        load(box) {
            val film=try { cinema.net.details(seed) } finally { box.removeView(waiting) }
            select(film)
            if(film.credits.isNotBlank()) box.stack(text(film.credits))
            if(!film.series) return@load
            val history=runCatching { model.episodeProgress(film) }.getOrDefault(emptyMap()).toMutableMap()
            currentCoroutineContext().ensureActive()
            val seasons=film.episodes.map { it.season }.filter { it>0 }.distinct()
            if(seasons.isEmpty()) { box.stack(text("No episode information available")); return@load }
            fun rail(line:LinearLayout)=HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled=false
                isFocusable=false
                addView(line,WRAP,WRAP)
                pages.stack(this,10)
            }
            val tabs=row()
            val seasonBar=rail(tabs)
            val cards=row().apply { gravity=Gravity.TOP }
            val episodeBar=rail(cards)
            val bulk=button("Season options") {}
            pages.stack(bulk,6)
            var visibleSeason:Int?=null
            fun selectSeason(season:Int) {
                if(visibleSeason==season)return
                visibleSeason=season
                model.cinemaRoute=route.copy(season=season)
                for(i in seasons.indices) {
                    val tab=tabs.getChildAt(i) as Button
                    val active=seasons[i]==season
                    tab.setTextColor(if(active) context.getColor(R.color.text) else textColor)
                    tab.background=control(if(active) context.getColor(R.color.violet) else surface)
                    if(active) tab.post { seasonBar.scrollTo(tab.left,0) }
                }
                cards.removeAllViews()
                episodeBar.scrollTo(0,0)
                val episodes=film.episodes.filter { it.season==season }
                bulk.text=context.getString(R.string.season_progress,season,episodes.count { history[it.id]==1f },episodes.size)
                bulk.setOnClickListener {
                    AlertDialog.Builder(context).setTitle("Season $season")
                        .setItems(arrayOf("Mark season watched","Mark season unwatched")) { _,which ->
                            val watched=which==0
                            AlertDialog.Builder(context)
                                .setMessage("Mark ${episodes.size} episodes as ${if(watched)"watched" else "unwatched"}? This clears their resume points.")
                                .setNegativeButton(android.R.string.cancel,null)
                                .setPositiveButton(if(watched)R.string.mark_watched else R.string.mark_unwatched) { _,_ ->
                                    mark(episodes.map { CatalogPlay(film,it) },watched) {
                                        for(ep in episodes)if(watched)history[ep.id]=1f else history.remove(ep.id)
                                        select(film)
                                        if(visibleSeason==season) { visibleSeason=null;selectSeason(season);bulk.requestFocus() }
                                    }
                                }.show()
                        }.show()
                }
                val width=dp(if(wide) 240 else 208)
                fun chunk(start:Int) {
                    for(ep in episodes.drop(start).take(16)) {
                        val still=ImageView(context).apply {
                            scaleType=ImageView.ScaleType.CENTER_CROP
                            background=control()
                            clipToOutline=true
                        }
                        val point=resume.firstOrNull { it.play.film.id==film.id && it.play.episode?.id==ep.id }
                        val fraction=history[ep.id] ?: point?.fraction
                        val tile=column().apply {
                            foreground=control(Color.TRANSPARENT)
                            contentDescription="Episode ${ep.number} · ${ep.title}"+fraction.watchLabel()
                            isFocusable=true
                            setOnClickListener { watch(film,ep) }
                            setPadding(dp(9),dp(9),dp(9),dp(9))
                            addView(still,MATCH,width*9/16)
                            addView(watchMeter(fraction),MATCH,dp(4))
                            stack(text("${ep.number}   ${ep.title}",15,true).apply {
                                maxLines=1; ellipsize=TextUtils.TruncateAt.END
                            },2)
                            if(point!=null) stack(text("Resume · ${point.elapsed}",13,true).apply { setTextColor(accent) },0)
                            stack(text(listOf(ep.date,ep.description).filter(String::isNotBlank).joinToString(" · "),13).apply {
                                maxLines=2; ellipsize=TextUtils.TruncateAt.END
                            },0)
                        }
                        val change=button(context.getString(if(fraction==1f)R.string.mark_unwatched else R.string.mark_watched)) {}
                        change.setOnClickListener {
                            val watched=history[ep.id]!=1f
                            mark(listOf(CatalogPlay(film,ep)),watched) {
                                if(watched)history[ep.id]=1f else history.remove(ep.id)
                                change.setText(if(watched)R.string.mark_unwatched else R.string.mark_watched)
                                tile.getChildAt(1).showFraction(history[ep.id])
                                tile.contentDescription="Episode ${ep.number} · ${ep.title}"+history[ep.id].watchLabel()
                                if(point!=null)tile.getChildAt(3).isVisible=false
                                bulk.text=context.getString(R.string.season_progress,season,episodes.count { history[it.id]==1f },episodes.size)
                                select(film)
                            }
                        }
                        tile.setOnLongClickListener { change.performClick() }
                        cards.addView(column().apply { stack(tile,0);stack(change,6) },
                            LinearLayout.LayoutParams(width,WRAP).apply { marginEnd=dp(14) })
                        tile.whenVisible { image(still,ep.image,480) }
                    }
                    if(start+16<episodes.size) cards.getChildAt(cards.childCount-2).whenVisible { chunk(start+16) }
                }
                chunk(0)
                episodesTarget=(cards.getChildAt(0) as? ViewGroup)?.getChildAt(0)
            }
            for(season in seasons) tabs.addView(button("Season $season") { selectSeason(season) }.apply {
                setOnFocusChangeListener { _,focused -> if(focused && !isInTouchMode)selectSeason(season) }
            },
                LinearLayout.LayoutParams(WRAP,WRAP).apply { marginEnd=dp(8) })
            val saved=resume.firstOrNull { it.play.film.id==film.id }?.play?.episode
            selectSeason((route.season ?: saved?.season)?.takeIf { it in seasons } ?: seasons.first())
            model.requestedEpisode?.let { target ->
                model.requestedEpisode=null
                val preferred=model.nextProvider
                model.nextProvider=null
                film.episodes.find { it.id==target.id }?.let { watch(film,it,preferred) }
            }
        }
    }

    private fun watch(film:Film,ep:Installment?,preferred:WatchTab?=null):Unit=with(d) {
        val manageSources: (() -> Unit)? = if (home.member.canImport) {
            { model.settings(context.getString(R.string.settings_sources)) }
        } else null
        val picker = SourcePicker(d, ep?.title ?: film.title, manageSources) { watch(film, ep) }
        val dialog=picker.dialog
        // Coalesce bursts from large catalogs without delaying the first playable result.
        var latest=emptyList<WatchOption>()
        val publish=Runnable { if(dialog.isShowing)picker.show(latest) }
        var scheduled=false
        val job=jobs.launch {
            val request=launch(Dispatchers.IO) {
                val result=try {
                    cinema.watch(film,ep,order={ tabs -> withContext(Dispatchers.Main) { picker.order(tabs) } },status={ step,state ->
                        withContext(Dispatchers.Main) { picker.status(step,state) }
                    }) { choices ->
                        withContext(Dispatchers.Main) {
                            val same=preferred?.let { tab -> choices.firstOrNull { it.tab==tab } }
                            if(same!=null && dialog.isShowing && !picker.interacted) {
                                dialog.dismiss()
                                same.play()
                            } else {
                                val first=latest.isEmpty()
                                latest=choices
                                if(first)picker.show(choices)
                                else if(!scheduled) {
                                    scheduled=true
                                    pages.postOnAnimation {
                                        scheduled=false
                                        publish.run()
                                    }
                                }
                            }
                        }
                    }
                } catch (_:Exception) { ensureActive(); WatchResult(emptyList(),true) }
                withContext(Dispatchers.Main) { publish.run(); picker.finish(result.partial) }
            }
            request.join()
        }
        picker.onDismiss = { job.cancel() }
        pages.doOnDetach { dialog.dismiss() }
    }
}
