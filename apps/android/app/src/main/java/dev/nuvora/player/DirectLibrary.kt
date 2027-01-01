package dev.nuvora.player

import android.content.Context
import androidx.core.content.edit
import androidx.core.database.sqlite.transaction
import android.util.Base64
import java.io.InputStream
import java.io.IOException
import android.os.SystemClock
import java.util.UUID
import javax.crypto.SecretKey
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal fun transientFailure(error:Exception)=when(error){
    is SessionStorageError -> false
    is ServerError -> error.status>=500 || error.status==429
    else -> error is IOException
}

internal val directCatalogKinds=setOf("m3u","xtream","debrid","alldebrid","premiumize","torbox")
internal fun String.hexDigest()=Base64.decode(this,Base64.NO_WRAP).joinToString("") { "%02x".format(it) }
internal fun String.base64Digest()=Base64.encodeToString(chunked(2).map { it.toInt(16).toByte() }.toByteArray(),Base64.NO_WRAP)

// A Direct index lives in an encrypted-address SQLite library isolated from Offline profiles.
// Nuvora Server never receives this catalog, the media URLs, or the user's search query.
internal class DirectLibrary(
    val remote:Connect, val local:LocalLibrary, val service:Pair<Int,Int>,
    private val member:Member, private val cloud:DebridApi?,preferences:JSONObject, val xtream: Xtream? = null
) : LibrarySource by local {
    val layout=DirectLayout(this,preferences)
    var matchedShows:List<ProviderShow> = emptyList()
    override fun hideChannel(media:Int,playlist:Int?,group:String?){
        if(!member.canEdit)throw ServerError(403)
        local.hideChannel(media,playlist,group)
        layout.saveChannels(false)
    }
    override fun restoreHidden(id:Int){
        if(!member.canEdit)throw ServerError(403)
        local.restoreHidden(id)
        layout.saveChannels(false)
    }
    override fun moveChannel(source:Title,target:Title,playlist:Int?){
        if(!member.canEdit)throw ServerError(403)
        local.moveChannel(source,target,playlist)
        layout.saveChannels(true)
    }
    override val origin get()=remote.origin
    override fun me()=member.copy(canImport=false)

    override fun capture(id: Int, recording: String?): Stream {
        val stream = local.capture(id, recording)
        if (recording == null) return authorized(stream)
        return Stream(recording, stream.position, remote.reserveDirect(service))
    }

    fun recordingSource(id: Int): DirectRecording {
        val fingerprint = local.readableDatabase.rawQuery(
            "SELECT fingerprint FROM media WHERE id=? AND visible=1 AND kind='live'",
            arrayOf(id.toString())
        ).use { if (it.moveToFirst()) it.getString(0) else throw ServerError(404) }
        return DirectRecording(service.first, service.second, fingerprint)
    }
    private fun authorized(stream:Stream):Stream{
        val before=SystemClock.elapsedRealtime()
        val slot=remote.reserveDirect(service)
        try{
            val url=if(cloud!=null){
                val file=JSONObject(String(Base64.decode(stream.url.substringAfterLast('/').removeSuffix(".mp4"),Base64.URL_SAFE)))
                runBlocking { cloud.resolve(CloudItem(file.getString("id"),file.getString("name"),parent=file.getString("parent"))) }
            }else stream.url
            return Stream(playbackUrl(url),stream.position,slot,stream.episodes,stream.connections,
                recordable=stream.recordable).also {
                it.capacityKey="direct-${service.first}"
                it.authorizedUntil=before+45000L
                if(cloud==null)it.formats=stream.formats
                else it.renew(remote)
            }
        } catch(e:Exception){runCatching {remote.releasePlayback(slot)};throw e}
    }
    override fun liveStream(id:Int,playlist:Int?,resolve:(String,String)->String)=authorized(local.liveStream(id,playlist,resolve))
    override fun stream(id:Int,resolve:(String,String)->String)=authorized(local.stream(id,resolve))
    override fun replay(id:Int,request:Replay)=authorized(local.replay(id,request))
    override fun episode(item:Title,playlist:Int?,from:EpisodeStep?)=authorized(local.episode(item,playlist,from))

    private fun change(id:Int,data:JSONObject) {
        val hash=local.readableDatabase.rawQuery("SELECT fingerprint FROM media WHERE id=? AND visible=1",arrayOf(id.toString())).use {
            if(!it.moveToFirst())throw ServerError(404)
            it.getString(0).hexDigest()
        }
        synchronized(local) {
            val db=local.writableDatabase
            db.execSQL("CREATE TABLE IF NOT EXISTS direct_queue(id INTEGER PRIMARY KEY, ref TEXT, kind TEXT, data TEXT)")
            val kind=if(data.has("position"))"position" else if(data.has("favorite"))"favorite" else "visited"
            db.execSQL("INSERT INTO direct_queue(ref,kind,data) VALUES(?,?,?)",
                arrayOf(hash,kind,data.put("ref",hash).toString()))
            flush()
        }
    }

    // Only opaque identifiers and activity are queued. The database belongs to this
    // profile, service identity and configuration revision, never another profile.
    fun flush(reopening:Boolean=false):Boolean=synchronized(local) {
        val db=local.writableDatabase
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE name='direct_queue'",null).use {it.moveToFirst()})
            return@synchronized true
        while(true){
            val row=db.rawQuery("SELECT id,data FROM direct_queue ORDER BY id LIMIT 1",null).use {
                if(it.moveToFirst())it.getLong(0) to JSONObject(it.getString(1)) else null
            } ?: break
            try {
                remote.directActivity(service,row.second,true)
            } catch(e:Exception) {
                if(transientFailure(e))return@synchronized false
                if(e is ServerError && e.status==409 && row.second.has("position")){
                    // A more recent checkpoint won. Never replay subsequent stale revisions.
                    db.delete("direct_queue","ref=? AND kind='position'",arrayOf(row.second.getString("ref")))
                    if(reopening)continue
                }
                throw e
            }
            db.delete("direct_queue","id=?",arrayOf(row.first.toString()))
        }
        true
    }
    override fun favorite(id:Int,enabled:Boolean){
        change(id,JSONObject().put("favorite",enabled))
        local.favorite(id,enabled)
    }
    override fun save(id:Int,position:Position):Position{
        change(id,JSONObject().put("position",position.revision).put("seconds",position.seconds).put("completed",position.watched))
        return local.save(id,position)
    }
    fun started(id:Int,live:Boolean){
        change(id,JSONObject().put("visited",true))
        local.played(id,live)
    }
    fun restore()=synchronized(local){
        if(!flush(reopening=true))return@synchronized
        var after:String?=null
        val db=local.writableDatabase
        do {
            val rows=remote.directActivity(service,JSONObject().put("after",after),false).getJSONArray("items")
            db.transaction(exclusive=false) {
                for(i in 0 until rows.length()){
                    val row=rows.getJSONObject(i)
                    after=row.getString("ref")
                    val fingerprint=after.base64Digest()
                    val id=db.rawQuery("SELECT id FROM media WHERE fingerprint=?",arrayOf(fingerprint)).use {if(it.moveToFirst())it.getInt(0) else null} ?: continue
                    db.execSQL("UPDATE media SET favorite=?,seconds=?,revision=?,watched=? WHERE id=?",arrayOf<Any>(
                        if(row.getBoolean("favorite"))1 else 0,row.getDouble("seconds"),row.getInt("revision"),row.optLong("visited"),id))
                    if(row.getBoolean("completed"))db.execSQL("INSERT OR IGNORE INTO completed VALUES(?)",arrayOf(id))
                    else db.execSQL("DELETE FROM completed WHERE media=?",arrayOf(id))
                    if(!row.isNull("visited"))db.execSQL("INSERT OR REPLACE INTO live_history SELECT id,watched FROM media WHERE id=? AND kind='live'",arrayOf(id))
                }
            }
        }while(rows.length()==250)
    }
}

