package dev.nuvora.player

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class Slot(val start: Long, val stop: Long, val show: Programme?)

// Split only at programme boundaries. Overlapping listings use the same
// latest-start rule for drawing, hit testing and details.
private fun Title.slots(start: Long): List<Slot> {
    val end = start + GUIDE_WINDOW
    val times = sortedSetOf(start, end)
    for (show in guide) {
        if (show.start in start..end) times.add(show.start)
        if (show.stop in start..end) times.add(show.stop)
    }
    return times.zipWithNext { from, to -> Slot(from, to, programmeAt(from)) }
}

// Only paint the visible rectangle. The pinned ruler and channel column use
// the same coordinate transforms as hit testing, even on partial programmes.
@android.annotation.SuppressLint("ViewConstructor") // Built with a schedule and callbacks, never inflated.
internal class GuideGrid(
    private val design: Design, state: Screen.Timeline,
    private val load: (GuidePosition) -> Unit, private val open: (Title, Long) -> Unit,
    private val selected: (Title, Programme?) -> Unit
) : View(design.context) {
    var onClock: ((Long) -> Unit)? = null
    var sidebar:(()->Unit)?=null
    var details:((Title,Long)->Unit)?=null
    val logos=mutableMapOf<Int,android.graphics.Bitmap>()
    private val pos = state.position
    private val page = state.page
    private var counts = page.total?.let { GuideCounts(it, page.preceding) }

    fun displayCounts(value: GuideCounts?) {
        if (counts != value) {
            counts = value
            invalidate()
        }
    }

    private val items = page.items
    private val item get() = items[pos.row]
    private val schedules = items.map { it.slots(pos.start) }
    private val span = design.options.optInt("timeline").takeIf { it in listOf(30,60,90,120,180) }?.times(60L) ?: if (design.wide) 4 * TICK else 2 * TICK
    private val rowHeight = design.dp(design.options.optInt("rowHeight").takeIf { it in 42..72 } ?: when(design.options.optString("guideLayout")) { "Compact" -> 42; "Spacious" -> 68; else -> if(design.tv)50 else 49 })
    private val ruler = design.dp(34)
    private val channelWidth get() = min(design.dp(if (design.wide) 188 else 112), width / 3)
    private val visibleRows get() = max(1, (height - ruler) / rowHeight)
    private val pad = design.dp(2).toFloat()
    private val radius = design.dp(8).toFloat()
    private val logoBounds = android.graphics.RectF()
    private val logoPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val brush = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clock = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val times = mutableMapOf<Long, String>()
    private val active = design.color("selectedColor",design.color("accent",context.getColor(R.color.violet)))
    private val marker = design.color("nowColor",context.getColor(R.color.sky_rose))
    private val white = design.contrast(context.getColor(R.color.text),active)
    private val programme=design.color("programmeColor",design.surface)
    private val opacity=design.options.optInt("guideOpacity",100).coerceIn(60,100)
    private val missing = context.getString(R.string.guide_missing)
    private var replayable = false
    private val tick = object : Runnable {
        override fun run() {
            val show = item.programmeAt(pos.time)
            val now = System.currentTimeMillis()/1000
            if (replayable != (show?.canReplay(now) == true)) select()
            else {
                onClock?.invoke(now)
                invalidate()
            }
            postDelayed(this, 30000)
        }
    }

    init {
        isFocusable = true
        isClickable = true
        pos.row = items.indexOfFirst { it.id == pos.channel }.takeIf { it >= 0 }
            ?: pos.before?.let { first -> items.indexOfLast { it.channelPosition < first }.takeIf { it >= 0 } }
            ?: pos.row.coerceIn(items.indices)
        select()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        tick.run()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hold)
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    private fun reveal() {
        pos.first = pos.first.coerceIn(max(0, pos.row - visibleRows + 1), pos.row)
            .coerceAtMost(max(0, items.size - visibleRows))
        val slot = pos.time / TICK * TICK
        pos.left = pos.left.coerceIn(slot + TICK - span, slot)
            .coerceIn(pos.start, pos.start + GUIDE_WINDOW - span)
        var time = pos.left
        while (time < pos.left + span) {
            times.getOrPut(time) { clock.format(Date(time * 1000)) }
            time += TICK
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = reveal()

    private fun select() {
        reveal()
        pos.channel = item.id
        val show = item.programmeAt(pos.time)
        val now = System.currentTimeMillis() / 1000
        replayable = show?.canReplay(now) == true
        contentDescription = listOf(item.title, show?.guideLabel(context, now) ?: missing,
            show?.let { programmeRange(context, it) } ?: clock.format(Date(pos.time * 1000))).joinToString(", ")
        selected(item, show)
        invalidate()
    }

    private fun move(row: Int, time: Long, pan: Long = 0): Boolean {
        if (row < 0) load(pos.page(page.previous ?: return false, items.first().channelPosition))
        else if (row >= items.size) page.next?.let { load(pos.page(it)) }
        else if (time in 0..253402280000L) {
            val dense = items[row].truncatedAt(time)
            if (dense || time < pos.start || time >= pos.start + GUIDE_WINDOW) {
                val next = pos.jump(time).copy(row = row, channel = items[row].id)
                load(if (dense) next.copy(start = time) else next)
            } else {
                pos.left += pan
                pos.time = time
                pos.row = row
                select()
            }
        }
        return true
    }

    // Step to a neighbouring listing. In gaps move at most half an hour
    // and stop at the first broadcast, including short bulletins.
    private fun step(forward: Boolean): Boolean {
        val time = pos.time
        val show = item.programmeAt(time)
        val target = if (forward) {
            val next = item.guide.firstOrNull { it.start > time }?.start ?: Long.MAX_VALUE
            min(show?.stop ?: min(time + TICK, pos.start + GUIDE_WINDOW), next)
        } else {
            val prior = item.guide.lastOrNull { it.stop <= time }?.stop ?: 1L
            max(show?.start?.minus(1) ?: max(time - TICK, pos.start - 1), prior - 1)
        }
        return move(pos.row, target)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_INFO -> { details?.invoke(item,pos.time); true }
        KeyEvent.KEYCODE_DPAD_LEFT -> if(sidebar!=null && pos.time<=System.currentTimeMillis()/1000 &&
            pos.time>=pos.left && pos.time<pos.left+TICK && item.guide.none { it.stop<=pos.time }) { sidebar?.invoke(); true } else step(false)
        KeyEvent.KEYCODE_DPAD_RIGHT -> step(true)
        KeyEvent.KEYCODE_DPAD_UP -> move(pos.row - 1, pos.time)
        KeyEvent.KEYCODE_DPAD_DOWN -> move(pos.row + 1, pos.time)
        KeyEvent.KEYCODE_PAGE_UP -> move(if (pos.row == 0) -1 else max(0, pos.row - visibleRows), pos.time)
        KeyEvent.KEYCODE_PAGE_DOWN -> move(if (pos.row == items.lastIndex) items.size
            else min(items.lastIndex, pos.row + visibleRows), pos.time)
        else -> super.onKeyDown(keyCode, event)
    }

    override fun performLongClick():Boolean {
        details?.invoke(item,pos.time) ?: return super.performLongClick()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        open(item, pos.time)
        return true
    }

    private var startX = 0f
    private var startY = 0f
    private var held=false
    private val hold=Runnable {
        val row=pos.first+(startY.toInt()-ruler)/rowHeight
        if(startY>=ruler && row in items.indices && details!=null) {
            val time=if(startX<channelWidth) pos.time else pos.left+((startX-channelWidth)*span/(width-channelWidth)).toLong()
            move(row,time)
            held=performLongClick()
        }
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                held=false
                postDelayed(hold,android.view.ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if(max(abs(event.x-startX),abs(event.y-startY))>design.dp(12)) removeCallbacks(hold)
            MotionEvent.ACTION_CANCEL -> removeCallbacks(hold)
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                if(held) return true
                val dx = startX - event.x
                val dy = startY - event.y
                if (max(abs(dx), abs(dy)) > design.dp(12)) {
                    if (abs(dx) > abs(dy)) {
                        val pan = if (dx > 0) span / 2 else -span / 2
                        move(pos.row, pos.time + pan, pan)
                    } else {
                        val delta = max(1, (abs(dy) / rowHeight).roundToInt())
                        val last = min(items.lastIndex, pos.first + visibleRows - 1)
                        val target = when {
                            dy > 0 && last == items.lastIndex -> items.size
                            dy > 0 -> min(items.lastIndex, last + delta)
                            pos.first == 0 -> -1
                            else -> max(0, pos.first - delta)
                        }
                        move(target, pos.time)
                    }
                } else if (event.y >= ruler) {
                    val row = pos.first + (event.y.toInt() - ruler) / rowHeight
                    val time = if (event.x < channelWidth) pos.time else
                        pos.left + ((event.x - channelWidth) * span / (width - channelWidth)).toLong()
                    if (row in items.indices) {
                        val same = row == pos.row && item.programmeAt(time) == item.programmeAt(pos.time)
                        move(row, time)
                        if ((same || details!=null || event.x < channelWidth) && pos.row == row && pos.time == time) performClick()
                    }
                }
            }
        }
        return true
    }

    private fun x(time: Long) = channelWidth + (time - pos.left).toFloat() / span * (width - channelWidth)

    private val labelMargin = design.dp(if (design.wide) 10 else 6)
    private val boldFont = Typeface.create(design.font,Typeface.BOLD)
    private fun labelSize(sp: Int) = android.util.TypedValue.applyDimension(
        android.util.TypedValue.COMPLEX_UNIT_SP, (sp + if (design.tv) 1 else 0)*design.fontScale, resources.displayMetrics)
    private val smallSize = labelSize(11)
    private val normalSize = labelSize(13)

    private fun label(canvas: Canvas, value: String, left: Float, right: Float, center: Float,
                      color: Int, bold: Boolean = false, small: Boolean = false) {
        val margin = labelMargin
        if (right - left < margin * 3) return
        brush.color = color
        brush.typeface = if (bold) boldFont else design.font
        brush.textSize = if (small) smallSize else normalSize
        val text = TextUtils.ellipsize(value, brush, right - left - 2 * margin, TextUtils.TruncateAt.END)
        canvas.drawText(text.toString(), left + margin, center - (brush.ascent() + brush.descent()) / 2, brush)
    }

    override fun onDraw(canvas: Canvas) {
        val now = System.currentTimeMillis() / 1000
        val end = pos.left + span
        val middle = ruler / 2f
        label(canvas, counts?.let { "${it.preceding + pos.row + 1} / ${it.total}" } ?: context.getString(R.string.guide_channels), 0f, channelWidth.toFloat(), middle, design.accent, true)
        var time = pos.left
        while (time < end) {
            label(canvas, times.getValue(time), x(time), x(time + TICK), middle, design.secondary, true)
            time += TICK
        }
        for (index in pos.first until min(items.size, pos.first + visibleRows + 1)) {
            val top = (ruler + (index - pos.first) * rowHeight).toFloat()
            val center = top + rowHeight / 2
            if(index==pos.row) {
                brush.color=design.raised
                canvas.drawRoundRect(0f,top+pad,channelWidth-pad,top+rowHeight-pad,radius,radius,brush)
            }
            val channel = items[index]
            val name = (if(channel.favorite)"♥  " else "")+design.channelLabel(channel)
            val offset = if (channel.group.isEmpty()) 0 else design.dp(10)
            val indent = (channel.logo ?: logos[channel.id])?.takeIf { design.options.optBoolean("channelLogos",true) }?.let { image ->
                val h = design.dp(if (design.wide) 28 else 20)*design.options.factor("logoSize")
                logoBounds.set(pad, center - h / 2, pad + h * 1.5f, center + h / 2)
                canvas.drawBitmap(image, null, logoBounds, logoPaint)
                logoBounds.right
            } ?: 0f
            label(canvas, name, indent, channelWidth.toFloat(), center - offset,
                if (index == pos.row) design.accent else design.textColor, true)
            if (offset > 0) label(canvas, channel.group, indent, channelWidth.toFloat(),
                center + offset, design.secondary, small = true)

            fun cell(start: Long, stop: Long, show: Programme?) {
                val left = x(start) + pad
                val right = x(stop) - pad
                val chosen = index == pos.row && pos.time in start until stop
                if (right <= left) {
                    if (chosen) {
                        brush.color = design.accent
                        canvas.drawRect(left - pad, top + pad, right + pad, top + rowHeight - pad, brush)
                    }
                    return
                }
                brush.color = if (chosen) active else programme
                brush.alpha=brush.alpha*opacity/100
                if (show == null && !chosen) brush.alpha = 135
                canvas.drawRoundRect(left, top + pad, right, top + rowHeight - pad, radius, radius, brush)
                if (chosen && hasFocus()) {
                    brush.color=design.focusInk
                    brush.style=android.graphics.Paint.Style.STROKE
                    brush.strokeWidth=pad
                    canvas.drawRoundRect(left,top+pad,right,top+rowHeight-pad,radius,radius,brush)
                    brush.style=android.graphics.Paint.Style.FILL
                }
                val color = when {
                    chosen -> white
                    show == null -> design.contrast(design.secondary,programme)
                    show.canReplay(now) -> design.contrast(design.accent,programme)
                    stop <= now -> design.contrast(design.secondary,programme)
                    else -> design.contrast(design.textColor,programme)
                }
                val placeholder = if (channel.truncatedAt(start)) context.getString(R.string.more_listings) else missing
                val title = if (show?.canReplay(now) == true) "▶  ${show.title}" else show?.title
                label(canvas, title ?: placeholder, left, right, center, color, chosen)
            }

            for (slot in schedules[index]) {
                if (slot.start >= end) break
                if (slot.stop > pos.left) cell(max(slot.start, pos.left), min(slot.stop, end), slot.show)
            }
        }
        if (now in pos.left until end) {
            brush.color = marker
            brush.strokeWidth = pad
            canvas.drawCircle(x(now), ruler - pad, pad * 2, brush)
            canvas.drawLine(x(now), ruler.toFloat(), x(now), height.toFloat(), brush)
        }
    }
}
