package dev.nuvora.player

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.view.ancestors
import androidx.core.view.doOnLayout
import kotlinx.coroutines.Job

// A single scroll observer per viewport. Test whole shelves first so a long
// page never performs a global visibility walk per off-screen poster per frame.
internal class ScrollViewport(private val scroll: ContentScroll) {
    private inner class Watch(
        val view: View, val group: View, val near: (() -> Job?)?,
        val release: (() -> Unit)?, val missing: (() -> Boolean)?, val load: () -> Unit
    ) : View.OnAttachStateChangeListener {
        var displayed = false
        var warmed = false
        var warming: Job? = null
        fun reset() {
            warming?.cancel()
            warming = null
            warmed = false
            if (displayed) release?.invoke()
            displayed = false
        }
        override fun onViewAttachedToWindow(v: View) {
            v.removeOnAttachStateChangeListener(this)
            v.whenInViewport(near,release,missing,load)
        }
        override fun onViewDetachedFromWindow(v: View) {
            remove(this)
            reset()
            if (release!=null) v.addOnAttachStateChangeListener(this)
        }
    }
    private val groups = linkedMapOf<View,MutableSet<Watch>>()
    private val bounds = Rect()
    private val visible = Rect()
    private var scheduled = false
    private var direction = 1
    private val observer = ViewTreeObserver.OnScrollChangedListener { moved(0) }
    private val frame = Runnable {
        scheduled = false
        check(false)
    }
    private val settled = Runnable { check(true) }

    fun register(view: View, near: (() -> Job?)?, release: (() -> Unit)?, missing:(()->Boolean)?, load: () -> Unit) {
        if (groups.isEmpty()) scroll.viewTreeObserver.addOnScrollChangedListener(observer)
        val group = view.ancestors.takeWhile { it !== scroll }
            .firstOrNull { it is ShelfRail<*> || it is Carousel } as? View ?: view
        val watch = Watch(view,group,near,release,missing,load)
        groups.getOrPut(group) { linkedSetOf() }.add(watch)
        view.addOnAttachStateChangeListener(watch)
        view.doOnLayout { moved(0) }
    }

    private fun remove(watch: Watch) {
        watch.view.removeOnAttachStateChangeListener(watch)
        val group = groups[watch.group] ?: return
        group.remove(watch)
        if (group.isEmpty()) groups.remove(watch.group)
        if (groups.isEmpty()) detach()
    }

    fun detach() {
        if (scroll.viewTreeObserver.isAlive)
            scroll.viewTreeObserver.removeOnScrollChangedListener(observer)
        scroll.removeCallbacks(frame)
        scroll.removeCallbacks(settled)
        scheduled = false
    }

    fun recheckMissing() {
        for (children in groups.values) for (watch in children)
            if (watch.displayed && watch.missing?.invoke()==true) watch.reset()
        moved(0)
    }

    fun moved(dy: Int) {
        if (dy != 0) direction = if (dy > 0) 1 else -1
        if (scheduled || groups.isEmpty()) return
        scheduled = true
        scroll.postOnAnimation(frame)
        scroll.removeCallbacks(settled)
        scroll.postDelayed(settled,120)
    }

    private fun check(warm: Boolean) {
        if (!scroll.isAttachedToWindow || !scroll.isShown) return
        val start = scroll.scrollY
        val end = start + scroll.height
        val margin = if (warm) scroll.height else 0
        val ready = mutableListOf<Watch>()
        val nearby = mutableListOf<Watch>()
        val distant = mutableListOf<Watch>()
        for ((group,children) in groups) {
            if (!group.isShown || group.height == 0) continue
            group.getDrawingRect(bounds)
            scroll.offsetDescendantRectToMyCoords(group,bounds)
            // Rails recycle horizontally. Vertical scrolling leaves all rows
            // attached, so release their artwork beyond a viewport of slack.
            if (warm && (bounds.bottom <= start - margin || bounds.top >= end + margin)) {
                for (watch in children) if (watch.displayed || watch.warmed) distant.add(watch)
                continue
            }
            if (bounds.bottom <= start - (if (direction < 0) margin else 0) ||
                bounds.top >= end + (if (direction > 0) margin else 0)) continue
            val inRow = bounds.bottom > start && bounds.top < end
            for (watch in children) {
                val view = watch.view
                if (watch.displayed || watch.warmed) {
                    if (warm && group is Carousel) {
                        view.getDrawingRect(visible)
                        scroll.offsetDescendantRectToMyCoords(view,visible)
                        if (visible.right <= -scroll.width || visible.left >= 2*scroll.width) distant.add(watch)
                    }
                    if (watch.displayed) continue
                }
                if (inRow && view.getGlobalVisibleRect(visible)) {
                    ready.add(watch)
                } else if (warm && !watch.warmed && watch.near != null && view.isShown) {
                    // One extra card at either horizontal edge, including on
                    // the next vertical row. Never page a catalog speculatively.
                    view.getDrawingRect(visible)
                    scroll.offsetDescendantRectToMyCoords(view,visible)
                    if (visible.right > -view.width && visible.left < scroll.width + view.width) {
                        nearby.add(watch)
                    }
                }
            }
        }
        // Bind after traversal. A binding may register more cards or append a page.
        for (watch in distant) watch.reset()
        for (watch in ready) {
            if (!watch.view.isAttachedToWindow || !watch.view.isShown) continue
            if (watch.release == null) remove(watch) else watch.displayed = true
            watch.load()
        }
        for (watch in nearby) {
            if (!watch.view.isAttachedToWindow || !watch.view.isShown) continue
            watch.warmed = true
            watch.warming = watch.near?.invoke()
        }
    }
}