internal fun directScope(api: Connect, member: Member, request: JSONObject): String {
    val name = libraryScope(api.origin, member) + "/" + request.getString("identity") + "/" + request.getInt("revision")
    return "direct-" + UUID.nameUUIDFromBytes(name.toByteArray())
}

internal class DirectCatalog(private val context:Context,private val key:()->SecretKey,private val transport:DebridTransport){
    private val databases = mutableMapOf<Pair<String, Int>, LocalLibrary>()
    private val locks = Array(32) { Mutex() }
    private fun lock(id: Int) = locks[id and 31]
    private val times=context.getSharedPreferences("direct-refresh",0)
    private var closed = false

    @Synchronized fun close() {
        closed = true
        databases.values.forEach { it.close() }
        databases.clear()
    }

    // One active revision per server, profile and connection. Preserve the old
    // file for recording references, but release its SQLite connection pool.
    @Synchronized internal fun library(owner: String, id: Int, scope: String): LocalLibrary {
        check(!closed)
        val slot = owner to id
        val previous = databases[slot]
        if (previous?.localScope == scope) return previous
        previous?.close()
        return LocalLibrary(context, scope, key).also { databases[slot] = it }
    }

    suspend fun open(api:Connect,member:Member,row:JSONObject,force:Boolean=false,show:Film?=null)=lock(row.getInt("id")).withLock {
        val id=row.getInt("id")
        val request=api.directService(id)
        val revision=request.getInt("revision")
        if(revision!=row.getInt("revision"))throw ServerError(409)
        val kind=row.getString("kind")
        require(kind in directCatalogKinds)
        val name=row.getString("label")
        val parts=request.getInt("parts")
        val scope=directScope(api,member,request)
        val db=library(libraryScope(api.origin,member),id,scope)
        val url=request.getString("url")
        val xc=if(kind=="xtream")Xtream(url,request.getString("username"),request.getString("password")) else null
        val provider=when(kind){
            "alldebrid"->DebridService.ALL
            "premiumize"->DebridService.PREMIUMIZE
            "torbox"->DebridService.TORBOX
            else->null
        }
        val cloud=provider?.let { DebridApi(it,CloudToken(request.getString("key")),transport) }
        val library=DirectLibrary(api,db,id to revision,member,cloud,request.optJSONObject("layout")?:JSONObject(),xc)
        val job=currentCoroutineContext()
        val check={job.ensureActive()}
        val now=System.currentTimeMillis()
        fun due(key:String):Boolean{
            val hours=row.optInt(key,24)
            val last=times.getLong(scope+key,0)
            if(force || last==0L)return force || hours>0
            val rule=row.clockSchedule(if(key=="hours")"schedule" else "guideSchedule")
            return hours>0 && now >= (rule?.next(last) ?: (last+hours*3600000L))
        }
        val old=db.playlists().singleOrNull()
        if(old==null || due("hours")){
            val target=PlaylistTarget(name,old,parts=parts)
            fun load(input:InputStream)=db.publish(target,input,{},check)
            when {
                xc!=null->{xc.test();xc.playlist(Choice(Catalog.LIVE,name,"all",parts),check,::load)}
                kind=="m3u"->downloadPlaylist(url,::load)
                else -> load(cloudList(cloud,request).byteInputStream())
            }
            times.edit { putLong(scope+"hours",System.currentTimeMillis()) }
        }
        val list=db.playlists().single()
        if(kind=="xtream" || kind=="m3u")library.layout.apply(list)
        val guide=request.opt("guide") as? String ?: xc?.guideUrl
        if(show==null && guide!=null && parts and 1!=0 && (old==null || due("guideHours"))){
            try{
                downloadPlaylist(guide){db.importGuide(list,it,{},check)}
                times.edit { putLong(scope+"guideHours",System.currentTimeMillis()) }
            }catch(e:Exception){check()}
        }
        if(xc!=null && show?.series==true){
            library.matchedShows=db.matchingShows(list.id,show,check).map {
                it.copy(expanded=times.getBoolean(scope+"/"+list.handle+"/"+it.ref,false))
            }
        }
        library.restore()
        library
    }

