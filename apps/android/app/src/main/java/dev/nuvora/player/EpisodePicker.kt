package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.doOnDetach
import androidx.core.view.isVisible
import kotlinx.coroutines.*

internal fun Design.episodePicker(anchor: View, state: Screen.Playing, model: LibraryModel, save: () -> Unit,
                                  currentProgress: () -> Float?) {
    val scope = MainScope()
    val play = state.catalogPlay
    val metadata = play?.film?.episodes.orEmpty().filter { it.season > 0 }.associateBy { it.season to it.number }
    val images = scope.async(start = CoroutineStart.LAZY) { runCatching { model.episodeImages(state) }.getOrNull() }
    val short = context.resources.configuration.screenHeightDp < 420
    val content = column()
    val panel = column().apply { setPadding(dp(16), dp(8), dp(16), dp(14)) }
    val dialog = AlertDialog.Builder(context).setView(panel).create()
    panel.stack(row().apply {
        flex(text(play?.film?.title ?: "Seasons and episodes", 18, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        addView(action("Close",R.drawable.ic_close) { dialog.dismiss() })
    }, 0)
    panel.stack(content, 2)
    dialog.setOnDismissListener { scope.cancel() }
    anchor.doOnDetach { dialog.dismiss() }
    dialog.show()
    dialog.window?.apply {
        setGravity(Gravity.BOTTOM)
        setBackgroundDrawable(GradientDrawable().apply {
            setColor(background)
            cornerRadius = dp(18).toFloat()
        })
        setLayout(minOf(dp(900), context.resources.displayMetrics.widthPixels - dp(16)), WRAP)
    }

    fun rail(line: LinearLayout) = carousel().apply {
        isHorizontalScrollBarEnabled = false
        addView(line, WRAP, WRAP)
    }

    fun display(items: List<Episode>) {
        content.removeAllViews()
        val bySeason = items.filter { it.season > 0 }.groupBy { it.season }.toSortedMap()
        if (bySeason.isEmpty()) {
            content.stack(text("No other episodes available"))
            return
        }
        val tabs = ActionRow(context)
        val episodes = row()
        val visible = rail(episodes)
        val synopsis = text("", 14).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            isVisible = false
        }
        content.stack(rail(tabs), 0)
        content.stack(visible, 8)
        content.stack(synopsis, 0)
        val active = play?.episode?.season ?: items.firstOrNull { it.id == state.title?.id }?.season
        val current = active?.takeIf { it in bySeason } ?: bySeason.firstKey()
        val width = dp(if (wide) 174 else 148)
        var visibleSeason: Int? = null
        fun select(season: Int, moveFocus: Boolean) {
            if(visibleSeason==season && !moveFocus) return
            visibleSeason=season
            var selected = tabs.getChildAt(0)
            for (i in 0 until tabs.childCount) {
                val tab = tabs.getChildAt(i)
                if (tab.tag == season) selected = tab
                tab.isSelected = tab.tag == season
                tab.background = control(if (tab.tag == season) context.getColor(R.color.violet) else surface)
            }
            episodes.removeAllViews()
            visible.scrollTo(0, 0)
            synopsis.isVisible = false
            val rows = bySeason.getValue(season).sortedBy { it.episode }
            val index = rows.indexOfFirst { ep ->
                play?.episode?.let { it.season == season && it.number == ep.episode } ?: (ep.id == state.title?.id)
            }
            fun append(offset: Int) {
                for (i in offset until minOf(offset + 20, rows.size)) {
                    val ep = rows[i]
                    val meta = metadata[season to ep.episode]
                    val title = meta?.title ?: cleanEpisodeName(ep.title).substringAfterLast(" · ")
                    val caption = "E${ep.episode}   $title"
                    val playing = i == index
                    val fraction = if (playing) currentProgress() else ep.fraction
                    val meter = watchMeter(fraction)
                    val description = if (playing) "Now playing · $caption" else caption
                    val art = ImageView(context).apply {
                        scaleType = ImageView.ScaleType.CENTER
                        setImageDrawable(icon(R.drawable.ic_episode, secondary, 26))
                    }
                    val tile = column().apply {
                        id = View.generateViewId()
                        nextFocusUpId = selected.id
                        isFocusable = true
                        contentDescription = description + fraction.watchLabel()
                        background = control(if (playing) context.getColor(R.color.violet) else surface)
                        foreground = control(Color.TRANSPARENT)
                        clipToOutline = true
                        setPadding(dp(8),dp(8),dp(8),dp(6))
                        addView(art, MATCH, if (short) dp(58) else (width-dp(16)) * 9 / 16)
                        addView(meter, MATCH, dp(4))
                        stack(text(if (playing) "▶  $caption" else caption, 14, true).apply {
                            showWatched(this, fraction)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(dp(8), dp(8), dp(8), dp(8))
                        }, 0)
                        setOnFocusChangeListener { _, focused ->
                            if (focused) {
                                selected.nextFocusDownId = id
                                synopsis.text = meta?.description
                                synopsis.isVisible = !short && !meta?.description.isNullOrBlank()
                            }
                        }
                        setOnClickListener {
                            dialog.dismiss()
                            if (!playing) { save(); model.pickEpisode(state, ep) }
                        }
                    }
                    episodes.addView(tile, LinearLayout.LayoutParams(width, WRAP).apply { marginEnd = dp(12) })
                    if (playing) {
                        val ticker = scope.launch {
                            while (isActive) {
                                delay(1000)
                                val progress = currentProgress()
                                meter.showFraction(progress)
                                tile.contentDescription = description + progress.watchLabel()
                            }
                        }
                        tile.doOnDetach { ticker.cancel() }
                    }
                    if (!meta?.image.isNullOrBlank()) tile.whenVisible {
                        val task = scope.launch {
                            val still = runCatching { images.await()?.image(meta.image, 480) }.getOrNull() ?: return@launch
                            ensureActive()
                            art.scaleType = ImageView.ScaleType.CENTER_CROP
                            art.setImageBitmap(still)
                        }
                        tile.doOnDetach { task.cancel() }
                    }
                }
                if (offset + 20 < rows.size) episodes.loadAtEnd { append(offset + 20) }
            }
            append(0)
            val target = episodes.getChildAt(index.coerceAtLeast(0).coerceAtMost(episodes.childCount - 1))
            selected.nextFocusDownId = target.id
            if (moveFocus && tv) target.post { target.requestFocus() }
        }
        for (season in bySeason.keys) {
            val tab = button("Season $season") { select(season, true) }.apply {
                id = View.generateViewId()
                tag = season
                setOnFocusChangeListener { _,focused -> if(focused && !isInTouchMode)select(season,false) }
            }
            tabs.addView(tab, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(6) })
            if (tv && current == season) tab.post { tab.requestFocus() }
        }
        select(current, false)
    }

    fun load() {
        content.removeAllViews()
        content.stack(skeleton(lines = true))
        scope.launch {
            try {
                if (metadata.isEmpty() || play == null) display(model.availableEpisodes(state))
                else {
                    val history = runCatching { model.episodeProgress(play.film) }.getOrDefault(emptyMap())
                    ensureActive()
                    display(metadata.values.map { Episode(0, 0, it.title, it.season, it.number, history[it.id]) })
                }
            } catch (e: Exception) {
                ensureActive()
                content.removeAllViews()
                content.stack(button("Couldn’t load episodes · Retry") { load() })
            }
        }
    }
    load()
}
