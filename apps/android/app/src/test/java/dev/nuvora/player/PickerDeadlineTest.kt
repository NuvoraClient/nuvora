package dev.nuvora.player

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.descendants
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class PickerDeadlineTest {
    private class Pending : HttpURLConnection(URL("https://fixture.invalid")) {
        val started = CountDownLatch(1)
        val closed = CountDownLatch(1)
        override fun connect() {
            PickerCalls.register(this)
            started.countDown()
        }
        override fun usingProxy() = false
        override fun disconnect() = closed.countDown()
    }

    private fun SourcePicker.labels() = (dialog.window!!.decorView as ViewGroup).descendants
        .filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()

    @Test fun deadlineIncludesQueueAndBootstrapAndKeepsPlayableResults() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val main = shadowOf(Looper.getMainLooper())
            val started = SystemClock.elapsedRealtime()
            main.idleFor(40,TimeUnit.SECONDS)
            val picker = SourcePicker(Design(controller.get()),"It",started=started) {}
            val pending = Pending()
            val step = WatchStep("Large list")
            picker.status(step,"Checking…")
            val source = WatchOption("Ready",Origin.ADDON) {}
            picker.show(listOf(source))
            val release = CountDownLatch(1)
            try {
                picker.resolve {
                    pending.connect()
                    // A platform read may continue to block even after disconnect.
                    release.await(5,TimeUnit.SECONDS)
                    WatchResult(emptyList(),false)
                }
                assertTrue(pending.started.await(3,TimeUnit.SECONDS))
                main.idleFor(started+44_999-SystemClock.elapsedRealtime(),TimeUnit.MILLISECONDS)
                assertTrue(picker.labels().any { it.contains("Checking") })
                main.idleFor(1,TimeUnit.MILLISECONDS)
                assertTrue(pending.closed.await(2,TimeUnit.SECONDS))
                picker.status(step,"Checking…")
                picker.show(listOf(source,WatchOption("Late",Origin.SERVER) {}))
                val labels = picker.labels()
                assertTrue(labels.toString(),labels.any { it.contains("Timed out") })
                assertTrue(labels.any { it.contains("Ready") })
                assertFalse(labels.any { it.contains("Checking") || it.contains("Late") })
            } finally {
                release.countDown()
                picker.dialog.dismiss()
            }
        }
    }

    @Test fun completedSearchLeavesMetadataSocketsOpenUntilDismissal() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val main = shadowOf(Looper.getMainLooper())
            val picker = SourcePicker(Design(controller.get()), "Movie") {}
            val pending = Pending()
            picker.resolve { pending.connect(); WatchResult(emptyList(),false) }
            picker.waitForLabel("Unavailable in your sources")
            main.idleFor(46,TimeUnit.SECONDS)
            assertEquals(1L,pending.closed.count)
            picker.dialog.dismiss()
            main.idle()
            assertTrue(pending.closed.await(2,TimeUnit.SECONDS))
        }
    }

    @Test fun refreshCancelsTheOldReadAndGivesTheNewPickerItsOwnDeadline() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val main = shadowOf(Looper.getMainLooper())
            val design = Design(controller.get())
            val old = Pending()
            val fresh = Pending()
            lateinit var next: SourcePicker
            val picker = SourcePicker(design, "Movie") {
                next = SourcePicker(design, "Movie") {}
                next.resolve { fresh.connect(); awaitCancellation() }
            }
            picker.resolve { old.connect(); awaitCancellation() }
            assertTrue(old.started.await(3, TimeUnit.SECONDS))
            main.idleFor(30, TimeUnit.SECONDS)
            (picker.dialog.window!!.decorView as ViewGroup).descendants
                .single { it.contentDescription == "Refresh" }.performClick()
            main.idle()
            assertFalse(picker.dialog.isShowing)
            assertTrue(old.closed.await(2, TimeUnit.SECONDS))
            assertTrue(fresh.started.await(3, TimeUnit.SECONDS))
            main.idleFor(20, TimeUnit.SECONDS)
            assertEquals(1L, fresh.closed.count)
            assertTrue(next.labels().any { it.contains("Checking") })
            main.idleFor(25, TimeUnit.SECONDS)
            assertTrue(fresh.closed.await(2, TimeUnit.SECONDS))
            assertFalse(next.labels().any { it.contains("Checking") })
            next.dialog.dismiss()
        }
    }

    @Test fun dismissalDisconnectsOnlyThisPickerAndExpiredBootstrapCannotAutoplay() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val main = shadowOf(Looper.getMainLooper())
            val design = Design(controller.get())
            val first = SourcePicker(design,"Film") {}
            val second = SourcePicker(design,"Episode",waiting=true) {}
            val a = Pending()
            val b = Pending()
            first.resolve { a.connect(); awaitCancellation() }
            second.resolve { b.connect(); awaitCancellation() }
            assertTrue(a.started.await(3,TimeUnit.SECONDS))
            assertTrue(b.started.await(3,TimeUnit.SECONDS))
            first.dialog.dismiss()
            main.idle()
            assertTrue(a.closed.await(2,TimeUnit.SECONDS))
            assertEquals(1L,b.closed.count)
            main.idleFor(45,TimeUnit.SECONDS)
            assertTrue(b.closed.await(2,TimeUnit.SECONDS))
            second.playMatch(WatchOption("Late",Origin.PLAYLIST) { fail("Auto-played a late result") })
            assertTrue(second.labels().any { it.contains("couldn’t be checked") })
            second.dialog.dismiss()
        }
    }

    @Test fun emptyEpisodeCollectionsSkipPublicationButMissingDataIsAnError() {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1",0),0)
        val replies = listOf("""{"episodes":[]}""","""{"episodes":{}}""","""{"error":true}""").iterator()
        server.createContext("/player_api.php") { request ->
            val data = replies.next().toByteArray()
            request.sendResponseHeaders(200,data.size.toLong())
            request.responseBody.use { it.write(data) }
        }
        server.start()
        try {
            val client = Xtream("http://127.0.0.1:${server.address.port}","viewer","fixture")
            val show = ProviderShow(1,"1","Series","1","Drama")
            fun read() = client.episodes(show,{}) { fail("Published an empty episode list") }
            assertFalse(read())
            assertFalse(read())
            assertThrows(InvalidPlaylist::class.java) { read() }
        } finally { server.stop(0) }
    }

    private fun SourcePicker.waitForLabel(text: String) {
        val main = shadowOf(Looper.getMainLooper())
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < end && text !in labels()) {
            Thread.sleep(10)
            main.idle()
        }
        assertTrue(labels().toString(), text in labels())
    }

    @Test fun stalledEditionReleasesItsSlotWhileOtherEditionsContinueAndFocusSurvives() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val main=shadowOf(Looper.getMainLooper())
            val picker=SourcePicker(Design(controller.get()),"Series") {}
            val old=WatchOption("Ready",Origin.PLAYLIST) {}
            val pending=Pending()
            val tab=WatchTab(Origin.PLAYLIST)
            val other = CountDownLatch(5)
            val versions=(1..9).map { ProviderShow(1,"$it","Series","1","Drama") }
            kotlinx.coroutines.runBlocking {
                picker.episodes.initial(tab,versions,Film("fixture","Series",true),null,SourceRules()) { show,later ->
                    if(later && show.ref!="4") other.countDown()
                    else if(later) {
                        pending.connect()
                        awaitCancellation()
                    }
                }
            }
            picker.show(listOf(old))
            main.idle()
            val card=(picker.dialog.window!!.decorView as ViewGroup).descendants.single { it.tag === old }
            assertTrue(card.requestFocusFromTouch())
            main.idleFor(44,TimeUnit.SECONDS)
            picker.finish(false)
            assertTrue(pending.started.await(3,TimeUnit.SECONDS))
            picker.waitForLabel("1 source · Checking… (1 left)")
            assertEquals(0L, other.count)
            main.idleFor(2,TimeUnit.SECONDS)
            assertEquals(1L,pending.closed.count)
            picker.show(listOf(old,WatchOption("Additional",Origin.PLAYLIST) {}))
            assertTrue(card.hasFocus())
            main.idleFor(43,TimeUnit.SECONDS)
            assertTrue(pending.closed.await(2,TimeUnit.SECONDS))
            main.idle()
            assertTrue(picker.labels().containsAll(listOf("Ready","Additional")))
            (picker.dialog.window!!.decorView as ViewGroup).descendants
                .filterIsInstance<android.widget.Button>().single { it.text==tab.name }.performClick()
            assertTrue(picker.labels().any { it.contains("Timed out") })
            assertFalse(picker.labels().any { it.contains("Checking") })
            assertFalse(picker.episodes.queued(tab))
            picker.dialog.dismiss()
        }
    }

    @Test fun allVersionsRunWithoutClicksAndOnlyTheFinalEmptyResultOffersSetup() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val picker=SourcePicker(Design(controller.get()),"Series") {}
            val tab=WatchTab(Origin.PLAYLIST)
            val step=WatchStep("Playlist",tab)
            val versions=(1..56).map { ProviderShow(1,"$it","Series","1","Drama") }
            val seen=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            kotlinx.coroutines.runBlocking {
                picker.episodes.initial(tab,versions,Film("fixture","Series",true),null,SourceRules()) { show,_ ->
                    check(seen.add(show.ref))
                }
            }
            picker.status(step,"Done")
            picker.finish(false)
            assertTrue(picker.labels().contains("Checking… (53 left)"))
            assertFalse(picker.labels().any { it.contains("No matches") || it.contains("Check more") })
            picker.waitForLabel("Unavailable in your sources")
            assertEquals(56,seen.size)
            assertTrue(picker.labels().contains(controller.get().getString(R.string.source_ask_admin)))
            picker.dialog.dismiss()
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television")
    fun emptyAndFailedConnectionsExplainTheirOwnStateOnFocusAndHover() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val picker=SourcePicker(Design(controller.get()),"Series") {}
            val root=picker.dialog.window!!.decorView as ViewGroup
            val tabs=listOf("Ready","Empty","Offline","Slow").map { WatchTab(Origin.PLAYLIST,it,it) }
            val steps=tabs.map { WatchStep(it.name,it) }
            fun button(tab: WatchTab)=root.descendants.filterIsInstance<android.widget.Button>().single { it.text==tab.name }
            picker.order(tabs)
            steps.forEach { picker.status(it,"Checking…") }
            picker.show(listOf(WatchOption("Match",Origin.PLAYLIST,tabs.first()) {}))
            assertEquals(controller.get().getString(R.string.source_connection_checking),button(tabs[1]).tooltipText)
            listOf("Done","Done","Unavailable","Timed out").forEachIndexed { i,state -> picker.status(steps[i],state) }
            picker.finish(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(picker.labels().contains("1 source · Incomplete · Retry"))
            assertFalse(picker.labels().any { "failed" in it || "Timed out" in it })
            val expected=listOf(R.string.source_connection_empty,R.string.source_connection_unavailable,
                R.string.source_connection_timeout)
            for ((i,tab) in tabs.drop(1).withIndex()) {
                val text=controller.get().getString(expected[i])
                assertEquals(text,button(tab).tooltipText)
                assertTrue(button(tab).requestFocusFromTouch())
                assertTrue(picker.labels().toString(),text in picker.labels())
            }
            button(tabs.first()).performClick()
            assertTrue(picker.labels().containsAll(listOf("1 source","Match")))
            picker.dialog.dismiss()
        }
    }

    @Test fun savedMatchErrorsDoNotBlameConnectionsCheckedByTheSharedIndex() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            for (indexState in listOf("Done", "Unavailable")) {
                val picker=SourcePicker(Design(controller.get()),"Series") {}
                val tab=WatchTab(Origin.PLAYLIST,"library","Library")
                picker.order(listOf(tab))
                picker.status(WatchStep("Saved matches"),"Unavailable")
                picker.status(WatchStep("Indexed sources",sharedIndex=true),indexState)
                picker.finish(true)
                (picker.dialog.window!!.decorView as ViewGroup).descendants
                    .filterIsInstance<android.widget.Button>().single { it.text==tab.name }.performClick()
                val expected=if (indexState=="Done") R.string.source_connection_empty
                    else R.string.source_connection_unavailable
                assertTrue(controller.get().getString(expected) in picker.labels())
                picker.dialog.dismiss()
            }
        }
    }

    @Test fun oneUnavailableVersionDoesNotStopOtherBatchesOrImplyAnEmptyResult() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val picker=SourcePicker(Design(controller.get()),"Series") {}
            val tab=WatchTab(Origin.PLAYLIST)
            val versions=(1..10).map { ProviderShow(1,"$it","Series","1","Drama") }
            val seen=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            kotlinx.coroutines.runBlocking {
                picker.episodes.initial(tab,versions,Film("fixture","Series",true),null,SourceRules()) { show,_ ->
                    seen.add(show.ref)
                    if (show.ref=="4") throw ServerError(502)
                }
            }
            picker.status(WatchStep("Playlist",tab),"Done")
            picker.finish(false)
            picker.waitForLabel("Some sources couldn’t be checked")
            assertEquals(10,seen.size)
            assertFalse(picker.labels().any { "No matches" in it })
            picker.dialog.dismiss()
        }
    }
}