    suspend fun expand(shelf: DirectLibrary, show: ProviderShow): Boolean = lock(shelf.service.first).withLock {
        val (id,revision)=shelf.service
        if (shelf.remote.directService(id).getInt("revision")!=revision) throw ServerError(409)
        val db=shelf.local
        val list=db.playlists().single()
        val marker=db.localScope+"/"+list.handle+"/"+show.ref
        if(!times.getBoolean(marker,false)){
            val job=currentCoroutineContext()
            val check={job.ensureActive()}
            check()
            val published=requireNotNull(shelf.xtream).episodes(show,check) {
                db.publish(PlaylistTarget(list.name,list,append=true),it,{},check)
            }
            if (published) times.edit { putBoolean(marker,true) }
            published
        } else false
    }
    private suspend fun cloudList(cloud:DebridApi?,request:JSONObject):String{
        val list=StringBuilder("#EXTM3U\n")
        fun add(name:String,url:String){
            if(list.length>16*1024*1024)throw PlaylistTooLarge()
            list.append("#EXTINF:1,").append(label(name)).append('\n').append(playlistUrl(url)).append('\n')
        }
        if(cloud==null){
            val key=request.optString("key")
            val url=request.getString("url")
            val address=if(url.trimEnd('/')==DebridService.REAL.origin)DebridService.REAL.origin+"/rest/1.0/downloads?limit=1000" else url
            val rows=providerRequest(address,{if(key.isNotBlank())setRequestProperty("Authorization","Bearer "+key.credential())}) {
                val data=it.readNBytesCompat(8388609)
                require(data.size<=8388608)
                JSONArray(String(data))
            }
            for(i in 0 until rows.length())with(rows.getJSONObject(i)){add(getString("filename"),getString("download"))}
        }else{
            val queue=mutableListOf<String?>(null)
            val seen=mutableSetOf<String>()
            var pages=0
            while(queue.isNotEmpty()){
                val folder=queue.removeAt(0)
                var start=0
                do{
                    currentCoroutineContext().ensureActive()
                    if(++pages>2048)throw PlaylistTooLarge()
                    val page=cloud.page(folder,start)
                    for(file in page.items){
                        if(file.folder){ if(seen.add(file.id))queue.add(file.id);continue }
                        val meta=JSONObject().put("name",file.name).put("parent",file.parent).put("id",file.id).toString()
                        add(file.name,"https://direct.invalid/movie/"+Base64.encodeToString(meta.toByteArray(),Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)+".mp4")
                    }
                    start+=CLOUD_PAGE
                }while(page.more)
            }
        }
        return list.toString()
    }
}

