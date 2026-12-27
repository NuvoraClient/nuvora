package dev.nuvora.player

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.ProgressBar
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

internal fun versionReport(
    latest: AndroidRelease? = null,
    checkedAt: Long = 0,
    result: String = "unknown"
): JSONObject = JSONObject()
    .put("platform", "android")
    .put("version", BuildConfig.VERSION_NAME)
    .put("build", BuildConfig.VERSION_CODE)
    .put("protocol", BuildConfig.CONNECT_PROTOCOL)
    .put("result", result)
    .put("checkedAt", checkedAt.takeIf { it > 0 } ?: JSONObject.NULL)
    .put("latest", latest?.let {
        JSONObject().put("version", it.version).put("build", it.build)
    } ?: JSONObject.NULL)

internal class AppUpdates(private val activity: MainActivity, private val model: LibraryModel) {
    private val source = ReleaseSource(activity)
    private val prefs = activity.getSharedPreferences(UPDATE_PREFS, 0)
    private val version = BuildConfig.VERSION_NAME
    private val build = BuildConfig.VERSION_CODE
    private val protocol = BuildConfig.CONNECT_PROTOCOL
    private val enabled = activity.packageName == RELEASE_ID && BuildConfig.CATALOG_PUBLIC_KEY.isNotEmpty()
    private val beta get() = prefs.getBoolean("beta", "-beta." in version)
    private val automatic get() = prefs.getBoolean("automatic", true)
    private var check: Job? = null
    private var installing: Job? = null
    private var nextCheck = 0L
    private var previous: Connect? = null
    private var permission: Pair<AndroidRelease,String?>? = null
    private var dialog: AlertDialog? = null

    init {
        if (prefs.getInt("pending", Int.MAX_VALUE) <= build)
            prefs.edit { remove("pending").putString("result", "installed") }
    }

    private fun message(text: String) = Toast.makeText(activity,text,Toast.LENGTH_LONG).show()
    private fun builder(title:String, text:String) = AlertDialog.Builder(activity).setTitle(title).setMessage(text)
    private fun show(builder:AlertDialog.Builder) {
        dialog?.dismiss()
        dialog = builder.show()
    }
    private fun ready(origin:String?):Boolean {
        val page = model.screen.value
        return activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            ((page is Screen.Home && page.origin==origin) ||
                (page is Screen.Welcome && origin!=null && page.incompatibleOrigin==origin))
    }

    fun settings() {
        val page = model.screen.value as? Screen.Home ?: return
        val options = if(page.origin==null) arrayOf("Include beta releases","Check automatically") else arrayOf("Include beta releases")
        val choices = if(page.origin==null) booleanArrayOf(beta,automatic) else booleanArrayOf(beta)
        if (!enabled) {
            show(builder("Updates","Nuvora $version · Build $build\nIn-app updates require an official signed release.")
                .setPositiveButton(android.R.string.ok,null))
            return
        }
        show(AlertDialog.Builder(activity).setTitle("Updates · $version ($build)")
            .setMultiChoiceItems(options,choices) { _, index, value ->
                prefs.edit { putBoolean(if (index == 0) "beta" else "automatic", value) }
            }
            .setPositiveButton("Check now") { _,_ -> poll(true) }
            .setNegativeButton("Close",null))
    }

    fun blocked(origin: String) {
        if (installing?.isActive == true || permission != null) return
        check?.cancel()
        check = activity.lifecycleScope.launch {
            val rules = withContext(Dispatchers.IO) { runCatching { Connect.updateRules(origin) }.getOrNull() }
            if ((model.screen.value as? Screen.Welcome)?.incompatibleOrigin!=origin) return@launch
            val tooNew = rules!=null && protocol > rules.protocols.max()
            val explanation = if (tooNew) "This version requires a newer server protocol. Contact your administrator." else
                "Your version is unsupported by this server. Check for a compatible update or contact your administrator."
            val prompt = builder("Connection unavailable", "$explanation\n\nChoose Change server to sign in elsewhere or open Offline mode.")
                .setPositiveButton("Retry") { _,_-> model.retryConnection(origin) }
                .setNegativeButton("Change server",null)
            if (!tooNew && enabled) prompt.setNeutralButton("Check for update") { _,_-> poll(true, origin) }
            show(prompt)
        }
    }

