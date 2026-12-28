package dev.nuvora.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.view.Choreographer
import android.widget.ImageView
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

// All browse artwork slots have explicit bounds. ImageView normally requests
// a full layout whenever the new intrinsic bitmap dimensions differ.
internal class ArtworkView(context: Context) : ImageView(context) {
    private var binding = false

    private inline fun fixedSlot(update: () -> Unit) {
        val previous = binding
        binding = true
        try { update() } finally { binding = previous }
    }

    override fun setImageDrawable(drawable: Drawable?) = fixedSlot { super.setImageDrawable(drawable) }

    // Changing from a centered placeholder to cropped artwork can request
    // another measure even if both drawables have identical dimensions.
    fun bind(bitmap: Bitmap, fit: ScaleType) = fixedSlot {
        scaleType = fit
        setImageBitmap(bitmap)
    }

    override fun requestLayout() {
        if (!binding || !isLaidOut || layoutParams?.width == WRAP || layoutParams?.height == WRAP)
            super.requestLayout()
    }
}

internal fun ImageView.releaseArtwork() {
    (tag as? Job)?.cancel()
    tag = null
    setImageDrawable(null)
}

// Disk hits often complete in a single burst. Bound the number of new GPU
// uploads in one frame. Cached images and the selected header skip the queue.
internal class ArtworkFrames : Choreographer.FrameCallback {
    private val waiting = ArrayDeque<CancellableContinuation<Unit>>()
    private var scheduled = false

    suspend fun next() = suspendCancellableCoroutine<Unit> { task ->
        waiting.addLast(task)
        schedule()
    }

    private fun schedule() {
        if (!scheduled && waiting.isNotEmpty()) {
            scheduled = true
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun doFrame(time: Long) {
        var remaining = 2
        while (waiting.isNotEmpty() && remaining > 0) {
            val task = waiting.removeFirst()
            if (task.isActive) {
                task.resume(Unit)
                remaining--
            }
        }
        scheduled = false
        schedule()
    }
}
