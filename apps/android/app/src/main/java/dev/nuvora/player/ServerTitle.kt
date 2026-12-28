package dev.nuvora.player

import android.app.AlertDialog
import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import kotlinx.coroutines.runInterruptible

internal fun ServerVideo.playbackOptions(context: Context, play: (Boolean,Boolean) -> Unit): AlertDialog.Builder {
    val options = buildList {
        add(R.string.media_direct)
        add(R.string.media_transcode)
        if (ms > 0) {
            add(R.string.restart)
            add(R.string.media_transcode_restart)
        }
    }
    val resume = if (ms > 0) "\n" + context.getString(R.string.resume, DateUtils.formatElapsedTime(ms / 1000)) else ""
    return AlertDialog.Builder(context).setTitle(name + resume)
        .setItems(options.map { context.getString(it) }.toTypedArray()) { _, index ->
            play(index == 1 || index == 3, index >= 2)
        }.setNegativeButton(android.R.string.cancel, null)
}

// Direct browser titles have provider IDs, never local playlist IDs. Keep
// playback with the same account, library and grant even on a mixed shelf.
internal class ServerTitle(private val browser: ServerBrowser, private val video: ServerVideo) {
    fun show(anchor: View, design: Design, model: LibraryModel): Boolean {
        val account = browser.account ?: return false
        val library = browser.library ?: return false
        val owner = model.screen.value
        fun current() = owner === model.screen.value && browser.scope == model.recordingScope() && anchor.isAttachedToWindow
        if (!current() || browser.rows?.videos?.contains(video) != true) return false
        val context = anchor.context
        val label = "${account.system.label} · ${library.name}"
        val menu = TitleMenu(design,model,anchor,video.name,label)
        fun play(selection: ServerVideo, transcode: Boolean = false, restart: Boolean = false) {
            if (current()) model.playServer(selection,transcode,restart,unified=browser)
        }
        fun options(item: ServerVideo) {
            if (current()) item.playbackOptions(context) { transcode, restart ->
                play(item,transcode,restart)
            }.show().ownedBy(anchor)
        }
        fun choose() {
            if (!current()) return
            anchor.titleLookup(model,{
                model.readMore(owner) {
                    runInterruptible { account.api.current(library,video.id) }.also {
                        require(it.name == video.name && it.episode == video.episode)
                    }
                }
            }) { item ->
                if (item.cuts.size < 2) options(item)
                else {
                    val labels = item.cuts.mapIndexed { i, cut ->
                        listOfNotNull("#${i+1}",cut.height.takeIf { it > 0 }?.let { "${it}p" },
                            cut.formats.takeIf(String::isNotBlank),
                            cut.size.takeIf { it > 0 }?.let { Formatter.formatFileSize(context,it) })
                            .joinToString(" · ")
                    }
                    AlertDialog.Builder(context).setTitle("Choose source")
                        .setItems(labels.toTypedArray()) { _, i -> options(item.copy(selectedCut=item.cuts[i].id)) }
                        .setNegativeButton(android.R.string.cancel,null).show().ownedBy(anchor)
                }
            }
        }
        val action = if (video.ms > 0) context.getString(R.string.resume_title,
            DateUtils.formatElapsedTime(video.ms / 1000)) else context.getString(R.string.play)
        menu.option("View details",R.drawable.ic_discover) {
            val facts = listOfNotNull(video.year,video.season?.let { s -> video.number?.let { "S$s E$it" } },
                video.duration.takeIf { it > 0 }?.let { DateUtils.formatElapsedTime(it / 1000) },
                context.getString(R.string.watched).takeIf { video.watched }).joinToString(" · ")
            AlertDialog.Builder(context).setTitle(video.name)
                .setMessage(listOf(label,facts).filter(String::isNotBlank).joinToString("\n"))
                .setPositiveButton(action) { _,_ -> play(video) }
                .setNeutralButton("Choose source") { _,_ -> choose() }
                .setNegativeButton(android.R.string.cancel,null).show().ownedBy(anchor)
        }
        menu.option(action,R.drawable.ic_play) { play(video) }
        menu.option("Choose source",R.drawable.ic_tracks,::choose)
        if (account.service == null) {
            menu.data(read={
                val editions = buildList { video.forEachVersion(account,library,::add) }
                val first = editions.first()
                val version = try { saved(first) } catch (_: IllegalArgumentException) { first }
                version.card() to editions
            }) { (card,editions) ->
                menu.lists(card,model::redrawHome) {
                    for (edition in editions) save(edition)
                }
            }
        } else if (!video.episode && video.match?.imdb == true) {
            // Only a public title can be saved independently of an assigned connection.
            menu.lists(Card(VideoKind.MOVIE,video.match,video.name,video.year),model::redrawHome)
        }
        return menu.show()
    }
}
