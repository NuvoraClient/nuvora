package dev.nuvora.player

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils.TruncateAt
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.view.ViewTreeObserver
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.graphics.drawable.toDrawable
import kotlinx.coroutines.*

private val swatches = intArrayOf(R.color.tile_cobalt, R.color.tile_ember, R.color.tile_sea,
    R.color.tile_orchid, R.color.violet, R.color.tile_forest)

private fun TextView.linesAtMost(count: Int) {
    maxLines = count
    ellipsize = TruncateAt.END
}

internal fun Design.category(title: Title): String {
    val index = when (title.kind) {
        "live" -> 1
        "vod" -> 2
        "episode" -> 3
        "radio" -> 4
        else -> 0
    }
    val category = context.resources.getStringArray(R.array.categories)[index]
    return if (title.canResume && title.watched && options.optBoolean("watched",true)) context.getString(R.string.watched_category, category) else category
}

private fun Design.tile(item: Title, click: () -> Unit): LinearLayout {
    val symbol = when (item.kind) {
        "live" -> R.drawable.ic_live
        "radio" -> R.drawable.ic_radio
        "episode" -> R.drawable.ic_episode
        else -> R.drawable.ic_movie
    }
    val tint = context.getColor(swatches[item.id % swatches.size])
    val white = context.getColor(R.color.text)
    val caption = if (item.canResume && item.watched && options.optBoolean("watched",true)) context.getString(R.string.watched)
        else if (item.canResume && item.seconds > 0) DateUtils.formatElapsedTime(item.seconds.toLong())
        else item.duration?.let { DateUtils.formatElapsedTime(it.toLong()) } ?: item.group.ifBlank { category(item) }
    return column().apply {
        isFocusable = true
        setOnClickListener { click() }
        background = GradientDrawable(GradientDrawable.Orientation.TR_BL,
            intArrayOf(tint, context.getColor(R.color.sky_night))).apply { cornerRadius = dp(12).toFloat() }
        foreground = control(Color.TRANSPARENT)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        flex(text("", 12).apply {
            gravity = Gravity.TOP
            setCompoundDrawablesRelative(item.logo?.let { logoDrawable(it, 24) } ?: icon(symbol, white, 24), null,
                if (item.favorite) icon(R.drawable.ic_heart_filled, white, 17) else null, null)
            setPadding(0,0,0,0)
        })
        stack(text(item.title, 15, true).apply {
            setTextColor(white)
            linesAtMost(2)
            setPadding(0,0,0,0)
        }, 0)
        stack(text(caption, 12).apply {
            setTextColor(white)
            linesAtMost(1)
            setPadding(0,0,0,0)
        }, 3)
        val fraction = item.movieFraction
        if (fraction != null) addView(watchMeter(fraction), MATCH, dp(4))
        contentDescription = listOf(item.title, category(item), caption).distinct().joinToString(", ") + fraction.watchLabel()
    }
}

