package dev.nuvora.player

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job

// Keep the pagination cursor separate from the recycled views. A page may be
// appended while returning to a saved selection well beyond the first screen.
internal class ShelfRail<T>(
    val heading: View,
    width: Int,
    gap: Int,
    create: () -> LinearLayout,
    bind: (LinearLayout, T, Int) -> Unit,
    visible: (LinearLayout, T) -> Unit
) : RecyclerView(heading.context) {
    private class Holder(val tile: LinearLayout) : ViewHolder(tile) {
        fun clearArt() {
            val art = tile.getChildAt(0) as ImageView
            (art.tag as? Job)?.cancel()
            art.tag = null
            art.setImageDrawable(null)
        }
    }

    private val items = mutableListOf<T>()
    private val offsets = mutableListOf<Int>()
    private var more: (() -> Unit)? = null
    private var restore = NO_POSITION
    private val cards = object : Adapter<Holder>() {
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = Holder(create().apply {
            layoutParams = LayoutParams(width, WRAP).also { it.marginEnd = gap }
            isFocusable = true
        })

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.clearArt()
            holder.tile.setOnLongClickListener(null)
            holder.tile.isLongClickable = false
            bind(holder.tile, items[position], offsets[position])
        }

        override fun onViewAttachedToWindow(holder: Holder) {
            val position = holder.layoutPosition
            if (position == NO_POSITION) return
            val tile = holder.tile
            if (position == restore) tile.post {
                if (restore == position && tile.isAttachedToWindow && holder.bindingAdapterPosition == position) {
                    restore = NO_POSITION
                    tile.requestFocusFromTouch()
                }
            }
            tile.whenVisible {
                if (holder.bindingAdapterPosition != position) return@whenVisible
                visible(tile, items[position])
                if (position >= items.size - 3) {
                    val advance = more
                    more = null
                    advance?.invoke()
                }
            }
        }

        override fun onViewDetachedFromWindow(holder: Holder) = holder.clearArt()
    }

    init {
        layoutManager = LinearLayoutManager(context, HORIZONTAL, false)
        adapter = cards
        isFocusable = false
        itemAnimator = null
        isNestedScrollingEnabled = false
    }

    // A held D-pad can outrun smooth scrolling. Finish revealing the current
    // card before the layout manager searches for (and recycles) its neighbour.
    override fun focusSearch(focused: View, direction: Int): View? {
        if (scrollState == SCROLL_STATE_SETTLING && (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT)) {
            val tile = findContainingItemView(focused)
            if (tile != null && !isComputingLayout) {
                stopScroll()
                val distance = when {
                    tile.left < paddingLeft -> tile.left - paddingLeft
                    tile.right > width - paddingRight -> tile.right - width + paddingRight
                    else -> 0
                }
                if (distance != 0) scrollBy(distance, 0)
            }
        }
        return super.focusSearch(focused, direction)
    }

    fun append(page: List<T>, offset: Int, focus: Int, next: (() -> Unit)?) {
        val start = items.size
        items.addAll(page)
        repeat(page.size) { offsets.add(offset) }
        more = next
        cards.notifyItemRangeInserted(start, page.size)
        if (focus in page.indices) {
            restore = start + focus
            scrollToPosition(restore)
        }
    }
}