// Direct media servers use Nuvora positions even when several profiles share a login.
internal class ServerPositions(private val api:Connect,private val service:Pair<Int,Int>){
    private val saved=mutableMapOf<String,Position>()
    private fun ref(id:String)=positionDigest("server",id).hexDigest()
    init {
        var after:String?=null
        do{
            val rows=api.directActivity(service,JSONObject().put("after",after),false).getJSONArray("items")
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                after=row.getString("ref")
                saved[after]=Position(row.getDouble("seconds"),row.getInt("revision"),row.getBoolean("completed"))
            }
        }while(rows.length()==250)
    }
    @Synchronized fun get(id:String)=saved[ref(id)]?:Position(0.0,0)
    @Synchronized fun report(id:String,ms:Long,completed:Boolean){
        val key=ref(id)
        val old=get(id)
        val seconds=if(completed)0.0 else ms/1000.0
        if(old.seconds==seconds && old.watched==completed)return
        val result=api.directActivity(service,JSONObject().put("ref",key).put("position",old.revision)
            .put("seconds",seconds).put("completed",completed),true)
        saved[key]=Position(seconds,result.getInt("revision"),completed)
    }
}
internal fun Connect.directAccount(row:JSONObject):ServerAccount {
    val id=row.getInt("id")
    val data=directService(id)
    val system=MediaSystem.valueOf(row.getString("kind").uppercase())
    val service=id to data.getInt("revision")
    return ServerAccount(system,data.getString("url"),row.getString("label"),
        if(system==MediaSystem.PLEX)"plex" else data.getString("username"),data.getString("key"),
        service=service,positions=ServerPositions(this,service),providerProgress=data.optBoolean("providerProgress"))
}
