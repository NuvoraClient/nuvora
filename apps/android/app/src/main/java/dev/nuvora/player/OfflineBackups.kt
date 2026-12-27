package dev.nuvora.player

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.database.sqlite.transaction
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.UUID

private const val JOB=4207
private val writing=Mutex()
internal fun backupInProgress() = writing.isLocked

// Android grants access to the whole app. Another profile may still use the same tree.
internal fun releaseTree(context:Context,folders:FolderStore,uri:Uri) {
    if(LocalProfiles(context).list().any { OfflineBackups(context,it.id).uses(uri) })return
    val read=if(folders.references(FolderAccess(FolderKind.DEVICE,uri.toString())))0
        else android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
    runCatching { context.contentResolver.releasePersistableUriPermission(uri,
        read or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
}

internal class OfflineBackups(private val context:Context,private val profileScope:String="local") {
    private val prefs=context.getSharedPreferences(if(profileScope=="local")"offline-backups" else "offline-backups-$profileScope",Context.MODE_PRIVATE)
    private val resolver=context.contentResolver
    private val folder get()=prefs.getString("directory",null)?.toUri()
    private val local get()=File(context.noBackupFilesDir,if(profileScope=="local")"archives" else "archives-$profileScope").apply { mkdirs() }
    val automatic get()=prefs.contains("material")
    val clock get()=prefs.getString("schedule",null)?.let { JSONObject(it).clockSchedule("schedule") }
    val days get()=prefs.getInt("days",1)
    val keep get()=prefs.getInt("keep",7)
    val last get()=prefs.getLong("last",0L)
    fun uses(tree:Uri)=folder==tree
    val usesFolder get()=folder!=null
    val location get()=if(folder==null)"App storage · removed on uninstall" else "Selected folder"

    suspend fun directory(uri:Uri)=writing.withLock {
        require(DocumentsContract.isTreeUri(uri))
        val old=folder
        val flags=android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        resolver.takePersistableUriPermission(uri,flags)
        prefs.edit { putString("directory",uri.toString()) }
        if(uri!=old)release(old)
    }

    private fun files():Map<String,Uri> {
        val tree=folder ?: return local.listFiles().orEmpty().filter { it.name.endsWith(".nuvora") }
            .associate { it.name to Uri.fromFile(it) }
        val parent=DocumentsContract.getTreeDocumentId(tree)
        val query=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent)
        return requireNotNull(resolver.query(query,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)).use { rows ->
            buildMap {
                while(rows.moveToNext()) {
                    val name=rows.getString(1) ?: continue
                    if(name.endsWith(".nuvora"))put(name,DocumentsContract.buildDocumentUriUsingTree(tree,rows.getString(0)))
                }
            }
        }
    }

    fun names()=files().keys.sortedDescending()
    suspend fun delete(name:String)=writing.withLock {
        val uri=files().getValue(name)
        check(if(uri.scheme=="file")File(local,name).delete() else DocumentsContract.deleteDocument(resolver,uri))
        prefs.edit { putStringSet("owned",prefs.getStringSet("owned",emptySet()).orEmpty()-name) }
    }
    private fun release(tree:Uri?) {
        if(tree!=null)FolderStore(context){ keystoreKey("nuvora.folders.v1") }.use {
            releaseTree(context,it,tree)
        }
    }
    suspend fun detach()=writing.withLock {
        val tree=folder
        stop()
        prefs.edit { remove("directory");remove("owned");remove("last") }
        release(tree)
    }
    @android.annotation.SuppressLint("UseKtx") // Check persistence before removing local files.
    suspend fun removeProfile()=writing.withLock {
        val tree=folder
        stop()
        check(prefs.edit().clear().commit())
        release(tree)
        check(local.deleteRecursively())
    }

    private fun read(uri:Uri):String {
        val input:InputStream=if(uri.scheme=="file")File(requireNotNull(uri.path)).inputStream()
            else requireNotNull(resolver.openInputStream(uri))
        return input.bufferedReader().use { reader ->
            val block=CharArray(8192)
            buildString {
                while(true) {
                    val n=reader.read(block)
                    if(n<0)break
                    require(length+n<=BACKUP_BYTES)
                    append(block,0,n)
                }
            }
        }
    }

    private fun write(kind:String,file:String) {
        require(file.length<=BACKUP_BYTES)
        val name="Nuvora-${System.currentTimeMillis()}-$kind-${UUID.randomUUID()}.nuvora"
        val tree=folder
        if(tree==null) {
            val partial=File(local,"$name.partial")
            partial.writeText(file)
            check(partial.renameTo(File(local,name)))
        } else {
            val parent=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
            val target=requireNotNull(DocumentsContract.createDocument(resolver,parent,"application/octet-stream",name))
            requireNotNull(resolver.openOutputStream(target)).use { it.write(file.toByteArray()) }
            require(read(target)==file)
        }
        if(kind=="auto") {
            val owned=prefs.getStringSet("owned",emptySet()).orEmpty()+name
            val candidates=files()
            val old=owned.filter { it in candidates }.sortedDescending().drop(keep)
            for(item in old) {
                val uri=candidates.getValue(item)
                if(uri.scheme=="file")File(local,item).delete() else DocumentsContract.deleteDocument(resolver,uri)
            }
            prefs.edit { putStringSet("owned",owned-old.toSet());putLong("last",System.currentTimeMillis()) }
        }
    }

    private val settings get()=TrackPreferences(context)
    private val layouts get()=LayoutSettings(context)
    private suspend fun <T> stores(action:suspend(LocalLibrary,UnifiedStore,ProviderTransfer)->T):T {
        return LocalLibrary(context,profileScope).use { local ->
            UnifiedStore(context){ keystoreKey("nuvora.unified.v1") }.use { catalog ->
                FolderStore(context){ keystoreKey("nuvora.folders.v1") }.use { folders ->
                    val providers=ProviderTransfer(context,AddonStore(context),DebridStore(context){ keystoreKey("nuvora.debrid.v1") },
                        ServerAccounts(context),folders,RefreshStore(context),PlaylistLinks(context,null,profileScope,::playlistKey),catalog.library(profileScope))
                    action(local,catalog,providers)
                }
            }
        }
    }

    private suspend fun collect(parts:Set<String>,secrets:Boolean)=stores { local,store,providers ->
        val index=store.library(profileScope)
        val data=JSONObject().put("version",1).put("kind","offline").put("created",System.currentTimeMillis())
            .put("parts",JSONArray(parts.toList())).put("secrets",secrets)
        if("Settings" in parts)data.put("theme",local.me().theme).put("tracks",JSONObject(settings.raw(profileScope).portable()))
            .put("catalog",JSONObject(index.settings(),arrayOf("language","small")))
            .put("customization",Customization(context).account(profileScope))
            .put("tabs",JSONArray(layouts.order(profileScope,"tabs"))).put("rows",JSONArray(layouts.order(profileScope,"rows")))
        if("Lists" in parts)data.put("lists",index.savedLists())
        if("Activity" in parts)data.put("episodes",index.savedEpisodes()).put("resume",JSONArray(index.continuing().map { item ->
            JSONObject(String(item.encode())).also { row -> listOf("poster","image","art","description").forEach { row.remove(it) } }
        }))
        if("Providers" in parts) {
            data.put("providers",providers.descriptions())
            if(secrets)data.put("credentials",providers.export(local.playlists(),profileScope))
        }
        val job=currentCoroutineContext()
        local.backupPayload(data,secrets,parts) { job.ensureActive() }
    }

    suspend fun create(password:String,parts:Set<String>,secrets:Boolean,schedule:Boolean,days:Int,keep:Int,clock:ClockSchedule?=null)=writing.withLock {
        require(parts.isNotEmpty() && days in 1..30 && keep in 1..90)
        val archive=PortableArchive.derive(password)
        val file=archive.encrypt(collect(parts,secrets))
        if(schedule) {
            require(folder!=null)
            val wrapped=Envelope.encrypt(keystoreKey("nuvora.backups.v1"),archive.material)
            prefs.edit { putString("material",Base64.encodeToString(wrapped,Base64.NO_WRAP));putStringSet("parts",parts)
                putBoolean("secrets",secrets);putInt("days",days);putInt("keep",keep)
                putString("schedule",clock?.let { JSONObject().put("schedule",it.json()).toString() }) }
            arm()
        }
        write(if(schedule)"auto" else "manual",file)
    }

    fun stop() {
        prefs.edit { remove("material") }
        // The periodic job serves every offline profile on this installation.
        if(LocalProfiles(context).list().none { OfflineBackups(context,it.id).automatic })
            context.getSystemService(JobScheduler::class.java).cancel(JOB)
    }
    fun arm() {
        val jobs=context.getSystemService(JobScheduler::class.java)
        val period=if(clock!=null || jobs.getPendingJob(JOB)?.intervalMillis==900000L)900000L else 3600000L
        if(automatic && jobs.getPendingJob(JOB)?.intervalMillis!=period)check(jobs.schedule(JobInfo.Builder(JOB,ComponentName(context,BackupJob::class.java))
            .setPeriodic(period).setPersisted(true).build())==JobScheduler.RESULT_SUCCESS)
    }
    suspend fun due()=writing.withLock {
        if(!automatic || System.currentTimeMillis() < (clock?.next(last) ?: (last+days*86400000L)))return@withLock
        val wrapped=Base64.decode(prefs.getString("material",null),Base64.NO_WRAP)
        val archive=PortableArchive.fromKey(Envelope.decrypt(keystoreKey("nuvora.backups.v1"),wrapped))
        val data=collect(requireNotNull(prefs.getStringSet("parts",null)),prefs.getBoolean("secrets",false))
        currentCoroutineContext().ensureActive()
        if(automatic)write("auto",archive.encrypt(data))
    }

    fun preview(name:String,password:String):JSONObject {
        val text=read(files().getValue(name))
        val data=PortableArchive.derive(password,text).decrypt(text)
        require(data.getString("kind")=="offline")
        val parts=data.getJSONArray("parts")
        require(parts.length() in 1..backupParts.size && (0 until parts.length()).all { parts.getString(it) in backupParts })
        return data
    }

    suspend fun restore(data:JSONObject,password:String,parts:Set<String>,replace:Boolean)=writing.withLock {
        val secrets=data.getBoolean("secrets")
        require(data.getString("kind")=="offline" && parts.isNotEmpty() && backupParts.containsAll(parts))
        val before=collect(backupParts.toSet(),secrets)
        write("recovery",PortableArchive.derive(password).encrypt(before))
        stores { local,store,providers ->
            val index=store.library(profileScope)
            val rebuild=replace && secrets && "Library" in parts
            val activity="Activity" in parts
            val incoming=if("Providers" in parts)data.getJSONArray("providers") else null
            val credentials=if(incoming!=null && secrets)data.getJSONObject("credentials") else null
            val theme=if("Settings" in parts)data.getString("theme").also {
                require(it in listOf("dark","light","oled"))
                data.getJSONObject("tracks")
                if(data.has("customization"))validateCustomization(data.getJSONObject("customization"))
                for(name in listOf("rows","tabs")) {
                    val order=data.getJSONArray(name)
                    val current=layouts.order(profileScope,name)
                    require(order.length()==current.size && (0 until order.length()).map { i->order.getString(i) }.toSet()==current.toSet())
                }
            } else null
            fun commit(publish:()->Unit) {
                local.writableDatabase.transaction {
                    if(rebuild||activity)local.restoreLibrary(data.getJSONObject("tables"),rebuild,activity)
                    if(theme!=null)local.setTheme(theme)
                    store.writableDatabase.transaction {
                        if("Lists" in parts) {
                            if(replace)for(table in listOf("collections","picks"))delete(table,"scope=?",arrayOf(profileScope))
                            index.loadLists(data.getJSONArray("lists"))
                        }
                        if(activity) {
                            if(replace)index.clearProgress()
                            index.loadEpisodes(data.getJSONArray("episodes"))
                            for(row in data.getJSONArray("resume").objectsList().asReversed())index.progress(ContinueItem.decode(row))
                        }
                        publish()
                        if(theme!=null) {
                            val fields=index.settings()
                            val preferences=data.getJSONObject("catalog")
                            for(name in listOf("small","language"))fields.put(name,preferences.opt(name))
                            index.configure(fields)
                        }
                        if(incoming!=null)providers.applyOrder(incoming)
                        if(rebuild && credentials!=null)providers.restoreLinks(credentials,local.playlists(),profileScope)
                    }
                }
            }
            if(credentials!=null) {
                providers.import(credentials,if(rebuild)emptyList() else local.playlists(),profileScope,::commit) {}
            } else commit {}
            if("Settings" in parts) {
                val track=data.getJSONObject("tracks")
                settings.save(profileScope,settings.raw(profileScope).overlay { track.opt(it) })
                Customization(context).restore(data.optJSONObject("customization") ?: JSONObject(),replace,profileScope)
                for(name in listOf("rows","tabs"))layouts.apply(profileScope,name,data.getJSONArray(name))
            }
        }
    }
}

class BackupJob:JobService() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var running:Job?=null
    override fun onStartJob(params:JobParameters):Boolean {
        running=scope.launch {
            val retry=runCatching { LocalProfiles(applicationContext).list().forEach { OfflineBackups(applicationContext,it.id).due() } }.isFailure
            ensureActive()
            jobFinished(params,retry)
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean { running?.cancel();return true }
    override fun onDestroy() { scope.cancel();super.onDestroy() }
}
