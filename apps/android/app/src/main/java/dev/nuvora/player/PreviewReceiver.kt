package dev.nuvora.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class PreviewReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT < 26 || intent.action != TvContract.ACTION_PREVIEW_PROGRAM_BROWSABLE_DISABLED) return
        val program = intent.getLongExtra(TvContract.EXTRA_PREVIEW_PROGRAM_ID,-1)
        if (program > 0) maintainPreviews(context,program)
    }
}

// Restoration is called only from the private boot / package update receiver.
// Do not start an account, query metadata or ask the system to show a row here.
internal fun BroadcastReceiver.maintainPreviews(context: Context, disabled: Long? = null) {
    if (Build.VERSION.SDK_INT < 26 || !context.supportsTvRows()) return
    val pending = goAsync()
    CoroutineScope(providerWorker).launch {
        try {
            val choices = TvChoices(context)
            val store = TvPreviewStore(context)
            if (disabled != null) {
                store.removeDisabled(disabled,choices)
            } else if (choices.owner != null) {
                TvArtwork(context).restoreGrants()
            } else if (choices.cleanupPending) {
                store.reconcile(emptySet())
                TvArtwork(context).retain(emptySet())
                choices.cleaned()
            }
        } catch (_: Exception) {
            // The TV provider may be disabled or starting. Retry on next launch.
        } finally {
            pending?.finish()
        }
    }
}
