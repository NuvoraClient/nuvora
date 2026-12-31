package dev.nuvora.player

import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// A picker owns the queue. Never carry work, preferences or grants to a new dialog.
internal class EpisodeChecks {
    private class Check(val tab: WatchTab, val run: suspend (Boolean) -> Unit)
    private val pending = ArrayDeque<Check>()
    val providers = Semaphore(2)
    val remaining get() = synchronized(pending) { pending.size }
    fun remaining(tab: WatchTab?) = synchronized(pending) {
        pending.count { tab == null || tab == it.tab }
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
        val work = ranked.map { (show) -> Check(tab) { manual -> check(show,manual) } }
        synchronized(pending) { pending.addAll(work.drop(3)) }
        return run(work.take(3),false)
    }

    suspend fun more(tab: WatchTab?): Boolean {
        val work = synchronized(pending) {
            val batch = pending.asSequence().filter { tab==null || it.tab==tab }.take(3).toList()
            pending.removeAll(batch.toSet())
            batch
        }
        return run(work,true)
    }

    private suspend fun run(batch: List<Check>, manual: Boolean): Boolean = coroutineScope {
        // Dispatchers.IO can start children out of order. Claim the highest
        // priority edition only after a provider slot becomes available.
        val next = AtomicInteger()
        val failures = List(batch.size) {
            async {
                providers.withPermit {
                    ensureActive()
                    try {
                        batch[next.getAndIncrement()].run(manual)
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
        true
    }
}
