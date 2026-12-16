package dev.nuvora.player

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import androidx.core.view.descendants
import androidx.core.app.NotificationCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemindersTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java))
    private val notifications get() = app.getSystemService(NotificationManager::class.java)
    private val now = System.currentTimeMillis() / 1000
    private val show = Programme(now + 600, now + 900, "Forecast", "")
    private val entry = Reminder("local", null, 2, "Station", show)
    private fun allow() = shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

    @Test fun noSilentSaveWhenPermissionOrChannelIsBlocked() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(R.string.reminder_blocked, Reminders.save(app, entry))
        assertTrue(Reminders.list(app, entry.scope).isEmpty())
        allow()
        notifications.createNotificationChannel(android.app.NotificationChannel(
            "programmes", "Guide", NotificationManager.IMPORTANCE_NONE))
        assertEquals(R.string.reminder_blocked, Reminders.save(app, entry))
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test fun rearmEarliestAfterBootAndCancelAcrossGuideViews() {
        allow()
        val later = Reminder("local", 4, 7, "Other", Programme(now + 3600, now + 3900, "News", ""))
        Reminders.save(app, later)
        Reminders.save(app, entry)
        Reminders.save(app, entry.copy(playlist = 3, id = "alternate"))
        assertEquals(listOf(entry, later), Reminders.list(app, entry.scope))
        assertEquals(entry.due * 1000, alarms.scheduledAlarms.single().triggerAtMs)
        app.getSystemService(AlarmManager::class.java).cancelAll()
        assertTrue(alarms.scheduledAlarms.isEmpty())
        ReminderReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(entry.due * 1000, alarms.scheduledAlarms.single().triggerAtMs)
        Reminders.remove(app, entry.id)
        assertEquals(later.due * 1000, alarms.scheduledAlarms.single().triggerAtMs)
        Reminders.remove(app, later.id)
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test fun dueOnceWithPrivateTvIntentThenExpireWithoutLateDelivery() {
        allow()
        Reminders.save(app, entry)
        Reminders.refresh(app, entry.due - 1)
        assertTrue(notifications.activeNotifications.isEmpty())
        Reminders.refresh(app, entry.due)
        val posted = notifications.activeNotifications.single().notification
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        assertTrue(NotificationCompat.TvExtender(posted).isAvailableOnTv)
        val intent = shadowOf(posted.contentIntent).savedIntent
        assertEquals(Reminders.OPEN + entry.id, intent.action)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertNull(intent.data)
        assertNull(intent.extras)
        notifications.cancelAll()
        Reminders.refresh(app, show.start)
        assertTrue(notifications.activeNotifications.isEmpty())
        Reminders.refresh(app, show.stop)
        assertNull(Reminders.find(app, entry.id))
        Reminders.save(app, entry)
        Reminders.refresh(app, show.stop + 1)
        assertTrue(notifications.activeNotifications.isEmpty())
        assertNull(Reminders.find(app, entry.id))
    }

    @Test fun separateAccountsAndKeepStandaloneOnLogout() {
        allow()
        val viewer = Member("viewer", "dark", false, false)
        val scope = reminderScope("https://server.example", viewer)
        assertNotEquals(scope, reminderScope("https://other.example", viewer))
        assertNotEquals(scope, reminderScope("https://server.example", viewer.copy(name = "other")))
        val managed = entry.copy(scope = scope, id = "managed", show = show.copy(start = now + 120))
        assertEquals(R.string.reminder_started, Reminders.save(app, entry.copy(show = show.copy(start = now))))
        Reminders.save(app, entry)
        Reminders.save(app, managed)
        assertEquals("managed", notifications.activeNotifications.single().tag)
        Reminders.signOut(app)
        assertTrue(notifications.activeNotifications.isEmpty())
        assertTrue(Reminders.list(app, scope).isEmpty())
        assertEquals(listOf(entry), Reminders.list(app, "local"))
    }

    @Test fun coldTapThenDenyNotificationPermission() = coldTap(false)
    @Test fun coldTapThenGrantNotificationPermission() = coldTap(true)

    private fun coldTap(grant: Boolean) {
        allow()
        val key = KeyGenerator.getInstance("AES").generateKey()
        val saved = LocalLibrary(app) { key }.use { db ->
            val playlist = "#EXTM3U\n#EXTINF:-1 tvg-id=\"one\",Station\nhttps://media.invalid/live/1"
            db.importPlaylist(playlist.byteInputStream(), {}, {})
            db.importGuide(db.playlists().single(), fixtureGuide("one", now).inputStream(), {}, {})
            val item = db.timeline(GuideRequest(now)).items.single()
            val listing = item.guide.last()
            val row = entry.copy(channel = item.id, show = listing)
            assertFalse(row.matches(item.copy(guide = listOf(listing.copy(title = "Other"))), listing.start))
            assertFalse(row.matches(item.copy(guide = listOf(listing.copy(stop = listing.stop + 10))), listing.start))
            row
        }
        Reminders.save(app, saved)
        val intent = shadowOf(notifications.activeNotifications.single().notification.contentIntent).savedIntent
        assertEquals(Reminders.OPEN + saved.id, intent.action)
        assertEquals("local", Reminders.find(app, saved.id)?.scope)
        val model = LibraryModel(app, SessionStore(app, key), { key }, { key })
        Robolectric.buildActivity(MainActivity::class.java, intent).create().use { controller ->
            ViewModelProvider(controller.get(), viewModelFactory { initializer { model } })[LibraryModel::class.java]
            controller.start().resume().visible()
            for (attempt in 1..300) {
                shadowOf(Looper.getMainLooper()).idle()
                if (model.screen.value is Screen.Timeline) break
                Thread.sleep(10)
            }
            val guide = model.screen.value as Screen.Timeline

            assertTrue(model.standalone)
            assertNull(guide.notice)
            assertEquals(saved.show.start, guide.position.time)
            assertEquals(saved.channel, guide.position.channel)
            assertNull(controller.get().intent.action)
            // Request permission only when explicitly adding a reminder, never on a tap to open.
            val activity = controller.get()
            assertNull(shadowOf(activity).lastRequestedPermission)
            Reminders.remove(app, saved.id)
            shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            root.descendants.filterIsInstance<GuideGrid>().single().performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val details = ShadowAlertDialog.getLatestAlertDialog().window!!.decorView as ViewGroup
            details.descendants.filterIsInstance<Button>().single {
                it.text == activity.getString(R.string.reminder_set)
            }.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val request = shadowOf(activity).lastRequestedPermission
            assertEquals(Manifest.permission.POST_NOTIFICATIONS, request.requestedPermissions.single())
            assertEquals(saved.show, model.permissionRequest?.show)
            assertTrue(Reminders.list(app, "local").isEmpty())
            if (grant) allow()
            assertEquals(grant, Reminders.enabled(activity))
            assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, grant))
            assertNull(model.permissionRequest)
            if (grant) assertEquals(saved.show, Reminders.list(app, "local").single().show)
            else assertTrue(Reminders.list(app, "local").isEmpty())
        }
    }
}
