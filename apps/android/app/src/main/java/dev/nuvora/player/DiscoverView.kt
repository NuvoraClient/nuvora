package dev.nuvora.player

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

internal fun Context.kindName(kind: VideoKind) = resources.getStringArray(R.array.discover_kinds)[kind.ordinal]
private fun Context.chartName(chart: Chart) = resources.getStringArray(R.array.discover_charts)[chart.ordinal]
private fun Context.seasonName(n: Int) = if (n == 0) getString(R.string.discover_specials)
    else getString(R.string.discover_season,n)

internal fun DiscoveryPage.heading(context: Context) = with(context) {
    when (section) {
        Section.DISCOVER -> getString(R.string.discover)
        Section.SEARCH -> getString(R.string.discover_search)
        Section.RESULTS -> when (filter) {
            Criteria() -> getString(R.string.discover_browse)
            Criteria(kind=VideoKind.SHOW) -> getString(R.string.discover_shows)
            Criteria(kind=VideoKind.MOVIE) -> getString(R.string.movies)
            else -> getString(R.string.discover_results)
        }
        Section.SUGGESTIONS -> getString(R.string.discover_suggestions)
        Section.COLLECTIONS, Section.ORGANIZE -> getString(R.string.discover_collections)
        Section.SAVED -> list?.name ?: getString(R.string.discover_watch)
        Section.CHART -> chartName(requireNotNull(chart))
        Section.DETAILS -> kindName(requireNotNull(title).kind)
    }
}

