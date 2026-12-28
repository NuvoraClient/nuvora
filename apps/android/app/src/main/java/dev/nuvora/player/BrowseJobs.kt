package dev.nuvora.player

import kotlinx.coroutines.*

// A title can open before its poster, Next up or optional catalogs finish.
// These requests can outlive the visible Home without touching the detail
// page. Direct viewer actions (including playback) must never be deferred.
internal class BrowseJobs : CoroutineScope by MainScope() {
    val frames = ArtworkFrames()
    private val previewJob = SupervisorJob(coroutineContext.job)
    val previews = CoroutineScope(coroutineContext + previewJob)
    private var hidden: CompletableDeferred<Unit>? = null

    // Called on Main. Only view-local images and jobs that wait before
    // attaching rows may still be running when we retain this page.
    fun hide(): Boolean {
        if (hidden != null) return true
        if (coroutineContext.job.children.any { it !== previewJob && it.isActive }) return false
        hidden = CompletableDeferred()
        return true
    }

    fun show() {
        val previous = hidden
        hidden = null
        previous?.complete(Unit)
    }

    suspend fun awaitVisible() {
        currentCoroutineContext().ensureActive()
        while (true) (hidden ?: return).await()
    }
}
