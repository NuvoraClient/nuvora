package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.view.isVisible
import androidx.core.graphics.drawable.toDrawable
import kotlinx.coroutines.*

internal data class CinemaRoute(val page:String="Home",val query:String="",val genre:String="",val year:Int?=null,
    val offset:Int=0,val sort:String="Popular",val film:Film?=null,val season:Int?=null,val focus:String?=null)

internal class CinemaPane(private val d:Design,private val model:LibraryModel,private val home:Screen.Home,
    private val pages:LinearLayout,private val dashboard:LinearLayout,private val catalog:LinearLayout,
    private val pinned:LinearLayout,private val scroll:ScrollView) {
    var onDestination:(String)->Unit={}
    private val lifetime=MainScope()
    private var jobs=MainScope()
    private lateinit var cinema:Cinema
    private var spotlight:Job?=null
    private val route get()=model.cinemaRoute
    private val year=java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
    private val hero get()=if(d.tv) pinned else catalog
    private val back:()->Boolean={
        when {
            route.film!=null -> { show(route.copy(film=null,season=null)); true }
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
            lifetime.launch {
                try {
                    cinema=model.cinema(home)
                    show(route)
                    if(route.page!="Home") launch(Dispatchers.IO) { runCatching { cinema.update() } }
                } catch (_:Exception) {
                    ensureActive()
                    with(d) { catalog.stack(text("Catalog offline · Library and Live TV are still available")) }
                }
            }
        }
    }

    fun go(page:String) = show(CinemaRoute(page))

    private fun show(target:CinemaRoute) {
        model.cinemaRoute=target
        onDestination(target.page)
        if(!::cinema.isInitialized) {
            if(target.page=="Library") model.search("","")
            return
        }
        jobs.cancel()
        jobs=MainScope()
        pages.removeAllViews()
        pinned.removeAllViews()
        catalog.removeAllViews()
        scroll.scrollTo(0,0)
        with(d) {
            if(target.film==null && target.page=="Home") {
                pages.stack(dashboard,0)
                dashboard.getChildAt(1).isVisible=true
                landing()
            } else {
                val bar=row()
                val up=button("‹  Back") { back() }
                bar.addView(up)
                bar.flex(text(target.film?.title ?: target.page,20,true).apply { maxLines=1 },gap=14)
                pages.stack(bar,0)
                if (tv) up.post { up.requestFocus() }
                when {
                    target.film!=null -> detail(target.film)
                    target.page=="Library" -> library()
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
        if(url.isBlank()) return
        view.tag=url
        jobs.launch {
            val result=runCatching { cinema.net.image(url,size) }.getOrNull()
            ensureActive()
            if(view.tag==url && result!=null) {
                view.scaleType=ImageView.ScaleType.CENTER_CROP
                view.setImageBitmap(result)
            }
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
        val heading=copy(if(wide) 32 else 26,if(tv && !detail) 1 else 2,true)
        val specs=copy(13,if(tv && !detail) 1 else 2,true).apply { setTextColor(context.getColor(R.color.highlight)) }
        val plot=copy(14,if(detail) 5 else 2)
        var current=initial
        val primary=button("Watch",true) {
            when {
                current.series && detail -> {
                    val season=pages.getChildAt(2)
                    if(season!=null) {
                        scroll.scrollTo(0,season.top)
                        val first=pages.getChildAt(3) ?: season
                        if(first.isInTouchMode) first.requestFocusFromTouch() else first.requestFocus()
                    }
                }
                current.series -> show(route.copy(film=current))
                else -> watch(current,null)
            }
        }
        val save=button("+ List") {
            val card=current.card()
            load(box) {
                val enabled=withContext(Dispatchers.IO) {
                    val store=cinema.index.discover
                    val value=WATCHLIST !in store.membership(card)
                    store.set(card,WATCHLIST,value)
                    value
                }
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
            stack(heading,0)
            stack(specs,0)
            stack(plot,2)
            stack(row().apply {
                addView(primary)
                addView(save,LinearLayout.LayoutParams(WRAP,WRAP).apply { marginStart=dp(8) })
                if(!detail) addView(button("Info") { show(route.copy(film=current)) },
                    LinearLayout.LayoutParams(WRAP,WRAP).apply { marginStart=dp(8) })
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
        fun select(film:Film) {
            current=film
            heading.text=film.title
            specs.text=listOfNotNull(film.year?.toString(),film.rating.takeIf { it.isNotBlank() }?.let { "★ $it" },
                film.runtime,film.genres).filter(String::isNotBlank).joinToString("   ·   ")
            plot.text=film.description
            primary.text=if(film.series) "Episodes" else "▶  Watch"
            backdrop.tag=null
            backdrop.setImageDrawable(null)
            image(backdrop,film.background.ifBlank { film.poster },1200)
            save.setText(R.string.save_short)
            spotlight?.cancel()
            spotlight=jobs.launch {
                val saved=runCatching { withContext(Dispatchers.IO) { cinema.index.discover.membership(film.card()) } }.getOrNull()
                if(current==film && saved?.contains(WATCHLIST)==true) save.setText(R.string.saved_short)
            }
        }
        select(initial)
        if(tv && (detail || route.focus==null)) primary.post { primary.requestFocus() }
        return@with ::select
    }

    private fun strip(box:LinearLayout,title:String,rows:List<Film>,select:((Film)->Unit)?=null) = with(d) {
        if(rows.isEmpty()) return@with
        if(title.isNotEmpty()) box.stack(text(title,18,true),14)
        val line=row()
        rows.forEach { film ->
            val poster=ImageView(context).apply {
                setImageDrawable(icon(if(film.series) R.drawable.ic_episode else R.drawable.ic_movie,secondary,28))
                scaleType=ImageView.ScaleType.CENTER
                background=control()
                clipToOutline=true
            }
            val width=dp(if(tv) 112 else if(wide) 123 else 106)
            val card=column().apply {
                isFocusable=true
                foreground=control(Color.TRANSPARENT)
                setPadding(dp(4),dp(4),dp(4),dp(4))
                addView(poster,width,width*3/2)
                stack(text(film.title,13,true).apply { maxLines=1; ellipsize=TextUtils.TruncateAt.END },0)
                contentDescription=film.title
                setOnClickListener { show(route.copy(film=film,focus=film.id)) }
                setOnFocusChangeListener { _,focused ->
                    if(focused) {
                        model.cinemaRoute=route.copy(focus=film.id)
                        select?.invoke(film)
                    }
                }
            }
            line.addView(card,LinearLayout.LayoutParams(width+dp(8),WRAP).apply { marginEnd=dp(6) })
            if(tv && film.id==route.focus) card.post { card.requestFocus() }
            image(poster,film.poster,340)
        }
        box.stack(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled=false; addView(line) },0)
    }

    private fun landing() = with(d) {
        val box=column()
        catalog.stack(box,0)
        val personal=column()
        val slots=List(5) { column().also { box.stack(it,0) } }
        box.addView(personal,3)
        fun localStrip(title:String,cards:List<Card>) {
            if(cards.isEmpty()) return
            val line=row()
            for(card in cards) line.addView(button(card.title) { model.openCard(card) }.apply {
                maxLines=2
                ellipsize=TextUtils.TruncateAt.END
                gravity=Gravity.START or Gravity.CENTER_VERTICAL
            },LinearLayout.LayoutParams(dp(198),dp(86)).apply { marginEnd=dp(10) })
            personal.stack(text(title,18,true),14)
            personal.stack(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled=false; addView(line) },0)
        }
        load(personal) {
            val watched=(home.shelves.history+home.shelves.recent).filter { it.watched && it.kind=="episode" }
            val (episodes,suggestions)=withContext(Dispatchers.IO) {
                cinema.update()
                watched.mapNotNull { cinema.index.nextEpisode(it.id) }.distinctBy { it.id }
                    .filter { next -> watched.none { it.title==next.title } } to
                    cinema.index.browse(Criteria(),0,recommend=true)
            }
            localStrip("Next episodes",episodes.take(8))
            localStrip("Recommended for you",suggestions.take(8))
        }
        var select:((Film)->Unit)?=null
        fun shelf(slot:Int,title:String,list:List<Film>) {
            if(list.isEmpty()) return
            if(select==null) {
                dashboard.getChildAt(1).isVisible=false
                select=banner(hero,list.first(),false)
                if(hero==catalog) { catalog.removeView(box); catalog.stack(box,0) }
            }
            strip(slots[slot],title,list.take(12),select)
        }
        var remaining=4
        for(i in 0..3) load(slots[i+1]) {
            val list=runCatching { cinema.net.titles(i%2==1,year=year.takeIf { i>=2 }) }.getOrDefault(emptyList())
            currentCoroutineContext().ensureActive()
            if(--remaining==0 && list.isEmpty() && select==null) {
                box.stack(button("Catalog unavailable · Retry") { go("Home") })
            }
            shelf(i+1,listOf("Popular movies","Popular series","New movies","New series")[i],list)
        }
        load(slots[0]) {
            val cards=withContext(Dispatchers.IO) { cinema.index.discover.picks(WATCHLIST,0) }
            val list=cards.filter { it.match.startsWith("tt") && it.kind in setOf(VideoKind.MOVIE,VideoKind.SHOW) }
                .take(10).mapNotNull { runCatching { cinema.net.details(Film(it.match,it.title,it.kind==VideoKind.SHOW,it.year)) }.getOrNull() }
            currentCoroutineContext().ensureActive()
            shelf(0,"My list",list)
        }
    }

    private fun choices(title:String,options:List<String>,pick:(String)->Unit) {
        val dialog=AlertDialog.Builder(d.context).setTitle(title).setItems(options.toTypedArray()) { _,i -> pick(options[i]) }.show()
        pages.doOnDetach { dialog.dismiss() }
    }

    private fun browse(target:CinemaRoute) = with(d) {
        val search=target.page=="Search"
        val series=target.page=="Series"
        if(search) {
            val field=input(R.string.search_hint,limit=120).apply { setText(target.query) }
            fun submit()=show(target.copy(query=field.text.toString().trim(),offset=0,focus=null))
            field.imeOptions=EditorInfo.IME_ACTION_SEARCH
            field.setOnEditorActionListener { _,_,_ -> submit(); true }
            pages.stack(row().apply { flex(field); addView(button("Search",true) { submit() }) })
            if(target.query.isBlank()) { field.post { field.requestFocus() }; return@with }
        } else {
            pages.stack(row().apply {
                flex(button(if(target.sort=="Library") "All titles" else "In library",target.sort=="Library") {
                    show(CinemaRoute(target.page,sort=if(target.sort=="Library") "Popular" else "Library"))
                })
                if(target.sort!="Library") flex(button(target.genre.ifBlank { "Genre" }) {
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
                if(target.sort!="Library") flex(button(target.sort) {
                    choices("Sort this page",listOf("Popular","Rating","Newest","A–Z")) {
                        show(target.copy(sort=it,offset=0,focus=null))
                    }
                },gap=6)
            })
        }
        val results=column()
        pages.stack(results)
        val wait=text("Loading…")
        results.stack(wait)
        load(results) {
            var more=false
            if(target.sort!="Library") {
                for(isShow in if(search) listOf(false,true) else listOf(series)) {
                    val list=try { cinema.net.titles(isShow,target.query,target.genre,target.year,target.offset) }
                    catch (e:CancellationException) { throw e }
                    catch (_:Exception) {
                        results.stack(button("Catalog unavailable · Retry") { show(target) })
                        continue
                    }
                    val sorted=when(target.sort) {
                        "Rating" -> list.sortedByDescending { it.rating.toDoubleOrNull() }
                        "Newest" -> list.sortedByDescending { it.year }
                        "A–Z" -> list.sortedBy { it.title }
                        else -> list
                    }
                    if(list.size>=50) more=true
                    sorted.take(50).chunked(10).forEachIndexed { i,films ->
                        strip(results,if(i==0 && search) (if(isShow) "Series" else "Movies") else "",films)
                    }
                }
            }
            if(search || target.sort=="Library") {
                val cards=withContext(Dispatchers.IO) {
                    cinema.update()
                    cinema.index.browse(Criteria(text=target.query,year=target.year,
                        kind=if(search) null else if(series) VideoKind.SHOW else VideoKind.MOVIE),target.offset)
                }
                if(cards.isNotEmpty()) results.stack(text("In your library",18,true))
                cards.take(UNIFIED_PAGE).forEach { card -> results.stack(button(card.title) { model.openCard(card) }) }
                if(cards.size>UNIFIED_PAGE) more=true
                if(series || search) {
                    val shows=withContext(Dispatchers.IO) { cinema.shows(target.query,target.offset,if(search) 50 else UNIFIED_PAGE) }
                    val limit=if(search) 50 else UNIFIED_PAGE
                    val groups=shows.groupBy { it.playlist }
                    if(groups.values.any { it.size>=if(search) 50 else UNIFIED_PAGE+1 }) more=true
                    for(show in groups.values.flatMap { it.take(limit) }) {
                        val title=button("${show.title} · ${show.category}") {
                            load(results) {
                                wait.isVisible=true
                                wait.setText(R.string.loading_episodes)
                                withContext(Dispatchers.IO) { cinema.open(show) }
                                model.search("episode",show.title.take(120))
                            }
                        }
                        results.stack(title)
                        show.poster?.let { url ->
                            jobs.launch {
                                val art=runCatching { downloadArtwork(url,200) }.getOrNull() ?: return@launch
                                val drawable=art.toDrawable(context.resources)
                                drawable.setBounds(0,0,dp(45),dp(68))
                                title.setCompoundDrawablesRelative(drawable,null,null,null)
                                title.compoundDrawablePadding=dp(12)
                            }
                        }
                    }
                }
            }
            wait.isVisible=results.childCount==1
            wait.setText(R.string.no_titles)
            val step=if(target.sort=="Library") UNIFIED_PAGE else 50
            results.stack(row().apply {
                if(target.offset>0) flex(button("Previous") { show(target.copy(offset=target.offset-step,focus=null)) })
                if(more) flex(button("Next") { show(target.copy(offset=target.offset+step,focus=null)) })
            })
        }
    }

    private fun library() = with(d) {
        pages.stack(button("Browse all media") { model.search("","") })
        pages.stack(button("My list and collections",click=model::openDiscover))
        pages.stack(button("Versions and metadata",click=model::openUnified))
        pages.stack(button("Favorites") { model.search("favorites","") })
        pages.stack(button("History") { model.search("history","") })
        if(home.member.canImport) pages.stack(button("Playlists",click=model::playlists))
        load(pages) {
            val cards=withContext(Dispatchers.IO) {
                cinema.update()
                cinema.index.browse(Criteria(),0,recommend=true)
            }
            if(cards.isNotEmpty()) pages.stack(text("Recommended from your library",18,true))
            cards.take(10).forEach { card -> pages.stack(button(card.title) { model.openCard(card) }) }
        }
    }

    private fun detail(seed:Film) = with(d) {
        val box=column()
        pages.stack(box,0)
        val select=banner(box,seed,true)
        if(seed.series) load(box) { withContext(Dispatchers.IO) { cinema.expand(seed) } }
        load(box) {
            val film=cinema.net.details(seed)
            select(film)
            if(film.credits.isNotBlank()) box.stack(text(film.credits))
            if(!film.series) return@load
            val seasons=film.episodes.map { it.season }.distinct()
            val season=route.season ?: seasons.firstOrNull { it>0 } ?: seasons.firstOrNull()
            if(season==null) { box.stack(text("No episode information available")); return@load }
            pages.stack(button("Season $season  ▾") {
                choices(film.title,seasons.map { "Season $it" }) { show(route.copy(season=it.substringAfterLast(' ').toInt())) }
            })
            val episodes=film.episodes.filter { it.season==season }
            fun chunk(start:Int) {
                for(ep in episodes.drop(start).take(30)) {
                    val still=ImageView(context).apply { scaleType=ImageView.ScaleType.CENTER_CROP }
                    image(still,ep.image,320)
                    pages.stack(row().apply {
                        background=control()
                        contentDescription="Episode ${ep.number} · ${ep.title}"
                        isFocusable=true
                        descendantFocusability=android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        setOnClickListener { watch(film,ep) }
                        addView(still,dp(if(wide) 160 else 98),dp(if(wide) 90 else 64))
                        flex(column().apply {
                            stack(text("${ep.number}   ${ep.title}",15,true),0)
                            stack(text(listOf(ep.date,ep.description).filter(String::isNotBlank).joinToString(" · "),13).apply {
                                maxLines=2; ellipsize=TextUtils.TruncateAt.END
                            },0)
                        },gap=12)
                    })
                }
                if(start+30<episodes.size) pages.stack(button("More episodes") {
                    pages.removeViewAt(pages.childCount-1)
                    chunk(start+30)
                })
            }
            chunk(0)
        }
    }

    private fun watch(film:Film,ep:Installment?):Unit=with(d) {
        val list=column()
        val message=text("Checking library and linked sources…")
        list.setPadding(dp(18),0,dp(18),dp(12))
        list.stack(message)
        val dialog=AlertDialog.Builder(context).setTitle(ep?.title ?: film.title).setView(scroll(list))
            .setNegativeButton(android.R.string.cancel,null).show()
        val job=jobs.launch {
            var shown=0
            val result=try {
                withContext(Dispatchers.IO) {
                    cinema.watch(film,ep) { choices ->
                        withContext(Dispatchers.Main) {
                            for (choice in choices.drop(shown)) {
                                val first=shown++==0
                                list.stack(button(choice.label,first) { dialog.dismiss(); choice.play() }.apply {
                                    if(first && tv) post { requestFocus() }
                                })
                            }
                        }
                    }
                }
            } catch (_:Exception) { ensureActive(); WatchResult(emptyList(),true) }
            message.text=when {
                result.partial -> "Some sources couldn’t be checked"
                result.choices.isEmpty() -> "Unavailable in your sources"
                else -> "Choose where to watch"
            }
            if(result.partial) list.stack(button("Retry") { dialog.dismiss(); watch(film,ep) })
        }
        dialog.setOnDismissListener { job.cancel() }
        pages.doOnDetach { dialog.dismiss() }
    }
}