internal fun Design.summary(card: Card, info: CachedDetails?): View {
    val data = info?.fields
    val episode = card.season != null && card.number != null
    val name = if (card.kind == VideoKind.SEASON) listOf(card.title,
        info?.title?.ifBlank { null } ?: context.seasonName(requireNotNull(card.season))).joinToString(" · ")
        else info?.title?.ifBlank { null } ?: card.title
    val facts = listOfNotNull(
        if (episode) context.getString(R.string.discover_episode,card.season,card.number) else null,
        data?.optString("date")?.ifBlank { null } ?: card.year?.toString()?.takeUnless { name.contains(it) },
        data?.optInt("runtime")?.takeIf { it > 0 }?.let { context.getString(R.string.discover_runtime,it) },
        data?.optDouble("rating")?.takeIf { it > 0 }?.let { "%.1f / 10".format(it) }
    )
    val copy = column().apply {
        stack(text(name, if (wide) 26 else 22,true).apply { letterSpacing = -.02f },0)
        if (facts.isNotEmpty()) stack(text(facts.joinToString("   ·   "),14,true).apply { setTextColor(accent) },0)
        data?.optString("genres")?.takeIf { it.isNotBlank() }?.let { stack(text(it,14),0) }
        val synopsis = info?.description?.ifBlank { null } ?: card.description
        if (synopsis.isNotBlank()) stack(text(synopsis,15),4)
        val credit = info?.credit ?: if (card.description.isNotBlank()) "TMDB" else ""
        if (credit.isNotBlank()) stack(text(credit,13,true).apply { setTextColor(accent) },2)
    }
    val image = info?.artwork ?: return copy
    val poster = ImageView(context).apply {
        setImageBitmap(image)
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    return if (wide && context.resources.configuration.fontScale <= 1.4f) row().apply {
        gravity = Gravity.TOP
        addView(poster,dp(175),dp(245))
        flex(copy,gap=20)
    } else column().apply {
        addView(poster,MATCH,dp(184))
        stack(copy)
    }
}

internal fun Design.credits(body: LinearLayout, info: CachedDetails?) = with(body) {
    val data = info?.fields ?: return@with
    for ((field,label) in listOf("cast" to R.string.discover_cast,"crew" to R.string.discover_crew)) {
        val people = data.optString(field)
        if (people.isNotBlank()) {
            stack(text(context.getString(label),17,true),14)
            stack(text(people,15),0)
        }
    }
    val id = Discovery.trailerId(data.optString("trailer")) ?: return@with
    stack(button(context.getString(R.string.discover_trailer)) {
        val intent = Intent(Intent.ACTION_VIEW,"https://www.youtube.com/watch?v=$id".toUri())
        try { context.startActivity(intent) }
        catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(context,R.string.discover_no_trailer,Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(context,R.string.discover_no_trailer,Toast.LENGTH_LONG).show()
        }
    })
}

internal class DiscoverView(private val design: Design, private val body: LinearLayout,
    private val panel: ScrollView, private val model: LibraryModel, private val view: UnifiedBrowser) {
    private val page = requireNotNull(view.discovery)
    private val context = design.context
    private val columns = with(context.resources.configuration) {
        design.wide && fontScale <= 1.4f || page.section == Section.DISCOVER && screenWidthDp >= 360 && fontScale <= 1.15f
    }
    private val controls = linkedMapOf<String,View>()
    private fun label(id: Int) = context.getString(id)

    private fun note(id: Int, strong: Boolean = false) = with(design) {
        body.stack(text(label(id),if (strong) 18 else 15,strong),if (strong) 16 else 5)
    }

    private fun control(key: String, title: String, iconId: Int? = null, primary: Boolean = false,
                        click: () -> Unit): Button = with(design) {
        button(title,primary,click).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(16),dp(12),dp(16),dp(12))
            minimumHeight = dp(if (tv) 58 else 52)
            if (iconId != null) {
                val color = if (primary) context.getColor(R.color.text) else accent
                setCompoundDrawablesRelative(icon(iconId,color,23),null,null,null)
                compoundDrawablePadding = dp(12)
            }
            controls[key] = this
        }
    }

    private fun place(vararg buttons: View) = with(design) {
        buttons.toList().chunked(if (columns) 2 else 1).forEach { pair ->
            if (pair.size == 1) body.stack(pair[0],8)
            else body.stack(row().apply {
                flex(pair[0])
                flex(pair[1],gap=12)
            },8)
        }
    }

    private fun link(key: String, title: String, icon: Int, next: DiscoveryPage, primary: Boolean = false) =
        control(key,title,icon,primary) { model.explore(next,key,panel.scrollY) }

    private fun charts() {
        note(R.string.discover_charts,true)
        if ("tmdb" in view.configured) {
            note(R.string.discover_online)
            place(*Chart.entries.map { chart ->
                link(chart.name,context.chartName(chart),R.drawable.ic_discover,DiscoveryPage(Section.CHART,chart=chart))
            }.toTypedArray())
        } else note(R.string.discover_setup)
    }

    fun render(playback: () -> View?): View? = with(design) {
        var play: View? = null
        when (page.section) {
            Section.DISCOVER -> {
                page.items.firstOrNull()?.let { feature(it) }
                place(link("search",label(R.string.discover_search),R.drawable.ic_search,DiscoveryPage(Section.SEARCH),true),
                    link("all",label(R.string.discover_browse),R.drawable.ic_library,DiscoveryPage(Section.RESULTS)))
                place(link("movies",label(R.string.movies),R.drawable.ic_movie,DiscoveryPage(Section.RESULTS,Criteria(kind=VideoKind.MOVIE))),
                    link("shows",label(R.string.discover_shows),R.drawable.ic_episode,DiscoveryPage(Section.RESULTS,Criteria(kind=VideoKind.SHOW))))
                place(link(WATCHLIST,label(R.string.discover_watch),R.drawable.ic_history,DiscoveryPage(Section.SAVED)),
                    link("lists",label(R.string.discover_collections),R.drawable.ic_playlists,DiscoveryPage(Section.COLLECTIONS)))
                place(link("suggestions",label(R.string.discover_suggestions),R.drawable.ic_discover,DiscoveryPage(Section.SUGGESTIONS)))
                note(R.string.discover_library,true)
                if (page.items.isEmpty()) note(R.string.unified_help)
                place(control("refresh",label(R.string.refresh),primary=page.items.isEmpty(),click=model::refreshUnified),
                    control("settings",label(R.string.metadata_settings),click=model::metadataSettings))
                items(page.items.drop(1))
                charts()
            }
            Section.SEARCH -> search()
            Section.COLLECTIONS, Section.ORGANIZE -> {
                val card = page.title
                if (card != null) body.stack(text(card.title,18,true))
                if (page.lists.isEmpty()) note(R.string.discover_no_lists)
                page.lists.forEach { list ->
                    if (card == null) place(link(list.id,list.name,R.drawable.ic_playlists,DiscoveryPage(Section.SAVED,list=list)))
                    else place(control(list.id,context.getString(if (list.id in page.saved) R.string.discover_in_list
                        else R.string.discover_add_list,list.name)) { model.savePick(list.id,panel.scrollY) })
                }
                collectionName(null)
                if (page.section == Section.COLLECTIONS) {
                    place(link(WATCHLIST,label(R.string.discover_watch),R.drawable.ic_history,DiscoveryPage(Section.SAVED)),
                        link("search",label(R.string.discover_search),R.drawable.ic_search,DiscoveryPage(Section.SEARCH)))
                    place(link("suggestions",label(R.string.discover_suggestions),R.drawable.ic_discover,DiscoveryPage(Section.SUGGESTIONS)))
                    charts()
                }
            }
            Section.SAVED -> {
                if (page.items.isEmpty()) note(R.string.discover_no_picks)
                items()
                page.list?.let { list ->
                    collectionName(list)
                    place(control("delete",label(R.string.discover_delete)) {
                        val dialog = AlertDialog.Builder(context).setMessage(context.getString(R.string.discover_confirm,list.name))
                            .setNegativeButton(android.R.string.cancel,null)
                            .setPositiveButton(R.string.discover_delete) { _,_ -> model.deleteCollection() }.show()
                        dialog.dismissOnDetach(body)
                    })
                }
            }
            Section.DETAILS -> {
                val card = requireNotNull(page.title)
                body.stack(summary(card,view.details),4)
                val group = card.kind == VideoKind.SHOW || card.kind == VideoKind.SEASON
                if (!group && view.versions.isEmpty()) note(R.string.discover_unavailable)
                if (view.versions.isNotEmpty()) play = playback()
                place(control(WATCHLIST,label(if (WATCHLIST in page.saved) R.string.discover_unsave else R.string.discover_save)) {
                    model.savePick(WATCHLIST,panel.scrollY)
                },link("organize",label(R.string.discover_organize),R.drawable.ic_playlists,DiscoveryPage(Section.ORGANIZE,title=card)))
                if (card.match.startsWith("name:") || MediaMatch.external(card.match,card.kind == VideoKind.EPISODE) != null)
                    place(control("lookup",label(if (view.details == null) R.string.metadata_lookup else R.string.metadata_refresh),
                        click=model::fetchMetadata))
                else if (view.versions.isNotEmpty()) note(R.string.metadata_needed)
                credits(body,view.details)
                if (group) {
                    val show = card.kind == VideoKind.SHOW
                    note(if (show) R.string.discover_seasons else R.string.discover_episodes,true)
                    if (page.items.isEmpty()) note(if (show) R.string.discover_no_seasons else R.string.discover_no_episodes)
                    items()
                }
            }
            else -> {
                if (page.section == Section.SUGGESTIONS) note(R.string.discover_signals)
                if (page.section == Section.CHART) note(R.string.discover_online)
                if (page.items.isEmpty()) note(when (page.section) {
                    Section.SUGGESTIONS -> R.string.discover_no_suggestions
                    Section.CHART -> R.string.chart_empty
                    else -> R.string.discover_empty
                })
                items()
            }
        }
        if (page.scroll > 0 && view.notice == null) panel.post { panel.scrollTo(0,page.scroll) }
        if (view.notice != null) play ?: controls.values.firstOrNull() else if (view.selected != null) play else controls[page.focus] ?: play ?: controls["search"] ?: controls.values.firstOrNull()
    }

    private fun feature(item: Card) = with(design) {
        val title = view.details?.title?.takeIf { it.isNotBlank() } ?: item.title
        val copy = column().apply {
            gravity = Gravity.BOTTOM
            minimumHeight = dp(if (wide) 158 else 174)
            setPadding(dp(18),dp(28),dp(18),dp(16))
            if (!wide) background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(
                    androidx.core.graphics.ColorUtils.setAlphaComponent(context.getColor(R.color.midnight),190),
                    android.graphics.Color.TRANSPARENT))
            stack(text(label(R.string.featured).uppercase(),11,true).apply {
                setTextColor(context.getColor(R.color.highlight))
                letterSpacing = .12f
            },0)
            stack(text(title,if (wide) 26 else 22,true).apply {
                setTextColor(context.getColor(R.color.text))
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            },0)
            val facts = listOfNotNull(context.kindName(item.kind),item.year?.takeUnless { title.contains(it.toString()) },
                view.details?.fields?.optString("genres")?.ifBlank { null })
            stack(text(facts.joinToString("  ·  "),13).apply {
                setTextColor(context.getColor(R.color.text))
            },0)
        }
        val tile = Panorama(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(context.getColor(R.color.midnight))
            }
            clipToOutline = true
            foreground = control(android.graphics.Color.TRANSPARENT)
            view.details?.artwork?.let { art ->
                addView(ImageView(context).apply {
                    setImageBitmap(art)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },FrameLayout.LayoutParams(dp(if (wide) 180 else 94),MATCH,Gravity.END))
            }
            addView(copy,FrameLayout.LayoutParams(MATCH,WRAP).apply {
                if (view.details?.artwork != null) marginEnd = dp(if (wide) 180 else 94)
            })
            isFocusable = true
            contentDescription = label(R.string.featured) + ", " + title
            setOnLongClickListener { it.indexedTitleMenu(design,model,item,{ model.discoverPage(0) }) { performClick() } }
            setOnClickListener {
                model.explore(DiscoveryPage(Section.DETAILS,title=item),item.id,panel.scrollY)
            }
        }
        body.stack(tile,6)
        controls[item.id] = tile
    }

    private fun items(cards: List<Card> = page.items, offset:Int=page.offset, start:Int=0) {
        val end=minOf(offset+UNIFIED_PAGE,cards.size)
        place(*cards.subList(start,end).map { item ->
            val title = when (item.kind) {
                VideoKind.SEASON -> context.seasonName(requireNotNull(item.season))
                VideoKind.EPISODE -> if (item.number != null) context.getString(R.string.discover_episode,item.season,item.number) +
                    "\n" + item.title else item.title
                else -> item.title + (item.year?.takeUnless { item.title.contains(it.toString()) }?.let { " · $it" } ?: "")
            }
            link(item.id,title,if (item.kind == VideoKind.MOVIE) R.drawable.ic_movie else R.drawable.ic_episode,
                DiscoveryPage(Section.DETAILS,title=item)).apply {
                setOnLongClickListener { it.indexedTitleMenu(design,model,item,{ model.discoverPage(0) }) { performClick() } }
            }
        }.toTypedArray())
        if (cards.size > end) design.loadMore(body) {
            val next=model.moreDiscovery()
            items(next.items,next.offset,end)
        }
    }

    private fun collectionName(list: CollectionName?) = with(design) {
        val field = input(R.string.discover_name,limit=60)
        if (list != null) field.setText(list.name)
        controls["name"] = field
        body.stack(field,16)
        val label = when {
            list != null -> R.string.discover_rename
            page.title != null -> R.string.discover_create
            else -> R.string.discover_new
        }
        val save = control("save",label(label)) { field.submitForm(model) { model.saveCollection(field.text.toString(),list != null) } }
        place(save)
        editorSequence(listOf(field),field) { save.performClick() }
    }

    private fun search() = with(design) {
        val initial = page.filter
        val terms = input(R.string.discover_query,limit=120).apply { setText(initial.text) }
        controls["query"] = terms
        body.stack(terms)
        note(R.string.discover_search_help)
        val year = input(R.string.discover_year,InputType.TYPE_CLASS_NUMBER,4)
        initial.year?.let { year.setText(context.getString(R.string.discover_year_value,it)) }
        body.stack(year)
        fun <T> cycle(id: Int, options: List<T>, value: T, title: (T) -> String): () -> T {
            var index = options.indexOf(value).coerceAtLeast(0)
            fun caption() = label(id) + " · " + title(options[index])
            val button = control(id.toString(),caption()) {}
            button.setOnClickListener {
                index = (index + 1) % options.size
                button.text = caption()
            }
            place(button)
            return { options[index] }
        }
        val any = label(R.string.discover_any)
        val kind = cycle(R.string.discover_kind,listOf(null,VideoKind.MOVIE,VideoKind.SHOW,VideoKind.EPISODE),initial.kind) {
            it?.let(context::kindName) ?: any
        }
        val source = cycle(R.string.discover_source,listOf(null) + Origin.entries,initial.source) {
            if (it == null) any else context.resources.getStringArray(R.array.discover_sources)[it.ordinal]
        }
        val quality = cycle(R.string.discover_quality,listOf(0,480,720,1080,2160),initial.quality) { if (it==0) any else "${it}p" }
        val newest = cycle(R.string.discover_sort,listOf(false,true),initial.newest) {
            label(if (it) R.string.discover_newest else R.string.discover_order)
        }
        val search = control("submit",label(R.string.search),R.drawable.ic_search,true) {
            val text = terms.text.toString().trim()
            val n = year.text.toString().toIntOrNull()
            if (year.text.isNotEmpty() && (n == null || n !in 1880..2099)) year.error = label(R.string.discover_invalid)
            else if (text.isNotEmpty() && Discovery.words(text).size !in 1..12) terms.error = label(R.string.discover_invalid)
            else terms.submitForm(model) {
                model.explore(DiscoveryPage(Section.RESULTS,Criteria(text,kind(),n,quality(),source(),newest())),"submit",panel.scrollY)
            }
        }
        place(search)
        editorSequence(listOf(terms,year), terms, android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
            search.performClick()
        }
    }
}
