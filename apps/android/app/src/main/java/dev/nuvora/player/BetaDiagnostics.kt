package dev.nuvora.player

import android.content.Context
import android.os.Build
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player

// Only process counters and system numbers. Never retain player events or media fields.
internal object BetaDiagnostics : Player.Listener {
    private var starts=0
    private var stalls=0
    private var failures=0
    private var lastError:Int?=null

    override fun onRenderedFirstFrame() { starts++ }
    override fun onPlaybackStateChanged(playbackState:Int) {
        if(playbackState==Player.STATE_BUFFERING) stalls++
    }
    override fun onPlayerError(error:PlaybackException) {
        failures++
        lastError=error.errorCode
    }
    fun summary(context: Context):String {
        val runtime=Runtime.getRuntime()
        val version=context.packageManager.getPackageInfo(context.packageName,0)
        return buildString {
            appendLine("Nuvora ${version.versionName} · build ${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(version)}")
            appendLine("Android API ${Build.VERSION.SDK_INT}")
            appendLine("Heap ${(runtime.totalMemory()-runtime.freeMemory())/1048576} / ${runtime.maxMemory()/1048576} MiB")
            appendLine("First frames $starts · Buffering events $stalls")
            appendLine("Playback errors $failures · Last code ${lastError ?: "none"}")
        }
    }
}
