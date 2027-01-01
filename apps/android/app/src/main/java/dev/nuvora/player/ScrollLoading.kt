package dev.nuvora.player

import android.graphics.Rect
import android.view.View
import android.view.FocusFinder
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.LinearLayout
import android.widget.BaseAdapter
import android.widget.ScrollView
import android.content.Context
import androidx.core.view.ancestors
import android.widget.Toast
import kotlinx.coroutines.*
import androidx.core.view.doOnAttach
import androidx.core.view.doOnLayout
import androidx.core.view.doOnDetach

@android.annotation.SuppressLint("ViewConstructor")
internal class ContentScroll(context: Context, duration: Long = 0) : ScrollView(context) {
    private val motion = FocusMotion(duration) { super.scrollTo(0, it) }
    private fun View.heading() = ancestors.firstNotNullOfOrNull {
        when (it) {
            is Carousel -> it.heading
            is ShelfRail<*> -> it.heading
            else -> null
        }
    }

    // ScrollView normally scrolls just enough to expose the focused card,
    // leaving the title above the viewport on the return trip.
    override fun arrowScroll(direction: Int): Boolean {
        val next = FocusFinder.getInstance().findNextFocus(this, findFocus(), direction)
        if (next?.heading() != null && next.requestFocus(direction)) return true
        return super.arrowScroll(direction)
    }

    private fun align(heading: View) {
        if (!heading.isLaidOut || !heading.isShown || isInTouchMode) return
        val rect = Rect()
        heading.getDrawingRect(rect)
        offsetDescendantRectToMyCoords(heading, rect)
        val gap = (heading.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.topMargin ?: 0
        val last = (getChildAt(0).height + paddingTop + paddingBottom - height).coerceAtLeast(0)
        scrollTo(0, (rect.top - gap).coerceIn(0,last))
    }

    override fun requestChildFocus(child: View, focused: View) = motion.focus {
        super.requestChildFocus(child, focused)
        focused.heading()?.let(::align)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // Late catalogs may insert rows above the selection.
        findFocus()?.heading()?.let { title -> motion.focus { align(title) } }
        focusTop()
        viewport.moved(0)
    }
    override fun scrollTo(x: Int, y: Int) {
        if (motion.focusing) motion.animate(scrollY, y)
        else if (y != scrollY || x != scrollX) { motion.cancel(); super.scrollTo(x, y) }
    }
    val viewport = ScrollViewport(this)
    // Android can dispatch visibility during construction, before the viewport exists.
    override fun onWindowFocusChanged(hasWindowFocus:Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if(hasWindowFocus)viewport.recheckMissing()
    }

    private var homeEntry:View?=null
    fun enterHome(content:View) {
        motion.cancel()
        super.scrollTo(0,0)
        homeEntry=content
        requestLayout()
    }

    private fun focusTop() {
        val content=homeEntry ?: return
        if(!content.isShown || isInTouchMode)return
        val first=content.getFocusables(FOCUS_FORWARD).firstOrNull { it.isShown && it.heading()!=null } ?: return
        if (!first.hasFocus())first.requestFocus()
        motion.cancel()
        super.scrollTo(0,0)
    }

    fun leaveEntry() { homeEntry=null }
    override fun dispatchKeyEvent(event:android.view.KeyEvent):Boolean {
        if(event.action==android.view.KeyEvent.ACTION_DOWN)leaveEntry()
        return super.dispatchKeyEvent(event)
    }
    override fun onInterceptTouchEvent(event:android.view.MotionEvent):Boolean {
        if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN)leaveEntry()
        return super.onInterceptTouchEvent(event)
    }
    override fun onFocusChanged(gain:Boolean,direction:Int,rect:Rect?) {
        super.onFocusChanged(gain,direction,rect)
        if(!gain && !hasFocus())leaveEntry()
    }
    val moving get() = motion.moving
    suspend fun awaitIdle() = motion.awaitIdle()
    override fun onDetachedFromWindow() {
        motion.cancel()
        viewport.detach()
        super.onDetachedFromWindow()
    }
    override fun onScrollChanged(x:Int, y:Int, oldX:Int, oldY:Int) {
        super.onScrollChanged(x,y,oldX,oldY)
        viewport.moved(y-oldY)
    }
}

