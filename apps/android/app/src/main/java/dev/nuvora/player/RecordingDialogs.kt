package dev.nuvora.player

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import android.text.format.Formatter
import android.widget.Toast
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import androidx.core.graphics.drawable.toDrawable
import androidx.lifecycle.viewModelScope
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class RecordingDialogs(
    private val design: Design, private val model: LibraryModel,
    private val present: (AlertDialog.Builder) -> AlertDialog
) {
    private val context = design.context
    private val store = model.recordings
    private val scope = model.recordingScope()
    private fun text(id: Int) = context.getString(id)
    private fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    private fun message(id: Int) = Toast.makeText(context, id, Toast.LENGTH_LONG).show()
    private fun dialog() = AlertDialog.Builder(context).setNegativeButton(R.string.back, null)
    private fun Recording.range() = programmeRange(context, Programme(start, stop, title, ""))

    private fun work(block: suspend () -> Unit) {
        model.viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message(recordingError(e).label) }
        }
    }

    fun record(item: Title, show: Programme?, playlist: Int?, playing: Screen.Playing?, manual: Boolean) {
        val library = scope ?: return
        val loading = present(dialog().setMessage(R.string.rec_check))
        work {
            val allowed = try { model.reviewRecording(item.id) }
            catch (e: Exception) { loading.dismiss(); throw e }
            if (!loading.isShowing) return@work
            loading.dismiss()
            if (!allowed) {
                present(dialog().setTitle(item.title).setMessage(R.string.rec_denied))
                return@work
            }
            fun confirm(plan: Recording) {
                val warning = if (playing == null || plan.start > epochSeconds()) "" else "\n\n${text(R.string.rec_leave)}"
                val panel = present(dialog().setTitle(plan.title)
                    .setMessage("${plan.range()}\n\n${text(R.string.rec_review)}$warning")
                    .setPositiveButton(R.string.rec_confirm, null))
                panel.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { button ->
                    button.isEnabled = false
                    work {
                        try {
                            model.scheduleRecording(plan, playing)
                            panel.dismiss()
                            message(R.string.rec_saved)
                        } finally { button.isEnabled = true }
                    }
                }
            }
            fun duration(start: Long?) {
                val lengths = listOf(15, 30, 60, 90, 120, 180)
                val labels = lengths.map { context.getString(R.string.rec_minutes, it) }
                present(dialog().setTitle(item.title).setItems(labels.toTypedArray()) { _, i ->
                    val from = start ?: epochSeconds()
                    confirm(Recording(library, item.id, item.title, from, from + lengths[i] * 60))
                })
            }
            val now = epochSeconds()
            if (show != null && show.stop > now) {
                if (show.stop - maxOf(show.start, now) > 86400) return@work message(R.string.rec_unsupported)
                confirm(Recording(library, item.id, show.title, maxOf(show.start, now), show.stop,
                    playlist, show.start))
            } else if (manual) pickTime(::duration)
            else if (playing != null) duration(null)
            else present(dialog().setTitle(item.title).setItems(arrayOf(text(R.string.rec_now),
                text(R.string.rec_manual))) { _, choice ->
                if (choice == 0) duration(null) else pickTime(::duration)
            })
        }
    }

    private fun pickTime(selected: (Long) -> Unit) {
        val date = Calendar.getInstance()
        DatePickerDialog(context, { _, year, month, day ->
            TimePickerDialog(context, { _, hour, minute ->
                date.set(year, month, day, hour, minute, 0)
                val seconds = date.timeInMillis / 1000
                if (seconds > epochSeconds()) selected(seconds) else message(R.string.rec_time_invalid)
            }, date.get(Calendar.HOUR_OF_DAY), date.get(Calendar.MINUTE), DateFormat.is24HourFormat(context)).show()
        }, date.get(Calendar.YEAR), date.get(Calendar.MONTH), date.get(Calendar.DAY_OF_MONTH)).show()
    }

    fun list() {
        val library = scope ?: return
        val loading = present(dialog().setMessage(R.string.loading))
        work {
            val (items, free) = try {
                withContext(Dispatchers.IO) { store.list(library) to availableBytes(context.noBackupFilesDir) }
            } catch (e: Exception) {
                loading.dismiss()
                throw e
            }
            if (!loading.isShowing || library != model.recordingScope()) return@work
            val used = context.getString(R.string.rec_used, size(items.sumOf { it.bytes }),
                size(store.quota(library) * MIB), size(free))
            lateinit var dialog: AlertDialog
            val panel = recordingPanel(design, used, items, { dialog.dismiss() },
                { settings(library, used) }, { list() }, ::details)
            dialog = present(AlertDialog.Builder(context).setView(panel))
            dialog.window?.setBackgroundDrawable(android.graphics.Color.TRANSPARENT.toDrawable())
        }
    }

    private fun details(row: Recording) {
        val running = row.status == RecordingStatus.RUNNING
        val action = when {
            running -> R.string.rec_stop
            row.pending -> R.string.rec_cancel
            else -> R.string.rec_delete
        }
        val builder = dialog().setTitle(row.title)
            .setMessage("${row.range()}\n${text(row.status.label)} · ${size(row.bytes)}")
            .setNegativeButton(R.string.back) { _, _ -> list() }
            .setNeutralButton(action) { _, _ ->
                present(dialog().setTitle(action).setMessage("${row.title}\n${row.range()}")
                    .setPositiveButton(action) { _, _ ->
                        work {
                            withContext(Dispatchers.IO) {
                                if (running) store.stop(row) else store.delete(row)
                            }
                            list()
                        }
                    })
            }
        if (!row.pending && row.bytes > 0) builder.setPositiveButton(R.string.rec_play) { _, _ -> model.watch(row) }
        present(builder)
    }

    private fun settings(library: String, used: String) = with(design) {
        val body = column()
        var quality = store.quality(library)
        var buffer = store.buffer(library)
        var quota = store.quota(library)
        val locks=model.custom.locks(model.uiScope)
        val editable=library.offlineScope() || (model.screen.value as? Screen.Home)?.member?.canEdit==true
        fun <T> select(key:String,label: Int, choices: List<T>, initial: T, change: (T) -> Unit) {
            var index = choices.indexOf(initial)
            val allowed=editable&&!locks.has(key)
            val button = button(context.getString(label, initial)+if(allowed)"" else " · Managed by administrator") {}
            button.isEnabled=allowed
            button.setOnClickListener {
                index = (index + 1) % choices.size
                change(choices[index])
                button.text = context.getString(label, choices[index])
            }
            body.stack(button)
        }
        body.setPadding(dp(20), dp(12), dp(20), dp(12))
        body.setBackgroundColor(design.background)
        body.stack(design.text(used))
        select("recordingQuality", R.string.rec_quality, Recordings.qualities, quality) { quality = it }
        body.stack(text("Applies to recordings and timeshift when the channel offers multiple resolutions.", 14))
        select("recordingBuffer",R.string.rec_buffer, Recordings.buffers, buffer) { buffer = it }
        select("recordingQuota",R.string.rec_quota, Recordings.quotas, quota) { quota = it }
        val panel = present(dialog().setTitle(R.string.rec_limit).setView(scroll(body))
            .setPositiveButton(android.R.string.ok, null))
        panel.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { button ->
            if (!editable) { panel.dismiss(); return@setOnClickListener }
            button.isEnabled = false
            work {
                try {
                    if (library != model.recordingScope()) return@work
                    if (library.offlineScope()) withContext(Dispatchers.IO) { store.configure(library, buffer, quota, quality) }
                    else {
                        if (quality != store.quality(library)) check(model.setProfileOption("recordingQuality", quality))
                        if (buffer != store.buffer(library)) check(model.setProfileOption("recordingBuffer", buffer))
                        if (quota != store.quota(library)) check(model.setProfileOption("recordingQuota", quota))
                    }
                    if (panel.isShowing) list()
                } finally { button.isEnabled = true }
            }
        }
        Unit
    }
}

