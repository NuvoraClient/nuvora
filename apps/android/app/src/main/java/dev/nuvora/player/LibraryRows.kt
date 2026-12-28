package dev.nuvora.player

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.format.DateUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import androidx.core.view.children
import androidx.core.view.doOnDetach
import androidx.core.view.isVisible
import kotlinx.coroutines.*

private fun Design.caption(item: Title) = listOfNotNull(
    category(item), item.group.takeIf { it.isNotBlank() },
    if (item.canResume && item.seconds > 0 && !item.watched) DateUtils.formatElapsedTime(item.seconds.toLong()) else null
).joinToString("  ·  ")

private fun Design.line(size: Int, bold: Boolean = false) = text("",size,bold).apply {
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    setPadding(0,dp(1),0,dp(1))
}

@Suppress("ViewConstructor")
internal class LibraryPreview(private val design: Design) : FrameLayout(design.context) {
    private val cover = ArtworkView(context)
    private val category = design.line(13,true)
    private val name = design.line(24,true)
    private val note = design.line(14)
    private val meter = design.watchMeter(null)
    private var selected: Title? = null
    private var picture: Bitmap? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        background = design.panel()
        clipToOutline = true
        addView(Panorama(context),MATCH,MATCH)
        addView(cover,MATCH,MATCH)
        addView(View(context).apply {
            val night = context.getColor(R.color.sky_night)
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(night,androidx.core.graphics.ColorUtils.setAlphaComponent(night,209),Color.TRANSPARENT))
        },MATCH,MATCH)
        with(design) {
            val white = context.getColor(R.color.text)
            category.setTextColor(white)
            category.letterSpacing = .1f
            name.setTextColor(white)
            name.maxLines = 2
            note.setTextColor(white)
            addView(column().apply {
                setPadding(dp(18),dp(14),dp(18),dp(18))
                stack(category,0)
                stack(name,2)
                stack(note,4)
            },LayoutParams(MATCH,WRAP,Gravity.BOTTOM))
            addView(meter,LayoutParams(MATCH,dp(4),Gravity.BOTTOM))
        }
    }

    fun bind(item: Title?, image: Bitmap?) {
        isVisible = item != null
        if (item == null) {
            selected = null
            picture = null
            cover.setImageDrawable(null)
            return
        }
        if (selected != item) {
            selected = item
            category.isVisible = item.kind != "vod"
            category.text = if (category.isVisible) design.category(item).uppercase() else ""
            name.text = item.title
            val current = item.programmeAt(System.currentTimeMillis()/1000)
            note.text = current?.title ?: listOfNotNull(item.group.ifBlank { null },
                item.duration?.let { DateUtils.formatElapsedTime(it.toLong()) }).joinToString("  ·  ")
            note.isVisible = note.text.isNotBlank()
            meter.showFraction(watchFraction(item.seconds,item.duration?.toLong() ?: 0L,item.watched))
        }
        if (picture === image) return
        picture = image
        cover.scaleType = if (image == null || !item.canResume || image.width < image.height)
            ImageView.ScaleType.FIT_END else ImageView.ScaleType.CENTER_CROP
        cover.setImageBitmap(image)
        if (image != null) design.reveal(cover,motion=Motion.BACKDROP)
    }
}

