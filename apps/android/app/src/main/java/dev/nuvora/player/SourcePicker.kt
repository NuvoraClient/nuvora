package dev.nuvora.player

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.view.KeyEvent
import android.widget.FrameLayout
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
import kotlinx.coroutines.sync.withPermit

// Tabs and result views stay mounted as the other providers finish. This keeps
// D-pad focus on the same row, even when two addons return the same URL.
internal class SourcePicker(
    private val d: Design,
    title: String,
    private val manageSources: (() -> Unit)? = null,
    private val preferences:SourcePreferences?=null,
    waiting: Boolean = false,
    private val automatic: Boolean = false,
    started: Long = android.os.SystemClock.elapsedRealtime(),
    private val canStart: () -> Boolean = { true },
    private val rules: SourceRules = SourceRules(),
    private var restoreTab:String?=null,
    retry: (String?) -> Unit
) {
    private class Section(val box: LinearLayout, val heading: TextView, var count: Int = 0)
    private val tabs = ActionRow(d.context)
    private val options = d.column()
    private val checks = d.column()
    private val empty = d.column().apply { isVisible = false }
    private val connectionMessage = d.text("", 16).apply {
        gravity = Gravity.CENTER
        setPadding(d.dp(16), d.dp(40), d.dp(16), d.dp(16))
        isVisible = false
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val results = d.scroll(d.column().apply {
        addView(options)
        addView(connectionMessage)
        addView(empty)
        addView(checks)
    })
    private val spacious=d.wide && d.context.resources.displayMetrics.widthPixels>=d.dp(660)
    private val message = d.text("Checking sources…", 13).apply {
        setTextColor(d.contrast(d.accent,d.background))
        accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(0,0,d.dp(12),0)
    }
    private val fallback = d.text("No verified match within your limits. Choose a source manually.", 13).apply {
        isVisible = false
        setTextColor(d.contrast(d.accent, d.background))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val sections = linkedMapOf<WatchTab, Section>()
    private val buttons = linkedMapOf<WatchTab?, Button>()
    private val labels = linkedMapOf<WatchStep, TextView>()
    private val pending = mutableSetOf<WatchStep>()
    private var selected: WatchTab? = null
    private val choices=mutableListOf<WatchOption>()
    private val ids=mutableMapOf<WatchOption,Long>()
    private val cards=mutableMapOf<WatchOption,View>()
    private val shown get()=choices.size
    private val list=ListView(d.context).apply {
        isVisible=false
        divider=null
        dividerHeight=d.dp(5)
        isVerticalScrollBarEnabled=true
        isSmoothScrollbarEnabled=false
        selector=d.control(android.graphics.Color.TRANSPARENT)
        setDrawSelectorOnTop(true)
        clipToPadding=true
        setPadding(d.dp(2),d.dp(4),d.dp(6),d.dp(4))
    }
    private val adapter=object:BaseAdapter(){
        var rows=listOf<WatchOption>()
        override fun getCount()=rows.size
        override fun getItem(position:Int)=rows[position]
        override fun getItemId(position:Int)=ids.getValue(rows[position])
        override fun hasStableIds()=true
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View {
            val item=rows[position]
            val view=convertView as? SourceCard ?: SourceCard(true)
            if(view.tag!==item) view.bind(item)
            return view
        }
    }

    private val original=linkedSetOf<WatchTab>()

    fun order(tabs:List<WatchTab>) {
        if (done || !dialog.isShowing) return
        original.addAll(tabs)
        // Reserve provider order without exposing unverified addon assignments.
        (preferences?.ordered(tabs) ?: tabs).forEach { section(it, reveal = it.origin != Origin.ADDON) }
        update()
    }

    private fun reorder() {
        val prefs=preferences ?: return
        val current = sections.keys.filter { it in buttons }
        if (current.isEmpty()) return
        d.providerOrder(prefs, current, { it.show().ownedBy(content) }) {
            val ordered=prefs.ordered(original.toList())
            val before=sections.toMap()
            sections.clear()
            var buttonIndex = 1
            for((index,tab) in ordered.withIndex()) {
                val group=before.getValue(tab)
                sections[tab]=group
                buttons[tab]?.let { button ->
                    tabs.removeView(button)
                    tabs.addView(button, buttonIndex++)
                }
                options.removeView(group.box)
                options.addView(group.box,index)
            }
            update()
            resetResults()
            buttons[selected]?.requestFocus()
        }
    }
    val episodes = EpisodeChecks {
        withContext(Dispatchers.Main) {
            if (!done && dialog.isShowing) updateSummary()
        }
    }
    private val opened = started
    private var firstPlayable = false
    private var backgroundChecks = false
    private var expired = false
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val calls = PickerCalls()
    private val deadline = started + 45_000L
    private fun remaining() = deadline - android.os.SystemClock.elapsedRealtime()

    private fun stop() {
        jobs.cancel()
        calls.cancel()
    }

    private var timer: Job? = null

    // The deadline runs on Main independently of a blocking platform read.
    // Each child has its own socket set and cannot publish after cancellation.
    private suspend fun checkEdition(request: EpisodeChecks.Request): String {
        val sockets = PickerCalls()
        val read = jobs.async(Dispatchers.IO + sockets.context) {
            try {
                request.run()
                "Done"
            } catch (e: Exception) {
                ensureActive()
                if (e is java.net.SocketTimeoutException || e is ServerError && e.status == 504)
                    "Timed out" else "Unavailable"
            }
        }
        return try {
            withTimeoutOrNull(45_000L) { read.await() } ?: "Timed out"
        } finally {
            read.cancel()
            sockets.cancel()
        }
    }

    private fun continueChecking() {
        backgroundChecks = true
        updateSummary()
        jobs.launch {
            List(2) {
                launch {
                    while (isActive) {
                        val request = episodes.next() ?: break
                        val step = labels.keys.firstOrNull { it.tab == request.tab }
                            ?: WatchStep(request.tab.name, request.tab)
                        val result = episodes.providers.withPermit { checkEdition(request) }
                        episodes.completed(request.tab)
                        if (result != "Done" || !episodes.queued(request.tab)) status(step, result)
                    }
                }
            }.joinAll()
            finish(false)
        }
    }

    fun resolve(request: suspend () -> WatchResult) {
        timer?.cancel()
        timer=jobs.launch {
            delay(remaining().coerceAtLeast(0L))
            stop()
            if (!done && dialog.isShowing) {
                expired=true
                reveal()
                finish(true)
            }
        }
        jobs.launch(Dispatchers.IO + calls.context) {
            val result = try { request() }
                catch (_: Exception) { ensureActive(); WatchResult(emptyList(), true) }
            withContext(Dispatchers.Main) {
                if (remaining() > 0) finish(result.partial)
            }
        }
    }
    private val metadata = Dispatchers.IO.limitedParallelism(3)
    // A card can move between the small view, the recycled list and several tabs.
    // Share the request and its result until this picker is dismissed.
    private val lookups = mutableMapOf<SourceTracks, Deferred<TrackLines>>()
    private val resolved = mutableMapOf<SourceTracks, TrackLines>()
    private var done = false
    private var partial = false
    var onDismiss: () -> Unit = {}
    var onChoice: () -> Unit = {}
    private fun launchChoice(choice: WatchOption) {
        if (!canStart()) return
        onChoice()
        close()
        choice.play()
    }
    val dialog: AlertDialog
    private val content = FrameLayout(d.context)
    private val layout: LinearLayout
    private var deferredRows = emptyList<WatchOption>()
    private var bestAvailable: WatchOption? = null
    private var graceElapsed = false
    private var committed = false

    // All transitions run on Main. Revealing the picker gives the viewer
    // permanent control of this request, including during late provider replies.
    fun candidate(choice: WatchOption, first: Boolean) {
        if (committed || !automatic || !choice.playable || !dialog.isShowing || layout.parent != null) return
        bestAvailable = choice
        if (first || graceElapsed) playMatch(choice)
    }

    private fun manualFallback() = rules.limited || (!rules.includeRemux &&
        deferredRows.any { SourceFacts.releaseType(it.release) == "Remux" })

    private fun chooseAvailable() {
        graceElapsed = true
        val match = bestAvailable
        if (match != null) playMatch(match)
        else if (manualFallback() && deferredRows.isNotEmpty() && layout.parent == null) {
            fallback.isVisible = true
            reveal()
        }
    }

    init {
        with(d) {
            addTab(null)
            layout = column().apply {
                background = panel(d.background, 18)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                stack(row().apply {
                    flex(text(title, if (spacious) 24 else 20, true).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(4),0,dp(8),0)
                    })
                    if(spacious) {
                        message.maxWidth=dp(320)
                        addView(message,WRAP,WRAP)
                    }
                    val size=if(tv)dp(38) else WRAP
                    if(preferences?.orderLocked==false)addView(action(context.getString(R.string.source_order),R.drawable.ic_order,::reorder),
                        LinearLayout.LayoutParams(size,size).apply { marginEnd=dp(6) })
                    addView(action("Refresh", R.drawable.ic_refresh) { if(dialog.isShowing){ close(); retry(selected?.key) } }.apply { tag="refresh" },size,size)
                    addView(action("Close", R.drawable.ic_close) { close() }, LinearLayout.LayoutParams(size, size).apply { marginStart = dp(6) })
                }, 0)
                stack(carousel().apply {
                    isHorizontalScrollBarEnabled = false
                    addView(tabs, WRAP, WRAP)
                }, 8)
                if(!spacious)stack(message,4)
                stack(fallback,4)
                flex(results)
                list.adapter=adapter
                // Some TV remotes have channel keys but no page keys. Use the actual
                // visible rows, since a wrapped filename can span several lines.
                list.setOnKeyListener { _,code,event ->
                    val direction=when(code) {
                        KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> 1
                        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> -1
                        else -> return@setOnKeyListener false
                    }
                    if(event.action==KeyEvent.ACTION_DOWN && adapter.count>0) {
                        val page=(list.lastVisiblePosition-list.firstVisiblePosition).coerceAtLeast(1)
                        val target=(list.selectedItemPosition+direction*page).coerceIn(0,adapter.count-1)
                        list.setSelectionFromTop(target,0)
                    }
                    true
                }
                list.setOnItemClickListener { _,_,index,_ ->
                    val choice=adapter.getItem(index)
                    if(choice.playable) { launchChoice(choice) }
                }
                flex(list)
            }
            if (waiting || automatic) content.addView(column().apply {
                setPadding(dp(20),dp(16),dp(20),dp(16))
                stack(text(title,20,true),0)
                stack(text(context.getString(if (automatic) R.string.source_searching else R.string.source_previous),15),4)
                if (automatic) stack(text(rules.mode + "  ·  " + if (rules.waitSeconds == 0) "First match"
                    else "Wait up to ${rules.waitSeconds} s for a better match", 13), 4)
                stack(button(context.getString(R.string.show_sources), true) { reveal() })
            })
            dialog = AlertDialog.Builder(context).setView(content).show()
            dialog.setOnDismissListener { stop(); onDismiss() }
            dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
                setColor(d.background)
                cornerRadius = dp(18).toFloat()
            })
            if (automatic) jobs.launch {
                delay((started + rules.waitSeconds * 1_000L - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                chooseAvailable()
            } else if (!waiting) reveal()
        }
    }

    // Keep result updates off screen until the selected provider finishes. A
    // manual takeover must also prevent a later result from starting playback.
    fun reveal() = with(d) {
        if (!dialog.isShowing || layout.parent != null) return@with
        bestAvailable = null
        content.removeAllViews()
        content.addView(layout, MATCH, MATCH)
        reveal(layout)
        if (deferredRows.isNotEmpty()) {
            show(deferredRows)
            deferredRows = emptyList()
        }
        val metrics = context.resources.displayMetrics
        if (!wide) dialog.window?.setLayout(MATCH, MATCH)
        else dialog.window?.setLayout(minOf(dp(960), metrics.widthPixels - dp(if(tv)64 else 24)),
            minOf(dp(680), metrics.heightPixels - dp(if(tv)56 else 40)))
        if (tv) buttons.getValue(null).requestFocus()
    }

    private fun close() { stop(); dialog.dismiss() }

    fun playMatch(choice: WatchOption) {
        if (remaining() <= 0 || !canStart() || committed || layout.parent != null || !dialog.isShowing || !choice.playable) return
        committed = true
        launchChoice(choice)
    }

    private fun addTab(tab: WatchTab?, index: Int = tabs.childCount) = with(d) {
        val button = button(tab?.name ?: "All", tab == selected) {
            if(selected==tab)return@button
            restoreTab=null
            selected = tab
            for ((key, control) in buttons) {
                val active = key == tab
                control.isSelected = active
                val fill=if(active) color("accent",context.getColor(R.color.violet)) else surface
                control.background = control(fill)
                control.setTextColor(contrast(if(active) context.getColor(R.color.text) else textColor,fill))
            }
            update()
            resetResults()
        }.apply {
            if(tv) {
                minHeight=dp(36)
                minimumHeight=dp(36)
                setPadding(dp(11),dp(4),dp(11),dp(4))
            }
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
        tabs.addView(button, index, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(7) })
    }

    private fun section(tab: WatchTab, reveal: Boolean = true): Section {
        val section = sections.getOrPut(tab) {
            original.add(tab)
            with(d) {
                val heading = text("", 13, true).apply {
                    setPadding(dp(4), dp(6), 0, dp(2))
                    setTextColor(contrast(accent, d.background))
                }
                val box = column()
                box.stack(heading, 0)
                this@SourcePicker.options.stack(box, 3)
                Section(box, heading)
            }
        }
        if (reveal && tab !in buttons) {
            val earlier = sections.keys.takeWhile { it != tab }.count { it in buttons }
            addTab(tab, earlier + 1)
            if(restoreTab==tab.key){
                restoreTab=null
                buttons[tab]?.let { control ->
                    control.performClick()
                    if(d.tv)control.requestFocus()
                }
            }
        }
        return section
    }

    private fun update(listChanged:Boolean=true) {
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
            val state = when {
                step in pending || !done && step.tab?.let(episodes::queued) == true -> "Checking…"
                step in issues -> issues.getValue(step)
                step.tab?.let { sections[it]?.count } == 0 -> "No matches"
                else -> null
            }
            label.isVisible = selected == null && shown == 0 && state != null
            if (label.isVisible) label.text = d.context.getString(R.string.source_status, step.label, state)
        }
        if (listChanged) displayList()
        updateSummary()
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            for ((key, button) in buttons) {
                if (key == null) continue
                val hint = if (sections[key]?.count == 0) explanation(checking(key), issue(key)) else null
                if (button.tooltipText != hint) button.tooltipText = hint
            }
        }
    }

    private fun updateSummary() {
        val tab = selected
        val count = tab?.let { sections[it]?.count } ?: shown
        val busy = if (tab == null) !done else checking(tab)
        val issue = tab?.let(::issue)
        empty.isVisible = done && !partial && shown == 0 && tab == null
        connectionMessage.isVisible = tab != null && count == 0
        if (connectionMessage.isVisible) connectionMessage.text = explanation(busy, issue)
        val left = if (busy && backgroundChecks) episodes.remaining(tab) else 0
        val total = if (count == 1) "1 source" else "$count sources"
        message.text = when {
            left > 0 -> (if (count > 0) "$total · " else "") + d.context.getString(R.string.source_checking_remaining, left)
            count > 0 && busy -> "$total    ·    Checking…"
            count > 0 && (issue == "Timed out" || tab == null && expired) -> "$total · Timed out · Incomplete · Retry"
            count > 0 && (issue != null || tab==null && partial) -> "$total · Incomplete · Retry"
            count > 0 -> total
            busy -> "Checking sources…"
            tab != null -> issue ?: "No matching sources"
            expired -> "Timed out · Some sources couldn’t be checked"
            partial -> "Some sources couldn’t be checked"
            else -> "Unavailable in your sources"
        }
    }

    // Tabs backed only by the shared index have no individual worker.
    private fun checking(tab: WatchTab) = !done && (episodes.queued(tab) ||
        pending.any { it.tab == tab } || !backgroundChecks && labels.keys.none { it.tab == tab })

    private val issues = mutableMapOf<WatchStep, String>()

    private fun issue(tab: WatchTab): String? {
        val local = issues.entries.firstOrNull { it.key.tab == tab }
        if (local != null) return local.value
        if (labels.keys.any { it.tab == tab }) return null
        return issues.entries.firstOrNull { it.key.sharedIndex }?.value
    }

    private fun explanation(busy: Boolean, issue: String?) = d.context.getString(when {
        busy -> R.string.source_connection_checking
        issue == "Timed out" -> R.string.source_connection_timeout
        issue != null -> R.string.source_connection_unavailable
        else -> R.string.source_connection_empty
    })

    fun status(step: WatchStep, state: String) = with(d) {
        if (done || !dialog.isShowing) return@with
        step.tab?.let(::section)
        labels.getOrPut(step) { text("", 14).also { checks.stack(it, 2) } }
        if (state == "Checking…") pending.add(step) else pending.remove(step)
        // Retain an earlier error when another batch on this connection succeeds.
        if (state != "Checking…" && state != "Done") issues[step] = state
        update(listChanged=false)
    }

    // TextView supports this strategy since API 23. LineBreaker inlines the
    // same integer as Layout.BREAK_STRATEGY_SIMPLE on older TVs.
    @android.annotation.SuppressLint("InlinedApi")
    private fun line(value:String,bold:Boolean=false,size:Int=13) = d.text(value,size,bold).apply {
        setPadding(0,0,0,0)
        includeFontPadding=false
        breakStrategy=android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
    }

    private fun bindTracks(view: View, card: LinearLayout, source: SourceTracks) = with(d) {
        val video = card.getChildAt(0) as TextView
        val audio = card.getChildAt(1) as TextView
        card.tag = source
        fun render(tracks: TrackLines) {
            video.text = context.getString(R.string.source_video,tracks.video)
            video.isVisible = tracks.video.isNotEmpty()
            audio.text = context.getString(R.string.source_audio,tracks.audio)
            audio.isVisible = tracks.audio.isNotEmpty()
            if(spacious)card.isVisible=video.isVisible || audio.isVisible
        }
        val sourceOwner=card.tag
        val known = resolved[source] ?: source.known
        render(known)
        val lookup = source.lookup ?: return@with
        if (source in resolved || known.complete && !rules.limited) return@with
        view.whenVisible {
            if (card.tag !== sourceOwner || !jobs.isActive || !dialog.isShowing) return@whenVisible
            val pending = lookups.getOrPut(source) {
                jobs.async(metadata + calls.context) {
                    val found = try { episodes.providers.withPermit { runInterruptible { lookup() } } }
                        catch (_: Exception) { ensureActive(); TrackLines() }
                    TrackLines(found.video.ifBlank { known.video }, found.audio.ifBlank { known.audio })
                }
            }
            jobs.launch {
                val result = pending.await()
                resolved[source] = result
                if (card.tag === sourceOwner) render(result)
            }
        }
    }

    // Keep the text hierarchy when ListView reuses a row. A late track
    // response must still belong to the current source before it can render.
    private inner class SourceCard(private val recycled:Boolean):LinearLayout(d.context) {
        private val provider=line("",true)
        private val fileSize=line("")
        private val title=line("",true,15)
        private val details=line("",true)
        private val description=line("")
        private val tracks=d.column()

        init {
            with(d) {
                val tint=contrast(accent,surface)
                provider.setTextColor(tint)
                details.setTextColor(tint)
                this@SourceCard.background=control()
                if(!recycled) scaleFeedback(duration(Motion.PRESS))
                isFocusable=!recycled
                orientation=if(spacious) HORIZONTAL else VERTICAL
                gravity=Gravity.CENTER_VERTICAL
                minimumHeight=if(tv)dp(44) else maxOf(dp(48),(48*resources.displayMetrics.density).toInt())
                val inset = dp(if (recycled && spacious) 7 else 12)
                setPadding(dp(14),inset,dp(14),inset)
                if(recycled && spacious) {
                    val left=column()
                    left.stack(provider,0)
                    left.stack(fileSize,1)
                    addView(left,dp(116),WRAP)
                }
                val body=if(spacious)column().also { flex(it,1f,if(recycled)10 else 0) } else this@SourceCard
                if(recycled && !spacious)body.stack(provider,0)
                body.stack(title,0)
                body.stack(details,if (recycled) 1 else 4)
                body.stack(description,2)
                tracks.stack(line("",size=14),if (spacious) 1 else 5)
                tracks.stack(line(""),3)
                if(spacious)flex(tracks,1.35f,14) else body.stack(tracks,0)
            }
        }

        fun bind(choice:WatchOption) {
            tag=choice
            if(!recycled)setOnClickListener { if(choice.playable){ launchChoice(choice) } }
            provider.text=choice.tab.name
            if (spacious && !recycled) {
                val mark = if (choice.playable) R.drawable.ic_play else R.drawable.ic_close
                title.setCompoundDrawablesRelative(d.icon(mark, if (choice.playable) d.focusInk else d.secondary, 16),null,null,null)
                title.compoundDrawablePadding = d.dp(8)
            }
            title.text=choice.label.substringBefore('\n')
            description.text=choice.label.substringAfter('\n',"")
            description.isVisible=description.text.isNotBlank()
            val size=choice.bytes.takeIf { it>0 }?.let { android.text.format.Formatter.formatShortFileSize(context,it) }
            fileSize.text=size
            fileSize.isVisible=size!=null
            details.text=listOfNotNull(choice.details.takeIf { it.isNotBlank() },size.takeUnless { recycled && spacious })
                .joinToString(" · ")
            details.isVisible=details.text.isNotEmpty()
            tracks.tag=null
            tracks.isVisible=choice.tracks!=null
            if(choice.tracks==null) {
                for(i in 0..1)(tracks.getChildAt(i) as TextView).text=""
            } else bindTracks(this,tracks,choice.tracks)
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
        if (done || !dialog.isShowing) return@with
        // Batches are cumulative. Wait for a manual takeover before binding
        // cards or requesting track metadata that autoplay will never display.
        if (layout.parent == null) {
            deferredRows = choices
            // A timed search may have expired before the first reply. Once
            // there are alternatives, offer them without waiting for every
            // slow provider. First match still waits for an eligible result.
            if (automatic && !committed && graceElapsed && manualFallback() && rules.waitSeconds > 0)
                chooseAvailable()
            return@with
        }
        val before=shown
        for (i in before until choices.size) {
            val choice=choices[i]
            val group=section(choice.tab)
            group.count++
            ids[choice]=i.toLong()
            this@SourcePicker.choices.add(choice)
            if(choices.size<=24) group.box.stack(SourceCard(false).also {
                cards[choice]=it
                it.bind(choice)
            },5)
        }
        update()
        if (BuildConfig.DEBUG && !firstPlayable && choices.any { it.playable }) {
            firstPlayable=true
            val elapsed=android.os.SystemClock.elapsedRealtime()-opened
            android.util.Log.d("Nuvora","Picker first result ${elapsed}ms")
        }
    }

    fun finish(incomplete: Boolean) {
        if (done || !dialog.isShowing) return
        timer?.cancel()
        timer = null
        if (automatic && !backgroundChecks) chooseAvailable()
        if (committed) return
        reveal()
        partial = partial || incomplete || issues.isNotEmpty()
        if(partial) (layout.findViewWithTag<View>("refresh"))?.apply {
            contentDescription="Retry"
            if(android.os.Build.VERSION.SDK_INT>=26) tooltipText="Retry incomplete source checks"
        }
        if (!expired && !backgroundChecks && jobs.isActive && episodes.remaining(null) > 0)
            return continueChecking()
        done = true
        if (BuildConfig.DEBUG) android.util.Log.d("Nuvora","Picker finished ${android.os.SystemClock.elapsedRealtime()-opened}ms")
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
        for (step in labels.keys) {
            if (step in pending || expired && step.tab?.let(episodes::queued) == true)
                issues[step] = d.context.getString(R.string.source_expired)
        }
        pending.clear()
        update()
    }
}
