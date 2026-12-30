package dev.nuvora.player

import android.content.Context
import androidx.core.view.doOnDetach
import androidx.core.view.doOnAttach
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal const val GUIDE_ROWS = 12
internal const val GUIDE_SHOWS = 48
internal const val GUIDE_WINDOW = 10800L
internal const val TICK = 1800L

internal const val MAX_CHANNEL_GROUPS = 100
data class ChannelGroup(val id: Int, val name: String, val revision: Int, val member: Boolean)

data class GuideRequest(val start: Long, val after: Int = 0, val favorites: Boolean = false,
                        val playlist: Int? = null, val group: String? = null, val customGroup: Int? = null,
                        val anchor: Int? = null, val nowNext: Boolean = false)

internal data class GuideCounts(val total: Int, val preceding: Int)

data class ChannelHit(val id:Int, val name:String)
data class ProgrammeCursor(val start: Long, val channel: Int)
data class ProgrammeHit(val id: Int, val channel: String, val show: Programme) {
    val cursor get() = ProgrammeCursor(show.start, id)
}
data class GuidePage<T>(val items: List<T> = emptyList(), val more: Boolean = false)
internal const val GUIDE_RESULTS = 50

internal fun Title.programmeAt(time: Long) = guide.lastOrNull { it.start <= time && time < it.stop }

internal fun Title.truncatedAt(time: Long) = guide.size == GUIDE_SHOWS && time >= guide.last().stop

internal fun programmeRange(context: Context, show: Programme): String =
    DateUtils.formatDateRange(context, show.start * 1000, show.stop * 1000,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME)

// Keep only the selected window and channel cursor, even after a jump across the library.
data class GuidePosition(
    val playlist: Int? = null,
    var time: Long = System.currentTimeMillis() / 1000,
    val start: Long = windowStart(time),
    val after: Int = 0,
    val group: String? = null,
    val before: Int? = null,
    val favorites: Boolean = false,
    var row: Int = 0,
    var first: Int = 0,
    var channel: Int? = null,
    var left: Long = time / TICK * TICK,
    val custom: ChannelGroup? = null,
    val anchor: Int? = null
) {
    val request get() = GuideRequest(start, after, favorites, playlist, group, custom?.id, anchor)

    fun jump(target: Long) = copy(time = target, start = windowStart(target), left = target / TICK * TICK)

    fun filter() = page(0).copy(favorites = !favorites)

    fun locate(hit: ProgrammeHit) = jump(hit.show.start).page(0).copy(channel = hit.id, anchor = hit.id)

    fun page(cursor: Int, beforeId: Int? = null) =
        copy(after = cursor, before = beforeId, row = 0, first = 0, channel = null, anchor = null)

    companion object {
        private fun windowStart(time: Long) = (time / TICK * TICK - TICK).coerceAtLeast(0)
    }
}

internal fun guideDays(time: Long): List<Long> = (-7..7).map { offset ->
    Calendar.getInstance().apply {
        timeInMillis = time * 1000
        add(Calendar.DAY_OF_MONTH, offset)
    }.timeInMillis / 1000
}

