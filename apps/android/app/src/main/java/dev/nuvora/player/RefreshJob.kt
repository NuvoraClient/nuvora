package dev.nuvora.player

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import java.io.IOException
import java.io.InputStream
import javax.crypto.SecretKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class RefreshJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = scope.launch {
            val retry = try {
                withContext(Dispatchers.IO) {
                    RefreshWorker(applicationContext).run { ensureActive() }
                }
                false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                true
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

internal class RefreshWorker(
    private val context: Context,
    private val session: SessionStore = SessionStore(context),
    private val key: () -> SecretKey = ::playlistKey,
    private val localKey: () -> SecretKey = ::libraryKey,
    private val download: (String, (InputStream) -> Unit) -> Unit = { url, consume -> downloadPlaylist(url, consume) }
) {
    private val store = RefreshStore(context, key)
    private class Superseded : Exception()

    companion object {
        fun refreshing() = running.isNotEmpty()
        private val running=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    }

    fun guide(id:String,api:LibrarySource,checkActive:()->Unit) {
        // Keep the UI connection pool available even for reads requiring its primary connection.
        if(api is LocalLibrary) LocalLibrary(context,api.localScope,localKey).use {
            refresh(id,it,refreshTime(),checkActive,onlyGuide=true)
        } else refresh(id,api,refreshTime(),checkActive,onlyGuide=true)
    }

    fun catchUp(scope: String, api: LibrarySource, now: Long = refreshTime(), checkActive: () -> Unit) {
        val due = store.plans().filter { it.scope == scope && it.due(now) }
        if (due.isEmpty()) return
        fun update(source: LibrarySource) {
            for (plan in due) refresh(plan.key, source, now, checkActive)
        }
        if (api is LocalLibrary) LocalLibrary(context, api.localScope,localKey).use(::update) else update(api)
    }

    fun run(now: Long = refreshTime(), checkActive: () -> Unit = {}) {
        val due = store.plans().filter { it.due(now) }
        for((id,plans) in due.filter { it.scope.offlineScope() }.groupBy { it.scope }) {
            LocalLibrary(context, id,localKey).use { local ->
                plans.forEach { refresh(it.key, local, now, checkActive) }
            }
        }
        val managed = due.filter { !it.scope.offlineScope() }
        if (managed.isEmpty()) return
        checkActive()
        val api = session.client()
        if (api == null) {
            store.signOut()
            return
        }
        managed.forEach { refresh(it.key, api, now, checkActive) }
    }

    private fun refresh(id: String, api: LibrarySource, now: Long, checkActive: () -> Unit, onlyGuide:Boolean=false) {
        if(!running.add(id)) return
        try { execute(id,api,now,checkActive,onlyGuide) } finally { running.remove(id) }
    }

    private fun execute(id:String, api:LibrarySource, now:Long, checkActive:()->Unit, onlyGuide:Boolean) {
        // A successful playlist publication rotates its handle and advances the
        // revision. Read that committed state before independently refreshing XMLTV.
        val started=android.os.SystemClock.elapsedRealtime()
        fun finished()=now+(android.os.SystemClock.elapsedRealtime()-started)/1000
        for (xml in listOf(false, true)) {
            if(onlyGuide && !xml) continue
            checkActive()
            val plan = store.read(id) ?: return
            if (!plan.enabled || !plan.status(xml).due(now)) continue
            try {
                if(api is Connect && api.supportsSync) {
                    fun lease(action:String)=api.sync("lease",org.json.JSONObject().put("action",action)
                        .put("playlist",plan.id).put("kind",if(xml)"guide" else "playlist").put("hours",if(plan.status(xml).schedule!=null)1 else plan.status(xml).hours)
                        .apply {
                            val status = plan.status(xml)
                            val schedule = status.schedule
                            if(schedule?.intervalMinutes != null) put("intervalMinutes",schedule.intervalMinutes)
                            else if(schedule != null) put("scheduled",status.next)
                        })
                    val claim=lease("claim")
                    if(!claim.getBoolean("granted")) {
                        val last=claim.optLong("updated")
                        if(last>0)store.observed(plan,xml,last)
                        continue
                    }
                    var done=false
                    try { update(api,plan,xml,::finished,checkActive);done=true }
                    finally { runCatching { lease(if(done)"done" else "release") } }
                } else update(api, plan, xml, ::finished, checkActive)
            } catch (_: Superseded) {
                continue
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                checkActive()
                val status = when {
                    e is ServerError && e.status == 409 -> RefreshResult.CHANGED
                    e is ServerError && e.status in listOf(401, 403) -> RefreshResult.DENIED
                    e is ServerError && e.status < 500 && e.status != 429 -> RefreshResult.FAILED
                    e is ProviderDenied || e is SessionStorageError -> RefreshResult.FAILED
                    e is IOException -> RefreshResult.RETRY
                    else -> RefreshResult.FAILED
                }
                store.finish(plan, xml, status, finished())
            }
        }
    }

    private fun update(api: LibrarySource, plan: RefreshPlan, xml: Boolean, finished: ()->Long, checkActive: () -> Unit) {
        var version = -1L
        fun check() {
            checkActive()
            val latest = RefreshStore.version
            if (version != latest) {
                val current = store.read(plan.key)
                if (current == null || !current.enabled || current.revision != plan.revision ||
                    current.handle != plan.handle || current.status(xml) != plan.status(xml)) {
                    throw Superseded()
                }
                version = latest
            }
        }
        check()
        val member = api.me()
        if (!member.canImport || libraryScope(api.origin, member) != plan.scope) throw ServerError(403)
        val row = api.playlists().firstOrNull { it.id == plan.id }
        if (row == null || !row.enabled || !plan.matches(row)) throw ServerError(409)
        val links = PlaylistLinks(context, api.origin, member.storageId, key)
        val linked=links.list(listOf(row), emptySet()).single()
        if (!xml && (linked.xtream || linked.portal)) {
            val (account,choice)=links.account(linked)
            account.test()
            check()
            val target=PlaylistTarget(row.name,linked,portal=linked.portal,automatic=true)
            val result=account.playlist(choice,::check) { api.publish(target,it,{},::check) }
            links.save(result.handle,account.serialized(choice),linked.xtream,linked.portal)
            store.finish(plan,false,RefreshResult.UPDATED,finished(),result.handle)
            links.forget(row.handle)
            return
        }
        val url = if (xml) store.guideUrl(plan) else playlistUrl(links.read(row.handle))
        check()
        download(url) { input ->
            check()
            if (xml) {
                api.importGuide(row, input, {}, ::check, plan.keep, plan.discovered)
                store.finish(plan, true, RefreshResult.UPDATED, finished())
            } else {
                val target = PlaylistTarget(row.name, row, automatic = true, replayCache = context.cacheDir)
                val result = api.publish(target, input, {}, ::check)
                links.save(result.handle, url)
                store.finish(plan, false, RefreshResult.UPDATED, finished(), result.handle)
                links.forget(row.handle)
            }
        }
    }
}
