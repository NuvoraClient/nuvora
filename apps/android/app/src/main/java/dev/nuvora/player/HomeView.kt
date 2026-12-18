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
import android.widget.HorizontalScrollView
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
    return if (title.canResume && title.watched) context.getString(R.string.watched_category, category) else category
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
    val caption = if (item.canResume && item.watched) context.getString(R.string.watched)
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
        contentDescription = listOf(item.title, category(item), caption).distinct().joinToString(", ")
    }
}

private fun Design.hero(state: Screen.Home, main: Button, favorite: Button?): View {
    val item = state.shelves.featured
    val white = context.getColor(R.color.text)
    val caption = when {
        item == null -> context.getString(if (state.member.canImport) R.string.home_import else R.string.home_managed)
        else -> listOfNotNull(category(item), item.group, item.duration?.let { DateUtils.formatElapsedTime(it.toLong()) })
            .filter { it.isNotBlank() }.joinToString("   ·   ")
    }
    val copy = column().apply {
        val inset = dp(if (wide) 30 else 19)
        setPadding(inset, if (wide) inset else dp(116), inset, inset)
        gravity = Gravity.BOTTOM
        minimumHeight = dp(if (wide) 263 else 330)
        if (item != null) stack(text(context.getString(
            if (item.canResume && item.seconds > 0) R.string.resume_row else R.string.featured
        ).uppercase(), 11, true).apply {
            setTextColor(context.getColor(R.color.highlight))
            letterSpacing = .13f
        }, 0)
        stack(text(item?.title ?: context.getString(R.string.welcome_home), if (wide) 34 else 28, true).apply {
            linesAtMost(2)
            letterSpacing = -.025f
            setTextColor(white)
            setPadding(0,0,0,0)
        }, 0)
        stack(text(caption, 14).apply {
            linesAtMost(2)
            setTextColor(white)
        }, 0)
        stack(row().apply {
            if (favorite != null) {
                main.compoundDrawablePadding = dp(8)
                main.setPadding(dp(18), 0, dp(18), 0)
                addView(main, LinearLayout.LayoutParams(WRAP, WRAP, if (wide) 0f else 1f))
                addView(favorite, LinearLayout.LayoutParams(dp(50),dp(50)).apply { marginStart = dp(10) })
            } else addView(main)
        }, 12)
    }
    return Panorama(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(context.getColor(R.color.midnight))
        }
        clipToOutline = true
        val maxWidth = dp(410)
        addView(copy, FrameLayout.LayoutParams(if (wide) maxWidth else MATCH, WRAP, Gravity.BOTTOM))
    }
}

