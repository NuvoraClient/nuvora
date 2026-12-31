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
private const val RECONNECT=4208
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

    private suspend fun collect(selected:Set<String>,secrets:Boolean)=stores { local,store,providers ->
        val parts=selected.map { if(it=="Library")"Providers" else it }.toSet()
        require(backupParts.containsAll(parts))
        val index=store.library(profileScope)
        val data=JSONObject().put("version",2).put("kind","offline").put("created",System.currentTimeMillis())
            .put("parts",JSONArray(parts.toList())).put("secrets",secrets)
        if("Settings" in parts){
            val viewer=LocalProfiles(context).list().single { it.id==profileScope }
            data.put("viewer",JSONObject().put("name",viewer.name).put("avatar",viewer.avatar))
            data.put("sourcePreferences",SourcePreferences(context,profileScope).portable())
        }
        if("Settings" in parts)data.put("theme",local.me().theme).put("tracks",JSONObject(settings.raw(profileScope).portable()))
            .put("catalog",JSONObject(index.settings(),arrayOf("language","small")))
            .put("customization",Customization(context).account(profileScope))
            .put("tabs",JSONArray(layouts.order(profileScope,"tabs"))).put("rows",JSONArray(layouts.order(profileScope,"rows")))
        if("Lists" in parts)data.put("lists",index.savedLists())
        if ("Activity" in parts) data.put("episodes",index.savedEpisodes(portable=true))
            .put("resume",JSONArray(index.continuing().map { it.portable().put("media",0) }))
        if("Providers" in parts) {
            data.put("providers",providers.descriptions())
            if(secrets) {
                val saved=providers.export(local.playlists(),profileScope)
                val sources=(saved.remove("playlists") as JSONArray).objectsList().filter { it.has("address") || it.has("guide") }
                val waiting=pending().map { readSource(it) }
                saved.put("sources",JSONArray((waiting+sources).distinctBy { it.getString("handle") }))
                data.put("credentials",saved)
            }
        }
        val job=currentCoroutineContext()
        local.backupPayload(data,parts) { job.ensureActive() }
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
        if(data.getInt("version")==1) {
            require(parts.length() in 1..5)
            data.put("legacy",true)
            val normalized=(0 until parts.length()).map { parts.getString(it) }.filter { it!="Library" }.distinct().toMutableList()
            if((0 until parts.length()).any { parts.getString(it)=="Library" } && "Settings" !in normalized) {
                normalized.add("Settings")
                data.put("legacyChannelsOnly",true)
            }
            data.put("parts",JSONArray(normalized))
            data.put("personal",legacyPersonal(data.remove("tables") as? JSONObject ?: JSONObject()))
        }
        val available=data.getJSONArray("parts")
        require(available.length() in 0..backupParts.size && (0 until available.length()).all { available.getString(it) in backupParts })
        return data
    }

    suspend fun restore(data:JSONObject,password:String,parts:Set<String>,replace:Boolean)=writing.withLock {
        val secrets=data.getBoolean("secrets")
        require(data.getString("kind")=="offline" && parts.isNotEmpty() && backupParts.containsAll(parts))
        val before=collect(backupParts.toSet(),secrets)
        write("recovery",PortableArchive.derive(password).encrypt(before))
        stores { local,store,providers ->
            val index=store.library(profileScope)
            val activity="Activity" in parts
            val incoming=if("Providers" in parts)data.getJSONArray("providers") else null
            val credentials=if(incoming!=null && secrets)JSONObject(data.getJSONObject("credentials").toString()) else null
            val sources=credentials?.let {
                val rows=it.optJSONArray("sources") ?: it.getJSONArray("playlists")
                it.put("playlists",JSONArray())
                rows.objectsList().filter { row->row.has("address") || row.has("guide") }
            }.orEmpty()
            val queued=sources.distinctBy { it.opt("address") ?: it.getString("handle") }.associate { row ->
                val handle=UUID.fromString(row.getString("handle")).toString()
                if(row.has("address")){
                    val url=row.getString("address")
                    if(row.getBoolean("xtream"))Xtream.restore(url) else playlistUrl(url)
                }
                if(row.has("guide"))playlistUrl(row.getString("guide"))
                require(row.getString("name").matches(playlistName) && row.optInt("parts",15) in 1..15)
                for(key in listOf("schedule","guideSchedule"))row.optJSONObject(key)?.let { require(RefreshStatus.read(it).hours in 0..24) }
                val id="restore-$handle"
                id to Base64.encodeToString(Envelope.encrypt(playlistKey(),row.toString().toByteArray(),"$profileScope/$id".toByteArray()),Base64.NO_WRAP)
            }
            val theme=if("Settings" in parts && !data.optBoolean("legacyChannelsOnly"))data.getString("theme").also {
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
                    local.restorePersonal(data.getJSONArray("personal"),parts,replace)
                    if(theme!=null)local.setTheme(theme)
                    store.writableDatabase.transaction {
                        if("Lists" in parts) {
                            if(replace)for(table in listOf("collections","picks"))delete(table,"scope=?",arrayOf(profileScope))
                            index.loadLists(data.getJSONArray("lists"))
                        }
                        if(activity) {
                            if(replace)index.clearProgress()
                            index.loadEpisodes(data.getJSONArray("episodes"),portable=true)
                            for(row in data.getJSONArray("resume").objectsList().asReversed())index.progress(ContinueItem.decode(row).copy(media=0))
                        }
                        publish()
                        if(theme!=null) {
                            val fields=index.settings()
                            val preferences=data.getJSONObject("catalog")
                            for(name in listOf("small","language"))fields.put(name,preferences.opt(name))
                            index.configure(fields)
                        }
                        if(incoming!=null)providers.applyOrder(incoming)
                    }
                }
            }
            if(credentials!=null) {
                providers.import(credentials,local.playlists(),profileScope,::commit) {}
                if(queued.isNotEmpty()) {
                    prefs.edit(commit=true){ queued.forEach { (id,value)->putString(id,value) } }
                    context.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(RECONNECT,ComponentName(context,BackupJob::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
                }
            } else commit {}
            if(theme!=null) {
                data.optJSONObject("viewer")?.let { LocalProfiles(context).restoreAppearance(profileScope,it) }
                data.optJSONObject("sourcePreferences")?.let { prefs ->
                    SourcePreferences(context,profileScope).sync(JSONObject(),null,prefs::opt)
                }
                val track=data.getJSONObject("tracks")
                settings.save(profileScope,settings.raw(profileScope).overlay { track.opt(it) })
                Customization(context).restore(data.optJSONObject("customization") ?: JSONObject(),replace,profileScope)
                for(name in listOf("rows","tabs"))layouts.apply(profileScope,name,data.getJSONArray(name))
            }
        }
    }
    fun pending()=prefs.all.keys.filter { it.startsWith("restore-") }
    private fun readSource(id:String):JSONObject {
        val wrapped=Base64.decode(prefs.getString(id,null),Base64.NO_WRAP)
        return JSONObject(String(Envelope.decrypt(playlistKey(),wrapped,"$profileScope/$id".toByteArray())))
    }

    suspend fun reconnect() {
        val job=currentCoroutineContext()
        for(id in pending()) {
            job.ensureActive()
            try {
                val item=readSource(id)
                val address=item.opt("address") as? String
                val links=PlaylistLinks(context,null,profileScope,::playlistKey)
                LocalLibrary(context,profileScope).use { local ->
                    val rows=links.list(local.playlists(),emptySet())
                    val previous=rows.singleOrNull { it.handle==item.getString("handle") }
                        ?: rows.singleOrNull { it.linked && links.read(it.handle)==address }
                    if(previous?.enabled==false)return@use
                    if(previous==null && address==null)return@use
                    val target=PlaylistTarget(item.getString("name"),previous,automatic=true,parts=item.optInt("parts",15))
                    fun publish(input:InputStream)=local.publish(target,input,{},{job.ensureActive()})
                    var handle=previous?.handle
                    if(address!=null) {
                        val xtream=item.getBoolean("xtream")
                        val published=if(xtream) {
                            val (account,choice)=Xtream.restore(address)
                            account.playlist(choice,{job.ensureActive()},::publish)
                        } else {
                            lateinit var result:Published
                            downloadPlaylist(playlistUrl(address)){result=publish(it)}
                            result
                        }
                        handle=published.handle
                        links.save(published.handle,address,xtream)
                        if(previous!=null)links.forget(previous.handle)
                    }
                    val row=links.list(local.playlists(),emptySet()).single { it.handle==handle }
                    val store=RefreshStore(context)
                    store.published(profileScope,row)
                    if(item.has("guide"))store.queueGuide(profileScope,row,item.getString("guide"))
                    for(xml in listOf(false,true)){
                        val status=item.optJSONObject(if(xml)"guideSchedule" else "schedule")?.let(RefreshStatus::read) ?: continue
                        if(status.hours>0)store.configure(profileScope,row,xml,status.hours,clock=status.schedule)
                    }
                }
                prefs.edit { remove(id) }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){ /* Keep the encrypted work item for JobScheduler retry. */ }
        }
    }
}

class BackupJob:JobService() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val running=java.util.concurrent.ConcurrentHashMap<Int,Job>()
    override fun onStartJob(params:JobParameters):Boolean {
        running[params.jobId]=scope.launch {
            var retry=false
            for(profile in LocalProfiles(applicationContext).list()){
                val backups=OfflineBackups(applicationContext,profile.id)
                if(runCatching {
                    if(params.jobId==RECONNECT){
                        backups.reconnect()
                        if(backups.pending().isNotEmpty())retry=true
                    }else backups.due()
                }.isFailure)retry=true
            }
            ensureActive()
            jobFinished(params,retry)
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean { running.remove(params.jobId)?.cancel();return true }
    override fun onDestroy() { scope.cancel();super.onDestroy() }
}