// One-shot triggers work with touch, accessibility scrolling and TV focus scrolling.
// Re-arm only after the caller has appended another batch.
internal fun View.whenVisible(load: () -> Unit) = whenInViewport(null,load=load)

// Artwork bindings can also release distant bitmaps and bind again on return.
internal fun View.whenInViewport(near: (() -> Job?)?, release: (() -> Unit)? = null, missing:(()->Boolean)?=null,
                                 load: () -> Unit): Unit = doOnAttach {
    val scroll = ancestors.filterIsInstance<ContentScroll>().firstOrNull()
    if (scroll != null) {
        scroll.viewport.register(this,near,release,missing,load)
        return@doOnAttach
    }
    val rect = Rect()
    var active = true
    lateinit var check: () -> Unit
    val listener = ViewTreeObserver.OnScrollChangedListener { check() }
    fun remove() {
        active = false
        if (viewTreeObserver.isAlive) viewTreeObserver.removeOnScrollChangedListener(listener)
    }
    check = {
        if (active && isShown && getGlobalVisibleRect(rect)) {
            remove()
            post {
                if (isAttachedToWindow && isShown) load()
                else if (isAttachedToWindow) whenVisible(load)
            }
        }
    }
    viewTreeObserver.addOnScrollChangedListener(listener)
    doOnDetach { remove() }
    doOnLayout { post { check() } }
}

internal fun LinearLayout.loadAtEnd(load: () -> Unit) {
    getChildAt(childCount - 1)?.whenVisible(load)
}

// Keep the existing adapter and selection through network requests. A detached screen
// cannot publish a late result. Failed loads can be retried by scrolling back to the end.
internal fun AbsListView.loadOnScroll(more: () -> Boolean, earlier: (() -> Boolean)? = null,
    viewport: ((first: Int, visible: Int) -> Unit)? = null, read: suspend (forward: Boolean) -> Unit) = doOnAttach {
    val scope = MainScope()
    var loading = false
    var lastEdge = 0
    var armed = false
    val listener = object : AbsListView.OnScrollListener {
        override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
        override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
            if (!isAttachedToWindow) return
            viewport?.invoke(first,visible)
            if (loading || total == 0 || visible == 0) return
            val edge = when {
                first + visible >= total - 2 && more() -> 1
                first == 0 && armed && earlier?.invoke() == true -> -1
                else -> 0
            }
            if (first > 0) armed = true
            if (lastEdge == edge) return
            lastEdge = edge
            if (edge == 0) return
            loading = true
            scope.launch {
                try {
                    read(edge > 0)
                    ensureActive()
                    if (adapter.count != total) {
                        val index = if (isInTouchMode) firstVisiblePosition else selectedItemPosition
                        val top = getChildAt(index - firstVisiblePosition)?.top ?: 0
                        val added = adapter.count - total
                        lastEdge = 0
                        (adapter as BaseAdapter).notifyDataSetChanged()
                        if (edge < 0 && index >= 0) setSelectionFromTop(index + added, top)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { Toast.makeText(context,"Couldn’t load more. Scroll back to retry.",Toast.LENGTH_SHORT).show() }
                finally { loading = false }
            }
        }
    }
    setOnScrollListener(listener)
    doOnDetach { scope.cancel(); setOnScrollListener(null) }
}

internal fun Design.loadMore(body: LinearLayout, action: suspend () -> Unit) {
    fun fetch() {
        val scope = MainScope()
        val progress = text("Loading…")
        with(body) { stack(progress) }
        progress.doOnDetach { scope.cancel() }
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                val retry = button("Couldn’t load · Retry") {}
                retry.setOnClickListener { body.removeView(retry); fetch() }
                with(body) { stack(retry) }
            } finally { body.removeView(progress) }
        }
    }
    body.loadAtEnd(::fetch)
}