@Suppress("ViewConstructor")
private class LibraryRow(private val design: Design) : LinearLayout(design.context) {
    private val picture = ArtworkView(context)
    private val title = design.line(17,true)
    private val info = design.line(14)
    private val listings = List(2) { design.line(13) }
    private val meter = design.watchMeter(null)
    private val badge = ImageView(context)
    private var key = 0
    private var kind = ""
    val mediaId get() = key
    val bitmap get() = (picture.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap

    init {
        with(design) {
            gravity = Gravity.CENTER_VERTICAL
            orientation = HORIZONTAL
            this@LibraryRow.background = control()
            setPadding(dp(10),dp(9),dp(14),dp(9))
            addView(FrameLayout(context).apply {
                background = panel(raised,8)
                clipToOutline = true
                addView(picture,MATCH,MATCH)
                addView(meter,FrameLayout.LayoutParams(MATCH,dp(3),Gravity.BOTTOM))
            },dp(if (tv) 60 else 52),dp(if (tv) 66 else 58))
            flex(column().apply {
                stack(title,0)
                stack(info,1)
                for (field in listings) stack(field,2)
            },gap=12)
            addView(badge,LayoutParams(dp(20),dp(20)).apply { marginStart=dp(7) })
        }
    }

    fun image(bitmap: Bitmap?) {
        if (bitmap != null) {
            picture.bind(bitmap,if (kind == "vod" || kind == "episode")
                ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER)
        } else {
            val icon = when (kind) {
                "episode" -> R.drawable.ic_episode
                "live" -> R.drawable.ic_live
                "radio" -> R.drawable.ic_radio
                else -> R.drawable.ic_movie
            }
            picture.scaleType = ImageView.ScaleType.CENTER
            picture.setImageDrawable(design.icon(icon,design.accent,24))
        }
    }

    fun bind(item: Title, bitmap: Bitmap?) {
        key = item.id
        kind = item.kind
        image(bitmap)
        title.text = item.title
        info.text = design.caption(item)
        val watched = item.watched && design.options.optBoolean("watched",true)
        val marker = when {
            item.favorite -> R.drawable.ic_heart_filled
            watched -> R.drawable.ic_check
            else -> R.drawable.ic_chevron
        }
        badge.setImageDrawable(design.icon(marker,if (item.favorite || watched) design.accent else design.secondary))
        badge.contentDescription = if (item.favorite) context.getString(R.string.favorites) else null
        meter.showFraction(if (item.canResume) watchFraction(item.seconds,item.duration?.toLong() ?: 0,item.watched) else null)
        val now = System.currentTimeMillis()/1000
        for ((i,field) in listings.withIndex()) {
            val show = if (i == 0) item.guide.lastOrNull { it.start <= now && now < it.stop }
                else item.guide.firstOrNull { it.start > now }
            field.isVisible = show != null || (item.kind == "live" && i == 0 && item.guide.none { it.start > now })
            if (!field.isVisible) continue
            field.setTextColor(if (show != null && i == 0) design.focusInk else design.secondary)
            field.text = if (show == null) context.getString(R.string.guide_missing)
                else design.guideTime(show,now) + "   " + show.title
        }
    }
}

// Artwork is page-local and bounded. Bind a result to the current row by ID.
// Do not notify or remeasure the entire list for a single thumbnail.
internal class TitleAdapter(private val design: Design, var items: List<Title>,
    private val preview: LibraryPreview?, private val download: suspend (String,Int) -> Bitmap = ::downloadArtwork) : BaseAdapter() {
    private val images = object : LruCache<Int,Bitmap>(3 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount
    }
    private val missing = LruCache<Int,Boolean>(128)
    private var window = IntRange.EMPTY
    private var batch: Job? = null
    private val requests = mutableMapOf<Int,Job>()
    private val frames = ArtworkFrames()

    private fun cancelOutside(visible: Set<Int>) {
        for (id in requests.keys.filterNot(visible::contains)) requests.remove(id)?.cancel()
    }

    fun clearArtwork() {
        batch?.cancel()
        cancelOutside(emptySet())
        window = IntRange.EMPTY
        images.evictAll()
        missing.evictAll()
        preview?.bind(null,null)
    }

    fun attach(list: ListView, urls: suspend (List<Title>) -> Map<Int,String>): (Int, Int) -> Unit {
        val scope = MainScope()
        fun selected() {
            if (preview == null || !list.isShown) return
            val index = list.selectedItemPosition.takeIf { it >= 0 } ?: list.firstVisiblePosition
            val item = items.getOrNull(index)
            // The row can still be visible after a large cover leaves the cache.
            val row = list.getChildAt(index - list.firstVisiblePosition) as? LibraryRow
            preview.bind(item, item?.let { it.logo ?: row?.takeIf { r -> r.mediaId == it.id }?.bitmap ?: images.get(it.id) })
        }
        list.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, child: View?, position: Int, id: Long) = selected()
            override fun onNothingSelected(parent: AdapterView<*>) = selected()
        }
        list.doOnDetach {
            scope.cancel()
            clearArtwork()
        }
        return viewport@{ first,count ->
            val range = first until first + count
            if (range == window) return@viewport
            window = range
            batch?.cancel()
            // Keep work shared by overlapping viewports while the list moves.
            if (requests.isNotEmpty()) cancelOutside(range.mapNotNullTo(hashSetOf()) { items.getOrNull(it)?.id })
            if (range.isEmpty()) return@viewport
            batch = scope.launch {
                delay(75)
                selected()
                val visible = range.mapNotNull(items::getOrNull)
                    .filter { it.logo == null && it.id !in requests && images.get(it.id) == null && missing.get(it.id) == null }
                if (visible.isEmpty()) return@launch
                val addresses = urls(visible)
                for (item in visible) {
                    val address = addresses[item.id]
                    if (address == null) {
                        missing.put(item.id,true)
                        continue
                    }
                    val work = scope.launch(start=CoroutineStart.LAZY) {
                        val image = try { download(address,if (design.wide) 480 else 192) }
                            catch (_: Exception) { ensureActive(); null }
                        ensureActive()
                        if (image == null) missing.put(item.id,true)
                        else {
                            frames.next()
                            images.put(item.id,image)
                            list.children.filterIsInstance<LibraryRow>().firstOrNull { it.mediaId==item.id }?.image(image)
                            selected()
                        }
                    }
                    requests[item.id] = work
                    work.invokeOnCompletion { if (requests[item.id] === work) requests.remove(item.id) }
                    work.start()
                }
            }
        }
    }

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = items[position].id.toLong()
    override fun hasStableIds() = true
    override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
        val row = recycled as? LibraryRow ?: LibraryRow(design)
        val item = items[position]
        row.bind(item,item.logo ?: images.get(item.id))
        return row
    }
}
