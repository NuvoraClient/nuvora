package dev.nuvora.player

import java.net.SocketTimeoutException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class EpisodeChecksTest {
    @Test fun simultaneousPublicationsShareAReadAndEmptyChecksSkipIt()=runBlocking {
        val updates = MatchReloads()
        var reads = 0
        updates.after(false) { fail("Empty publication") }
        List(2) { launch { updates.after(true) { reads++ } } }.joinAll()
        assertEquals(1, reads)
        updates.after(true) { reads++ }
        assertEquals(2, reads)
    }

    private val tab=WatchTab(Origin.PLAYLIST,"primary")
    private val film=Film("fixture","Series",true,tmdb=9)
    private val shows=(1..56).map {
        ProviderShow(1,"$it","Series","1","Drama",provider="tmdb:9",expanded=it==1,series="edition$it")
    }

    @Test fun cachedAndPriorEditionsUseDistinctBudgetsAndRespectLimits()=runBlocking {
        val checks=EpisodeChecks()
        val picked=mutableListOf<String>()
        val previous=EpisodeSource(tab.origin,tab.addon,"old").apply { series="edition56" }
        val editions=shows.map {
            when(it.ref){
                "55" -> it.copy(category="1080p ENG")
                "54" -> it.copy(category="1080p FRA")
                "53" -> it.copy(category="1080p ENG",provider=null)
                else -> it
            }
        }
        checks.initial(tab,editions,film,previous,SourceRules(quality=1080,audio="en")) { show,manual ->
            if(manual) assertTrue(picked.size>=3)
            picked.add(show.ref)
        }
        assertEquals(listOf("56","55","54"),picked)
        assertTrue(checks.queued(tab))
        assertEquals(52,checks.remaining(null))
        while (true) {
            val batch=checks.next() ?: break
            assertEquals(tab,batch.tab)
            batch.run()
            checks.completed(tab)
        }
        assertFalse(checks.queued(tab))
        assertEquals(0,checks.remaining(null))
        assertEquals(55,picked.distinct().size)
        assertEquals("53",picked.last())
        assertFalse(picked.contains("1"))
    }

    @Test fun twoPermitsSpanPlaylistsAndFastSuccessDoesNotWaitForSlowFailure()=runBlocking {
        val checks=EpisodeChecks()
        var running=0
        var peak=0
        val slow=CompletableDeferred<Unit>()
        val first=CompletableDeferred<Unit>()
        val done=mutableListOf<String>()
        val jobs=listOf(tab,tab.copy(addon="other")).map { provider -> async {
            try {
                checks.initial(provider,shows,film,null,SourceRules()) { show,_ ->
                    peak=maxOf(peak,++running)
                    try {
                        if(provider==tab && show.ref=="2"){
                            slow.await()
                            throw ServerError(504)
                        }
                        yield()
                        done+=provider.addon
                        first.complete(Unit)
                    } finally { running-- }
                }
            } catch(_:SocketTimeoutException){ false }
        } }
        withTimeout(2000) { first.await() }
        assertTrue(done.isNotEmpty())
        assertFalse(jobs.first().isCompleted)
        slow.complete(Unit)
        assertEquals(listOf(false,true),jobs.awaitAll())
        assertEquals(2,peak)
        assertEquals(5,done.size)
        val firstBatch=checks.next()!!
        firstBatch.run()
        checks.completed(firstBatch.tab)
        assertEquals(51,checks.remaining(firstBatch.tab))
        assertEquals(103,checks.remaining(null))
        val secondBatch=checks.next()!!
        assertNotEquals(firstBatch.tab,secondBatch.tab)
        secondBatch.run()
        checks.completed(secondBatch.tab)
        assertEquals(102,checks.remaining(null))
        assertEquals(7,done.size)
        assertEquals(2,peak)
    }
}
