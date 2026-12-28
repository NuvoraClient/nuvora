package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.Toast
import androidx.core.graphics.drawable.toDrawable
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

// Keep every dialog bound to its originating screen. A profile change, revoked
// grant or replaced result must also close any child collection chooser.
internal fun AlertDialog.ownedBy(anchor: View): AlertDialog {
    dismissOnDetach(anchor)
    if (!anchor.isAttachedToWindow) dismiss()
    return this
}

// Quick, cached responses need no loading window. A dismissed window
// must never start playback, open another dialog or change a profile.
internal fun <T> View.titleLookup(model: LibraryModel, read: suspend () -> T, action: (T) -> Unit) {
    val owner = model.screen.value
    val scope = model.recordingScope() ?: return
    fun current() = isAttachedToWindow && isShown && model.screen.value === owner && model.recordingScope() == scope
    if (!current()) return
    model.viewModelScope.launch {
        var dialog: AlertDialog? = null
        val work = coroutineContext.job
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { work.cancel() }
        }
        addOnAttachStateChangeListener(listener)
        val pending = launch loading@{
            delay(180)
            if (!current()) return@loading
            dialog = AlertDialog.Builder(context).setMessage(R.string.working)
                .setNegativeButton(android.R.string.cancel,null).show()
            dialog?.setOnDismissListener { work.cancel() }
        }
        try {
            val value = try { read() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                ensureActive()
                if (current()) Toast.makeText(context,R.string.media_failed,Toast.LENGTH_SHORT).show()
                return@launch
            }
            ensureActive()
            if (current() && dialog?.isShowing != false) action(value)
        } finally {
            pending.cancel()
            removeOnAttachStateChangeListener(listener)
            dialog?.setOnDismissListener(null)
            dialog?.dismiss()
        }
    }
}

