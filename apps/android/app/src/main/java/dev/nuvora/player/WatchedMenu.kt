package dev.nuvora.player

import android.app.AlertDialog
import android.view.View
import android.widget.TextView

internal fun View.watchedMenu(title: String, watched: Boolean, sources: (() -> Unit)? = null, change: (Boolean) -> Unit): Boolean {
    val action = context.getString(if (watched) R.string.mark_unwatched else R.string.mark_watched)
    AlertDialog.Builder(context)
        .setTitle(title)
        .setItems(if (sources == null) arrayOf(action) else arrayOf(action, context.getString(R.string.show_sources))) { _, index ->
            if (index == 0) change(!watched) else sources?.invoke()
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show().ownedBy(this)
    return true
}

internal fun View.enableWatchedMenu(item: Title, model: LibraryModel, close: () -> Unit = {}) {
    if (item.canResume && item.revision != null) setOnLongClickListener {
        it.watchedMenu(item.title, item.watched) {
            close()
            model.toggleWatched(item)
        }
    }
}

internal fun View.seasonMenu(season: Int, size: Int, change: (Boolean) -> Unit): Boolean {
    AlertDialog.Builder(context)
        .setTitle("Season $season")
        .setItems(arrayOf("Mark season watched", "Mark season unwatched")) { _, which ->
            val watched = which == 0
            val label = if (watched) "watched" else "unwatched"
            val episodes = if (size == 1) "1 episode" else "$size episodes"
            AlertDialog.Builder(context)
                .setTitle("Season $season")
                .setMessage("Mark $episodes as $label? This clears their resume points.")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(if (watched) R.string.mark_watched else R.string.mark_unwatched) { _, _ ->
                    change(watched)
                }.show().ownedBy(this)
        }.setNegativeButton(android.R.string.cancel, null)
        .show().ownedBy(this)
    return true
}

internal fun Design.showWatched(label: TextView, fraction: Float?) {
    val check = if (fraction == 1f && options.optBoolean("watched", true)) icon(R.drawable.ic_check, accent, 16) else null
    label.compoundDrawablePadding = dp(5)
    label.setCompoundDrawablesRelative(null, null, check, null)
}