internal fun homeView(
    design: Design, state: Screen.Home, model: LibraryModel, actions: (Title) -> Unit, recordings:()->Unit,
    account: () -> Unit
): View = with(design) {
    val shelves = state.shelves
    val content = column()
    val scroll = scroll(content).apply {
        // A fill-viewport remeasure lets a MATCH_PARENT backdrop consume the space for episode rows.
        isFillViewport=false
        isVerticalScrollBarEnabled=false
    }
    val targets = mutableMapOf<String, View>()
    val tiles=mutableMapOf<Int,MutableList<LinearLayout>>()
    val side = wide
    val right=options.optString("side")=="Right"
    val inset = dp(if (tv) 24 else 16)
    val intent = model.homeFocus
    val offset = model.homeOffset

    fun View.remember(key: String) {
        targets[key] = this
        id = View.generateViewId()
        setOnFocusChangeListener { _, focused -> if (focused) model.homeFocus = key }
    }
    fun nav(label: Int, symbol: Int, compact: Boolean = false, go: () -> Unit) =
        button(context.getString(label), click = go).apply {
            val color = textColor
            background = control(Color.TRANSPARENT)
            setTextColor(color)
            val glyph = icon(symbol, color, if (compact) 22 else 20)
            setCompoundDrawablesRelative(if (compact) null else glyph, if (compact) glyph else null, null, null)
            compoundDrawablePadding = dp(if (compact) 4 else 12)
            textSize = if (compact) 12f else if (tv) 17f else 15f
            val pad = dp(if (compact) 2 else 12)
            setPadding(pad,dp(7),pad,dp(7))
            gravity = if (compact) Gravity.CENTER else Gravity.CENTER_VERTICAL or Gravity.START
            remember("nav-$label")
        }
    val rail = if (side) column() else row()
    val destinations=mutableMapOf<String,Button>()
    fun destination(label: Int, symbol: Int, go: () -> Unit): Button {
        val tab = nav(label,symbol,!side,go)
        destinations[context.getString(label)]=tab
        if (side) rail.stack(tab, 3) else if(options.itemsFor("navigation").size>5)rail.addView(tab,dp(90),WRAP) else rail.flex(tab)
        return tab
    }
    val catalog=column()
    val dashboard=column()
    val pages=column()
    val pinned=column()
    val results=FrameLayout(context).apply { visibility=View.GONE }
    val scenery = FrameLayout(context)
    val pane=CinemaPane(design,model,state,pages,dashboard,catalog,pinned,scroll,results,scenery)
    val area=column().apply {
        flex(scroll)
        flex(results)
    }
    val search = nav(R.string.search,R.drawable.ic_search) { pane.go("Search") }
    val settings = nav(R.string.settings,R.drawable.ic_settings,go=account).apply {
        contentDescription=context.getString(R.string.account_menu,state.member.profileName ?: state.member.name)
    }
    if (side) {
        rail.stack(brand(),0)
        rail.stack(search,12)
    } else {
        search.text = ""
        search.contentDescription = context.getString(R.string.search)
        content.stack(row().apply {
            flex(brand())
            addView(search)
            addView(settings)
        },0)
    }
    val destinationsById=mutableMapOf<String,Button>()
    val entries=(options.optJSONArray("navigation") ?: model.defaultNavigation()).objectsList()
    for(entry in entries.filterNot { it.optBoolean("hidden") }) {
        val page=entry.optString("page")
        val tab=when(page) {
            "home" -> destination(R.string.home,R.drawable.ic_home) { pane.go("Home") }
            "movies" -> destination(R.string.movies,R.drawable.ic_movie) { pane.go("Movies") }
            "series" -> destination(R.string.series,R.drawable.ic_episode) { pane.go("Series") }
            "live" -> destination(R.string.live_tv,R.drawable.ic_live) { model.enterLive() }
            "list" -> destination(R.string.save_short,R.drawable.ic_heart) { model.openDiscover(Section.SAVED) }
            "favorites" -> destination(R.string.favorites,R.drawable.ic_heart) { model.search("favorites","") }
            "recordings" -> destination(R.string.recordings,R.drawable.ic_history,recordings)
            "group" -> destination(R.string.playlists,R.drawable.ic_playlists) { model.enterLive(entry.optJSONObject("scope")?.guidePosition()) }
            "addon" -> destination(R.string.addons,R.drawable.ic_library) { pane.openCatalog(entry.optString("ref")) }
            else -> continue
        }
        if(page=="group" || page=="addon")tab.remember("shortcut-"+entry.getString("id"))
        tab.text=entry.optString("title",tab.text.toString())
        tab.contentDescription=tab.text
        tab.tag="destination:$page"
        destinationsById[page]=tab
    }
    settings.tag="destination:settings"
    search.tag="destination:search"
    destinationsById["search"]=search
    val home=destinationsById["home"] ?: destination(R.string.home,R.drawable.ic_home) { pane.go("Home") }
    if(model.startedScope!=model.uiScope) {
        model.startedScope=model.uiScope
        if(model.cinemaRoute==CinemaRoute()) {
            val start=options.optString("startup","home")
            if(start!="home")scroll.post {
                if(scroll.isAttachedToWindow && model.screen.value===state)destinationsById[start]?.performClick()
            }
        }
    }
    pane.homeId=home.id
    if (side) rail.stack(settings,12)
    settings.setOnLongClickListener { model.settings(context.getString(R.string.settings_profiles)); true }
    content.stack(pages,0)
    pages.stack(dashboard,0)
    dashboard.stack(catalog,0)
    val body=dashboard

    fun shelf(title: Int, kind: String, items: List<Title>) {
        if (items.isEmpty()) return
        val section = context.getString(title)
        val heading=row().apply {
            flex(text(section,18,true))
            addView(button(context.getString(R.string.more_titles)) { model.search(kind,"") }.apply {
                remember("all-$title")
                textSize = if (tv) 15f else 13f
                setTextColor(accent)
                background = control(Color.TRANSPARENT)
                contentDescription = context.getString(R.string.open_section,section)
            })
        }
        body.stack(heading,12)
        val strip = row()
        items.forEachIndexed { index, item ->
            val card = tile(item) { actions(item) }
            card.enableWatchedMenu(item, model)
            tiles.getOrPut(item.id) { mutableListOf() }.add(card)
            card.remember("$title-${item.id}")
            strip.addView(card, LinearLayout.LayoutParams(dp(if (wide) 204 else 159),
                dp(if (tv) 139 else 128)).apply { if (index > 0) marginStart = dp(12) })
        }
        body.stack(carousel(heading).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip, WRAP, WRAP)
        },2)
    }
    if(!options.has("shelves") && !options.has("heroRow")) {
    shelf(R.string.live_history,"liveHistory",shelves.liveHistory)
    shelf(R.string.favorites,"favorites",shelves.favorites)
    shelf(R.string.history,"history",shelves.history)
    }
    content.setPadding(0,0,0,inset)
    scroll.setOnScrollChangeListener { _,_,y,_,_ -> model.homeOffset = y }
    scroll.post {
        if (!scroll.isAttachedToWindow) return@post
        scroll.scrollTo(0,offset)
        if (tv || !scroll.isInTouchMode) {
            val target = targets[intent] ?: home
            if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
            target.requestRectangleOnScreen(Rect(0,0,target.width,target.height),true)
        }
    }
    destinations["Search"]=search
    pane.focusRail={
        !rail.hasFocus() && destinations[model.cinemaRoute.page]?.requestFocus()==true
    }
    pane.onDestination={ page ->
        for((name,tab) in destinations) {
            val color=if(name==page) accent else textColor
            tab.isSelected = name == page
            tab.background=control(if(name==page) surface else Color.TRANSPARENT)
            tab.setTextColor(if(tv && options.optBoolean("expand",true) && !rail.hasFocus())Color.TRANSPARENT else color)
            tab.compoundDrawablesRelative.forEach { it?.setTint(color) }
        }
    }
    pane.onDestination(model.cinemaRoute.page)
    scroll.doOnAttach {
        val scope=MainScope()
        scroll.doOnDetach { scope.cancel() }
        val items=(shelves.liveHistory+shelves.favorites+shelves.history).distinctBy { it.id }
        scope.launch {
            for ((id,url) in model.artwork(state,items,null)) launch {
                val bitmap=runCatching { downloadArtwork(url,320) }.getOrNull() ?: return@launch
                ensureActive()
                val isChannel=items.firstOrNull { it.id==id }?.kind=="live"
                for(card in tiles[id].orEmpty()) {
                    val icon=card.getChildAt(0) as TextView
                    val height=dp(if(isChannel) 32 else 40)
                    val width=(height*bitmap.width/bitmap.height).coerceIn(1,dp(72))
                    val image=bitmap.toDrawable(context.resources).apply { setBounds(0,0,width,height) }
                    icon.setCompoundDrawablesRelative(image,null,icon.compoundDrawablesRelative[2],null)
                }
            }
        }
    }
    pane.attach()
    if (side) object:FrameLayout(context) {
        override fun focusSearch(focused:View?,direction:Int):View? {
            val next=super.focusSearch(focused,direction)
            if(direction==(if(right)View.FOCUS_RIGHT else View.FOCUS_LEFT) && next?.parent===rail && !rail.hasFocus())
                return destinations[model.cinemaRoute.page] ?: next
            return next
        }
    }.apply {
        clipToPadding = false
        setPadding(inset,inset,inset,0)
        if (tv) addView(scenery, FrameLayout.LayoutParams(MATCH, heroHeight + inset + dp(44)).apply {
            setMargins(-inset, -inset, -inset, 0)
        })
        val collapsed=tv && options.optBoolean("expand",true)
        val gutter=dp(if(collapsed)60 else 166)+inset
        addView(column().apply {
            stack(pinned,0)
            flex(area)
        },FrameLayout.LayoutParams(MATCH,MATCH).apply {
            if(right)marginEnd=gutter else marginStart=gutter
        })
        rail.setPadding(0,0,0,inset)
        val sidebar=design.scroll(rail).apply { isVerticalScrollBarEnabled = false }
        addView(sidebar,FrameLayout.LayoutParams(dp(166),MATCH,if(right)Gravity.END else Gravity.START))
        if(collapsed) {
            val shade=View(context).apply {
                background=GradientDrawable(if(right)GradientDrawable.Orientation.RIGHT_LEFT else GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(design.background,Color.TRANSPARENT))
            }
            addView(shade,FrameLayout.LayoutParams(dp(100),MATCH,if(right)Gravity.END else Gravity.START).apply {
                if(right)marginEnd=dp(166) else marginStart=dp(166)
            })
            fun resize() {
                val expanded=rail.hasFocus()
                val size=dp(if(expanded) 166 else 60)
                if(sidebar.layoutParams.width==size) return
                sidebar.setBackgroundColor(if(expanded)design.background else Color.TRANSPARENT)
                shade.visibility=if(expanded)View.VISIBLE else View.GONE
                if(expanded)design.reveal(sidebar)
                sidebar.layoutParams=sidebar.layoutParams.apply { width=size }
                for(i in 0 until rail.childCount) {
                    val label=rail.getChildAt(i) as TextView
                    label.setSingleLine()
                    label.ellipsize=TruncateAt.END
                    label.setTextColor(when {
                        !expanded -> Color.TRANSPARENT
                        destinations[model.cinemaRoute.page]===label -> accent
                        else -> textColor
                    })
                    if(label is Button) label.setPadding(dp(if(expanded) 12 else 18),dp(7),dp(12),dp(7))
                }
            }
            resize()
            val focus=ViewTreeObserver.OnGlobalFocusChangeListener { _,_ -> resize() }
            sidebar.doOnAttach {
                sidebar.viewTreeObserver.addOnGlobalFocusChangeListener(focus)
                sidebar.doOnDetach { sidebar.viewTreeObserver.removeOnGlobalFocusChangeListener(focus) }
                sidebar.post { resize() }
            }
        }
    } else column().apply {
        setPadding(inset,dp(10),inset,dp(6))
        flex(area)
        if(options.itemsFor("navigation").size>5)stack(carousel().apply { addView(rail,WRAP,WRAP) },4) else stack(rail,4)
    }
}
