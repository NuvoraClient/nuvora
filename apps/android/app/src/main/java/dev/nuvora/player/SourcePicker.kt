package dev.nuvora.player

import android.app.AlertDialog
import android.view.View
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.ListView
import android.widget.BaseAdapter
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.widget.Button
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
    private val tabs = ActionRow(d.context)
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
    var interacted=false
        private set
    private val choices=mutableListOf<WatchOption>()
    private val ids=mutableMapOf<WatchOption,Long>()
    private val cards=mutableMapOf<WatchOption,View>()
    private val shown get()=choices.size
    private val list=ListView(d.context).apply {
        isVisible=false
        divider=null
        dividerHeight=d.dp(10)
        selector=d.control(android.graphics.Color.TRANSPARENT)
        setDrawSelectorOnTop(true)
        clipToPadding=false
        setPadding(d.dp(4),d.dp(6),d.dp(4),d.dp(8))
    }
    private val adapter=object:BaseAdapter(){
        var rows=listOf<WatchOption>()
        override fun getCount()=rows.size
        override fun getItem(position:Int)=rows[position]
        override fun getItemId(position:Int)=ids.getValue(rows[position])
        override fun hasStableIds()=true
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View {
            val item=rows[position]
            val view=convertView as? LinearLayout ?: d.column()
            if(view.tag!==item) {
                view.removeAllViews()
                view.tag=item
                bind(view,item,true)
            }
            return view
        }
    }

    fun order(tabs:List<WatchTab>) {
        tabs.forEach { section(it) }
        update()
    }
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val metadata = Dispatchers.IO.limitedParallelism(3)
    // A card can move between the small view, the recycled list and several tabs.
    // Share the request and its result until this picker is dismissed.
    private val lookups = mutableMapOf<SourceTracks, Deferred<TrackLines>>()
    private val resolved = mutableMapOf<SourceTracks, TrackLines>()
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
                    addView(action("Refresh", R.drawable.ic_refresh) { close(); retry() })
                    addView(action("Close", R.drawable.ic_close) { close() }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(6) })
                }, 0)
                stack(carousel().apply {
                    isHorizontalScrollBarEnabled = false
                    addView(tabs, WRAP, WRAP)
                }, 8)
                stack(message.apply { setTextColor(contrast(accent, d.background)); accessibilityLiveRegion=android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE }, 2)
                flex(results)
                list.adapter=adapter
                list.setOnItemClickListener { _,_,index,_ ->
                    val choice=adapter.getItem(index)
                    if(choice.playable) { close(); choice.play() }
                }
                flex(list)
            }
            dialog = AlertDialog.Builder(context).setView(layout).show()
            dialog.window?.apply {
                setBackgroundDrawable(GradientDrawable().apply {
                    setColor(d.background)
                    cornerRadius = dp(18).toFloat()
                })
                val metrics = context.resources.displayMetrics
                setLayout(minOf(dp(960), metrics.widthPixels - dp(24)), minOf(dp(650), metrics.heightPixels - dp(40)))
            }
            dialog.setOnDismissListener { jobs.cancel(); onDismiss() }
            if (tv) buttons.getValue(null).requestFocus()
        }
    }

    private fun close() = dialog.dismiss()

    private fun addTab(tab: WatchTab?) = with(d) {
        val button = button(tab?.name ?: "All", tab == selected) {
            if(selected==tab)return@button
            interacted=true
            selected = tab
            for ((key, control) in buttons) {
                val active = key == tab
                control.isSelected = active
                control.background = control(if (active) context.getColor(R.color.violet) else surface)
                control.setTextColor(if (active) context.getColor(R.color.text) else textColor)
            }
            update()
            resetResults()
        }.apply {
            id = View.generateViewId()
            isSelected = tab == selected
            setOnKeyListener { _,code,event ->
                if(code!=KeyEvent.KEYCODE_DPAD_DOWN || event.action!=KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                if(list.isVisible && adapter.count>0) {
                    list.requestFocus()
                    list.setSelectionFromTop(0,0)
                    true
                } else {
                    val first=sections.values.firstOrNull { it.box.isVisible }?.box?.getChildAt(1)
                    if(first==null) false else {
                        first.requestFocus()
                        results.scrollTo(0,0)
                        true
                    }
                }
            }
            setOnFocusChangeListener { _,focused ->
                if(focused && !isInTouchMode && selected!=tab) performClick()
            }
        }
        buttons[tab] = button
        tabs.addView(button, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(7) })
    }

    private fun section(tab: WatchTab) = sections.getOrPut(tab) {
        with(d) {
            addTab(tab)
            val heading = text("", 15, true).apply { setPadding(0,dp(5),0,0) }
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
                Origin.ADDON ->
                    if (key.name == key.origin.display) "" else "${key.origin.display}   /   "
                else -> ""
            }
            section.heading.text = d.context.getString(R.string.source_status, prefix + key.name, section.count.toString())
        }
        for ((step, label) in labels) {
            label.isVisible = (selected == null || step.tab == selected) &&
                (step in pending || step.tab?.let { sections[it]?.count } == 0 || step in failed)
        }
        displayList()
        val count = selected?.let { sections[it]?.count } ?: shown
        empty.isVisible = done && !partial && shown == 0 && selected == null
        val busy = !done && (selected == null || pending.any { it.tab == selected || it.tab == null })
        message.text = when {
            count > 0 && !busy && (partial || failed.isNotEmpty()) && selected==null -> "$count sources · Some checks failed"
            count > 0 -> "$count " + (if (count == 1) "source" else "sources") + if (busy) "    ·    Checking…" else ""
            busy -> "Checking sources…"
            selected!=null && failed.any { it.tab==selected } -> labels[failed.first { it.tab==selected }]?.text.toString()
            partial && selected==null -> "Some sources couldn’t be checked"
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
        if (state !in listOf("Checking…","Done")) failed.add(step)
        val result = if (state == "Done" && step.tab?.let { sections[it]?.count } == 0) "No matches" else state
        label.text = context.getString(R.string.source_status, step.label, result)
        update()
    }

    private fun bindTracks(card: LinearLayout, source: SourceTracks) = with(d) {
        val video = text("", 14)
        val audio = text("", 14)
        for (line in listOf(video, audio)) {
            line.setPadding(0, 0, 0, dp(4))
            card.stack(line, 0)
        }
        fun render(tracks: TrackLines) {
            video.text = context.getString(R.string.source_video,tracks.video)
            video.isVisible = tracks.video.isNotEmpty()
            audio.text = context.getString(R.string.source_audio,tracks.audio)
            audio.isVisible = tracks.audio.isNotEmpty()
        }
        val sourceOwner=card.tag
        val known = resolved[source] ?: source.known
        render(known)
        val lookup = source.lookup ?: return@with
        if (source in resolved) return@with
        val pending = lookups.getOrPut(source) {
            jobs.async(metadata) {
                val found = try { lookup() } catch (_: Exception) { ensureActive(); TrackLines() }
                TrackLines(found.video.ifBlank { known.video }, found.audio.ifBlank { known.audio })
            }
        }
        jobs.launch {
            val result = pending.await()
            resolved[source] = result
            if (card.tag === sourceOwner) render(result)
        }
    }

    private fun bind(card:LinearLayout,choice:WatchOption,recycled:Boolean) = with(d) {
        val lines=choice.label.split('\n',limit=2)
        card.apply {
            background=control()
            isFocusable=!recycled
            setPadding(dp(18),dp(12),dp(18),dp(12))
            if(recycled)stack(text(choice.tab.name,13,true).apply { setTextColor(accent) },0)
            stack(text(lines.first(),16,true).apply { setPadding(0,dp(1),0,dp(3)) },0)
            val details=listOfNotNull(choice.details.takeIf { it.isNotBlank() },choice.bytes.takeIf { it>0 }?.let {
                android.text.format.Formatter.formatShortFileSize(context,it)
            })
            if(details.isNotEmpty())stack(text(details.joinToString(" · "),14,true).apply {
                setTextColor(accent)
                setPadding(0,dp(2),0,dp(6))
            },0)
            lines.getOrNull(1)?.let { stack(text(it,14),0) }
            choice.tracks?.let { bindTracks(card,it) }
            if(!recycled)setOnClickListener { if(choice.playable){ close();choice.play() } }
        }
    }

    private fun resetResults() {
        results.scrollTo(0,0)
        if(list.isVisible && adapter.count>0) list.setSelectionFromTop(0,0)
    }

    private fun displayList() {
        list.nextFocusUpId=buttons.getValue(selected).id
        val large=shown>24 && (selected==null || (sections[selected]?.count ?: 0)>0)
        val previous=if(large && results.hasFocus())cards.entries.firstOrNull { it.value.hasFocus() }?.key else null
        results.isVisible=!large
        list.isVisible=large
        if(!large)return
        val rank=sections.keys.withIndex().associate { it.value to it.index }
        val rows=choices.filter { selected==null || it.tab==selected }.sortedBy { rank[it.tab] }
        if(rows==adapter.rows)return

        // ListView selects a row even while the tabs have focus. Only anchor
        // a real selection, or the first visible card during touch scrolling.
        val anchor=when {
            list.hasFocus() -> list.selectedView
            list.isInTouchMode && list.canScrollVertically(-1) -> list.getChildAt(0)
            else -> null
        }
        val choice=previous ?: (anchor?.tag as? WatchOption)
        val index=choice?.let(rows::indexOf) ?: -1
        val top=anchor?.let { it.top-list.paddingTop } ?: 0
        adapter.rows=rows
        adapter.notifyDataSetChanged()
        if(previous!=null)list.requestFocus()
        if(index>=0)list.setSelectionFromTop(index,top) else resetResults()
    }

    fun show(choices: List<WatchOption>) = with(d) {
        if (done) return@with
        val before=shown
        for (i in before until choices.size) {
            val choice=choices[i]
            val group=section(choice.tab)
            group.count++
            ids[choice]=i.toLong()
            this@SourcePicker.choices.add(choice)
            if(choices.size<=24) group.box.stack(column().also {
                cards[choice]=it
                bind(it,choice,false)
            },10)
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
