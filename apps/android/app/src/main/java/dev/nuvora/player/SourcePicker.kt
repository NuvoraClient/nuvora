package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import kotlinx.coroutines.*

// Tabs and result views stay mounted as the other providers finish. This keeps
// D-pad focus on the same row, even when two addons return the same URL.
internal class SourcePicker(
    private val d: Design,
    title: String,
    private val manageSources: (() -> Unit)? = null,
    retry: () -> Unit
) {
    private class Section(val box: LinearLayout, val heading: TextView, var count: Int = 0)
    private val tabs = d.row()
    private val options = d.column()
    private val checks = d.column()
    private val empty = d.column().apply { isVisible = false }
    private val results = d.scroll(d.column().apply { addView(options); addView(empty); addView(checks) })
    private val message = d.text("Checking sources…", 14)
    private val sections = linkedMapOf<WatchTab, Section>()
    private val buttons = linkedMapOf<WatchTab?, Button>()
    private val labels = linkedMapOf<WatchStep, TextView>()
    private val pending = mutableSetOf<WatchStep>()
    private var selected: WatchTab? = null
    private var shown = 0
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val metadata = Dispatchers.IO.limitedParallelism(3)
    private var done = false
    private var partial = false
    var onDismiss: () -> Unit = {}
    val dialog: AlertDialog

    init {
        with(d) {
            addTab(null)
            val layout = column().apply {
                setPadding(dp(18), dp(12), dp(18), dp(12))
                stack(row().apply {
                    flex(text(title, 20, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                    addView(button("Refresh") { close(); retry() })
                    addView(button("Close") { close() }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(6) })
                }, 0)
                stack(HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(tabs, WRAP, WRAP)
                }, 8)
                stack(message.apply { setTextColor(contrast(accent, d.background)); accessibilityLiveRegion=android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE }, 2)
                flex(results)
            }
            dialog = AlertDialog.Builder(context).setView(layout).show()
            dialog.window?.apply {
                setBackgroundDrawable(GradientDrawable().apply {
                    setColor(d.background)
                    cornerRadius = dp(18).toFloat()
                })
                val metrics = context.resources.displayMetrics
                setLayout(minOf(dp(760), metrics.widthPixels - dp(24)), minOf(dp(650), metrics.heightPixels - dp(40)))
            }
            dialog.setOnDismissListener { jobs.cancel(); onDismiss() }
            if (tv) buttons.getValue(null).requestFocus()
        }
    }

    private fun close() = dialog.dismiss()

    private fun addTab(tab: WatchTab?) = with(d) {
        val button = button(tab?.name ?: "All", tab == selected) {
            selected = tab
            for ((key, control) in buttons) {
                val active = key == tab
                control.isSelected = active
                control.background = control(if (active) context.getColor(R.color.violet) else surface)
                control.setTextColor(if (active) context.getColor(R.color.text) else textColor)
            }
            update()
            results.scrollTo(0, 0)
        }.apply {
            isSelected = tab == selected
            maxWidth = dp(232)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        buttons[tab] = button
        tabs.addView(button, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(7) })
    }

    private fun section(tab: WatchTab) = sections.getOrPut(tab) {
        with(d) {
            addTab(tab)
            val heading = text("", 15, true)
            val box = column()
            box.stack(heading, 0)
            this@SourcePicker.options.stack(box, 3)
            Section(box, heading)
        }
    }

    private fun update() {
        for ((key, section) in sections) {
            section.box.isVisible = section.count > 0 && (selected == null || selected == key)
            val prefix = when (key.origin) {
                Origin.ADDON, Origin.SERVER, Origin.PLAYLIST ->
                    if (key.name == key.origin.display) "" else "${key.origin.display}   /   "
                else -> ""
            }
            section.heading.text = d.context.getString(R.string.source_status, prefix + key.name, section.count.toString())
        }
        for ((step, label) in labels) {
            label.isVisible = (selected == null || step.tab == selected) &&
                (step in pending || step.tab?.let { sections[it]?.count } == 0 || step in failed)
        }
        val count = selected?.let { sections[it]?.count } ?: shown
        empty.isVisible = done && !partial && shown == 0 && selected == null
        val busy = !done && (selected == null || pending.any { it.tab == selected || it.tab == null })
        message.text = when {
            count > 0 -> "$count " + (if (count == 1) "source" else "sources") + if (busy) "    ·    Checking…" else ""
            busy -> "Checking sources…"
            partial && (selected == null || failed.any { it.tab == selected }) -> "Some sources couldn’t be checked"
            selected != null -> "No matching sources"
            else -> "Unavailable in your sources"
        }
    }

    private val failed = mutableSetOf<WatchStep>()

    fun status(step: WatchStep, state: String) = with(d) {
        if (done) return@with
        step.tab?.let(::section)
        val label = labels.getOrPut(step) { text("", 14).also { checks.stack(it, 2) } }
        if (state == "Checking…") pending.add(step) else pending.remove(step)
        if (state == "Incomplete") failed.add(step)
        val result = if (state == "Done" && step.tab?.let { sections[it]?.count } == 0) "No matches" else state
        label.text = context.getString(R.string.source_status, step.label, result)
        update()
    }

    private fun bindTracks(card: LinearLayout, source: SourceTracks) = with(d) {
        val video = text("", 14)
        val audio = text("", 14)
        for (line in listOf(video, audio)) {
            line.setPadding(0, 0, 0, dp(4))
            line.maxLines = 3
            line.ellipsize = TextUtils.TruncateAt.END
            card.stack(line, 0)
        }
        fun render(tracks: TrackLines) {
            video.text = context.getString(R.string.source_video,tracks.video)
            video.isVisible = tracks.video.isNotEmpty()
            audio.text = context.getString(R.string.source_audio,tracks.audio)
            audio.isVisible = tracks.audio.isNotEmpty()
        }
        val known = source.known
        render(known)
        val lookup = source.lookup ?: return@with
        if (known.complete) return@with
        jobs.launch {
            val found = try {
                withContext(metadata) { lookup() }
            } catch (e: Exception) {
                ensureActive()
                return@launch
            }
            render(TrackLines(found.video.ifBlank { known.video }, found.audio.ifBlank { known.audio }))
        }
    }

    fun show(choices: List<WatchOption>) = with(d) {
        if (done) return@with
        for (i in shown until choices.size) {
            val choice = choices[i]
            val group = section(choice.tab)
            val lines = choice.label.split('\n', limit = 2)
            val card = column().apply {
                background = control()
                isFocusable = true
                setPadding(dp(16), dp(6), dp(16), dp(6))
                stack(text(lines.first(), 16, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, 0)
                val details = listOfNotNull(choice.details.takeIf { it.isNotBlank() },
                    choice.bytes.takeIf { it > 0 }?.let { android.text.format.Formatter.formatShortFileSize(context, it) })
                if (details.isNotEmpty()) stack(text(details.joinToString(" · "), 14, true).apply {
                    setTextColor(accent)
                    setPadding(0, 0, 0, dp(4))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }, 0)
                lines.getOrNull(1)?.let {
                    stack(text(it, 14).apply {
                        setPadding(0, 0, 0, dp(5))
                        maxLines = 3
                        ellipsize = TextUtils.TruncateAt.END
                    }, 0)
                }
                setOnClickListener { close(); choice.play() }
            }
            group.count++
            group.box.stack(card, 5)
            choice.tracks?.let { bindTracks(card, it) }
            shown++
        }
        update()
    }

    fun finish(incomplete: Boolean) {
        if (done) return
        done = true
        partial = incomplete
        if (!partial && shown == 0) with(d) {
            if (manageSources == null) {
                empty.stack(text(context.getString(R.string.source_ask_admin), 15))
            } else {
                empty.stack(text(context.getString(R.string.source_setup_help), 15))
                empty.stack(button(context.getString(R.string.source_open_settings), true) {
                    close()
                    manageSources.invoke()
                })
            }
        }
        for (step in pending) {
            labels[step]?.text = d.context.getString(R.string.source_status, step.label,
                d.context.getString(R.string.source_expired))
            failed.add(step)
        }
        pending.clear()
        update()
    }
}
