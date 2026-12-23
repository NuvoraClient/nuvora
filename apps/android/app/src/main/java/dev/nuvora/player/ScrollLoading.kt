package dev.nuvora.player

import android.graphics.Rect
import android.view.View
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
    override fun requestChildFocus(child: View, focused: View) =
        motion.focus { super.requestChildFocus(child, focused) }
    override fun scrollTo(x: Int, y: Int) {
        if (motion.focusing) motion.animate(scrollY, y)
        else { motion.cancel(); super.scrollTo(x, y) }
    }
    override fun onDetachedFromWindow() { motion.cancel(); super.onDetachedFromWindow() }
    val edges = mutableSetOf<() -> Unit>()
    override fun onScrollChanged(x:Int, y:Int, oldX:Int, oldY:Int) {
        super.onScrollChanged(x,y,oldX,oldY)
        edges.toList().forEach { it() }
    }
}

// One-shot triggers work with touch, accessibility scrolling and TV focus scrolling.
// Re-arm only after the caller has appended another batch.
internal fun View.whenVisible(load: () -> Unit) = doOnAttach {
    val rect = Rect()
    val scroll = ancestors.filterIsInstance<ContentScroll>().firstOrNull()
    var active = true
    lateinit var check: () -> Unit
    val listener = ViewTreeObserver.OnScrollChangedListener { check() }
    fun remove() {
        active = false
        scroll?.edges?.remove(check)
        if (viewTreeObserver.isAlive) viewTreeObserver.removeOnScrollChangedListener(listener)
    }
    check = {
        if (active && isShown && getGlobalVisibleRect(rect)) {
            remove()
            post { if (isAttachedToWindow) load() }
        }
    }
    scroll?.edges?.add(check)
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
    read: suspend (forward: Boolean) -> Unit) = doOnAttach {
    val scope = MainScope()
    var loading = false
    var lastEdge = 0
    var armed = false
    val listener = object : AbsListView.OnScrollListener {
        override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
        override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
            if (loading || total == 0 || visible == 0 || !isAttachedToWindow) return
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
