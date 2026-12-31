package dev.nuvora.player

import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// A picker owns the queue. Never carry work, preferences or grants to a new dialog.
internal class EpisodeChecks(private val progress: suspend () -> Unit = {}) {
    class Batch(val tab: WatchTab, val run: suspend () -> Unit)
    private val pending = linkedMapOf<WatchTab, ArrayDeque<Batch>>()
    private val outstanding = mutableMapOf<WatchTab, Int>()
    val providers = Semaphore(2)
    fun queued(tab: WatchTab) = synchronized(pending) { tab in pending }
    fun remaining(tab: WatchTab?) = synchronized(pending) {
        if (tab == null) outstanding.values.sum() else outstanding[tab] ?: 0
    }

    suspend fun initial(tab: WatchTab, shows: List<ProviderShow>, film: Film,
                        previous: EpisodeSource?, rules: SourceRules,
                        check: suspend (ProviderShow, Boolean) -> Unit): Boolean {
        val preferences = rules.copy(
            mode=if (rules.mode==SourceRules.ASK) SourceRules.PROVIDER_FIRST else rules.mode,
            maxGB=0.0, maxHeight=0
        )
        val ranked = shows.filterNot { it.expanded }.map { show ->
            val facts = SourceFacts.read(show.title+" "+show.category,0,0,"","",rules.audio.isNotEmpty())
            val rank = preferences.rank(0,facts)
            val same = previous?.provider==tab.addon && show.series!=null && show.series==previous.series
            val exact = film.tmdb!=null && show.provider=="tmdb:${film.tmdb}"
            Triple(show, if (same) 0 else if (exact) 1 else 2, rank)
        }.sortedWith(compareBy({ it.second }, { it.third }))
        val work = ranked.map { it.first }
        val later = work.drop(3)
        if (later.isNotEmpty()) {
            suspend fun checkLater(show: ProviderShow) {
                try { check(show,true) }
                finally {
                    currentCoroutineContext().ensureActive()
                    synchronized(pending) { outstanding[tab] = outstanding.getValue(tab) - 1 }
                    progress()
                }
            }
            val batches = later.chunked(3).map { group -> Batch(tab) { run(group, ::checkLater) } }
            synchronized(pending) {
                outstanding[tab] = (outstanding[tab] ?: 0) + later.size
                pending.getOrPut(tab) { ArrayDeque() }.addAll(batches)
            }
        }
        run(work.take(3)) { check(it,false) }
        return true
    }

    // Rotate playlists so a series with dozens of editions cannot monopolize
    // every round after the initial, autoplay-eligible checks.
    fun next(): Batch? = synchronized(pending) {
        val tab = pending.keys.firstOrNull() ?: return null
        val queue = pending.remove(tab)!!
        val batch = queue.removeFirst()
        if (queue.isNotEmpty()) pending[tab] = queue
        batch
    }

    private suspend fun run(batch: List<ProviderShow>, check: suspend (ProviderShow) -> Unit) = coroutineScope {
        // Dispatchers.IO can start children out of order. Claim the highest
        // priority edition only after a provider slot becomes available.
        val next = AtomicInteger()
        val failures = List(batch.size) {
            async {
                providers.withPermit {
                    ensureActive()
                    try {
                        check(batch[next.getAndIncrement()])
                        ensureActive()
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ensureActive()
                        e
                    }
                }
            }
        }.awaitAll().filterNotNull()
        if (failures.any { it is SocketTimeoutException || it is ServerError && it.status==504 })
            throw SocketTimeoutException()
        if (failures.isNotEmpty()) throw failures.first()
    }
}
