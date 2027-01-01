package dev.nuvora.player

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONObject

internal data class Reminder(
    val scope: String, val playlist: Int?, val channel: Int, val station: String, val show: Programme,
    val id: String = UUID.randomUUID().toString(), val delivered: Boolean = false
) {
    val due get() = show.start - 300
    val position get() = GuidePosition(playlist, show.start, anchor = channel, channel = channel)

    fun matches(item: Title?, time: Long): Boolean {
        // Channel IDs remain stable across personal renames. The station is the saved alert label.
        if (item?.id != channel) return false
        val listing = item.programmeAt(time) ?: return false
        return show.start == listing.start && show.stop == listing.stop && show.title == listing.title
    }

    fun encode(): String = JSONObject().put("scope", scope).put("playlist", playlist)
        .put("channel", channel).put("station", station).put("start", show.start).put("stop", show.stop)
        .put("title", show.title).put("delivered", delivered).toString()

    companion object {
        fun decode(key: String, json: JSONObject) = Reminder(
            json.getString("scope"), json.optInt("playlist").takeIf { it > 0 },
            json.getInt("channel"), json.getString("station"),
            Programme(json.getLong("start"), json.getLong("stop"), json.getString("title"), ""),
            key, json.getBoolean("delivered")
        )
    }
}

// One wakeup for the whole queue. Neither the alarm nor the notification carries a URL or session.
internal object Reminders {
    const val WAKE = "dev.nuvora.player.REMINDER_WAKE"
    const val OPEN = "dev.nuvora.player.REMINDER."
    private const val CHANNEL = "programmes"
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    val alerts = MutableSharedFlow<Reminder>(extraBufferCapacity = 100)
    @Volatile private var next = 0L

    private fun prefs(context: Context) = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)
    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)
    private fun now() = System.currentTimeMillis() / 1000

    fun enabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return false
        val notifications = manager(context)
        return notifications.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 26 ||
            notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE)
    }

    private fun read(context: Context) = prefs(context).all.mapNotNull { (key, value) ->
        runCatching { Reminder.decode(key, JSONObject(value as String)) }.getOrNull()
    }

    fun list(context: Context, scope: String) = read(context)
        .filter { it.scope == scope && it.show.stop > now() }.sortedBy { it.show.start }

    fun find(context: Context, id: String) = read(context).firstOrNull { it.id == id && it.show.stop > now() }

    @Synchronized fun save(context: Context, entry: Reminder): Int {
        val time = now()
        if (entry.show.start <= time) return R.string.reminder_started
        if (!enabled(context)) return R.string.reminder_blocked
        val entries = read(context).filter { it.show.stop > time }
        if (entries.any { it.scope == entry.scope && it.channel == entry.channel &&
            it.station == entry.station && it.show == entry.show.copy(description = "", hasArtwork = false, archiveDays = 0) })
            return R.string.reminder_saved
        if (entries.size >= 100) return R.string.reminder_limit
        prefs(context).edit { putString(entry.id, entry.encode()) }
        refresh(context, time)
        return R.string.reminder_saved
    }

    @Synchronized fun remove(context: Context, id: String) {
        prefs(context).edit { remove(id) }
        manager(context).cancel(id, 0)
        refresh(context)
    }

    @Synchronized fun signOut(context: Context) {
        prefs(context).edit {
            for (entry in read(context)) if (!entry.scope.offlineScope()) {
                remove(entry.id)
                manager(context).cancel(entry.id, 0)
            }
        }
        refresh(context)
    }

    // While the app is visible, avoid waiting for a deferred OS alarm.
    fun checkDue(context: Context) {
        if (now() >= next) refresh(context)
    }

    @Synchronized fun refresh(context: Context, time: Long = now()) {
        val rows = read(context)
        prefs(context).edit {
            for (entry in rows) when {
                entry.show.stop <= time -> {
                    remove(entry.id)
                    manager(context).cancel(entry.id, 0)
                }
                !entry.delivered && entry.due <= time -> {
                    if (enabled(context)) notify(context, entry, time)
                    alerts.tryEmit(entry)
                    putString(entry.id, entry.copy(delivered = true).encode())
                }
            }
        }
        next = rows.filter { it.show.stop > time }.minOfOrNull {
            if (it.delivered || it.due <= time) it.show.stop else it.due
        } ?: Long.MAX_VALUE
        val alarms = context.getSystemService(AlarmManager::class.java)
        val wake = PendingIntent.getBroadcast(context, 0, Intent(context, ReminderReceiver::class.java).setAction(WAKE), FLAGS)
        if (next == Long.MAX_VALUE) alarms.cancel(wake)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next * 1000, wake)
    }

    private fun notify(context: Context, entry: Reminder, time: Long) {
        val notifications = manager(context)
        val target = Intent(context, MainActivity::class.java).setAction(OPEN + entry.id)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(context, 0, target, FLAGS)
        if (Build.VERSION.SDK_INT >= 26) {
            notifications.createNotificationChannel(NotificationChannel(
                CHANNEL, context.getString(R.string.reminders), NotificationManager.IMPORTANCE_HIGH))
        }
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter((entry.show.stop - time) * 1000)
            .extend(NotificationCompat.TvExtender().setChannelId(CHANNEL).setContentIntent(open))

        // The schedule or account may have changed since saving. Resolve only after a tap.
        val scope=if(entry.scope.offlineScope())entry.scope else entry.scope.substringBeforeLast('-')
        val start = Customization(context).effective(scope).clock(context).format(Date(entry.show.start * 1000))
        val notification = builder.setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle(context.getString(R.string.reminder_title, start))
            .setContentText(context.getString(R.string.reminder_check))
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true).setContentIntent(open).build()
        try {
            notifications.notify(entry.id, 0, notification)
        } catch (_: SecurityException) {
            // Permission was revoked between the permission check and posting.
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            maintainPreviews(context)
        when (intent.action) {
            Reminders.WAKE, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED ->
                Reminders.refresh(context)
        }
    }
}