    fun poll(manual:Boolean = false, blockedOrigin:String? = null) {
        val page = model.screen.value as? Screen.Home
        if (page==null && blockedOrigin==null) return
        val origin = blockedOrigin ?: page?.origin
        val client = model.updateClient
        val now = android.os.SystemClock.elapsedRealtime()
        if (!manual && (dialog?.isShowing==true || check?.isActive==true ||
            (origin==null && !automatic) || (previous===client && now<nextCheck))) return
        if (installing?.isActive==true || permission!=null) return
        previous=client
        nextCheck=now+60000
        check?.cancel()
        if (manual) message("Checking for updates…")
        check=activity.lifecycleScope.launch {
            try {
                val rules = if(origin==null) null else withContext(Dispatchers.IO) {
                    if(manual) Connect.updateRules(origin) else client?.profile?.let(ClientRules::read)
                }
                if (origin!=null && rules==null) {
                    if(manual) message("This server does not report compatible versions.")
                    return@launch
                }
                if (!enabled) {
                    // Development builds can report their version without contacting GitHub.
                    if (client != null && client === model.updateClient)
                        withContext(Dispatchers.IO) { client.reportVersion(versionReport()) }
                    return@launch
                }
                var failed=false
                val catalog = withContext(Dispatchers.IO) {
                    val cached = source.cached()
                    if(manual || cached == null || System.currentTimeMillis()-source.checkedAt !in 0 until CHECK_INTERVAL) {
                        try { source.refresh() } catch (_:Exception) { failed=true; cached }
                    } else cached
                }
                val latest=catalog?.latest(rules,Build.VERSION.SDK_INT,beta)
                val result = if (failed || catalog == null) "check-failed"
                    else prefs.getString("result", null) ?: "checked"
                val report = versionReport(latest, source.checkedAt, result)
                val reminder=if(client!=null && client===model.updateClient) withContext(Dispatchers.IO) {
                    client.reportVersion(report)
                } else null
                if(!ready(origin) || client!==model.updateClient) return@launch
                if(failed || catalog==null) {
                    if(manual) message("Could not verify the release list. Check your connection and retry.")
                    return@launch
                }
                if(latest==null || latest.build<=build) {
                    if(manual) message(if(latest==null || rules?.accepts(build,protocol)==false)
                        "No compatible upgrade is available. Contact your administrator." else "Nuvora $version is up to date.")
                    return@launch
                }
                if (!manual && (!activity.hasWindowFocus() || (model.screen.value as? Screen.Home)?.settingsPage!=null ||
                    (reminder==null && prefs.getLong("later-${latest.build}",0)>System.currentTimeMillis()))) return@launch
                offer(latest,origin)
                if(reminder!=null && client!=null) withContext(Dispatchers.IO) {
                    client.reportVersion(report.put("acknowledge",reminder))
                }
            } catch(e:Exception) {
                if(e is CancellationException) throw e
                if(manual) message("Could not check compatibility. Try again.")
            }
        }
    }

    private fun offer(release:AndroidRelease,origin:String?) {
        fun later() {
            prefs.edit { putLong("later-${release.build}", System.currentTimeMillis() + 7 * 86400000L) }
        }
        show(builder("Nuvora ${release.version} is available",
            "Installed $version · ${(release.size+1048575)/1048576} MB\n\n${release.notes}")
            .setPositiveButton("Update now"){_,_-> install(release,origin)}
            .setNegativeButton("Later"){_,_->later()}.setOnCancelListener { later() })
    }

    fun resumePermission() {
        val pending=permission ?: return
        permission=null
        if(Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls())
            message("Installation permission was not granted. You can retry in Updates.")
        else if (ready(pending.second)) install(pending.first,pending.second)
    }

    private fun busy() = Recordings.capturing() || RefreshWorker.refreshing() || backupInProgress()
    private fun install(release:AndroidRelease, origin:String?) {
        if (!ready(origin) || !enabled || busy()) {
            message("Finish playback, recordings and imports before updating.")
            return
        }
        if(Build.VERSION.SDK_INT>=26 && !activity.packageManager.canRequestPackageInstalls()) {
            try {
                permission=release to origin
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,"package:${activity.packageName}".toUri()))
            } catch (error: RuntimeException) {
                if (error !is ActivityNotFoundException && error !is SecurityException) throw error
                permission=null
                message("Allow installation from Nuvora in Android settings, then retry.")
            }
            return
        }
        val progress=ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal)
        val window=AlertDialog.Builder(activity).setTitle("Downloading Nuvora").setView(progress)
            .setNegativeButton(android.R.string.cancel){_,_->installing?.cancel()}
            .setOnCancelListener { installing?.cancel() }.show()
        dialog=window
        installing=activity.lifecycleScope.launch {
            var session:Int?=null
            var committed=false
            var result="download-failed"
            try {
                withContext(Dispatchers.IO) {
                    val apk=File.createTempFile("nuvora-", ".apk",activity.cacheDir)
                    try {
                        source.download(release,apk) { value -> progress.post { progress.progress=value } }
                        currentCoroutineContext().ensureActive()
                        result="install-failed"
                        if (origin!=null) require(Connect.updateRules(origin)?.accepts(release.build, release.protocol)==true)
                        session=stageUpdate(activity,apk,release)
                    } finally {apk.delete()}
                }
                check(ready(origin) && !busy())
                prefs.edit { remove("result") }
                commitUpdate(activity,requireNotNull(session),release.build)
                committed=true
            } catch(e:Exception) {
                if (e is CancellationException) result="cancelled"
                else message("Update failed. Check storage, network and permissions, then retry in Updates.")
                prefs.edit { remove("pending").putString("result", result) }
            } finally {
                if (!committed) session?.let { runCatching { activity.packageManager.packageInstaller.abandonSession(it) } }
                window.dismiss()
                nextCheck=0L
            }
        }
    }
}
