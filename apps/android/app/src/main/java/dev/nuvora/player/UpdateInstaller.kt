package dev.nuvora.player

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import java.io.File

@Suppress("DEPRECATION")
internal fun stageUpdate(context: Context, apk: File, release: AndroidRelease): Int {
    val pm = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    fun signer(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28)
        requireNotNull(info.signingInfo).apkContentsSigners.single() else requireNotNull(info.signatures).single()
    val installed = pm.getPackageInfo(context.packageName, flags)
    val incoming = requireNotNull(pm.getPackageArchiveInfo(apk.path, flags))
    require(installed.packageName == RELEASE_ID && incoming.packageName == installed.packageName &&
        incoming.versionName == release.version && PackageInfoCompat.getLongVersionCode(incoming) == release.build.toLong() &&
        release.build > PackageInfoCompat.getLongVersionCode(installed) && signer(installed) == signer(incoming))
    val installer = pm.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(RELEASE_ID)
        setSize(release.size)
        if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
    }
    val id = installer.createSession(params)
    try {
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, release.size).use { output ->
                apk.inputStream().use { it.copyTo(output) }
                session.fsync(output)
            }
        }
        return id
    } catch (e: Exception) {
        installer.abandonSession(id)
        throw e
    }
}

internal fun commitUpdate(context: Context, id: Int, build: Int) {
    val callback = Intent(context, UpdateReceiver::class.java)
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
    val target = PendingIntent.getBroadcast(context, id, callback, flags)
    context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE).edit { putInt("pending", build) }
    context.packageManager.packageInstaller.openSession(id).use { it.commit(target.intentSender) }
}

class UpdateReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_SUCCESS) return // Confirm success only on next launch.
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirmation != null && runCatching {
                context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess) return
        }
        val cancelled = status == PackageInstaller.STATUS_FAILURE_ABORTED
        context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE).edit {
            remove("pending").putString("result", if (cancelled) "cancelled" else "install-failed")
        }
        Toast.makeText(context, if (cancelled) "Update cancelled" else "Installation failed. Retry in Settings → System → Updates.", Toast.LENGTH_LONG).show()
    }
}