internal fun timelineView(
    design: Design, state: Screen.Timeline, model: LibraryModel,
    reminders: () -> Unit, choose: (Array<String>, (Int) -> Unit) -> Unit, open: (Title, Long) -> Unit
): View = with(design) {
    val pos = state.position
    val date = SimpleDateFormat("EEE d MMM", Locale.getDefault())
    val back = button(context.getString(R.string.back), click = model::closeGuide)
    val day = button(date.format(Date(pos.time * 1000))) {
        val options = guideDays(pos.time)
        val labels = options.map { date.format(Date(it * 1000)) }.toTypedArray()
        choose(labels) { model.moveGuide(pos.jump(options[it])) }
    }
    day.id = View.generateViewId()
    val now = button(context.getString(R.string.guide_now)) {
        model.moveGuide(pos.jump(System.currentTimeMillis() / 1000))
    }
    val favorites = button(if (wide) context.getString(R.string.favorites) else "", pos.favorites) {
        model.moveGuide(pos.filter())
    }.apply {
        contentDescription = context.getString(R.string.favorites)
        setCompoundDrawablesRelative(icon(R.drawable.ic_heart,
            if (pos.favorites) context.getColor(R.color.text) else accent), null, null, null)
        compoundDrawablePadding = if (wide) dp(8) else 0
    }
    val search = button(context.getString(R.string.search), click = model::findProgramme).apply {
        setCompoundDrawablesRelative(icon(R.drawable.ic_search, accent), null, null, null)
        compoundDrawablePadding = dp(7)
        contentDescription = context.getString(R.string.find_programme)
    }
    val group = button(pos.filterLabel(context) ?: context.getString(R.string.all_groups),
        click = {}).apply {
        setOnClickListener { livePicker(this,model,state) }
        if (pos.group != null || pos.custom != null) setTextColor(accent)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        if (wide) maxWidth = dp(148)
    }
    val bell = button("", click = reminders).apply {
        contentDescription = context.getString(R.string.reminders)
        setCompoundDrawablesRelative(icon(R.drawable.ic_reminder, accent), null, null, null)
    }
    val controls = listOf(back, day, now, favorites, group, search, bell)
    val location=text(context.getString(R.string.tv_guide),15,true).apply {
        maxLines=1
        ellipsize=TextUtils.TruncateAt.END
        if(pos.playlist!=null) {
            val job=MainScope()
            doOnDetach { job.cancel() }
            job.launch {
                runCatching { model.liveLists().firstOrNull { it.id==pos.playlist }?.name }.getOrNull()?.let { text=it }
            }
        }
    }
    val header = row().apply {
        addView(back)
        if (wide) flex(location,gap=10)
        else controls.forEach {
            it.minWidth = dp(48)
            it.setPadding(dp(6), 0, dp(6), 0)
            it.maxLines = 1
        }
        if (wide) addView(day) else flex(day, gap = 4)
        val actions = if (wide) listOf(now, favorites, group, search, bell) else listOf(now, favorites)
        for (control in actions) {
            addView(control, android.widget.LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(6) })
        }
    }
    val infoMode=options.optString("guideInfo","Full")
    val compact = context.resources.configuration.screenHeightDp < 420 || infoMode!="Full" || options.optString("guideLayout")=="Compact"
    fun line(size: Int, bold: Boolean) = text("", size, bold).apply {
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, 0, 0, 0)
    }
    val heading = line(if (compact) 16 else 21, true)
    val info = line(13, false).apply { setTextColor(accent) }
    val description = line(14, false)
    val elapsed = watchMeter(null)
    column().apply {
        stack(header, 0)
        if(!wide && pos.playlist!=null) stack(location,0)
        if (!wide) stack(row().apply {
            flex(group)
            for (control in listOf(search, bell)) addView(control, android.widget.LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(6) })
        }, 5)
        state.notice?.let { stack(text(context.getString(it), 14)) }
        if (state.page.items.isEmpty()) {
            val empty = when {
                pos.favorites -> R.string.guide_no_favorites
                pos.custom != null -> R.string.empty_custom_group
                pos.group != null -> R.string.empty_group
                else -> R.string.guide_empty
            }
            flex(text(context.getString(empty)).apply { gravity = Gravity.CENTER })
            val hidden = button(context.getString(R.string.hidden_entries), click = model::openHidden)
            stack(hidden)
            val target = when {
                state.notice == R.string.channel_hidden || state.notice == R.string.group_hidden -> hidden
                pos.custom != null && !pos.favorites -> group
                else -> favorites
            }
            if (tv) target.post {
                if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
            }
        } else {
            val scope=MainScope()
            if(state.page.items.none { it.guide.isNotEmpty() }) {
                val status=line(13,true).apply { setTextColor(accent); visibility=View.GONE }
                stack(status,4)
                scope.launch {
                    model.guideStatus.collect { value ->
                        val message=value?.takeIf { pos.playlist==null || it.first==pos.playlist }?.second
                        if(message!=null) status.setText(message)
                        status.visibility=if(message==null) View.GONE else View.VISIBLE
                    }
                }
            }
            val poster=android.widget.ImageView(context).apply {
                scaleType=android.widget.ImageView.ScaleType.FIT_CENTER
                visibility=View.GONE
            }
            var artwork:Job?=null
            val showLogos=options.optBoolean("channelLogos",true)
            val previews=options.optBoolean("previewArt",true) && !compact && wide
            val stations=if(showLogos) state.page.items.associate { it.id to (it.logo ?: stationBadge(it.title)) }.toMutableMap()
                else mutableMapOf<Int,android.graphics.Bitmap>()
            var fallback:Int?=null
            fun display(image:android.graphics.Bitmap?) {
                poster.setImageBitmap(image)
                poster.visibility=if(image==null) View.GONE else View.VISIBLE
            }
            if(infoMode!="Off")stack(row().apply {
                if(!compact) {
                    background=panel()
                    setPadding(dp(14),dp(9),dp(12),dp(9))
                }
                flex(column().apply {
                    stack(heading,0)
                    stack(info,2)
                    if(!compact) {
                        stack(description,3)
                        addView(elapsed,android.widget.LinearLayout.LayoutParams(MATCH,dp(3)).apply { topMargin=dp(6) })
                    }
                })
                if(!compact && wide) addView(poster,dp(156),dp(88))
            }, if(compact) 4 else 12)
            var updateTime: (Long) -> Unit = {}
            val grid = GuideGrid(design, state, model::moveGuide, { item,time ->
                val listing=item.programmeAt(time)
                if(listing==null || listing==item.programmeAt(System.currentTimeMillis()/1000)) model.play(item)
                else open(item,time)
            }) { item, show ->
                artwork?.cancel()
                fallback=if(previews) item.id else null
                display(if(previews) stations[item.id] else null)
                if(previews && show!=null) artwork=scope.launch {
                    delay(200)
                    val bitmap=model.programmeArtwork(item,show) ?: return@launch
                    ensureActive()
                    fallback=null
                    display(bitmap)
                }
                day.text = date.format(Date(pos.time * 1000))
                heading.text = show?.guideLabel(context) ?: item.title
                val range = show?.let { programmeRange(context, it) }
                    ?: DateFormat.getTimeFormat(context).format(Date(pos.time * 1000)) + "   ·   " +
                        context.getString(R.string.guide_missing)
                updateTime = { current ->
                    val fraction=show?.elapsed(current)
                    elapsed.showFraction(fraction)
                    info.text = listOfNotNull(if(fraction!=null) context.getString(R.string.guide_now) else null,
                        item.title, range).joinToString("   ·   ")
                }
                updateTime(System.currentTimeMillis()/1000)
                description.text = show?.description?.ifBlank { item.group } ?: item.group
            }
            grid.onClock={ updateTime(it) }
            grid.logos.putAll(stations)
            grid.isLongClickable=true
            grid.details=open
            grid.sidebar={ livePicker(grid,model,state) }
            grid.doOnAttach {
                val calls = PickerCalls()
                grid.doOnDetach {
                    calls.cancel()
                    scope.cancel()
                }
                if (state.page.total == null) scope.launch(calls.context) {
                    state.countRefresh.collectLatest {
                        delay(200)
                        val counts = model.guideCounts(state)
                        ensureActive()
                        if (model.screen.value === state && grid.isAttachedToWindow) grid.displayCounts(counts)
                    }
                }
                scope.launch {
                    if(showLogos)for((id,url) in model.artwork(state,state.page.items,pos.playlist)) launch {
                        val image=runCatching { downloadArtwork(url,160) }.getOrNull() ?: return@launch
                        ensureActive()
                        grid.logos[id]=image
                        stations[id]=image
                        if(fallback==id) display(image)
                        grid.invalidate()
                    }
                }
            }
            grid.id = View.generateViewId()
            grid.nextFocusUpId = day.id
            controls.forEach { it.nextFocusDownId = grid.id }
            flex(grid, gap = if (compact) 2 else 10)
            if (tv) grid.post {
                if (grid.isInTouchMode) grid.requestFocusFromTouch() else grid.requestFocus()
            }
        }
    }
}

internal fun Programme.elapsed(now:Long):Float? =
    if(now in start until stop) (now-start).toFloat()/(stop-start) else null