internal class TitleMenu(
    private val design: Design, private val model: LibraryModel,
    private val anchor: View, title: String, caption: String = "",
) {
    private val owner = model.screen.value
    private val scope = model.recordingScope()
    private val context = design.context
    private val body = with(design) {
        column().apply {
            val gap = dp(if (tv) 20 else 16)
            setPadding(gap, gap, gap, gap)
            if (caption.isNotBlank()) stack(text(caption,13,true).apply {
                setTextColor(focusInk)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0,0,0,0)
            }, 0)
            stack(text(title,23,true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, 0)
        }
    }
    private val dialog = AlertDialog.Builder(context).setView(design.scroll(body).apply {
        isFillViewport = false
        isVerticalScrollBarEnabled = false
        background = design.panel(design.background, 18)
    }).create()
    private var first: Button? = null

    private fun current() = anchor.isAttachedToWindow && model.screen.value === owner &&
        model.recordingScope() == scope

    fun option(label: String, icon: Int, action: () -> Unit): Button = with(design) {
        val button = button(label) {
            dialog.dismiss()
            if (current()) action()
        }.apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setCompoundDrawablesRelative(icon(icon, focusInk, 20), null, null, null)
            compoundDrawablePadding = dp(14)
        }
        if (first == null) first = button
        body.stack(button, 5)
        button
    }

    fun show(): Boolean = with(design) {
        if (!current()) return@with false
        dialog.window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        dialog.window?.setWindowAnimations(0)
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
        dialog.ownedBy(anchor)
        val width = context.resources.displayMetrics.widthPixels
        dialog.window?.apply {
            setGravity(if (tv) Gravity.END or Gravity.CENTER_VERTICAL else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            setLayout(minOf(width, dp(if (tv) 368 else 520)), WRAP)
            setDimAmount(.56f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        if (tv) first?.requestFocus()
        reveal(body)
        true
    }

    fun <T> data(change: Boolean = false, read: UnifiedStore.Index.() -> T, done: (T) -> Unit) {
        val library = scope ?: return
        model.viewModelScope.launch {
            try {
                val value = model.titleData(library,read)
                if (change) {
                    model.syncNow()
                    model.tvChannels.changed()
                }
                if (current()) done(value)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (current()) message("Couldn’t update this title")
            }
        }
    }

    private fun message(text: String) = Toast.makeText(context,text,Toast.LENGTH_SHORT).show()

    fun lists(card: Card, changed: () -> Unit, remember: UnifiedStore.Index.() -> Unit = {}) {
        val toggle = option("My list", R.drawable.ic_heart) {
            data(change=true, read={
                val enabled = WATCHLIST !in discover.membership(card)
                if (enabled) remember()
                discover.set(card,WATCHLIST,enabled)
                enabled
            }) { enabled ->
                message(if (enabled) "Added to My list" else "Removed from My list")
                changed()
            }
        }
        data(read={ WATCHLIST in discover.membership(card) }) { saved ->
            toggle.text = if (saved) "Remove from My list" else "Add to My list"
            if (saved) toggle.setCompoundDrawablesRelative(
                design.icon(R.drawable.ic_heart_filled,design.focusInk,20),null,null,null)
        }
        option("Collections", R.drawable.ic_library) {
            data(read={ discover.collections() to discover.membership(card) }) { (lists, saved) ->
                val labels = lists.map { context.getString(
                    if (it.id in saved) R.string.discover_in_list else R.string.discover_add_list, it.name) }
                AlertDialog.Builder(context).setTitle(R.string.discover_collections)
                    .setItems((labels + context.getString(R.string.discover_create)).toTypedArray()) { _, i ->
                        if (!current()) return@setItems
                        val list = lists.getOrNull(i)
                        if (list == null) newCollection(card, changed, remember)
                        else data(true, { if (list.id !in saved) remember(); discover.set(card, list.id, list.id !in saved) }) {
                            message(if (list.id in saved) "Removed from ${list.name}" else "Added to ${list.name}")
                            changed()
                        }
                    }.setNegativeButton(android.R.string.cancel,null).show().ownedBy(anchor)
            }
        }
    }

    private fun newCollection(card: Card, changed: () -> Unit, remember: UnifiedStore.Index.() -> Unit) {
        val field = design.input(R.string.discover_name,limit=60)
        val window = AlertDialog.Builder(context).setTitle(R.string.discover_new).setView(field)
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(R.string.discover_create,null).show().ownedBy(anchor)
        val submit = window.getButton(AlertDialog.BUTTON_POSITIVE)
        submit.setOnClickListener {
            val name = field.text.toString().trim()
            if (name.isBlank()) {
                field.error = context.getString(R.string.collection_invalid)
                return@setOnClickListener
            }
            submit.isEnabled = false
            data(true, {
                try { remember(); discover.name(name,first=card); true } catch (_: IllegalArgumentException) { false }
            }) { saved ->
                submit.isEnabled = true
                if (saved) {
                    window.dismiss()
                    message("Added to $name")
                    changed()
                } else field.error = context.getString(R.string.collection_invalid)
            }
        }
        window.editFields(field)
    }

    fun episodeActions(select: ((Film,Installment) -> Unit) -> Unit,
                       mark: (List<CatalogPlay>,Boolean) -> Unit) {
        option("Episode watched status",R.drawable.ic_check) {
            select { title, episode ->
                data(read={ episodeProgress(title)[episode.id] == 1f }) { watched ->
                    anchor.watchedMenu("S${episode.season} E${episode.number} · ${episode.title}",watched) {
                        mark(listOf(CatalogPlay(title,episode)),it)
                    }
                }
            }
        }
        option("Season watched status",R.drawable.ic_episode) {
            select { title, episode ->
                val season = episode.season
                val episodes = title.episodes.filter { it.season == season }
                if (episodes.isEmpty()) message("No episode information available")
                else anchor.seasonMenu(season,episodes.size) { watched ->
                    mark(episodes.map { CatalogPlay(title,it) },watched)
                }
            }
        }
    }

    // An unplayed saved series has no checkpoint. Resolve only after the
    // viewer explicitly asks to play, pick a source or change watched status.
    fun resolveSeries(seed: Film, saved: Installment?, action: (Film,Installment) -> Unit,
                      details: (suspend () -> Film)? = null, missing: () -> Unit = {}) {
        val member = when (owner) {
            is Screen.Home -> owner.member
            is Screen.Unified -> owner.browser.member
            is Screen.Addons -> owner.browser.member
            else -> return
        }
        anchor.titleLookup(model,{
            try { details?.invoke() ?: model.cinema(member).details(seed) }
            catch (_: Exception) { currentCoroutineContext().ensureActive(); seed }
        }) { full ->
            val episode = if (saved != null) full.episodes.find { it.id == saved.id } ?: saved
                else full.episodes.firstOrNull { it.season > 0 }
            if (episode == null) {
                missing()
                message("No episode information available")
            } else action(full,episode)
        }
    }

    // Start with local actions. A slow connected lookup only delays the
    // optional checkpoint controls, never presentation of the menu.
    fun playlistActions(version: Version, play: Button, changed: () -> Unit) {
        model.viewModelScope.launch {
            val item = try { model.readMore(owner) { it.resolvePlaylist(version) } }
                catch (_: Exception) { ensureActive(); return@launch }
            if (!dialog.isShowing || !current()) return@launch
            if (item.revision != null) option(if (item.watched) "Mark unwatched" else "Mark watched",R.drawable.ic_check) {
                model.toggleWatched(item)
            }
            if (item.seconds > 0 && !item.watched) {
                play.text = context.getString(R.string.resume_title,android.text.format.DateUtils.formatElapsedTime(item.seconds.toLong()))
                data(read={
                    val key = checkpoint(item)
                    key to dismissed(key)
                }) { (key,hidden) -> visibility({ key },hidden,changed) }
            }
        }
    }

    fun visibility(point: ContinueItem, changed: () -> Unit) {
        // Home may still be refreshing when the user immediately reopens
        // the menu. Read the current state for this exact checkpoint.
        data(read = {
            val key = ResumeKey.of(point)
            key to dismissed(key)
        }) { (key, hidden) -> visibility({ key },hidden,changed) }
    }

    fun visibility(key: () -> ResumeKey, hidden: Boolean, changed: () -> Unit) {
        option(if (hidden) "Show in Continue watching" else "Hide from Continue watching", R.drawable.ic_history) {
            data(true, { dismiss(key(), !hidden) }) {
                message(if (hidden) "Restored to Continue watching" else "Hidden · Progress saved")
                changed()
            }
        }
    }
}

private fun UnifiedStore.Index.checkpoint(item: Title, link: CatalogPlay? = linked(item.id)): ResumeKey {
    val point = link?.let { selection -> continuing().firstOrNull {
        it.play.film.id == selection.film.id && it.play.episode?.id == selection.episode?.id
    } }
    return point?.let(ResumeKey::of) ?: ResumeKey.of(item)
}

// Unmatched playlist entries retain their real media ID. Resolving another
// indexed edition still checks the grant, source and current title at play time.
internal fun View.libraryTitleMenu(design: Design, model: LibraryModel, item: Title,
                                   details: () -> Unit): Boolean {
    if (!item.canResume) return false
    val menu = TitleMenu(design,model,this,item.title,item.group)
    menu.option("View details",R.drawable.ic_discover,details)
    val progress = item.seconds > 0 && !item.watched
    menu.option(if (progress) context.getString(R.string.resume_title,android.text.format.DateUtils.formatElapsedTime(item.seconds.toLong()))
        else "Play", R.drawable.ic_play) { model.play(item) }
    val source = playlistVersion(item.id,item.title,item.playlistName ?: item.group,item.kind,
        item.movieId.orEmpty(),null,null)
    menu.data(read={
        val version = try { saved(source) } catch (_: IllegalArgumentException) { source }
        val link = linked(item.id)
        val key = checkpoint(item,link)
        Triple(version,link?.film?.card() ?: version.card(),key to dismissed(key))
    }) { (version,card,visibility) ->
        menu.option("Choose source",R.drawable.ic_tracks) {
            menu.data(read={ versions(version.group,0,settings().optBoolean("small")).filter { it.id != version.id } }) { others ->
                val labels = listOf(item.playlistName ?: item.group.ifBlank { "Playlist" }) + others.map {
                    listOf(it.label,it.title).filter(String::isNotBlank).joinToString(" · ")
                }
                AlertDialog.Builder(context).setTitle("Choose source").setItems(labels.toTypedArray()) { _, i ->
                    if (i == 0) model.play(item) else model.playFromMenu(others[i-1])
                }.setNegativeButton(android.R.string.cancel,null).show().ownedBy(this)
            }
        }
        menu.lists(card,model::redrawHome) {
            if (version === source && card.id == source.group) {
                try { saved(source) } catch (_: IllegalArgumentException) { save(source) }
            }
        }
        menu.option(if (item.favorite) "Remove from favorites" else "Add to favorites", R.drawable.ic_heart_filled) {
            model.favorite(item)
        }
        if (item.revision != null) menu.option(if (item.watched) "Mark unwatched" else "Mark watched",R.drawable.ic_check) {
            model.toggleWatched(item)
        }
        if (progress) menu.visibility({ visibility.first },visibility.second,model::redrawHome)
        menu.show()
    }
    return true
}

internal fun Card.catalogFilm(): Film? = if ((match.imdb || match.startsWith("addon:")) &&
    kind in setOf(VideoKind.MOVIE,VideoKind.SHOW)) Film(match,title,kind == VideoKind.SHOW,year) else null

internal fun View.indexedTitleMenu(design: Design, model: LibraryModel, card: Card,
                                   changed: () -> Unit = {}, scroll: Int = 0, listTarget: Card = card,
                                   details: () -> Unit): Boolean {
    val origin = model.screen.value
    val menu = TitleMenu(design,model,this,card.title,context.previewKind(card.kind))
    menu.option("View details",R.drawable.ic_discover,details)
    val film = card.catalogFilm()
    menu.data(read={
        val point = continuing().firstOrNull { it.play.film.id == card.match }
        val rows = if (film != null || card.kind == VideoKind.SHOW || card.kind == VideoKind.SEASON) emptyList()
            else versions(card.id,0,settings().optBoolean("small"))
        val watched = film != null && !film.series && movieProgress(listOf(film.id))[film.id] == 1f
        Triple(rows,point,watched)
    }) { (versions,point,watched) ->
        val series = film?.takeIf { it.series }
        fun select(action: (Film,Installment) -> Unit) {
            menu.resolveSeries(requireNotNull(series),point?.play?.episode,action)
        }
        fun play(value: CatalogPlay, manual: Boolean) {
            if (!model.openSavedTitle(card,scroll,value,manual)) model.recoverCatalog(origin,value,manual)
        }
        fun start(manual: Boolean) {
            when {
                point != null -> play(point.play,manual)
                series != null -> select { title, episode -> play(CatalogPlay(title,episode),manual) }
                film != null -> play(CatalogPlay(film,null),manual)
                !manual -> model.playFromMenu(versions.first())
                else -> AlertDialog.Builder(context).setTitle("Choose source").setItems(
                    versions.map { "${it.label} · ${it.title}" }.toTypedArray()) { _,i ->
                        if (model.screen.value === origin) model.playFromMenu(versions[i])
                    }.setNegativeButton(android.R.string.cancel,null).show().ownedBy(this)
            }
        }
        if (versions.isNotEmpty() || point != null || film != null) {
            val play = menu.option(point?.action ?: "Play",R.drawable.ic_play) { start(false) }
            menu.option("Choose source",R.drawable.ic_tracks) { start(true) }
            if (point == null && versions.firstOrNull()?.source == Origin.PLAYLIST)
                menu.playlistActions(versions.first(),play,changed)
        } else if (card.kind == VideoKind.SHOW || card.kind == VideoKind.SEASON)
            menu.option("Choose episode",R.drawable.ic_episode,details)
        menu.lists(listTarget,changed)
        if (series != null) menu.episodeActions(::select) { plays,value ->
            menu.data(true,{ mark(plays,value) }) { changed() }
        } else if (film != null) {
            menu.option(if (watched) "Mark unwatched" else "Mark watched",R.drawable.ic_check) {
                menu.data(true,{ mark(listOf(CatalogPlay(film,null)),!watched) }) { changed() }
            }
        }
        if (point != null) menu.visibility(point,changed)
        menu.show()
    }
    return true
}
