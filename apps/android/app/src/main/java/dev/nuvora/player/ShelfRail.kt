package dev.nuvora.player

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.yield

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
            (tile.getChildAt(0) as ImageView).releaseArtwork()
        }
    }

    var prefetch: ((T) -> Job?)? = null
    private val items = mutableListOf<T>()
    private val offsets = mutableListOf<Int>()
    private var more: (() -> Unit)? = null
    private var restore = NO_POSITION
    private val cards = object : Adapter<Holder>() {
        // Pages only append. Stable positions let RecyclerView restore the
        // focused card across a page insertion during a held D-pad scroll.
        init { setHasStableIds(true) }
        override fun getItemId(position: Int) = position.toLong()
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
            tile.whenInViewport(prefetch?.let { warm ->
                { if (holder.bindingAdapterPosition == position) warm(items[position]) else null }
            }, release = holder::clearArt) {
                if (holder.bindingAdapterPosition != position) return@whenInViewport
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
        // A poster or banner can cause layout between focus moving to an
        // off-screen neighbour and the first scroll frame. Keep that card
        // attached in either direction. Art still waits for actual visibility.
        val stride = width + gap
        layoutManager = object : LinearLayoutManager(context, HORIZONTAL, false) {
            override fun calculateExtraLayoutSpace(state: State, space: IntArray) {
                super.calculateExtraLayoutSpace(state, space)
                if (this@ShelfRail.hasFocus()) {
                    space[0] = maxOf(space[0], stride)
                    space[1] = maxOf(space[1], stride)
                }
            }
        }
        adapter = cards
        isFocusable = false
        itemAnimator = null
        isNestedScrollingEnabled = false
    }

    // A held D-pad can outrun smooth scrolling. Finish revealing the current
    // card before the layout manager searches for (and recycles) its neighbour.
    override fun focusSearch(focused: View, direction: Int): View? {
        if (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) {
            val tile = findContainingItemView(focused)
            if (tile != null && !isComputingLayout) {
                if (scrollState == SCROLL_STATE_SETTLING) stopScroll()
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

    // A focus change can stop one animation and start the next in the
    // same input event. Let the new selection cancel its predecessor first.
    suspend fun awaitIdle() {
        yield()
        while (scrollState != SCROLL_STATE_IDLE) {
            val idle = CompletableDeferred<Unit>()
            val listener = object : OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == SCROLL_STATE_IDLE) idle.complete(Unit)
                }
            }
            addOnScrollListener(listener)
            try {
                idle.await()
                yield()
            } finally {
                removeOnScrollListener(listener)
            }
        }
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
