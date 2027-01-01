package dev.nuvora.player

import android.content.pm.PackageManager
import android.os.Build
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.DefaultLoadControl
import java.net.URI

// Android TV excludes entertainment playback from its PiP usage categories.
internal fun Design.supportsLivePip() = !tv && Build.VERSION.SDK_INT >= 26 &&
    context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

internal enum class LiveBuffer(val label: Int) {
    AUTO(R.string.track_auto), QUICK(R.string.buffer_fast), STEADY(R.string.buffer_stable);

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun loadControl(liveChannel: Boolean = true): DefaultLoadControl? {
        val builder = DefaultLoadControl.Builder()
        return when (this) {
            // Keep normal tuning fast. After a stall, one late segment may
            // arrive on its own. Wait for more before resuming the channel.
            AUTO -> if (!liveChannel) null else builder.setBufferDurationsMsForStreaming(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS, 5000
            ).build()
            QUICK -> builder.setBufferDurationsMsForStreaming(3000, 8000, 500, 1000).build()
            STEADY -> builder.setBufferDurationsMsForStreaming(20000, 45000, 2500, 5000).build()
        }
    }
}

internal fun Stream.providerOrigin() =
    URI(folder?.origin ?: url).let { it.host.lowercase() to if (it.port >= 0) it.port else if (it.scheme == "http") 80 else 443 }

internal fun Stream.sharesAllowance(other: Stream) =
    if (capacityKey != null && other.capacityKey != null) capacityKey == other.capacityKey
    else providerOrigin() == other.providerOrigin()

internal fun Stream.canShareWith(other: Stream): Boolean {
    if (portal && other.portal) return false
    return !sharesAllowance(other) || (connections ?: 1) >= 2 && (other.connections ?: 1) >= 2
}

// Bound retries even when a stream alternates between playing and failing.
internal class LiveRetries {
    private var attempts = 0
    private var since: Long? = null

    fun playing(now: Long) { since = now }

    fun retry(code: Int, now: Long): Long? {
        when (code) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
            PlaybackException.ERROR_CODE_TIMEOUT -> Unit
            else -> return null
        }
        if (since?.let { now - it >= 30000 } == true) attempts = 0
        since = null
        if (attempts >= 2) return null
        return if (attempts++ == 0) 1000L else 3000L
    }
}