internal fun homeView(
    design: Design, state: Screen.Home, model: LibraryModel, actions: (Title) -> Unit,
    account: () -> Unit
): View = with(design) {
    val shelves = state.shelves
    val feature = shelves.featured
    val content = column()
    val scroll = scroll(content).apply {
        // A fill-viewport remeasure lets a MATCH_PARENT backdrop consume the space for episode rows.
        isFillViewport=false
        isVerticalScrollBarEnabled=false
    }
    val targets = mutableMapOf<String, View>()
    val tiles=mutableMapOf<Int,MutableList<LinearLayout>>()
    val side = wide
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
        if (side) rail.stack(tab, 3) else rail.flex(tab)
        return tab
    }
    val catalog=column()
    val dashboard=column()
    val pages=column()
    val pinned=column()
    val pane=CinemaPane(design,model,state,pages,dashboard,catalog,pinned,scroll)
    val search = nav(R.string.search,R.drawable.ic_search) { pane.go("Search") }
    val settings = nav(R.string.settings,R.drawable.ic_account,go=account).apply {
        contentDescription=context.getString(R.string.account_menu,state.member.name)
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
    val home = destination(R.string.home,R.drawable.ic_home) { pane.go("Home") }
    destination(R.string.movies,R.drawable.ic_movie) { pane.go("Movies") }
    destination(R.string.series,R.drawable.ic_episode) { pane.go("Series") }
    destination(R.string.live_tv,R.drawable.ic_live) { model.openGuide() }
    destination(R.string.library,R.drawable.ic_library) { pane.go("Library") }
    if (side) rail.stack(settings,12)
    content.stack(pages,0)
    pages.stack(dashboard,0)
    dashboard.stack(catalog,0)
    val body=dashboard

    val label = when {
        feature == null -> context.getString(if (state.member.canImport) R.string.playlists else R.string.refresh)
        feature.canResume && feature.seconds > 0 -> context.getString(R.string.resume,
            DateUtils.formatElapsedTime(feature.seconds.toLong()))
        else -> context.getString(R.string.play)
    }
    val main = button(label,true) {
        when {
            feature != null -> model.play(feature)
            state.member.canImport -> model.playlists()
            else -> model.home()
        }
    }.apply {
        remember("primary")
        if (feature != null) setCompoundDrawablesRelative(icon(R.drawable.ic_play, context.getColor(R.color.text)),null,null,null)
        if (side) nextFocusLeftId = home.id
    }
    home.nextFocusRightId = if (side) main.id else View.NO_ID
    val favorite = feature?.let { item ->
        button("") { model.favorite(item) }.apply {
            remember("heart")
            contentDescription = context.getString(if (item.favorite) R.string.unfavorite else R.string.favorite)
            val heart = if (item.favorite) R.drawable.ic_heart_filled else R.drawable.ic_heart
            setCompoundDrawablesRelative(icon(heart, if (item.favorite) accent else textColor, 24),null,null,null)
            setPadding(dp(13),0,dp(13),0)
        }
    }
    body.stack(hero(state,main,favorite),if (side) 0 else 16)
    fun shelf(title: Int, kind: String, items: List<Title>) {
        if (items.isEmpty()) return
        val section = context.getString(title)
        body.stack(row().apply {
            flex(text(section,18,true))
            addView(button(context.getString(R.string.more_titles)) { model.search(kind,"") }.apply {
                remember("all-$title")
                textSize = if (tv) 15f else 13f
                setTextColor(accent)
                background = control(Color.TRANSPARENT)
                contentDescription = context.getString(R.string.open_section,section)
            })
        },12)
        val strip = row()
        items.forEachIndexed { index, item ->
            val card = tile(item) { actions(item) }
            tiles.getOrPut(item.id) { mutableListOf() }.add(card)
            card.remember("$title-${item.id}")
            strip.addView(card, LinearLayout.LayoutParams(dp(if (wide) 204 else 159),
                dp(if (tv) 139 else 128)).apply { if (index > 0) marginStart = dp(12) })
        }
        body.stack(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip, WRAP, WRAP)
        },2)
    }
    shelf(R.string.resume_row,"continue",shelves.ongoing)
    shelf(R.string.live_history,"liveHistory",shelves.liveHistory)
    shelf(R.string.favorites,"favorites",shelves.favorites)
    shelf(R.string.recent,"",shelves.recent)
    shelf(R.string.history,"history",shelves.history)
    content.setPadding(0,0,0,inset)
    scroll.setOnScrollChangeListener { _,_,y,_,_ -> model.homeOffset = y }
    scroll.post {
        if (!scroll.isAttachedToWindow) return@post
        scroll.scrollTo(0,offset)
        if (tv || !scroll.isInTouchMode) {
            val target = targets[intent] ?: main
            if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
            target.requestRectangleOnScreen(Rect(0,0,target.width,target.height),true)
        }
    }
    destinations["Search"]=search
    pane.onDestination={ page ->
        for((name,tab) in destinations) {
            val color=if(name==page) accent else textColor
            tab.background=control(if(name==page) surface else Color.TRANSPARENT)
            tab.setTextColor(color)
            tab.compoundDrawablesRelative.forEach { it?.setTint(color) }
        }
    }
    pane.onDestination(model.cinemaRoute.page)
    scroll.doOnAttach {
        val scope=MainScope()
        scroll.doOnDetach { scope.cancel() }
        val items=(shelves.ongoing+shelves.liveHistory+shelves.favorites+shelves.recent+shelves.history).distinctBy { it.id }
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
    if (side) row().apply {
        setPadding(inset,inset,inset,0)
        rail.setPadding(0,0,0,inset)
        val sidebar=design.scroll(rail).apply { isVerticalScrollBarEnabled = false }
        addView(sidebar,LinearLayout.LayoutParams(dp(166),MATCH))
        if(tv) {
            fun resize() {
                val expanded=rail.hasFocus()
                val size=dp(if(expanded) 166 else 60)
                if(sidebar.layoutParams.width==size) return
                sidebar.layoutParams=sidebar.layoutParams.apply { width=size }
                for(i in 0 until rail.childCount) {
                    val label=rail.getChildAt(i) as TextView
                    label.setSingleLine()
                    label.ellipsize=TruncateAt.END
                    label.setTextColor(if(expanded) textColor else Color.TRANSPARENT)
                    if(label is Button) label.setPadding(dp(if(expanded) 12 else 18),dp(7),dp(12),dp(7))
                }
            }
            val focus=ViewTreeObserver.OnGlobalFocusChangeListener { _,_ -> resize() }
            sidebar.doOnAttach {
                sidebar.viewTreeObserver.addOnGlobalFocusChangeListener(focus)
                sidebar.doOnDetach { sidebar.viewTreeObserver.removeOnGlobalFocusChangeListener(focus) }
                sidebar.post { resize() }
            }
        }
        addView(column().apply {
            stack(pinned,0)
            flex(scroll)
        },LinearLayout.LayoutParams(0,MATCH,1f).apply { marginStart = inset })
    } else column().apply {
        setPadding(inset,dp(10),inset,dp(6))
        flex(scroll)
        stack(rail,4)
    }
}
