package dev.nuvora.player

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.tv.TvContract
import android.os.Build
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal fun Context.supportsTvRows() = Build.VERSION.SDK_INT >= 26 &&
    resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION &&
    packageManager.resolveContentProvider(TvContract.AUTHORITY,0) != null

// Serialize writes across activity recreation. A cancelled art fetch must not
// republish a former profile, including when sign-out interrupts a refresh.
internal val providerWorker = Dispatchers.IO.limitedParallelism(1)

internal class TvChannels(private val app: Application, private val model: LibraryModel) {
    private val onTv = Build.VERSION.SDK_INT >= 26 &&
        app.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    val supported by lazy { app.supportsTvRows() }
    private val choices by lazy { TvChoices(app) }
    private val art by lazy { TvArtwork(app) }
    private var home: Screen.Home? = null
    private var publishing: Job? = null
    private var generation = 0L

    fun request(intent: Intent) = if (supported) choices.request(intent) else null
    fun selected(scope: String) = choices.selected(scope)
    private data class Offer(val scope: String, val row: TvRow, val id: Long, val added: Boolean)
    private var offer: Offer? = null
    val visibility = kotlinx.coroutines.flow.MutableStateFlow(0L)

    fun requested(row: TvRow, id: Long, added: Boolean) {
        offer = choices.owner?.let { Offer(it,row,id,added) }
    }

    fun visibilityResult(accepted: Boolean) {
        val pending = offer ?: return
        offer = null
        model.viewModelScope.launch {
            try {
                if (accepted || !pending.added || pending.scope != choices.owner) return@launch
                val channel = runCatching { channels()[pending.row] }.getOrNull() ?: return@launch
                if (channel.id != pending.id || channel.visible || pending.scope != choices.owner) return@launch
                // Returning from Android's permission UI can recreate the activity
                // or leave it momentarily on the loading screen.
                runCatching { applyChange(pending.scope,pending.row,false) }
            } finally {
                visibility.value++
            }
        }
    }

    fun observe() {
        if (!onTv) return
        if (choices.cleanupPending) deactivate()
        model.viewModelScope.launch {
            model.screen.collect { page ->
                if (page is Screen.Welcome && choices.owner?.offlineScope() == false) deactivate()
                if (!supported) return@collect
                if (page is Screen.Home) {
                    val scope = recordingScope(page.origin,page.member)
                    if (scope != model.recordingScope()) return@collect
                    if (choices.owner != null && choices.owner != scope) deactivate()
                    val changed = home?.shelves != page.shelves || home?.member != page.member ||
                        home?.layout != page.layout
                    home = page
                    if (choices.selected(scope).isEmpty()) return@collect
                    if (choices.owner == null) choices.activate(scope)
                    if (changed) refresh()
                }
            }
        }
    }

    fun pause() {
        home = null
        stop()
    }

