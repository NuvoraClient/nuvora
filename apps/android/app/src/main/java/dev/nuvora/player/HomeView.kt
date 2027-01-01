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
    val category = mediaCategoryLabels[index]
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
    val inset = pageInset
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
            val glyph = icon(symbol, color, if (compact || tv) 22 else 20)
            setCompoundDrawablesRelative(if (compact) null else glyph, if (compact) glyph else null, null, null)
            compoundDrawablePadding = dp(if (compact) 4 else 12)
            textSize = fontScale * if (compact) 12f else if (tv) 16f else 15f
            maxLines = if (compact) 2 else 1
            ellipsize = TruncateAt.END
            val pad = dp(if (compact) 2 else 12)
            setPadding(pad,dp(7),pad,dp(7))
            gravity = if (compact) Gravity.CENTER else Gravity.CENTER_VERTICAL or Gravity.START
            remember("nav-$label")
        }
    val rail = if (side) column() else row().apply {
        setPadding(dp(5), dp(5), dp(5), dp(5))
        background = panel(surface, 22)
    }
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
    val startup = if (model.startedScope != model.uiScope && model.cinemaRoute == CinemaRoute() &&
        options.optString("startup","home") in setOf("home","movies","series")) BrowseStartup(design) else null
    val pane=CinemaPane(design,model,state,pages,dashboard,catalog,pinned,scroll,results,scenery,actions,startup)
    val area=column().apply {
        flex(scroll)
        flex(results)
    }
    val search = nav(R.string.search,R.drawable.ic_search) { pane.go("Search") }
    val settings = nav(R.string.settings,R.drawable.ic_settings,go=account).apply {
        contentDescription=context.getString(R.string.account_menu,state.member.profileName ?: state.member.name)
    }
    val party = model.partyApi?.let {
        nav(R.string.party_join, R.drawable.ic_party) { pane.joinParty() }.apply {
            contentDescription = context.getString(R.string.party_join_title)
        }
    }
    var mobileHeader: View? = null
    if (side) {
        rail.stack(brand().apply { setPadding(dp(9), dp(2), 0, dp(5)) },0)
        rail.stack(search,12)
        party?.let { rail.stack(it, 3) }
    } else {
        search.text = ""
        search.contentDescription = context.getString(R.string.search)
        settings.text = ""
        party?.text = ""
        for (button in listOfNotNull(search, party, settings)) {
            button.compoundDrawablePadding = 0
            button.gravity = Gravity.CENTER
            button.setPadding(0, 0, 0, 0)
        }
        content.stack(row().apply {
            mobileHeader = this
            flex(brand())
            party?.let { addView(it) }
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
            if (item.canResume) card.setOnLongClickListener { it.libraryTitleMenu(design,model,item) { actions(item) } }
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
    scroll.setOnScrollChangeListener { _,_,y,_,_ ->
        model.homeOffset = y
        // Only TV browsing pins its header. On detail and touch screens it
        // scrolls under the navigation, in step with the title.
        if (!scenery.isActivated) scenery.translationY = -y.toFloat()
    }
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
    var refreshSidebar: (() -> Unit)? = null
    pane.onDestination={ page ->
        mobileHeader?.visibility = if (page == "Home" && model.cinemaRoute.film == null) View.VISIBLE else View.GONE
        for((name,tab) in destinations) {
            val color = if (name == page) focusInk else if (side) textColor else secondary
            tab.isSelected = name == page
            if (refreshSidebar == null) tab.background = control(if (name == page)
                androidx.core.graphics.ColorUtils.blendARGB(surface, accent, .14f) else Color.TRANSPARENT)
            tab.setTextColor(if(tv && options.optBoolean("expand",true))Color.TRANSPARENT else color)
            tab.compoundDrawablesRelative.forEach { it?.setTint(color) }
        }
        refreshSidebar?.invoke()
    }
    pane.onDestination(model.cinemaRoute.page)
    scroll.doOnAttach {
        val scope=MainScope()
        scroll.doOnDetach { scope.cancel() }
        // Legacy shelves can be hidden by the viewer's Home layout. Defer the
        // lookup until a card is visible and share one fetch across duplicates.
        val items = (shelves.liveHistory+shelves.favorites+shelves.history)
            .filter { it.id in tiles && it.logo == null }.distinctBy { it.id }
        val addresses = scope.async(start=CoroutineStart.LAZY) { model.artwork(state,items,null) }
        val requested = mutableSetOf<Int>()
        for (item in items) for (tile in tiles[item.id].orEmpty()) tile.whenVisible {
            val id = item.id
            if (!requested.add(id)) return@whenVisible
            scope.launch {
                val url = addresses.await()[id] ?: return@launch
                val bitmap=runCatching { downloadArtwork(url,320) }.getOrNull() ?: return@launch
                ensureActive()
                val isChannel=item.kind=="live"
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
    val page = if (side) object:FrameLayout(context) {
        override fun focusSearch(focused:View?,direction:Int):View? {
            val next=super.focusSearch(focused,direction)
            if(direction==(if(right)View.FOCUS_RIGHT else View.FOCUS_LEFT) && next?.parent===rail && !rail.hasFocus())
                return destinations[model.cinemaRoute.page] ?: next
            return next
        }
    }.apply {
        clipToPadding = false
        setPadding(inset,inset,inset,0)
        addView(scenery, FrameLayout.LayoutParams(MATCH, heroHeight + inset + dp(44)).apply {
            setMargins(-inset, -inset, -inset, 0)
        })
        val collapsed=tv && options.optBoolean("expand",true)
        val gutter = sidebarWidth + inset
        addView(column().apply {
            stack(pinned,0)
            flex(area)
        },FrameLayout.LayoutParams(MATCH,MATCH).apply {
            if(right)marginEnd=gutter else marginStart=gutter
        })
        rail.setPadding(0,0,0,inset)
        val sidebar=design.scroll(rail).apply { isVerticalScrollBarEnabled = false }
        val edge = if (right) Gravity.END else Gravity.START
        val fullWidth = dp(176)
        if (collapsed) {
            val fade = if (right) GradientDrawable.Orientation.RIGHT_LEFT else GradientDrawable.Orientation.LEFT_RIGHT
            // Icons, hit targets and focus geometry never move. Only the
            // non-focusable label layer and gradient fade over the content.
            val scrim = FrameLayout(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                background = GradientDrawable(fade, intArrayOf(design.background, design.background,
                    design.background, Color.TRANSPARENT))
                alpha = 0f
            }
            addView(scrim, FrameLayout.LayoutParams(fullWidth + dp(112), MATCH, edge).apply {
                topMargin = -inset
                if (right) marginEnd = -inset else marginStart = -inset
            })
            addView(sidebar, FrameLayout.LayoutParams(sidebarWidth, MATCH, edge))
            val labels = (0 until rail.childCount).map { i ->
                val tab = rail.getChildAt(i) as TextView
                tab.setSingleLine()
                tab.ellipsize = TruncateAt.END
                tab.setTextColor(Color.TRANSPARENT)
                if (tab is Button) tab.setPadding(dp(15),dp(7),0,dp(7))
                val label = TextView(context).apply {
                    text = tab.text
                    typeface = tab.typeface
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, tab.textSize)
                    setSingleLine()
                    ellipsize = TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL or if (right) Gravity.END else Gravity.START
                    setPaddingRelative(if (right) dp(12) else sidebarWidth,0,
                        if (right) sidebarWidth else dp(12),0)
                    if (tab is Button) setOnClickListener { tab.performClick() }
                    isFocusable = false
                }
                scrim.addView(label, FrameLayout.LayoutParams(fullWidth, WRAP, edge).apply {
                    if (right) marginEnd = inset else marginStart = inset
                })
                fun align() {
                    label.translationY = (inset + tab.top - sidebar.scrollY).toFloat()
                    if (label.layoutParams.height != tab.height) label.layoutParams =
                        label.layoutParams.apply { height = tab.height }
                }
                tab.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> align() }
                tab to label
            }
            sidebar.setOnScrollChangeListener { _,_,y,_,_ ->
                for ((tab,label) in labels) label.translationY = (inset + tab.top - y).toFloat()
            }
            var open: Boolean? = null
            fun update() {
                val expanded = rail.hasFocus()
                for ((tab,label) in labels) {
                    label.setTextColor(if (tab.isSelected || tab.isFocused) focusInk else textColor)
                    if (tab !is Button) continue
                    // The icon stays in its fixed hit target. Draw the selected fill
                    // and focus ring once, behind both the icon and its label.
                    label.isClickable = expanded
                    val state = (if (tab.isSelected) 1 else 0) + (if (tab.isFocused) 2 else 0)
                    if (label.tag != state) {
                        label.tag = state
                        label.background = sidebarItem(tab.isSelected,tab.isFocused)
                    }
                    val collapsedFill = !expanded && tab.isSelected
                    if (collapsedFill != (tab.background != null) || open == null)
                        tab.background = if (collapsedFill) sidebarItem(true,false) else null
                }
                if (open == expanded) return
                val time = if (open == null) 0L else duration(Motion.SIDEBAR)
                open = expanded
                scrim.animate().cancel()
                scrim.visibility = View.VISIBLE
                val opacity = if (expanded) 1f else 0f
                fun finish() { if (!rail.hasFocus()) scrim.visibility = View.INVISIBLE }
                if (time == 0L) {
                    scrim.alpha = opacity
                    finish()
                } else scrim.animate().alpha(opacity).setDuration(time).withEndAction(::finish).start()
            }
            refreshSidebar = ::update
            update()
            val focus = ViewTreeObserver.OnGlobalFocusChangeListener { _, _ -> update() }
            sidebar.doOnAttach {
                sidebar.viewTreeObserver.addOnGlobalFocusChangeListener(focus)
                sidebar.doOnDetach {
                    scrim.animate().cancel()
                    sidebar.viewTreeObserver.removeOnGlobalFocusChangeListener(focus)
                }
                sidebar.post { if (sidebar.isAttachedToWindow) update() }
            }
        } else addView(sidebar, FrameLayout.LayoutParams(fullWidth, MATCH, edge))
    } else column().apply {
        setPadding(0, 0, 0, dp(8))
        flex(FrameLayout(context).apply {
            addView(scenery, MATCH, heroHeight)
            addView(area, FrameLayout.LayoutParams(MATCH, MATCH).apply { setMargins(inset,dp(6),inset,0) })
        })
        val bar = if (options.itemsFor("navigation").size > 5) carousel().apply { addView(rail, WRAP, WRAP) } else rail
        addView(bar, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(inset, dp(4), inset, 0) })
    }
    startup?.cover(page) ?: page
}