internal fun recordingPanel(
    design: Design, used: String, items: List<Recording>, close: () -> Unit,
    settings: () -> Unit, refresh: () -> Unit, choose: (Recording) -> Unit
) = with(design) {
    val body = column()
    val inset = dp(18)
    body.setPadding(inset, inset, inset, inset)
    body.background = control(design.background)
    val storage = button(context.getString(R.string.rec_limit), click = settings)
    body.addView(row().apply {
        flex(text(context.getString(R.string.recordings), 21, true))
        addView(button(context.getString(R.string.back), click = close))
    })
    body.stack(text(used, 14), 4)
    body.stack(row().apply {
        flex(storage, 1.4f)
        flex(button(context.getString(R.string.refresh), click = refresh), gap = 8)
    })
    if (items.isEmpty()) body.stack(text(context.getString(R.string.rec_empty)))
    var first = storage
    for (row in items.sortedBy { !it.pending }) {
        val range = programmeRange(context, Programme(row.start, row.stop, row.title, ""))
        val status = context.getString(row.status.label)
        val heading = row.title.take(100)
        val summary = "$heading\n$status\n$range"
        val card = button(summary) { choose(row) }.apply {
            gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            isSingleLine = false
            maxLines = 6
            ellipsize = android.text.TextUtils.TruncateAt.END
            contentDescription = summary
            text = SpannableString(summary).apply {
                val label = heading.length + 1
                val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                setSpan(RelativeSizeSpan(.9f), label, length, flags)
                setSpan(ForegroundColorSpan(accent), label, label + status.length, flags)
                setSpan(ForegroundColorSpan(secondary), label + status.length, length, flags)
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        body.stack(card)
        if (first === storage) first = card
    }
    if (tv) first.post {
        if (first.isInTouchMode) first.requestFocusFromTouch() else first.requestFocus()
    }
    scroll(body)
}
