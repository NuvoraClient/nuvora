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

    @Test fun moreHasItsOwnDeadlineAndKeepsTheExistingChoice() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val main=shadowOf(Looper.getMainLooper())
            val picker=SourcePicker(Design(controller.get()),"Series") {}
            val old=WatchOption("Ready",Origin.PLAYLIST) {}
            val pending=Pending()
            val tab=WatchTab(Origin.PLAYLIST)
            val versions=(1..9).map { ProviderShow(1,"$it","Series","1","Drama") }
            kotlinx.coroutines.runBlocking {
                picker.episodes.initial(tab,versions,Film("fixture","Series",true),null,SourceRules()) { _,manual ->
                    if(manual) { pending.connect(); awaitCancellation() }
                }
            }
            picker.show(listOf(old))
            picker.finish(false)
            main.idleFor(44,TimeUnit.SECONDS)
            val more=(picker.dialog.window!!.decorView as ViewGroup).descendants
                .filterIsInstance<TextView>().single { it.text=="Check more (6)" }
            more.requestFocusFromTouch()
            more.performClick()
            assertTrue(pending.started.await(3,TimeUnit.SECONDS))
            main.idleFor(2,TimeUnit.SECONDS)
            assertEquals(1L,pending.closed.count)
            picker.show(listOf(old,WatchOption("Additional",Origin.PLAYLIST) {}))
            assertTrue(more.hasFocus())
            main.idleFor(43,TimeUnit.SECONDS)
            assertTrue(pending.closed.await(2,TimeUnit.SECONDS))
            assertEquals("Check more (3)",more.text)
            assertTrue(picker.labels().containsAll(listOf("Ready","Additional")))
            assertTrue(picker.labels().any { it.contains("Timed out") })
            picker.dialog.dismiss()
        }
    }

    @Test fun deferredVersionsAreNotEmptyUntilTheLastCheckCompletes() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val picker=SourcePicker(Design(controller.get()),"Series") {}
            val tab=WatchTab(Origin.PLAYLIST)
            val step=WatchStep("Playlist",tab)
            val versions=(1..4).map { ProviderShow(1,"$it","Series","1","Drama") }
            kotlinx.coroutines.runBlocking {
                picker.episodes.initial(tab,versions,Film("fixture","Series",true),null,SourceRules()) { _,_ -> }
            }
            picker.status(step,"Done")
            picker.finish(false)
            assertTrue(picker.labels().contains("More versions available"))
            assertFalse(picker.labels().any { it.contains("No matches") })
            (picker.dialog.window!!.decorView as ViewGroup).descendants
                .filterIsInstance<TextView>().single { it.text=="Check more (1)" }.performClick()
            val main=shadowOf(Looper.getMainLooper())
            val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3)
            while(System.nanoTime()<end && !picker.labels().contains("Unavailable in your sources")) {
                Thread.sleep(10)
                main.idle()
            }
            assertTrue(picker.labels().contains("Unavailable in your sources"))
            assertFalse(picker.labels().any { it.contains("More versions available") })
            picker.dialog.dismiss()
        }
    }
}