    fun deactivate() {
        if (!onTv || Build.VERSION.SDK_INT < 26) return
        pause()
        if (choices.owner == null && !choices.cleanupPending) return
        choices.activate(null)
        // Deletion must finish even if the activity closes immediately.
        model.viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable + providerWorker) {
                val removed = runCatching { TvPreviewStore(app).reconcile(emptySet()) }.isSuccess
                if (runCatching { art.retain(emptySet()) }.isSuccess && removed) choices.cleaned()
            }
        }
    }

    private fun stop() {
        generation++
        publishing?.cancel()
        publishing = null
    }

    suspend fun channels(): Map<TvRow,PublishedChannel> {
        if (!supported || Build.VERSION.SDK_INT < 26) return emptyMap()
        return withContext(providerWorker) { TvPreviewStore(app).channels() }
    }

    suspend fun change(page: Screen.Home, row: TvRow, enabled: Boolean): PublishedChannel? {
        if (Build.VERSION.SDK_INT < 26 || !supported) return null
        val scope = recordingScope(page.origin,page.member)
        check(model.recordingScope() == scope && page === model.screen.value)
        if (choices.owner != scope) {
            deactivate()
            choices.activate(scope)
        }
        home = page
        return applyChange(scope,row,enabled)
    }

    private suspend fun applyChange(scope: String, row: TvRow, enabled: Boolean): PublishedChannel? {
        if (Build.VERSION.SDK_INT < 26 || !supported || choices.owner != scope) return null
        stop()
        choices.choose(scope,row,enabled)
        val selected = choices.selected(scope)
        try {
            val channels = withContext(providerWorker) {
                check(choices.owner == scope)
                val result = TvPreviewStore(app).reconcile(selected)
                if (selected.isEmpty()) art.retain(emptySet())
                result
            }
            if (scope != choices.owner) return null
            if (selected.isEmpty()) {
                choices.activate(null)
                choices.cleaned()
            } else refresh(immediate = true)
            return channels[row]
        } catch (error: Exception) {
            if (enabled && error !is CancellationException) choices.choose(scope,row,false)
            refresh()
            throw error
        }
    }

    // A playlist item can have no catalog match. Keep its last confirmed
    // position even when the viewer presses Home directly from playback.
    fun progress(scope: String, item: Title, point: Position) {
        if (!onTv) return
        model.viewModelScope.launch {
            val page = home ?: return@launch
            if (scope != choices.owner || scope != model.recordingScope()) return@launch
            val others = page.shelves.ongoing.filterNot { it.id == item.id }
            val latest = if (point.watched || point.seconds <= 0) others else
                listOf(item.copy(seconds=point.seconds,revision=point.revision,watched=false)) + others
            home = page.copy(shelves=page.shelves.copy(ongoing=latest.take(50)))
            refresh()
        }
    }

    fun changed() {
        if (!supported) return
        model.viewModelScope.launch { refresh() }
    }

    private fun refresh(immediate: Boolean = false) {
        if (Build.VERSION.SDK_INT < 26) return
        val page = home ?: return
        val scope = recordingScope(page.origin,page.member)
        if (scope != choices.owner || scope != model.recordingScope()) return
        stop()
        val revision = generation
        val selected = selected(scope)
        publishing = model.viewModelScope.launch {
            if (!immediate) delay(400)
            try {
                val cinema = model.cinema(page, useBaseSource = true)
                val listings = cinema.tvRows(selected,page)
                val covers = mutableMapOf<String,TvCoverArt>()
                suspend fun publish(readCache: Boolean) {
                    ensureActive()
                    if (scope != model.recordingScope() || generation != revision) throw CancellationException()
                    withContext(providerWorker) {
                        ensureActive()
                        if (scope != choices.owner || selected != choices.selected(scope)) throw CancellationException()
                        val store = TvPreviewStore(app)
                        val channels = store.reconcile(selected)
                        val used = mutableSetOf<android.net.Uri>()
                        for ((row, items) in listings) {
                            ensureActive()
                            val entries = choices.visible(scope,row,items).map { item ->
                                if (readCache && item.coverKey !in covers)
                                    art.cached(item,scope)?.let { covers[item.coverKey] = it }
                                val cover = covers[item.coverKey]
                                if (cover != null && used.add(cover.uri)) art.allow(cover.uri)
                                TvEntry(item,choices.token(row,item),cover)
                            }
                            store.publish(channels.getValue(row),entries)
                            choices.published(scope,row,entries)
                        }
                        ensureActive()
                        art.retain(used)
                    }
                }
                // Remove stale cards and publish fresh positions before any downloads.
                publish(readCache = true)
                val missing = listings.flatMap { (row,items) -> choices.visible(scope,row,items) }
                    .distinctBy { it.coverKey }.filter { covers[it.coverKey]?.provisional != false }
                if (missing.isNotEmpty()) {
                    val fetched = loadArtwork(cinema,scope,missing)
                    if (fetched.isNotEmpty()) {
                        covers.putAll(fetched)
                        publish(readCache = false)
                    }
                }
            } catch (error: Exception) {
                ensureActive()
                // The TV provider can be disabled independently of Nuvora.
                android.util.Log.w("Nuvora", "TV channel refresh unavailable (${error.javaClass.simpleName})")
            }
        }
    }

    private suspend fun loadArtwork(cinema: Cinema, scope: String, items: List<TvListing>): Map<String,TvCoverArt> =
        withContext(Dispatchers.IO) {
            val pool = Semaphore(2)
            val covers = java.util.concurrent.ConcurrentHashMap<String,TvCoverArt>()
            withTimeoutOrNull(8_000) {
                coroutineScope {
                    for (item in items) launch {
                        pool.withPermit {
                            try {
                                art.load(cinema,item,scope)?.let { covers[item.coverKey] = it }
                            } catch (_: Exception) { ensureActive() }
                        }
                    }
                }
            }
            covers
        }

    suspend fun resolve(page: Screen.Home, request: TvRequest): TvTarget? {
        if (request.scope != model.recordingScope() || request.scope != choices.owner ||
            request.row !in choices.selected(request.scope)) return null
        val list = model.cinema(page).tvRows(setOf(request.row),page)[request.row].orEmpty()
        if (request.scope != choices.owner || request.row !in choices.selected(request.scope)) return null
        return choices.visible(request.scope,request.row,list)
            .firstOrNull { choices.token(request.row,it) == request.token }?.target
    }
}
