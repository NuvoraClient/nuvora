package dev.nuvora.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import androidx.core.content.ContextCompat

// The activity owns the single engine and its authorization. Keep the process
// foreground only for an explicitly selected, still-playing session. Never
// serialize a stream, title, credential or account into a notification.
class LiveAudioService : Service() {
    private var playerSession: MediaSession? = null
    private var owner = -1

    companion object {
        private const val CHANNEL = "live-audio"
        private const val STOP = "dev.nuvora.player.STOP_AUDIO"
        private var active: LiveAudioService? = null
        private var listening = false
        internal fun audioOnly(enabled: Boolean) {
            listening = enabled
            active?.playerSession?.isActive = enabled
        }

        private var session: (() -> Unit)? = null
        private var generation = 0

        internal fun start(context: Context, stop: () -> Unit): Boolean {
            if (session != null) return false
            session = stop
            generation++
            try {
                ContextCompat.startForegroundService(context, Intent(context, LiveAudioService::class.java))
                return true
            } catch (_: RuntimeException) {
                session = null
                return false
            }
        }

        internal fun finish(context: Context, stop: () -> Unit) {
            if (session !== stop) return
            session = null
            audioOnly(false)
            context.stopService(Intent(context, LiveAudioService::class.java))
        }
    }

    override fun onBind(intent: Intent) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            if (intent.getIntExtra("generation", -1) == generation) session?.invoke()
            if (session == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.background_listen), NotificationManager.IMPORTANCE_LOW))
        }
        val immutable = PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), immutable)
        val stop = PendingIntent.getService(this, generation, Intent(this, LiveAudioService::class.java)
            .setAction(STOP).putExtra("generation", generation), immutable or PendingIntent.FLAG_UPDATE_CURRENT)
        owner = generation
        active = this
        val ticket = generation
        val controls = MediaSession(this, "Nuvora Live").apply {
            setSessionActivity(open)
            setMetadata(MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, getString(R.string.audio_running)).build())
            setPlaybackState(PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_STOP or PlaybackState.ACTION_PAUSE)
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build())
            setCallback(object : MediaSession.Callback() {
                override fun onStop() { if (ticket == generation) session?.invoke() }
                override fun onPause() = onStop()
            })
            isActive = listening
        }
        playerSession?.release()
        playerSession = controls
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
            else Notification.Builder(this)
        val notification = builder
            .setSmallIcon(R.drawable.ic_radio)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.audio_running))
            .setContentIntent(open)
            .setOngoing(true)
            .setStyle(Notification.MediaStyle().setMediaSession(controls.sessionToken).setShowActionsInCompactView(0))
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,
                R.drawable.ic_radio), getString(R.string.audio_stop), stop).build())
            .build()
        try {
            startForeground(301, notification)
        } catch (_: RuntimeException) {
            session?.invoke()
        }
        if (session == null) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        playerSession?.release()
        playerSession = null
        if (active === this) active = null
        if (owner == generation) session?.invoke()
        super.onDestroy()
    }
}
