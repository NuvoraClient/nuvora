package dev.nuvora.player

import android.app.Application
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.TrackSelectionParameters
import java.io.InputStream
import javax.crypto.SecretKey
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal suspend fun <T> retryIndexing(notice: suspend () -> Unit, read: suspend () -> T): T {
    var announced = false
    while (true) {
        currentCoroutineContext().ensureActive()
        try { return read() }
        catch (_: SearchIndexing) {
            if (!announced) notice()
            announced = true
            delay(2000)
        }
    }
}

sealed interface Screen {
    data class Profiles(val viewers:List<Viewer>,val offline:Boolean,val error:String?=null,
        val requestedViewer:String?=null, val previewToken:String?=null):Screen
    data class Welcome(val message: Int? = null, val incompatibleOrigin:String?=null) : Screen
    data object Working : Screen
    data class Importing(val committed: Int = 0, val named: Boolean = false, val guide: Boolean = false) : Screen
    data class Imported(val result: ImportSummary) : Screen
    data class Problem(val message: Int) : Screen
    class Unified internal constructor(internal var browser: UnifiedBrowser, val loading: Boolean = false, internal val opening: Boolean = false) : Screen {
        internal val scanned = MutableStateFlow<Int?>(null)
    }
    class Folders internal constructor(internal var browser: FolderBrowser, val loading: Boolean = false,
                                       count: Int? = null) : Screen {
        internal val scanned = MutableStateFlow(count)
    }
    class Debrid internal constructor(internal var browser: DebridBrowser, val loading: Boolean = false) : Screen
    class Addons internal constructor(internal var browser: AddonBrowser, val loading: Boolean = false) : Screen
    class Servers internal constructor(internal var browser: ServerBrowser, val loading: Boolean = false) : Screen
    data class Home(val member: Member, val shelves: Shelves, val origin: String?,val layout:Int=0,val settingsPage:String?=null,val focusTile:String?=null) : Screen
    data class Library(
        val member: Member, var page: Page, var filter: Filter, var pageNumber: Int, val origin: String?,
        val playlistName: String? = null, val pageStarts: MutableMap<Int, Int> = mutableMapOf(0 to filter.after)
    ) : Screen
    data class Timeline(val member: Member, val page: Page, val position: GuidePosition, val notice: Int? = null) : Screen {
        internal val countRefresh = MutableStateFlow(0)
    }
    data class ChannelGroups(
        val guide: Timeline, val item: Title?, val picker: GuideLookup?,
        val rows: List<ChannelGroup> = emptyList(), val focusId: Int? = null,
        val notice: Int? = null, val loading: Boolean = false, val saving: Boolean = false
    ) : Screen
    data class LogoEditor(
        val guide: Timeline, val item: Title, val original: ChannelLogo,
        val preview: android.graphics.Bitmap? = original.image,
        val notice: Int? = null, val loading: Boolean = false, val saving: Boolean = false
    ) : Screen {
        val changed get() = preview !== original.image
    }
    data class ChannelMove(
        val guide: Timeline, val item: Title, var page: Page = guide.page,
        val after: Int = guide.position.after, val focus: Int = guide.position.row,
        val target: Title? = null, val loading: Boolean = false, val saving: Boolean = false
    ) : Screen
    data class Hidden(
        val guide: Timeline, val fromPicker: Boolean, var page: GuidePage<HiddenEntry> = GuidePage(),
        val cursors: List<Int> = emptyList(), val focus: Int = 0, val notice: Int? = null,
        val loading: Boolean = false, val restoring: Boolean = false
    ) : Screen
    data class ChannelEditor(
        val guide: Timeline, val item: Title, val label: ChannelLabel,
        val draft: ChannelDraft = ChannelDraft(label), val notice: Int? = null, val saving: Boolean = false
    ) : Screen
    data class GuideEditor(
        val guide: Timeline, val item: Title, var settings: GuideSettings,
        val query: String = "", val cursors: List<String> = emptyList(),
        val draft: GuideDraft = GuideDraft(settings.channel.orEmpty(), settings.minutes.toString()),
        val browsing: Boolean = false
    ) : Screen
    data class GuideLookup(
        val guide: Timeline,
        var query: String? = null,
        var groups: GuidePage<String> = GuidePage(),
        var hits: GuidePage<ProgrammeHit> = GuidePage(),
        var channels: GuidePage<ChannelHit> = GuidePage(),
        val groupCursors: List<String> = emptyList(),
        val hitCursors: List<ProgrammeCursor> = emptyList(),
        var groupFilter: String = "",
        val loading: Boolean = false
    ) : Screen
    data class Playlists(
        val member: Member, val origin: String?, val rows: List<Playlist>,
        val focusId: Int? = null, val result: ImportSummary? = null, val notice: Int? = null, val guide: Boolean = false
    ) : Screen {
        val visibleRows = rows.filter { it.isPlaylist }

        // The server compares the full order for concurrent changes. Keep
        // non-playlist libraries in their slots when saving a visible reorder.
        internal fun orderedIds(order: List<Playlist>): List<Int> {
            val ids = order.map { it.id }.iterator()
            return rows.map { if (it.isPlaylist) ids.next() else it.id }
        }
    }
    data class PlaylistOrder(val lists: Playlists, val draft: OrderDraft) : Screen
    data class Provider(
        val lists: Playlists, val parent: Choice?, var options: Choices,
        var page: Int = 0, val previous: Provider? = null, val focus: Int = 0, val notice: Int? = null,
        val portal: Boolean = false
    ) : Screen
    class Connecting(val back: Screen) : Screen
    data class Devices(
        val member: Member, val rows: List<Device>, val notice: Int? = null, val focusId: Int? = null,
        val reviewing: Boolean = false
    ) : Screen {
        val review = rows.singleOrNull { it.current }?.signOutReview?.takeIf { rows.size > 1 }
    }
    data object CheckingCode : Screen
    class ConfirmPair(val origin: String, val username: String, val code: String, val staySignedIn: Boolean = false) : Screen
    class Issuing(val previous: Devices) : Screen
    class Pairing(val previous: Devices, val origin: String, val code: String, val deadline: Long) : Screen
    data object OpeningPlayback : Screen
    data class Tuning(val title: Title, val error: Int? = null) : Screen
    class Playing(val stream: Stream, val title: Title?, val restart: Boolean = false,
                  val replay: Replay? = null, var replayPosition: Long = 0,
                  var tracks: TrackSelectionParameters? = null) : Screen {
        internal var timeshift = false
        internal var recording: Recording? = null
        internal var subtitle: ExternalSubtitle? = null
        internal var bitmapDisabled = false
        internal var addonSubtitle: LoadedCaption? = null
        internal var speed = 1f
        internal var finished = false
        internal var backupAttempt = false
        internal var quietTune = false
        internal var catalogPlay:CatalogPlay?=null
        internal var party: PartyTicket? = null
    }
}

// Calls are serialized on the same IO lane as navigation and session changes.
// Stop on an ambiguous write rather than retrying a stale revision.
class ProgressWriter(initial: Position, private val send: (Position) -> Position) {
    private var saved = initial
    private var stopped = false

    fun record(seconds: Double, watched: Boolean = false): Boolean {
        if (stopped || !seconds.isFinite() || seconds < 0) return false
        val change = saved.copy(seconds = seconds, watched = watched)
        if (change == saved) return false
        try {
            saved = send(change)
            return true
        } catch (e: Exception) {
            stopped = true
            throw e
        }
    }
}

class LibraryModel @JvmOverloads internal constructor(
    application: Application,
    private val store: SessionStore = SessionStore(application),
    private val localKey: () -> SecretKey = ::libraryKey,
    private val playlistKey: () -> SecretKey = ::playlistKey,
    addonKey: () -> SecretKey = { keystoreKey("nuvora.addons.v1") },
    cloudKey: () -> SecretKey = { keystoreKey("nuvora.debrid.v1") },
    folderKey: () -> SecretKey = { keystoreKey("nuvora.folders.v1") },
    metadataKey: () -> SecretKey = { keystoreKey("nuvora.unified.v1") },
    cloudEndpoint: (DebridService) -> String = { it.origin }
) : AndroidViewModel(application) {
    private val offlineProfiles=LocalProfiles(application)
    private val localScope get()=(source as? LocalLibrary)?.localScope ?: "local"
    internal val recordings = Recordings(application)
    private val refresh = RefreshStore(application, playlistKey)
    internal val trackPreferences = TrackPreferences(application)
    internal fun saveVideoSettings(playing: Screen.Playing, video: VideoSettings) {
        if (state.value !== playing) return
        val connected = client
        val scope = if (connected == null) localScope else connected.accountScope ?: return
        saveTracks(scope, trackPreferences.read(scope).copy(video = video))
    }

    internal fun trackDefaults(): TrackDefaults {
        val connected = client ?: return trackPreferences.read(localScope)
        return connected.accountScope?.let(trackPreferences::read) ?: TrackDefaults()
    }

    internal val custom=Customization(application)
    internal val uiScope get()=client?.accountScope ?: if(standalone)localScope else "guest"
    internal val style get()=custom.effective(uiScope)
    internal fun setProfileOption(key:String,value:Any?):Boolean {
        val scope=uiScope
        if(scope=="guest" || client?.profile?.optBoolean("canEdit",true)==false || custom.locks(scope).has(key))return false
        custom.save(scope,org.json.JSONObject().put(key,value),listOf(key)) { name,v->queuePreference(name,v) }
        return true
    }
    internal fun customize(values:org.json.JSONObject,keys:Collection<String>) {
        val scope=uiScope
        if(scope=="guest" || client?.profile?.optBoolean("canEdit",true)==false)return
        custom.save(scope,values,keys) { key,value ->
            if((client?.profile?.optInt("syncVersion") ?: 0) >= (if(key=="clockFormat")7 else 2))queuePreference(key,value)
        }
        redrawHome()
    }
    internal val settingsPosition = SettingsPosition()

    internal fun settings(page:String?,focus:String?=null) {
        val home=state.value as? Screen.Home ?: return
        if (page == null || home.settingsPage == null) settingsPosition.clear()
        state.value=home.copy(settingsPage=page,focusTile=focus)
    }
    fun settingsBack():Boolean {
        val home=state.value as? Screen.Home ?: return false
        val page=home.settingsPage ?: return false
        settings(if(page.isEmpty())null else "",page)
        return true
    }
    internal fun redrawHome() {
        val screen=state.value as? Screen.Home ?: return
        state.value=screen.copy(layout=screen.layout+1)
    }
    internal var startedScope:String?=null
    private val layouts=LayoutSettings(application)
    private val syncWake=kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val invalidated = java.util.concurrent.atomic.AtomicBoolean()
    private val events=SyncEvents { invalidated.set(true); syncNow() }
    private var syncing:Job?=null
    private var disconnected=false
    internal val syncStatus=MutableStateFlow("Connecting…")
    internal fun syncNow() { syncWake.trySend(Unit) }
    internal fun order(name:String)=layouts.order(client?.accountScope ?: localScope,name)

    internal fun saveLayout(name:String,order:List<String>) {
        val scope=client?.accountScope ?: if(standalone)localScope else return
        layouts.save(scope,name,order)
        queuePreference(name,org.json.JSONArray(order))
        val screen=state.value as? Screen.Home ?: return
        state.value=screen.copy(layout=screen.layout+1)
    }

    internal fun sourcePreferences(scope:String)=SourcePreferences(getApplication(),scope,
        client?.profile?.optBoolean("canEdit",true)!=false) { name,value ->
        val required = if (name in priorityKeys) 6 else if (name in sourceRuleKeys) 5 else 3
        if (scope == recordingScope() && (client?.profile?.optInt("syncVersion") ?: 0) >= required) queuePreference(name,value)
    }

    private fun queuePreference(name:String,value:Any?) {
        val api=client?.takeIf { it.supportsSync } ?: return
        val scope=api.recordingScope ?: return
        viewModelScope.launch {
            withContext(io) { catalog.library(scope).journal.edit(name,value) }
            syncNow()
        }
    }

    internal fun saveTracks(scope:String,value:TrackDefaults) {
        if(client?.profile?.optBoolean("canEdit",true)==false)return
        val previous=trackPreferences.read(scope).portable()
        trackPreferences.save(scope,value)
        val modern=(client?.profile?.optInt("syncVersion") ?: 0)>=3
        for((name,v) in trackPreferences.read(scope).portable())
            if(previous[name].toString()!=v.toString() && (modern || name !in segmentSettings) &&
                (name!="subtitleTypeOrder" || (client?.profile?.optInt("syncVersion") ?: 0)>=6))queuePreference(name,v)
    }

    private fun transfer(api:LibrarySource,member:Member,index:UnifiedStore.Index)=ProviderTransfer(
        getApplication(),addonStore,cloudStore,serverAccounts,folderStore,refresh,links(api,member),index)

    internal var providerSummary="No shared providers"
        private set
    private val worker=kotlinx.coroutines.sync.Mutex()
    internal fun linkManagedPlex(ticket: String?, result: (org.json.JSONObject?) -> Unit) {
        val api = client ?: return
        val current = uiScope
        viewModelScope.launch {
            val value = try { withContext(io) { api.linkPlex(ticket) } }
                catch (e: Exception) { if(e is CancellationException) throw e else null }
            if (api === client && current == uiScope) result(value)
        }
    }

    internal fun titleProviders(result:(List<Pair<String,String>>)->Unit) {
        val owner=state.value
        val directory=addonDirectory()
        val api=client
        viewModelScope.launch {
            val choices=mutableListOf("auto" to "Automatic · Combine enabled providers","cinemeta" to "Cinemeta")
            val services=withContext(io) { runCatching { api?.services().orEmpty() }.getOrDefault(emptyList()) }
            for(row in services) {
                val kind=row.optString("kind")
                if(row.optBoolean("enabled") && managedProviders.any { it.metadata && it.kind==kind })
                    choices.add("managed:"+row.getInt("id") to row.getString("label"))
            }
            val sources=runCatching { directory.all() }.getOrDefault(emptyList())
            for(addon in sources) {
                if("meta" in addon.hidden || !addon.resources.any { it.name=="meta" && it.types.any { type -> type=="movie" || type=="series" } })continue
                val label=services.find { it.optInt("id")==addon.service?.first }?.optString("label") ?: addon.name
                choices.add("addon:"+addon.identity to "$label · Addon")
            }
            if(state.value===owner && client===api)result(choices)
        }
    }

    internal fun addonOptions(row:org.json.JSONObject,show:(Addon?)->Unit) {
        val api=client ?: return
        val owner=state.value
        viewModelScope.launch {
            val addon=runCatching { withContext(Dispatchers.IO){api.assignedAddon(row)} }.getOrNull()
            if(client===api && state.value===owner)show(addon)
        }
    }
    internal fun hideAddon(addon:Addon,hidden:Set<String>,done:(Boolean)->Unit) {
        val api=client ?: return
        viewModelScope.launch {
            val ok=runCatching { withContext(io){api.hideAddon(requireNotNull(addon.service),hidden)} }.isSuccess
            if(client===api)done(ok)
        }
    }

    internal fun services(id:Int?,operation:String?,data:org.json.JSONObject?,result:(List<org.json.JSONObject>?)->Unit){
        val api=client ?: return
        val current=uiScope
        viewModelScope.launch {
            val rows=try{withContext(io) {
                if(operation!=null) {
                    api.service(id,operation,data)
                    if(operation!="test") CinemaNetwork.clearDetails()
                }
                api.services()
            }}catch(e:Exception){if(e is CancellationException)throw e;null}
            if(api===client && current==uiScope)result(rows)
        }
    }

    internal fun vault(action:String,password:String,complete:(String)->Unit) {
        val api=client ?: return
        viewModelScope.launch {
            val result=try {
                withContext(Dispatchers.IO) {
                    val member=api.me()
                    require(api.supportsSync && client===api)
                    val index=catalog.library(requireNotNull(api.recordingScope))
                    val journal=index.journal
                    val shared=transfer(api,member,index)
                    val account=requireNotNull(api.accountScope)
                    worker.withLock {
                        journal.exchange(api,index)
                        val before=journal.get("vault") as? String
                        if(action=="Unlock") {
                            requireNotNull(before)
                            val secret=PortableArchive.derive(password,before,PortableArchive.VAULT)
                            val data=secret.decrypt(before)
                            val lists=if(member.canImport)api.playlists() else emptyList()
                            shared.import(data,lists,account) { check(client===api) }
                            shared.applyOrder(journal.get("providers") as? org.json.JSONArray ?: org.json.JSONArray())
                            "Provider access saved on this device"
                        } else {
                            val value=if(action=="Reset")null else {
                                val data=shared.export(if(member.canImport)api.playlists() else emptyList(),account)
                                val secret=PortableArchive.derive(password,purpose=PortableArchive.VAULT)
                                secret.encrypt(data).also { require(it.length<=262144) }
                            }
                            require(client===api)
                            journal.edit("vault",value)
                            journal.exchange(api,index)
                            require(journal.get("vault")==value)
                            if(value==null)"Provider vault reset" else "Encrypted provider vault saved"
                        }
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){ "Could not complete transfer. Check the passphrase, provider access and connection." }
            if(api===client){syncNow();complete(result)}
        }
    }

    private fun providerChanges(api:Connect,member:Member,index:UnifiedStore.Index,after:Boolean) {
        if(client!==api || (api.profile?.optInt("familyVersion")?:0)>=2)return
        val shared=transfer(api,member,index)
        val journal=index.journal
        val prefs=getApplication<Application>().getSharedPreferences("provider-sync",0)
        val last=prefs.getString(index.scope,null)
        val published=journal.get("providers") as? org.json.JSONArray
        if(after && published!=null) {
            shared.applyOrder(published)
            providerSummary=published.objectsList().joinToString("\n") { row ->
                row.getString("label")+if(row.optBoolean("enabled"))"" else " · Disabled"
            }.ifBlank { "No shared providers" }
        }
        val rows=shared.descriptions()
        val signature=syncHash(rows.toString())
        if(!after && signature!=last && (last!=null || rows.length()>0))
            journal.edit("providers",rows,last==null)
        prefs.edit { putString(index.scope,signature) }
    }

    // Catalog pages share the Home screen. Replacing it tears down the title,
    // its source lookups and the focused episode, even for an unrelated shelf edit.
    private class PendingHome(val owner: Screen.Home, val shelves: Shelves, val redraw: Boolean)
    private var pendingHome: PendingHome? = null
    private var pickerToken: Any? = null

    private val browsingCatalog get() = cinemaRoute.film != null || cinemaRoute.page != "Home" || pickerToken != null

    // Managed show lookups prepend unplayed episodes to the server's ten newest
    // titles. Keep the current Home (and its focus) until the next real update.
    private fun Shelves.onlyAddedEpisodes(previous: Shelves): Boolean {
        if (recent == previous.recent || copy(recent = previous.recent) != previous) return false
        val newest = previous.recent.firstOrNull()?.id ?: 0
        val added = recent.takeWhile {
            it.id > newest && it.kind == "episode" && it.seconds == 0.0 && !it.watched && !it.favorite
        }
        return added.isNotEmpty() && recent == (added + previous.recent).take(10)
    }

    internal fun syncHome(visible: Screen.Home, member: Member, shelves: Shelves, redraw: Boolean) {
        if (state.value !== visible) return
        val refresh = redraw || pendingHome?.takeIf { it.owner === visible }?.redraw == true
        pendingHome = null
        if (!refresh && member == visible.member && shelves.onlyAddedEpisodes(visible.shelves)) return
        // Changes to the member (including permissions) must take effect immediately.
        if (member == visible.member && visible.settingsPage == null && browsingCatalog) {
            if (refresh || shelves != visible.shelves) pendingHome = PendingHome(visible, shelves, refresh)
            return
        }
        state.value = visible.copy(member = member, shelves = shelves, layout = visible.layout + if (refresh) 1 else 0)
    }

    internal fun resumeHomeUpdates(home: Screen.Home): Boolean {
        val pending = pendingHome ?: return false
        if (pending.owner !== home || state.value !== home || browsingCatalog) return false
        syncHome(home, home.member, pending.shelves, pending.redraw)
        return state.value !== home
    }

    // Refresh can open a replacement picker before Android delivers the old dismissal.
    internal fun sourcePickerOpened(home: Screen.Home): () -> Unit {
        val token = Any()
        pickerToken = token
        return {
            if (pickerToken === token) {
                pickerToken = null
                resumeHomeUpdates(home)
            }
        }
    }

    internal fun synchronize(active:Boolean) {
        syncing?.cancel()
        events.connect(null)
        if(!active)return
        syncing=viewModelScope.launch {
            var retry=1000L
            val homeReads = HomeReads()
            while(true) {
                val api=client
                var wait=1000L
                if(api!=null && api.supportsSync && api.recordingScope!=null) {
                    try {
                        val remote=withContext(Dispatchers.IO) { api.me() }
                        if(api.profile?.has("profileId")==true && remote.profileId==0) {
                            if(state.value !is Screen.Profiles) switchProfiles()
                            continue
                        }
                        if(client!==api)continue
                        events.connect(api.session)
                        val scope=requireNotNull(api.accountScope)
                        val index=withContext(io) { catalog.library(requireNotNull(api.recordingScope)) }
                        val journal=index.journal
                        val syncVersion = api.profile?.optInt("syncVersion") ?: 0
                        val modern = syncVersion >= 3
                        val sources=sourcePreferences(index.scope)
                        val changes=withContext(Dispatchers.IO) {
                            val snapshot=journal.state()
                            if (syncVersion >= 5 && snapshot.optInt("settingsVersion") < 5 && remote.canEdit)
                                sources.seedRules(journal, sourceRuleKeys - priorityKeys.toSet())
                            if(syncVersion >= 7 && snapshot.optInt("settingsVersion") < 7 && remote.canEdit)
                                custom.account(scope).opt("clockFormat")?.let { journal.edit("clockFormat",it,true) }
                            if(syncVersion >= 6 && snapshot.optInt("settingsVersion") < 6 && remote.canEdit) {
                                sources.seedRules(journal, priorityKeys)
                                val order=trackPreferences.raw(scope).subtitleOrder
                                if (order != subtitleTypes) journal.edit("subtitleTypeOrder",org.json.JSONArray(order),true)
                            }
                            if(modern && snapshot.optInt("settingsVersion")<3 && remote.canEdit) {
                                sources.seed(journal)
                                val saved=trackPreferences.raw(scope).portable()
                                for(key in segmentSettings)if(saved[key]!=SkipMode.BUTTON.name)journal.edit(key,saved[key],true)
                            }
                            if(!snapshot.has("epoch")) {
                                index.discover.seed()
                                for(card in index.continuing().asReversed()) {
                                    val data=card.syncValue(false)
                                    journal.edit("watch:"+syncHash(card.play.film.id),data,true)
                                    card.play.episode?.let { journal.edit("episode:"+syncHash(it.id),data,true) }
                                }
                                val metadata=index.settings()
                                for(field in listOf("language","small"))if(metadata.has(field))journal.edit(field,metadata.get(field),true)
                                for((field,value) in trackPreferences.raw(scope).portable())
                                    if(field!="subtitleTypeOrder" && field !in segmentSettings && value!=TrackDefaults().portable()[field])journal.edit(field,value,true)
                                for(name in listOf("rows","tabs"))if(layouts.customized(scope,name))
                                    journal.edit(name,org.json.JSONArray(layouts.order(scope,name)),true)
                            }
                            if((api.profile?.optInt("syncVersion") ?: 0)>=2 && !journal.state().has("defaults")) {
                                val saved=custom.account(scope)
                                for(name in saved.keys())if(name!="clockFormat")journal.edit(name,saved.get(name),true)
                            }
                            worker.withLock {
                                runCatching { providerChanges(api,remote,index,false) }
                                journal.exchange(api,index).also {
                                    if("providers" in it || providerSummary=="No shared providers")
                                        runCatching { providerChanges(api,remote,index,true) }
                                }
                            }
                        }
                        if(client!==api)continue
                        val pending=withContext(io) {
                            val locks=journal.state().getJSONObject("locks")
                            custom.sync(scope,journal,changes)
                            val options=custom.effective(scope)
                            val desiredBuffer=options.optInt("recordingBuffer",256)
                            val desiredQuota=options.optInt("recordingQuota",2048)
                            val quality=options.optString("recordingQuality","Best")
                            if(recordings.buffer(index.scope)!=desiredBuffer||recordings.quota(index.scope)!=desiredQuota||
                                recordings.quality(index.scope)!=quality)
                                recordings.applyLimits(index.scope,desiredBuffer,desiredQuota,quality)
                            val inherited=journal.state().optJSONObject("defaults")
                            fun effective(key:String):Any? = if(locks.has(key)) {
                                if(locks.isNull(key))inherited?.opt(key) else locks.get(key)
                            } else journal.get(key) ?: inherited?.opt(key)
                            if (modern) sources.sync(locks, inherited, ::effective, rules = syncVersion >= 5, priorities = syncVersion >= 6)
                            for (name in listOf("small","language")) {
                                if (name in changes || changes.any { it in setOf("locks","defaults","reset","rejected") }) {
                                    index.applySynced(name,effective(name))
                                }
                            }
                            val playbackLocks=locks.copyKeys(TrackDefaults().portable().keys.toList())
                            for(key in playbackLocks.keys())if(playbackLocks.isNull(key))playbackLocks.put(key,
                                journal.state().optJSONObject("defaults")?.opt(key) ?: TrackDefaults().portable()[key])
                            trackPreferences.policy(scope,playbackLocks)
                            val base=TrackDefaults().portable()
                            trackPreferences.saveRaw(scope,trackPreferences.raw(scope).overlay { key ->
                                if(!modern && key in segmentSettings || syncVersion < 6 && key=="subtitleTypeOrder")null
                                else journal.get(key) ?: inherited?.opt(key) ?: base[key]
                            })
                            for(name in listOf("rows","tabs")) {
                                layouts.apply(scope,name,effective(name) as? org.json.JSONArray)
                            }
                            journal.count()
                        }
                        if(remote.canImport && changes.any { it.startsWith("refresh:") })withContext(Dispatchers.IO) {
                            val rows=links(api,remote).list(api.playlists(),emptySet())
                            for(row in refresh.decorate(scope,rows).filter { it.enabled }) {
                                val hours=journal.get("refresh:"+row.id) as? org.json.JSONObject ?: continue
                                // An unrelated edit must not move an overdue job to the next week.
                                fun applyTimer(xml:Boolean,status:RefreshStatus) {
                                    val period=hours.getInt(if(xml)"guide" else "playlist")
                                    val clock=hours.clockSchedule(if(xml)"guideSchedule" else "schedule")
                                    if(period!=status.hours || clock!=status.schedule)
                                        refresh.configure(scope,row,xml,period,clock=clock)
                                }
                                if(row.linked)applyTimer(false,row.refresh)
                                row.guideRefresh?.let {applyTimer(true,it)}
                            }
                        }
                        if (changes.any { it.startsWith("watch:") || it.startsWith("episode:") ||
                            it.startsWith("dismissed:") || it.startsWith("pick:watchlist:") || it == "reset" })
                            tvChannels.changed()
                        val home = state.value as? Screen.Home
                        val shelves=if(home != null && homeReads.due(SystemClock.elapsedRealtime(),
                                invalidated.getAndSet(false) || disconnected || home.member != remote || changes.isNotEmpty())) {
                            withContext(Dispatchers.IO) { api.home() }.also {
                                homeReads.completed(SystemClock.elapsedRealtime())
                            }
                        } else null
                        if(client!==api)continue
                        val visible=state.value
                        if(visible is Screen.Home && visible === home && shelves!=null) {
                            withContext(io) { store.remember(api) }
                            if(state.value===visible && (visible.settingsPage == null || visible.member != remote)) {
                                val redraw=disconnected || changes.any { it in styleKeys || it=="metadataProvider" || it=="locks" || it=="defaults" || it=="reset" ||  it=="tabs" || it=="rows" || it.startsWith("watch:") || it.startsWith("dismissed:") || it.startsWith("pick:") }
                                syncHome(visible, remote, shelves, redraw)
                            }
                        }
                        disconnected=false
                        retry=1000L
                        syncStatus.value="Connected · $pending pending\nLast sync "+style.clock(getApplication()).format(java.util.Date())+
                            if("rejected" in changes)"\nAn incompatible change was skipped." else ""
                        wait=if(pending>0)100L else if(events.live)30000L else 5000L
                    } catch(e:Exception) {
                        if(e is CancellationException)throw e
                        if(client!==api)continue
                        if(e is ServerError && e.status==401 || e is UnsupportedClient || e is SessionStorageError) {
                            handle(e)
                            continue
                        }
                        disconnected=true
                        val count=runCatching { withContext(io) { catalog.library(requireNotNull(api.recordingScope)).journal.count() } }.getOrNull()
                        syncStatus.value=(if(e is ServerError)"Sync failed" else "Offline")+" · ${count ?: 0} pending\nRetrying automatically"
                        wait=retry
                        retry=(retry*2).coerceAtMost(60000)
                    }
                } else if(api!=null && api.profile!=null)syncStatus.value="Update Nuvora Server to enable synchronization"
                kotlinx.coroutines.withTimeoutOrNull(wait) { syncWake.receive() }
            }
        }
    }

    private val io = Dispatchers.IO.limitedParallelism(1)
    private val state = MutableStateFlow<Screen>(Screen.Working)
    val screen = state.asStateFlow()
    @Volatile private var source: LibrarySource? = null
    private val baseSource get()=(source as? AddonLive)?.parent ?: (source as? DirectLibrary)?.remote ?: source
    private val client get() = baseSource as? Connect
    internal val partyApi get() = client?.takeIf {
        !disconnected && it.session.selected > 0 && (it.profile?.optInt("watchPartyVersion") ?: 0) >= 1
    }
    internal var partyOpening: PartyTicket? = null
    internal var partyPicker: PartyTicket? = null
    internal fun partySources(ticket: PartyTicket, manual: Boolean = true) {
        if (ticket.closed || ticket.api !== client || ticket.scope != recordingScope()) {
            ticket.close()
            return
        }
        partyOpening = null
        partyPicker = ticket
        ticket.waitForPicker(viewModelScope)
        recovery = Recovery(ticket.play, manual, ticket.scope)
        home()
    }

    private fun clearParties() {
        partyPicker?.close()
        partyPicker = null
        partyOpening?.close()
        partyOpening = null
        (state.value as? Screen.Playing)?.party?.close()
    }

    internal val updateClient get() = client
    internal fun retryConnection(origin:String) {
        if (source!=null) return
        runAction {
            val stored=withContext(io){store.client()}?.takeIf { it.origin==origin }
            if(stored==null) Screen.Welcome() else {
                source=stored
                withContext(io){ stored.me() }
                withContext(io) { stored.lockViewer(); Screen.Profiles(stored.viewers(),false) }
            }
        }
    }
    private val liveIndexes by lazy { AddonLiveIndexes(getApplication(),localKey) }
    internal val currentLiveAddon get()=source as? AddonLive
    internal fun browseAddonLive(addon:Addon,page:LivePage?=null) {
        val visible=state.value as? Screen.Timeline ?: return
        val parent=baseSource ?: return
        val scope=recordingScope() ?: return
        runAction {
            try {
                val shelf=withContext(io) {
                    val db=liveIndexes.index(scope,addon)
                    if(page==null)AddonLive.open(parent,db,parent.me(),scope,addon)
                    else {
                        val pages=requireNotNull(currentLiveAddon).pages.map { if(it.catalog===page.catalog)page else it }
                        AddonLive.open(parent,db,parent.me(),scope,addon,pages)
                    }
                }
                val result=readGuidePage(shelf,GuidePosition(group=page?.catalog?.name),shelf.me())
                currentCoroutineContext().ensureActive()
                source=shelf
                result
            } catch(e:Exception) {
                if(e is CancellationException || e is ServerError && e.status==401)throw e
                visible.copy(notice=R.string.addon_failed)
            }
        }
    }
    private val directCatalog by lazy { DirectCatalog(getApplication(),localKey,cloudTransport) }
    internal suspend fun directOptions()=withContext(io) {
        client?.services()?.filter { it.optBoolean("enabled") && it.optString("mode")=="direct" &&
            it.optString("kind") in setOf("xtream","m3u") && (it.optInt("parts",15) and 1)!=0 }.orEmpty()
    }
    internal fun connectedGuide() {
        source=baseSource ?: return
        timeline=GuidePosition()
        reload()
    }
    internal val inDirectGuide get()=source is DirectLibrary || source is AddonLive
    internal suspend fun directShelf(api:Connect,member:Member,row:org.json.JSONObject,film:Film)=
        directCatalog.open(api,member,row,show=film)
    internal suspend fun expandDirect(shelf:DirectLibrary,show:ProviderShow): Boolean =directCatalog.expand(shelf,show)
    internal suspend fun directVersions(shelf:DirectLibrary,filter:VersionFilter,offer:suspend(Version)->Unit) {
        var after=0
        do {
            currentCoroutineContext().ensureActive()
            val batch=shelf.local.versions(after,filter)
            for(version in batch){
                after=version.ref.toInt()
                offer(version)
            }
        }while(batch.size==200)
    }
    internal fun watchDirect(shelf:DirectLibrary,version:Version,play:CatalogPlay,scope:String) {
        val home=state.value as? Screen.Home ?: return
        if(client!==shelf.remote || scope!=recordingScope())return
        returnToUnified=UnifiedBrowser(home.member,scope,fromCatalog=true,playing=play)
        source=shelf
        val title=Title(version.ref.toInt(),play.label,version.label,if(version.episode)"episode" else "vod",0.0,false)
        start(title,false,episodePlaylist=if(version.episode)shelf.local.playlists().single().id else null)
    }
    val standalone get() = baseSource is LocalLibrary
    internal val scheduleVersion get() = if (standalone) 4 else client?.scheduleVersion ?: 2
    internal val flexibleRefresh get() = standalone || (client?.profile?.optInt("syncVersion") ?: 0) >= 7
    private var progress: ProgressWriter? = null
    private var leaseJob:Job?=null
    private var activeStream: Stream? = null
        set(value){field=value;monitorLease()}
    private var secondStream: Stream? = null
        set(value){field=value;monitorLease()}

    private fun monitorLease(){
        leaseJob?.cancel()
        if(activeStream?.playbackId==null && secondStream?.playbackId==null)return
        leaseJob=viewModelScope.launch {
            while(true){
                val until=minOf(activeStream?.authorizedUntil?:Long.MAX_VALUE,secondStream?.authorizedUntil?:Long.MAX_VALUE)
                if(until==Long.MAX_VALUE)return@launch
                val remaining=until-SystemClock.elapsedRealtime()
                if(remaining<=0){
                    activeStream?.let(::releasePlayback)
                    secondStream?.let(::releasePlayback)
                    progress=null
                    state.value=Screen.Problem(R.string.playback_expired)
                    return@launch
                }
                delay(remaining)
            }
        }
    }
    private val opening = Mutex()
    private var channels = LiveChannels()
    private var lookupChannel: Job? = null
    private var channelSteps = 0
    private var action: Job? = null
    internal var checking = false
        private set
    private class Pick(val source: LibrarySource, val target: PlaylistTarget?)
    private var picker: Pick? = null
    private class SubtitlePick(val source: LibrarySource, val screen: Screen, val item: Title)
    private var subtitlePicker: SubtitlePick? = null
    private var logoPicker: ChannelLogo? = null
    private var atHome = true
    private var timeline: GuidePosition? = null
    val inGuide get() = timeline != null
    var homeFocus: String? = null
    var homeOffset = 0
    private var provider: CatalogAccount? = null
    private var scopedList: Playlist? = null
    private var filter = Filter()
    private val cursors = mutableListOf<Int>()
    var selection = 0
    var topRow = 0
    var topOffset = 0
    var localPosition = 0L

    internal val tvChannels = TvChannels(application,this)
    internal var previewDetails: TvTarget? = null

    init {
        tvChannels.observe()
        viewModelScope.launch {
            val session = try {
                withContext(io) {
                    // Android may have removed jobs after a force stop.
                    runCatching { refresh.rearm() }
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching { offlineProfiles.list().forEach { OfflineBackups(application,it.id).apply { arm() }.due() } }
                    }
                    runCatching { recordings.rearm() }
                    store.client()
                }
            } catch (_: Exception) {
                state.value = Screen.Welcome(R.string.storage_error)
                return@launch
            }
            if (session == null) state.value = Screen.Welcome()
            else {
                source = session
                runAction {
                    val current=withContext(io) { session.me() }
                    if(session.profile?.has("profileId")==true && (session.profile?.optInt("profileCount")!=1 || current.profileId==0 ||
                        withContext(io) { session.viewers().singleOrNull()?.protected==true })) {
                        withContext(io) { session.lockViewer();Screen.Profiles(session.viewers(),false) }
                    } else load(session, current)
                }
            }
        }
    }

    private fun reset(keepChannels: Boolean = false) {
        clearParties()
        if (!keepChannels) tvChannels.deactivate()
        previewDetails = null
        pendingHome = null
        pickerToken = null
        events.connect(null)
        disconnected=false
        providerSummary="No shared providers"
        syncStatus.value="Connecting…"
        guideParent=null
        pendingEpisode=null
        recovery=null
        cinemaRoute = CinemaRoute()
        CinemaNetwork.clear()
        returnToUnified = null
        returnToFolder = null
        returnToCloud = null
        returnToAddon = null
        returnToServer = null
        cancelChannelLookup()
        channels = LiveChannels()
        permissionRequest = null
        activeStream = null
        secondStream = null
        provider = null
        scopedList = null
        timeline = null
        startedScope=null
        source = null
        atHome = true
        checkedGuides.clear()
        guideMessage.value=null
        homeFocus = null
        homeOffset = 0
        settingsPosition.clear()
        picker = null
        subtitlePicker = null
        logoPicker = null
        progress = null
        filter = Filter()
        cursors.clear()
        resetFocus()
    }

    private fun resetFocus() {
        selection = 0
        topRow = 0
        topOffset = 0
    }

    private suspend fun handle(error: Exception) {
        if (error is CancellationException) throw error
        activeStream?.let(::releasePlayback)
        returnToFolder = null
        returnToCloud = null
        returnToAddon = null
        returnToServer = null
        progress = null
        if (error is UnsupportedClient) {
            if (action !== currentCoroutineContext()[Job]) action?.cancel()
            client?.takeIf { it.origin == error.origin }?.let { api ->
                viewModelScope.launch(io) { runCatching { api.reportUnsupported() } }
            }
            reset()
            state.value = Screen.Welcome(incompatibleOrigin=error.origin)
            return
        }
        if (error is SessionStorageError || (error is ServerError && error.status == 401)) {
            val hadSession = client != null
            // Sync and playback can both discover a revoked session on resume.
            // Retire the other action before it can report a failed sign-in.
            if (hadSession && action !== currentCoroutineContext()[Job]) action?.cancel()
            reset()
            withContext(NonCancellable) {
                withContext(io) {
                    runCatching { recordings.signOut() }
                    refresh.signOut()
                    Reminders.signOut(getApplication())
                    store.clear()
                }
                state.value = Screen.Welcome(when {
                    error is SessionStorageError -> R.string.storage_error
                    hadSession -> R.string.expired
                    else -> R.string.credentials_error
                })
            }
            return
        }
        val message = failureMessage(error, state.value)
        partyOpening?.let {
            Toast.makeText(getApplication(), message, Toast.LENGTH_LONG).show()
            partySources(it)
            return
        }
        leaveVersion()?.let {
            state.value = Screen.Unified(it.copy(notice = message))
            return
        }
        val tuning = state.value as? Screen.Tuning
        state.value = when {
            source == null -> Screen.Welcome(message)
            tuning != null -> tuning.copy(error = message)
            else -> Screen.Problem(message)
        }
    }

    private fun failureMessage(error: Exception, pending: Screen) = when {
            error is ServerError && error.status == 401 -> R.string.credentials_error
            error is AddonFailure -> error.messageId
            error is CaptureFailure -> error.reason.label
            error is PortalUnavailable -> R.string.portal_unavailable
            error is ProviderDenied -> R.string.provider_denied
            error is ProviderExpired -> R.string.provider_expired
            error is InvalidGuide || ((pending as? Screen.Importing)?.guide == true &&
                (error !is ServerError || error.status == 422)) -> R.string.guide_error
            error is InvalidPlaylist -> R.string.invalid_playlist
            error is PlaylistTooLarge -> R.string.too_large
            (pending as? Screen.Importing)?.named == true && error !is ServerError -> R.string.source_failed
            standalone && pending is Screen.Importing -> R.string.local_import_failed
            standalone -> R.string.local_error
            error is ServerError && error.status == 413 -> R.string.too_large
            error is ServerError && error.status == 422 -> R.string.invalid_playlist
            error is UnsupportedStream -> R.string.invalid
            error is ServerError && error.status == 409 && client == null -> R.string.device_limit
            error is ServerError && error.status == 409 -> R.string.conflict
            error is ServerError && error.status == 429 -> R.string.throttled
            error is ServerError && error.status == 403 -> R.string.denied
            pending is Screen.Importing -> R.string.import_failed
            else -> R.string.unavailable
        }

    private var submission: kotlinx.coroutines.CompletableDeferred<String?>? = null

    // A click registers exactly one action. Its result carries only a short error
    // message. Expired sessions and profile changes always supersede the form.
    internal fun submitForm(submit: () -> Unit): kotlinx.coroutines.Deferred<String?> {
        val result = kotlinx.coroutines.CompletableDeferred<String?>()
        submission = result
        try {
            submit()
            if (submission != null) result.complete(getApplication<Application>().getString(R.string.form_failed))
        } finally {
            submission = null
        }
        return result
    }

    private fun runAction(pending: Screen = Screen.Working, block: suspend () -> Screen) {
        val form = submission
        submission = null
        val initial = state.value
        val library = source
        action?.cancel()
        if (form == null) state.value = pending
        action = viewModelScope.launch {
            try {
                val next = block()
                ensureActive()
                if (form != null) {
                    if (state.value !== initial) return@launch
                    val message = (next as? Screen.Profiles)?.error ?:
                        next.formError()?.let { getApplication<Application>().getString(it) }
                    if (message != null && library === source) {
                        form.complete(message)
                        return@launch
                    }
                    if (initial is Screen.Provider && next is Screen.Playlists) provider = null
                }
                if (next is Screen.Playing) {
                    next.catalogPlay = returnToUnified?.playing
                    val party = partyOpening
                    partyOpening = null
                    if (party != null) {
                        val play = next.catalogPlay
                        if (!party.closed && party.api === client && party.scope == recordingScope() &&
                            play != null && play.film.id == party.play.film.id && play.episode?.id == party.play.episode?.id) {
                            party.play = play
                            next.party = party
                        } else {
                            party.close()
                            releasePlayback(next.stream)
                            reload()
                            return@launch
                        }
                    }
                } else if (partyOpening != null && pending === Screen.OpeningPlayback) {
                    Toast.makeText(getApplication(), (next as? Screen.Problem)?.message ?: R.string.version_unavailable, Toast.LENGTH_LONG).show()
                    partySources(requireNotNull(partyOpening))
                    return@launch
                }
                val back = if (next is Screen.Playing) null else leaveVersion()
                state.value = if (back == null) next else Screen.Unified(back.copy(notice = when (next) {
                    is Screen.Problem -> next.message
                    is Screen.Servers -> next.browser.notice
                    is Screen.Addons -> next.browser.notice
                    is Screen.Debrid -> next.browser.notice
                    is Screen.Folders -> next.browser.notice
                    else -> R.string.version_unavailable
                }))
            } catch (e: Exception) {
                ensureActive()
                if (form != null && state.value === initial && source === library &&
                    e !is UnsupportedClient && e !is SessionStorageError && !(client != null && e is ServerError && e.status == 401)) {
                    val reason = when {
                        initial is Screen.Welcome && e is ServerError && e.status in listOf(400, 401) ->
                            if (pending === Screen.CheckingCode) R.string.invalid_pair_code else R.string.login_failed
                        else -> failureMessage(e, pending)
                    }
                    form.complete(getApplication<Application>().getString(
                        if (reason == R.string.local_error) R.string.form_failed else reason))
                } else handle(e)
            } finally {
                form?.complete(null)
            }
        }
    }

    fun previewPair(origin: String, code: String, staySignedIn: Boolean = false) {
        if (source != null || state.value !is Screen.Welcome) return
        runAction(Screen.CheckingCode) {
            val username = withContext(io) { Connect.preview(origin, code) }
            Screen.ConfirmPair(origin, username, code, staySignedIn)
        }
    }

    fun confirmPair(review: Screen.ConfirmPair) {
        if (source != null || state.value !== review) return
        authenticate {
            val id = installation(getApplication(), review.origin)
            Connect.pair(review.origin, review.code, id, review.username, review.staySignedIn)
        }
    }

    fun dismissReview() {
        if (state.value is Screen.ConfirmPair || state.value === Screen.CheckingCode) {
            action?.cancel()
            state.value = Screen.Welcome()
        }
    }

    fun openLocal() {
        if (state.value !is Screen.Welcome || source != null) return
        val viewers=offlineProfiles.list()
        val only=viewers.singleOrNull()
        if(only==null || only.protected)state.value=Screen.Profiles(viewers,true)
        else { source=LocalLibrary(getApplication(),only.id,localKey);reload() }
    }

    fun switchProfiles() {
        val api=client
        if(standalone) {
            closeLocal()
            state.value=Screen.Profiles(offlineProfiles.list(),true)
        } else if(api!=null) {
            synchronize(false)
            reset()
            source=api
            runAction { withContext(io){api.lockViewer();Screen.Profiles(api.viewers(),false)} }
        }
    }

    fun leaveProfiles(){
        tvChannels.deactivate()
        if(client!=null)disconnect() else state.value=Screen.Welcome()
    }

    fun saveLocalProfile(name:String,pin:String?,existing:Boolean) {
        val id=if(existing && standalone)localScope else null
        if(existing && id==null || !existing && (state.value as? Screen.Profiles)?.offline!=true)return
        runAction {
            withContext(io){offlineProfiles.save(id,name,pin)}
            if(existing)closeLocal()
            Screen.Profiles(offlineProfiles.list(),true)
        }
    }

    fun deleteLocalProfile(scope:String) {
        if(!standalone || localScope!=scope || state.value !is Screen.Home)return
        runAction {
            closeLocal()
            withContext(io) { offlineProfiles.remove(scope,catalog,folderStore) }
            Screen.Profiles(offlineProfiles.list(),true)
        }
    }

    fun selectViewer(page:Screen.Profiles,viewer:Viewer,pin:String){
        if(state.value!==page || viewer !in page.viewers)return
        runAction { selectViewerResult(page,viewer,pin) }
    }

    private suspend fun selectViewerResult(page: Screen.Profiles, viewer: Viewer, pin: String): Screen {
        val api = client
        val allowed = withContext(io) {
            if (page.offline) offlineProfiles.unlock(viewer.id,pin) else try {
                requireNotNull(api).unlockViewer(viewer.id,pin)
                true
            } catch (e: ServerError) {
                if (e.status == 401 || e is UnsupportedClient) throw e
                false
            }
        }
        if (!allowed) return page.copy(error="Check the PIN or profile access. Too many attempts? Wait a minute.")
        if (page.offline) source = LocalLibrary(getApplication(),viewer.id,localKey)
        val request = page.previewToken?.takeIf { viewer.id == page.requestedViewer }?.let {
            tvChannels.request(getApplication<Application>().previewIntent(it))
        }
        if (api != null && request == null) synchronize(true)
        val result = load(requireNotNull(source))
        if (request != null && result is Screen.Home) {
            // Reconcile connected titles before resolving the opaque launcher ID.
            // A missing card, changed account or failed sync returns to browsing.
            startedScope = uiScope
            val target = try {
                if (api != null && api.supportsSync) withContext(Dispatchers.IO) {
                    worker.withLock {
                        val index = catalog.library(requireNotNull(api.recordingScope))
                        index.journal.exchange(api,index)
                    }
                }
                tvChannels.resolve(result,request)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (e is UnsupportedClient || e is SessionStorageError || e is ServerError && e.status == 401) throw e
                null
            }
            when (target) {
                is TvTarget.Catalog -> {
                    val episode = target.play.episode
                    cinemaRoute = CinemaRoute(film=target.play.film,season=episode?.season,episodeId=episode?.id)
                }
                null -> Toast.makeText(getApplication(),"This TV card is no longer available.",Toast.LENGTH_SHORT).show()
                else -> previewDetails = target
            }
            if (api != null) synchronize(true)
        }
        return result
    }

    internal fun cancelPreview(page: Screen.Profiles) {
        if (state.value === page && page.previewToken != null)
            state.value = page.copy(requestedViewer=null,previewToken=null)
    }

    internal fun openPreview(request: TvRequest) {
        val api = client
        val offline = request.scope.offlineScope()
        if (offline != (api == null) || recordingScope()?.let { it != request.scope } == true) return
        if (api == null && !standalone && state.value !is Screen.Welcome && state.value !is Screen.Profiles) return
        synchronize(false)
        tvChannels.pause()
        if (standalone) closeLocal(keepChannels = true)
        else if (api != null) {
            activeStream?.let(::releasePlayback)
            reset(keepChannels = true)
            source = api
        }
        runAction {
            val viewers = withContext(io) {
                if (api == null) offlineProfiles.list()
                else { api.lockViewer(); api.viewers() }
            }
            val target = viewers.singleOrNull { it.id == request.viewer }
            if (target == null) {
                tvChannels.deactivate()
                return@runAction Screen.Profiles(viewers,offline)
            }
            val page = Screen.Profiles(viewers,offline,requestedViewer=target.id,previewToken=request.token)
            if (target.protected) page else selectViewerResult(page,target,"")
        }
    }

    private fun closeLocal(keepChannels: Boolean = false) {
        val library = baseSource as? LocalLibrary ?: return
        // Reset clears the stream handles. Release the provider slot first so a
        // subsequent profile can open the same source, including after an error.
        activeStream?.let(::releasePlayback)
        reset(keepChannels)
        // Close behind pending writes, including when viewModelScope was just cancelled.
        io.dispatch(EmptyCoroutineContext) { library.close() }
    }

    fun clearHistory() {
        val library = source as? LocalLibrary ?: return
        if (state.value is Screen.Home) update {
            library.clearHistory()
            runCatching { catalog.library(localScope).clearProgress() }
            addonStore.clearPositions(localScope)
            cloudStore.positions.clear(localScope)
            folderStore.positions.clear(localScope)
        }
    }

    fun clearLiveHistory(reviewed: Screen.Library) {
        if (state.value !== reviewed || reviewed.filter.kind != "liveHistory") return
        val api = source ?: return
        runAction {
            withContext(io) { api.clearLiveHistory() }
            cursors.clear()
            filter = reviewed.filter.copy(after = 0, query = "")
            resetFocus()
            load(api)
        }
    }

    fun exitLocal() {
        if (!standalone) return
        action?.cancel()
        closeLocal()
        state.value = Screen.Welcome()
    }

    override fun onCleared() {
        clearParties()
        directCatalog.close()
        io.dispatch(EmptyCoroutineContext) { liveIndexes.close() }
        synchronize(false)
        activeStream?.let(::releasePlayback)
        closeLocal(keepChannels = true)
        io.dispatch(EmptyCoroutineContext) { catalog.close() }
        folderIo.dispatch(EmptyCoroutineContext) { folderStore.close() }
        super.onCleared()
    }

    fun authenticate(login: () -> Connect) {
        if (source != null) return
        runAction { connect(login) }
    }

    private suspend fun connect(login: () -> Connect): Screen {
        val connected = withContext(io) { login() }
        val stored = try {
            withContext(io) { requireNotNull(store.client(connected.session)) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            withContext(io) { runCatching { connected.logout() } }
            return Screen.Welcome(R.string.storage_error)
        }
        source = stored
        return try {
            load(stored)
        } catch (e: Exception) {
            if (e is CancellationException || source !== stored) throw e
            // A successful login followed by a failed initial profile fetch must
            // not leave a half-open session preventing a second attempt.
            source = null
            withContext(io) {
                store.clear()
                runCatching { stored.logout() }
            }
            throw e
        }
    }

    fun disconnect() {
        val connected = client ?: return
        reset()
        runAction {
            val revoked = withContext(io) {
                runCatching { recordings.signOut() }
                refresh.signOut()
                Reminders.signOut(getApplication())
                store.clear()
                runCatching { connected.logout() }.isSuccess
            }
            Screen.Welcome(if (revoked) null else R.string.local_logout)
        }
    }

    internal suspend fun <T> whileIndexing(
        notice: () -> Unit = { Toast.makeText(getApplication(), R.string.search_indexing, Toast.LENGTH_SHORT).show() },
        read: suspend () -> T
    ): T = retryIndexing({ withContext(Dispatchers.Main) { notice() } }, read)

    private suspend fun load(api: LibrarySource, restored: Member? = null): Screen {
        val request = filter
        val scope = scopedList?.name
        val number = cursors.size + 1
        val home = atHome
        val guide = timeline
        if (guide != null) return readGuidePage(api, guide)
        return withContext(io) {
            try {
                val member = restored ?: api.me()
                if(api is Connect && api.profile?.has("profileId")==true && member.profileId==0)
                    return@withContext Screen.Profiles(api.viewers(),false)
                if (home) Screen.Home(member, api.home(), api.origin).also {
                    if(api is Connect && api.supportsSync) { store.remember(api);syncNow() }
                } else Screen.Library(member, whileIndexing { api.library(request) }, request, number, api.origin, scope)
            } catch(e:java.io.IOException) {
                if(!home || api !is Connect || !transientFailure(e))throw e
                val cached=store.cached(api) ?: throw e
                disconnected=true
                syncNow()
                cached
            }
        }
    }

    // Scroll reads do not replace the current screen or interrupt the focused control.
    // Publish only on Main and only to the same signed-in screen.
    internal suspend fun <T> readMore(screen: Screen, read: suspend (LibrarySource) -> T): T {
        val api = source ?: throw CancellationException()
        if (state.value !== screen) throw CancellationException()
        val result = try { withContext(io) { read(api) } }
        catch (e: Exception) {
            if (state.value === screen && (e is SessionStorageError || e is ServerError && e.status == 401)) handle(e)
            throw e
        }
        if (state.value !== screen || api !== source) throw CancellationException()
        return result
    }

    internal suspend fun moreProvider(screen: Screen.Provider) {
        val account = provider ?: return
        val parent = screen.parent ?: return
        val next = readMore(screen) {
            val job = kotlinx.coroutines.currentCoroutineContext()
            account.browse(parent, screen.page + 1) { job.ensureActive() }
        }
        screen.page++
        screen.options = Choices(screen.options.rows + next.rows, next.more && next.rows.isNotEmpty())
    }

    internal suspend fun moreFolder(screen: Screen.Folders): List<FolderItem> {
        val view = screen.browser
        val folder = requireNotNull(view.root)
        val start = view.offset + FOLDER_PAGE
        val page = readMore(screen) { folderStore.page(view.scope, folder, view.directory?.path.orEmpty(), start) }
        screen.browser = view.copy(page=page.copy(items=requireNotNull(view.page).items + page.items),offset=start)
        return page.items
    }

    internal suspend fun moreCloud(screen: Screen.Debrid): List<CloudItem> {
        val view = screen.browser
        val dir = requireNotNull(view.directory)
        val start = dir.offset + CLOUD_PAGE
        val page = readMore(screen) { cloudStore.api(view.scope,dir.profile,cloudTransport).page(dir.folder?.id,start) }
        val added = page.items.filterNot { row -> dir.page.items.any { it.id == row.id } }
        screen.browser = view.copy(directory=dir.copy(page=page.copy(items=dir.page.items+added),offset=start))
        return added
    }

    internal suspend fun moreAddon(screen: Screen.Addons): List<AddonItem> {
        val view = screen.browser
        val addon = requireNotNull(view.source)
        val items = requireNotNull(view.page)
        val start = view.offsets.last()+items.count
        val page = readMore(screen) {
            require(addon in view.active)
            AddonTransport().catalog(addon,requireNotNull(view.catalog),view.filters,start)
        }
        val known = items.rows.mapTo(mutableSetOf()) { it.id }
        val added = page.rows.filter { known.add(it.id) }
        screen.browser = view.copy(offsets=view.offsets+start, page=AddonPage(items.rows+added,if(added.isEmpty()) 0 else page.count))
        return added
    }

    internal suspend fun moreIndex(screen: Screen.Unified, versions: Boolean): UnifiedBrowser {
        val view = screen.browser
        val result = readMore(screen) {
            val index = catalog.library(view.scope)
            if (versions) {
                val next = view.versions.lastIndex
                val rows = index.versions(view.versions.first().group,next,view.small)
                view.copy(versions=view.versions.dropLast(1)+rows,start=next)
            } else {
                val next = view.page.lastIndex
                view.copy(page=view.page.dropLast(1)+index.page(next),offset=next)
            }
        }
        screen.browser = result
        return result
    }

    internal suspend fun moreDiscovery(): DiscoveryPage {
        val screen = state.value as? Screen.Unified ?: throw CancellationException()
        val view = screen.browser
        val page = requireNotNull(view.discovery)
        val next = page.items.lastIndex
        val batch = readMore(screen) {
            requireNotNull(catalog.library(view.scope).discover(view,page.copy(offset=next,items=emptyList())).discovery)
        }
        val combined = page.copy(offset=next,items=page.items.dropLast(1)+batch.items.takeIf { batch.offset == next }.orEmpty())
        screen.browser = view.copy(discovery=combined)
        return combined
    }

    internal suspend fun updatedGuide(visible: Screen.Library, cursors: List<Int> = listOf(visible.filter.after)): List<Title>? {
        val api = source ?: return null
        if (state.value !== visible) return null
        return try {
            withContext(io) { cursors.flatMap { api.library(visible.filter.copy(after = it)).items } }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (state.value === visible && (e is SessionStorageError || e is ServerError && e.status == 401))
                handle(e)
            null
        }
    }

    internal var permissionRequest: Reminder? = null

    internal fun scope(member: Member) = libraryScope(client?.origin, member)

    internal fun openReminder(id: String) {
        cancelChannelLookup()
        channels = LiveChannels()
        val entry = Reminders.find(getApplication(), id)
        val visible = state.value
        if (entry == null || (entry.scope.offlineScope()) != (client == null) ||
            (source == null && visible !is Screen.Welcome)) {
            android.widget.Toast.makeText(getApplication(), R.string.reminder_unavailable,
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (source == null) {
            if(offlineProfiles.list().none { it.id==entry.scope && !it.protected }) {openLocal();return}
            source = LocalLibrary(getApplication(),entry.scope,localKey)
        }
        val api = source ?: return
        activeStream?.let(::releasePlayback)
        returnToFolder = null
        returnToCloud = null
        returnToAddon = null
        returnToServer = null
        progress = null
        runAction {
            val member = withContext(io) { api.me() }
            if (scope(member) != entry.scope) {
                return@runAction Screen.Problem(R.string.reminder_unavailable)
            }
            val result = readGuidePage(api, entry.position, member)
            val item = result.page.items.firstOrNull { it.id == entry.channel }
            if (entry.matches(item, entry.show.start) && Reminders.find(getApplication(), id) != null) result
            else {
                Reminders.remove(getApplication(), id)
                readGuidePage(api, GuidePosition(playlist = entry.playlist), member).copy(notice = R.string.guide_changed)
            }
        }
    }

    private var guideParent:Int?=null

    internal suspend fun liveLists() = withContext(io) { requireNotNull(source).guidePlaylists() }
    internal suspend fun liveGroups(id: Int?, after: String?, query: String, target: String?) = withContext(io) {
        val api = requireNotNull(source)
        val request = GuideRequest(System.currentTimeMillis()/1000, playlist=id)
        if (target != null && api is LocalLibrary) return@withContext api.groupsThrough(request, target)
        val page = api.guideGroups(request, after, query)
        if (target == null || !page.more || target in page.items) return@withContext page
        val names = page.items.toMutableSet()
        var more = true
        while (more && target !in names && names.size < 10000) {
            ensureActive()
            val next = api.guideGroups(request, names.last(), query)
            if (!names.addAll(next.items)) break
            more = next.more
        }
        if (target in names) GuidePage(names.toList(), more) else page
    }
    internal fun recentChannels() {
        timeline=null
        search("liveHistory","")
    }

    internal suspend fun artwork(screen:Screen,items:List<Title>,playlist:Int?):Map<Int,String> {
        val api=source ?: return emptyMap()
        if(state.value!==screen) return emptyMap()
        val ids=items.filter { it.logo==null }.map { it.id }.distinct()
        return withContext(io) {
            buildMap {
                for(page in ids.chunked(50)) {
                    ensureActive()
                    if(state.value!==screen) break
                    try { putAll(api.artwork(page,playlist)) }
                    catch(e:CancellationException) { throw e }
                    catch(_:Exception) { break }
                }
            }
        }
    }

    private val guideMessage=MutableStateFlow<Pair<Int,Int>?>(null)
    internal val guideStatus=guideMessage.asStateFlow()
    private val guideWorker=Dispatchers.IO.limitedParallelism(1)

    internal fun refreshDue() {
        val api = source ?: return
        val scope = recordingScope() ?: return
        viewModelScope.launch(guideWorker) {
            try {
                RefreshWorker(getApplication(), store, playlistKey, localKey).catchUp(scope, api) {
                    ensureActive()
                    if (source !== api || recordingScope() != scope) throw CancellationException()
                }
            } catch (_: Exception) {
                ensureActive() // Scheduling remains armed if storage is temporarily unavailable.
            }
        }
    }

    private fun syncGuide(api:LibrarySource,scope:String,id:Int) {
        viewModelScope.launch(guideWorker) {
            if(source!==api) return@launch
            val worker=RefreshWorker(getApplication(),store,playlistKey,localKey)
            guideMessage.value=id to R.string.guide_updating
            try {
                worker.guide("$scope:$id",api) {
                    ensureActive()
                    if(source!==api) throw CancellationException()
                }
                val message=when(refresh.read("$scope:$id")?.guide?.result) {
                    RefreshResult.RETRY -> R.string.guide_retrying
                    RefreshResult.DENIED -> R.string.guide_check_access
                    RefreshResult.FAILED -> R.string.guide_check_feed
                    else -> null
                }
                withContext(Dispatchers.Main) {
                    if(source!==api) return@withContext
                    guideMessage.value=message?.let { id to it }
                    when(val page=state.value) {
                        is Screen.Timeline -> refreshGuide(page) { true }
                        is Screen.Playlists -> {
                            val rows=withContext(io) { refresh.decorate(scope,links(api,page.member).list(api.playlists(),emptySet())) }
                            state.compareAndSet(page,page.copy(rows=rows,focusId=id))
                        }
                        else -> Unit
                    }
                }
            } catch (e:CancellationException) { throw e }
            catch (_:Exception) { if(source===api) guideMessage.value=id to R.string.guide_check_feed }
        }
    }

    // Older versions lost the XMLTV address if the first download failed.
    private val checkedGuides=mutableSetOf<String>()
    private fun recoverGuides(api:LibrarySource, page:Screen.Timeline) {
        if(!page.member.canImport || page.page.items.isEmpty() || page.page.items.any { it.guide.isNotEmpty() }) return
        val scope=libraryScope(api.origin,page.member)
        if(!checkedGuides.add("$scope:${page.position.playlist}")) return
        viewModelScope.launch(guideWorker) {
            try {
                val links=links(api,page.member)
                val lists=links.list(api.playlists(),emptySet())
                for(row in lists) {
                    ensureActive()
                    if(source!==api) return@launch
                    if(!row.enabled || row.radioOnly || !row.parts.includes("live") ||
                        page.position.playlist?.let { it!=row.id }==true) continue
                    val plan=refresh.read("$scope:${row.id}")
                    if(plan?.matches(row)==true && plan.encrypted!=null) {
                        if(plan.guide.due(refreshTime())) syncGuide(api,scope,row.id)
                        continue
                    }
                    if(api !is LocalLibrary || api.hasGuide(row.id)) continue
                    val url=try {
                        when {
                            row.xtream -> (links.account(row).first as Xtream).guideUrl
                            row.remotePlaylist -> downloadPlaylist(links.read(row.handle)) {
                                guideFromHeader(String(it.readNBytesCompat(16384)).substringBefore('\n'))
                            }
                            else -> null
                        }
                    } catch (_:Exception) { ensureActive(); null } ?: continue
                    if(source!==api) return@launch
                    refresh.queueGuide(scope,row,url)
                    syncGuide(api,scope,row.id)
                }
            } catch (e:CancellationException) { throw e }
            catch (_:Exception) { /* Guide access remains available during a provider outage. */ }
        }
    }

    internal suspend fun channelsForEditor(pos:GuidePosition,after:Int):Page? {
        val api=source ?: return null
        return withContext(io) { runCatching { api.timeline(pos.request.copy(after=after,nowNext=true)) }.getOrNull() }
    }

    internal fun enterLive(request:GuidePosition?=null) {
        val home=state.value as? Screen.Home ?: return
        val api=source ?: return
        val opts=style
        val preset=opts.optJSONObject("startGroup")
        val channel=if(request==null)when(opts.optString("liveStart")) {
            "Selected channel" -> opts.optJSONObject("startChannel")
            "Last channel" -> opts.optJSONObject("lastTuned")
            else -> null
        } else null
        if(request==null && preset==null && channel==null)return openGuide()
        val position=request ?: (channel ?: preset)?.guidePosition() ?: GuidePosition()
        viewModelScope.launch {
            val page=withContext(io) { runCatching { api.timeline(position.request) }.getOrNull() }
            if(state.value!==home)return@launch
            if(page==null || page.items.isEmpty())return@launch openGuide()
            guideParent=null
            timeline=position
            val station=page.items.firstOrNull()
            if(channel!=null && station!=null && station.id==position.anchor &&
                channel.optString("identity")==syncHash(station.title))start(station,false)
            else reload()
        }
    }

    fun openGuide(row: Playlist? = null) {
        if (row == null && state.value !is Screen.Home) return
        if (row != null && (!row.enabled || (state.value as? Screen.Playlists)?.rows?.contains(row) != true)) return
        guideParent=row?.id
        timeline = GuidePosition(playlist = row?.id)
        reload()
    }

    private suspend fun readGuidePage(api: LibrarySource, position: GuidePosition,
                                      member: Member? = null): Screen.Timeline {
        val snapshot = position.copy()
        val result = withContext(io) {
            if(api is AddonLive)api.schedule(snapshot.start,snapshot.request)
            api.guidePage(snapshot, member ?: api.me())
        }
        timeline = result.position
        recoverGuides(api,result)
        return result
    }

    internal suspend fun guideCounts(visible: Screen.Timeline): GuideCounts? {
        val api = source as? Connect ?: return null
        if (!api.deferredGuideCounts || state.value !== visible) return null
        val first = visible.page.items.firstOrNull() ?: return null
        val request = visible.position.request
        val counts = try {
            withContext(Dispatchers.IO) { api.guideCounts(request, first) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        return counts.takeIf {
            state.value === visible && source === api && visible.position.request == request &&
                it.total - it.preceding >= visible.page.items.size
        }
    }

    private fun canRetryGuide(error: Exception) = when (error) {
        is SessionStorageError -> false
        is ServerError -> error.status == 429 || error.status >= 500
        else -> error is java.io.IOException || error is android.database.sqlite.SQLiteException
    }

    // Poll independently of foreground actions. A result belongs only to the selection it started on.
    internal suspend fun refreshGuide(visible: Screen.Timeline, idle: () -> Boolean) {
        val api = source ?: return
        val pending = action
        val snapshot = visible.position.copy()
        fun current() = state.value === visible && source === api && action === pending &&
            pending?.isActive != true && visible.position == snapshot && idle()
        if (!current()) return
        val result = try {
            withContext(if (api is Connect) Dispatchers.IO else io) {
                if(api is AddonLive)api.schedule(snapshot.start,snapshot.request)
                val fresh = api.guidePage(snapshot, visible.member)
                if (fresh.page.sameGuide(visible.page) && fresh.position == snapshot &&
                    visible.notice != R.string.guide_refresh_failed) null else fresh
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (current()) {
                if (canRetryGuide(e)) state.value = visible.copy(notice = R.string.guide_refresh_failed)
                else handle(e)
            }
            return
        }
        if (result == null && current() && visible.page.total == null) visible.countRefresh.value++
        if (result != null && current()) {
            timeline = result.position
            state.value = result
        }
    }

    private var pendingGuide: GuidePosition? = null

    // Keep the grid visible during a page turn. A newer in-grid move wins over a late page.
    fun moveGuide(position: GuidePosition) {
        val visible = state.value as? Screen.Timeline ?: return
        val api = source ?: return
        // Held D-pad events can arrive faster than a page read. Let the identical
        // request finish. A change of direction or window still supersedes it.
        if (action?.isActive == true && pendingGuide == position) return
        pendingGuide = position
        val snapshot = visible.position.copy()
        runAction(visible) {
            val result = try {
                withContext(io) {
                    if(api is AddonLive)api.schedule(position.start,position.request)
                    api.guidePage(position, visible.member)
                }
            } catch (e: Exception) {
                if (!canRetryGuide(e)) throw e
                return@runAction visible.copy(notice = R.string.guide_refresh_failed)
            }
            if (visible.position != snapshot || result == visible) visible
            else result.also { timeline = it.position }
        }
    }

    internal suspend fun programmeArtwork(item: Title, show: Programme): android.graphics.Bitmap? {
        val guide = state.value as? Screen.Timeline ?: return null
        val api = source ?: return null
        if (item !in guide.page.items || show !in item.guide) return null
        val playlist = guide.position.playlist
        suspend fun fetch(library:Boolean): android.graphics.Bitmap? = try {
            val url = withContext(if (api is Connect) Dispatchers.IO else io) {
                if (library && api is Connect) api.previewArtwork(item.id, playlist, show, true)
                else api.programmeArtwork(item.id, playlist, show)
            }
            if (url == null || state.value !== guide) null else downloadArtwork(url).takeIf { state.value === guide }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (state.value === guide && (e is SessionStorageError || e is ServerError && e.status == 401))
                handle(e)
            null
        }
        if (show.hasArtwork) fetch(false)?.let { return it }
        return if (api is Connect && state.value === guide) fetch(true) else null
    }

    internal suspend fun guideLogo(item:Title): android.graphics.Bitmap? {
        val guide = state.value as? Screen.Timeline ?: return null
        item.logo?.let { return it }
        val url=artwork(guide,listOf(item),guide.position.playlist)[item.id] ?: return null
        return try { downloadArtwork(url,160) }
        catch (e:CancellationException) { throw e }
        catch (_:Exception) { null }
    }

    fun editLogo(item: Title) {
        val guide = state.value as? Screen.Timeline ?: return
        val api = source ?: return
        if (item.kind != "live" || item !in guide.page.items) return
        runAction { logoEditor(api, guide, item) }
    }

    private suspend fun logoEditor(api: LibrarySource, guide: Screen.Timeline, item: Title, notice: Int? = null): Screen {
        val logo = try {
            withContext(io) { api.channelLogo(item.id, guide.position.playlist) }
        } catch (e: ServerError) {
            if (e.status != 404) throw e
            return readGuidePage(api, guide.position).copy(notice = R.string.channel_unavailable)
        }
        return Screen.LogoEditor(guide, item, logo, notice = notice)
    }

    fun cancelLogo() {
        val editor = state.value as? Screen.LogoEditor ?: return
        if (editor.saving) return
        action?.cancel()
        logoPicker = null
        state.value = editor.guide
    }

    fun startLogoPick(): Boolean {
        val editor = state.value as? Screen.LogoEditor ?: return false
        if (editor.saving || editor.loading || logoPicker != null) return false
        logoPicker = editor.original
        return true
    }

    fun finishLogoPick(open: (() -> InputStream?)?) {
        val pick = logoPicker ?: return
        logoPicker = null
        val editor = state.value as? Screen.LogoEditor ?: return
        if (editor.original === pick && open != null)
            previewLogo { requireNotNull(open()).use(::readLogo) }
    }

    fun previewLogoLink(value: String) = previewLogo {
        downloadPlaylist(requireNotNull(logoLink(value)), ::readLogo)
    }

    private fun previewLogo(load: () -> android.graphics.Bitmap) {
        val editor = state.value as? Screen.LogoEditor ?: return
        if (editor.saving || editor.loading) return
        runAction(editor.copy(loading = true)) {
            try {
                editor.copy(preview = withContext(Dispatchers.IO) { load() }, notice = null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                editor.copy(notice = R.string.logo_error)
            }
        }
    }

    fun clearLogo() {
        val editor = state.value as? Screen.LogoEditor ?: return
        if (!editor.saving && !editor.loading) state.value = editor.copy(preview = null, notice = null)
    }

    fun saveLogo() {
        val editor = state.value as? Screen.LogoEditor ?: return
        val api = source ?: return
        if (!editor.changed || editor.saving || editor.loading) return
        val position = editor.guide.position
        runAction(editor.copy(saving = true)) {
            val notice = try {
                val logo = ChannelLogo(editor.original.revision, editor.preview, null)
                withContext(io) { api.saveLogo(editor.item.id, position.playlist, logo) }
                R.string.logo_saved
            } catch (e: ServerError) {
                when (e.status) {
                    409 -> {
                        val guide = readGuidePage(api, position)
                        val current = guide.page.items.find { it.id == editor.item.id }
                            ?: return@runAction guide.copy(notice = R.string.channel_unavailable)
                        return@runAction logoEditor(api, guide, current, R.string.logo_stale)
                    }
                    413 -> return@runAction editor.copy(notice = R.string.logo_rejected)
                    422 -> return@runAction editor.copy(notice = R.string.logo_full)
                    404 -> R.string.channel_unavailable
                    else -> throw e
                }
            }
            readGuidePage(api, position).copy(notice = notice)
        }
    }

    fun startChannelMove(item: Title) {
        val guide = state.value as? Screen.Timeline ?: return
        val index = guide.page.items.indexOf(item)
        if (index < 0 || item.kind != "live") return
        action?.cancel()
        state.value = Screen.ChannelMove(guide, item, focus = index)
    }

    fun pageChannelMove(after: Int) {
        val move = state.value as? Screen.ChannelMove ?: return
        if (move.loading || move.saving || after == move.after ||
            (after != 0 && after != move.page.next && after != move.page.previous)) return
        val api = source ?: return
        runAction(move.copy(loading = true)) {
            val request = move.guide.position.page(after).request
            val page = withContext(io) { api.timeline(request) }
            if (page.items.isEmpty()) return@runAction changedOrder(api, move)
            val index = if (after == move.page.previous && after != 0) page.items.lastIndex else 0
            move.copy(page = page, after = after, focus = index, target = null)
        }
    }

    fun chooseChannelPosition(index: Int) {
        val move = state.value as? Screen.ChannelMove ?: return
        if (move.loading || move.saving) return
        val target = move.page.items.getOrNull(index) ?: return
        state.value = move.copy(focus = index, target = target.takeUnless { it.id == move.item.id })
    }

    fun cancelChannelMove() {
        val move = state.value as? Screen.ChannelMove ?: return
        if (move.saving) return
        action?.cancel()
        state.value = move.guide
    }

    private suspend fun changedOrder(api: LibrarySource, move: Screen.ChannelMove): Screen.Timeline {
        val position = move.guide.position.page(0).copy(anchor = move.item.id, channel = move.item.id)
        return readGuidePage(api, position).copy(notice = R.string.channel_order_changed)
    }

    fun saveChannelMove() {
        val move = state.value as? Screen.ChannelMove ?: return
        val target = move.target ?: return
        val api = source ?: return
        if (move.loading || move.saving) return
        runAction(move.copy(saving = true)) {
            try {
                withContext(io) { api.moveChannel(move.item, target, move.guide.position.playlist) }
            } catch (e: ServerError) {
                if (e.status != 409) throw e
                return@runAction changedOrder(api, move)
            }
            val position = move.guide.position.page(0).copy(anchor = move.item.id, channel = move.item.id)
            val result = readGuidePage(api, position)
            if (result.page.items.none { it.id == move.item.id }) changedOrder(api, move)
            else result.copy(notice = R.string.channel_order_saved)
        }
    }

    fun hideChannel(item: Title, wholeGroup: Boolean) {
        val guide = state.value as? Screen.Timeline ?: return
        val api = source ?: return
        if (item.kind != "live" || item !in guide.page.items) return
        val pos = guide.position
        runAction {
            val notice = try {
                withContext(io) { api.hideChannel(item.id, pos.playlist, if (wholeGroup) item.group else null) }
                if (wholeGroup) R.string.group_hidden else R.string.channel_hidden
            } catch (e: ServerError) {
                if (e.status != 404 && e.status != 409) throw e
                R.string.visibility_changed
            }
            val target = if (wholeGroup && pos.group == item.group && notice == R.string.group_hidden)
                pos.page(0).copy(group = null) else pos.copy()
            readGuidePage(api, target).copy(notice = notice)
        }
    }

    fun openHidden() {
        val visible = state.value
        val guide = when (visible) {
            is Screen.GuideLookup -> if (!visible.loading && visible.query == null) visible.guide else return
            is Screen.Timeline -> visible
            else -> return
        }
        loadHidden(Screen.Hidden(guide, visible is Screen.GuideLookup))
    }

    fun pageHidden(forward: Boolean) {
        val current = state.value as? Screen.Hidden ?: return
        if (current.loading) return
        val cursors = when {
            forward && current.page.more -> current.cursors + (current.page.items.lastOrNull()?.id ?: return)
            !forward && current.cursors.isNotEmpty() -> current.cursors.dropLast(1)
            else -> return
        }
        loadHidden(current.copy(cursors = cursors, focus = 0))
    }

    fun restoreHidden(index: Int) {
        val current = state.value as? Screen.Hidden ?: return
        if (current.loading) return
        val entry = current.page.items.getOrNull(index) ?: return
        loadHidden(current.copy(focus = index), entry)
    }

    private var leaveAfterRestore = false

    private fun loadHidden(request: Screen.Hidden, restore: HiddenEntry? = null) {
        val api = source ?: return
        leaveAfterRestore = false
        runAction(request.copy(loading = true, restoring = restore != null, notice = null)) {
            val result = withContext(io) {
                val notice = if (restore == null) null else try {
                    api.restoreHidden(restore.id)
                    R.string.entry_restored
                } catch (e: ServerError) {
                    if (e.status != 404) throw e
                    R.string.visibility_changed
                }
                var cursors = request.cursors
                var page = api.hiddenEntries(cursors.lastOrNull())
                while (page.more && page.items.isNotEmpty() && page.items.size <= request.focus) {
                    val batch = api.hiddenEntries(page.items.last().id)
                    if (batch.items.isEmpty()) break
                    page = batch.copy(items=page.items+batch.items)
                }
                if (page.items.isEmpty() && cursors.isNotEmpty()) {
                    cursors = cursors.dropLast(1)
                    page = api.hiddenEntries(cursors.lastOrNull())
                }
                request.copy(page = page, cursors = cursors, notice = notice)
            }
            if (leaveAfterRestore && result.notice == R.string.entry_restored) hiddenDestination(api, result) else result
        }
    }

    fun leaveHidden() {
        val current = state.value as? Screen.Hidden ?: return
        val api = source ?: return
        if (current.restoring) {
            leaveAfterRestore = true
            return
        }
        runAction { hiddenDestination(api, current) }
    }

    private suspend fun hiddenDestination(api: LibrarySource, current: Screen.Hidden): Screen {
        val guide = readGuidePage(api, current.guide.position.copy())
        if (!current.fromPicker) return guide
        val groups = withContext(io) { api.guideGroups(guide.position.request, null) }
        return Screen.GuideLookup(guide, groups = groups)
    }

    fun editChannel(item: Title) {
        val guide = state.value as? Screen.Timeline ?: return
        val api = source ?: return
        if (item.kind != "live" || item !in guide.page.items) return
        runAction { channelEditor(api, guide, item) }
    }

    private suspend fun channelEditor(api: LibrarySource, guide: Screen.Timeline, item: Title,
                                      previous: Screen.ChannelEditor? = null): Screen {
        val label = try {
            withContext(io) { api.channelLabel(item.id, guide.position.playlist) }
        } catch (e: ServerError) {
            if (e.status != 404) throw e
            return readGuidePage(api, guide.position).copy(notice = R.string.channel_unavailable)
        }
        if (previous == null) return Screen.ChannelEditor(guide, item, label)
        // Keep the draft on a number collision. A newer revision needs fresh review.
        if (label.revision == previous.label.revision)
            return previous.copy(label = label, notice = R.string.number_in_use)
        val current = readGuidePage(api, guide.position)
        val row = current.page.items.find { it.id == item.id }
            ?: return current.copy(notice = R.string.channel_unavailable)
        val draft = ChannelDraft(label)
        val before = ChannelDraft(previous.label)
        if (previous.draft.name != before.name) draft.name = previous.draft.name
        if (previous.draft.number != before.number) draft.number = previous.draft.number
        return Screen.ChannelEditor(current, row, label, draft = draft, notice = R.string.channel_stale)
    }

    fun cancelChannelEdit() {
        val editor = state.value as? Screen.ChannelEditor ?: return
        if (!editor.saving) state.value = editor.guide
    }

    fun saveChannel() {
        val editor = state.value as? Screen.ChannelEditor ?: return
        val api = source ?: return
        val draft = editor.draft
        if (editor.saving || draft.error() != null) return
        val updated = editor.label.copy(name = draft.name.trim().ifEmpty { null }, number = draft.number.toIntOrNull())
        val position = editor.guide.position
        runAction(editor.copy(saving = true)) {
            val notice = try {
                withContext(io) { api.saveChannelLabel(editor.item.id, position.playlist, updated) }
                R.string.channel_saved
            } catch (e: ServerError) {
                when (e.status) {
                    409 -> return@runAction channelEditor(api, editor.guide, editor.item, editor)
                    404 -> R.string.channel_unavailable
                    else -> throw e
                }
            }
            readGuidePage(api, position).copy(notice = notice)
        }
    }

    fun editChannelGuide(item: Title) {
        val guide = state.value as? Screen.Timeline ?: return
        if (!guide.member.canImport || guide.position.playlist == null || item !in guide.page.items) return
        loadEditor(guide, item)
    }

    fun findGuideIds(query: String) {
        val editor = state.value as? Screen.GuideEditor ?: return
        loadEditor(editor.guide, editor.item, editor, query.trim())
    }

    fun pageGuideIds(forward: Boolean) {
        val editor = state.value as? Screen.GuideEditor ?: return
        val ids = editor.settings.ids
        val pages = when {
            forward && ids.more && ids.items.isNotEmpty() -> editor.cursors + ids.items.last()
            !forward && editor.cursors.isNotEmpty() -> editor.cursors.dropLast(1)
            else -> return
        }
        loadEditor(editor.guide, editor.item, editor, editor.query, pages)
    }

    private fun loadEditor(guide: Screen.Timeline, item: Title, editor: Screen.GuideEditor? = null,
                           query: String = "", cursors: List<String> = emptyList()) {
        val api = source ?: return
        val playlist = guide.position.playlist ?: return
        runAction {
            val settings = withContext(io) { api.guideSettings(playlist, item.id, query, cursors.lastOrNull()) }
            when {
                editor == null -> Screen.GuideEditor(guide, item, settings)
                settings.revision != editor.settings.revision -> readGuidePage(api, guide.position)
                    .copy(notice = R.string.guide_changed)
                else -> editor.copy(settings = settings, query = query, cursors = cursors, browsing = true)
            }
        }
    }

    fun cancelGuideEdit() {
        val editor = state.value as? Screen.GuideEditor ?: return
        state.value = editor.guide
    }

    fun saveGuideEdit() {
        val editor = state.value as? Screen.GuideEditor ?: return
        val api = source ?: return
        val playlist = editor.guide.position.playlist ?: return
        val minutes = editor.draft.minutes.toIntOrNull()?.takeIf { it in -1440..1440 } ?: return
        val channel = editor.draft.channel.trim().ifEmpty { null }
        runAction {
            val notice = try {
                withContext(io) {
                    if (!api.me().canImport) throw ServerError(403)
                    api.saveGuideSettings(playlist, editor.item.id, editor.settings.revision, channel, minutes)
                    refresh.advance(libraryScope(api.origin, editor.guide.member), playlist, editor.settings.revision)
                }
                R.string.guide_saved
            } catch (e: ServerError) {
                if (e.status != 409) throw e
                R.string.guide_changed
            }
            readGuidePage(api, editor.guide.position).copy(notice = notice)
        }
    }

    fun openChannelGroups(item: Title? = null) {
        val visible = state.value
        val picker = visible as? Screen.GuideLookup
        val guide = if (item != null) {
            val current = visible as? Screen.Timeline ?: return
            if (item.kind != "live" || item !in current.page.items) return
            current
        } else {
            if (picker == null || picker.query != null || picker.loading) return
            picker.guide
        }
        loadChannelGroups(Screen.ChannelGroups(guide, item, picker, focusId = guide.position.custom?.id))
    }

    private var closeAfterGroupSave = false

    private fun loadChannelGroups(editor: Screen.ChannelGroups, change: ((LibrarySource) -> Int)? = null) {
        val api = source ?: return
        closeAfterGroupSave = false
        runAction(editor.copy(loading = true, saving = change != null, notice = null)) {
            val result = withContext(io) {
                var notice: Int? = null
                val focus = try {
                    change?.invoke(api) ?: editor.focusId
                } catch (e: ServerError) {
                    if (e.status != 409) throw e
                    notice = R.string.groups_changed
                    editor.focusId
                }
                val rows = api.channelGroups(editor.item?.id)
                editor.copy(rows = rows, focusId = focus, notice = notice)
            }
            if (closeAfterGroupSave && result.notice == null) groupDestination(api, result) else result
        }
    }

    fun saveChannelGroup(group: ChannelGroup?, name: String?) {
        val editor = state.value as? Screen.ChannelGroups ?: return
        if (editor.loading || group != null && group !in editor.rows) return
        if (group == null && name == null || name != null && !playlistName.matches(name)) return
        loadChannelGroups(editor) { api ->
            if (group == null) api.createChannelGroup(requireNotNull(name), editor.item?.id)
            else {
                api.changeChannelGroup(group, name)
                group.id
            }
        }
    }

    fun selectChannelGroup(group: ChannelGroup) {
        val editor = state.value as? Screen.ChannelGroups ?: return
        if (editor.loading || group !in editor.rows) return
        val item = editor.item
        if (item == null) {
            val api = source ?: return
            runAction(editor.copy(loading = true)) {
                val rows = withContext(io) { api.channelGroups() }
                val current = rows.find { it.id == group.id }
                if (current == null) editor.copy(rows = rows, notice = R.string.group_removed)
                else readGuidePage(api, editor.guide.position.page(0).copy(group = null, custom = current))
            }
        } else loadChannelGroups(editor) { api ->
            api.setChannelGroup(group, item.id, !group.member)
            group.id
        }
    }

    fun leaveChannelGroups() {
        val editor = state.value as? Screen.ChannelGroups ?: return
        if (editor.saving) {
            // Let the write finish, and keep conflicts visible for review.
            closeAfterGroupSave = true
            return
        }
        val api = source ?: return
        if (editor.loading) {
            action?.cancel()
            state.value = editor.picker?.copy(guide = editor.guide) ?: editor.guide
        } else runAction { groupDestination(api, editor) }
    }

    private suspend fun groupDestination(api: LibrarySource, editor: Screen.ChannelGroups): Screen {
        val pos = editor.guide.position
        val active = pos.custom
        // A membership edit can remove the last visible row. A deletion clears the filter.
        val updated = if (active == null) editor.guide else {
            val group = editor.rows.find { it.id == active.id }
            val target = if (group == null) pos.page(0).copy(custom = null) else pos.copy(custom = group)
            readGuidePage(api, target)
        }
        return editor.picker?.copy(guide = updated) ?: updated
    }

    fun findProgramme() {
        val guide = state.value as? Screen.Timeline ?: return
        action?.cancel()
        state.value = Screen.GuideLookup(guide, query = "")
    }

    fun chooseGuideGroup() {
        val guide = state.value as? Screen.Timeline ?: return
        lookup(Screen.GuideLookup(guide))
    }

    fun searchGuide(text: String) {
        val search = state.value as? Screen.GuideLookup ?: return
        val query = text.trim()
        if (search.query == null || query.length > 120 || query.none { it.isLetterOrDigit() }) return
        lookup(Screen.GuideLookup(search.guide, query))
    }

    private fun lookup(request: Screen.GuideLookup) {
        val api = source ?: return
        val scope = request.guide.position.request
        runAction(request.copy(loading = true)) {
            withContext(io) {
                if (request.query == null)
                    request.copy(groups = api.guideGroups(scope, request.groupCursors.lastOrNull()))
                else {
                    val query=requireNotNull(request.query)
                    request.copy(channels=if(request.hitCursors.isEmpty())api.searchChannels(scope,query,0) else GuidePage(),
                        hits=api.searchGuide(scope,query,request.hitCursors.lastOrNull()))
                }
            }
        }
    }

    fun pageLookup(forward: Boolean) {
        val current = state.value as? Screen.GuideLookup ?: return
        if (current.loading) return
        if (current.query == null) {
            val cursors = current.groupCursors
            if (forward && current.groups.more && current.groups.items.isNotEmpty())
                lookup(current.copy(groupCursors = cursors + current.groups.items.last()))
            else if (!forward && cursors.isNotEmpty()) lookup(current.copy(groupCursors = cursors.dropLast(1)))
        } else {
            val cursors = current.hitCursors
            if (forward && current.hits.more && current.hits.items.isNotEmpty())
                lookup(current.copy(hitCursors = cursors + current.hits.items.last().cursor))
            else if (!forward && cursors.isNotEmpty()) lookup(current.copy(hitCursors = cursors.dropLast(1)))
        }
    }

    fun leaveLookup() {
        val current = state.value as? Screen.GuideLookup ?: return
        action?.cancel()
        state.value = current.guide
    }

    fun selectGuideResult(index: Int) {
        val current = state.value as? Screen.GuideLookup ?: return
        if (current.loading) return
        val api = source ?: return
        val pos = current.guide.position
        val channel = current.channels.items.getOrNull(index)
        val hit = current.hits.items.getOrNull(index-current.channels.items.size)
        val target = when {
            channel != null -> pos.page(0).copy(channel=channel.id,anchor=channel.id)
            hit != null -> pos.locate(hit)
            current.query != null -> return
            index == -1 -> pos.page(0).copy(group = null, custom = null)
            else -> pos.page(0).copy(group = current.groups.items.getOrNull(index) ?: return, custom = null)
        }
        runAction(current.copy(loading = true)) {
            val result = readGuidePage(api, target)
            if(channel!=null && result.page.items.none { it.id==channel.id })
                return@runAction result.copy(notice=R.string.guide_changed)
            val listing = result.page.items.firstOrNull { it.id == hit?.id }?.programmeAt(target.time)
            if (hit != null && (listing?.start != hit.show.start || listing.stop != hit.show.stop ||
                listing.title != hit.show.title)) {
                // A concurrent refresh may have deleted the result. Never select another channel silently.
                result.copy(notice = R.string.guide_changed)
            } else result
        }
    }

    fun closeGuide() {
        val row = guideParent
        guideParent=null
        timeline = null
        if (row == null) home() else managePlaylists(row)
    }

    fun home() {
        source=baseSource
        timeline = null
        scopedList = null
        atHome = true
        reload()
    }

    private val catalog = UnifiedStore(application, metadataKey)
    internal val serverAccounts = ServerAccounts(application)
    private val unifiedSources by lazy { UnifiedSources(folderStore, serverAccounts, cloudStore, addonStore) }
    private var returnToUnified: UnifiedBrowser? = null
    private fun unifiedView() = (state.value as? Screen.Unified)?.takeUnless { it.loading }?.browser

    internal var cinemaRoute = CinemaRoute()
    internal data class PendingEpisode(
        val episode: Installment,
        val preferred: EpisodeSource? = null,
        val manual: Boolean = false,
        val started: Long = android.os.SystemClock.elapsedRealtime()
    )
    internal var pendingEpisode: PendingEpisode? = null
    internal data class Recovery(val play: CatalogPlay, val manual: Boolean, val scope: String,
        val started: Long = android.os.SystemClock.elapsedRealtime())
    internal var recovery: Recovery? = null

    internal fun recoverCatalog(origin: Screen, play: CatalogPlay, manual: Boolean) {
        if (state.value !== origin) return
        recovery = Recovery(play, manual, recordingScope() ?: return)
        home()
    }
    internal var cinemaBack:(()->Boolean)? = null

    internal suspend fun <T> titleData(scope: String, action: UnifiedStore.Index.() -> T): T =
        withContext(io) {
            check(scope == recordingScope())
            catalog.library(scope).action()
        }

    internal suspend fun cinema(home:Screen.Home, useBaseSource: Boolean = false) =
        cinema(home.member,useBaseSource)

    internal suspend fun cinema(member: Member, useBaseSource: Boolean = false):Cinema {
        val api=requireNotNull(if (useBaseSource) baseSource else source)
        val scope=requireNotNull(recordingScope())
        return withContext(io) {
            Cinema(this@LibraryModel,member,api,links(api,member),catalog.library(scope),
                unifiedSources,!(api is Connect && disconnected),addonStore,cloudStore,cloudTransport)
        }
    }

    internal fun watchManaged(selection:String,play:CatalogPlay,scope:String,resume:Screen.Playing?=null,link:AddonLink?=null) {
        val api=client ?: return
        if(scope!=recordingScope())return
        if(resume==null) {
            val home=state.value as? Screen.Home ?: return
            returnToUnified=UnifiedBrowser(home.member,scope,fromCatalog=true,playing=play)
        }
        activeStream?.let(::releasePlayback)
        progress=null
        runAction(Screen.OpeningPlayback) {
            opening.withLock {
                var stream:Stream?=null
                try {
                    val opened=withContext(io) {
                        val position=Position(catalogPosition(scope,0L)/1000.0,0)
                        api.managedPlayback(selection,position).also { stream=it;it.addonLink=link ?: resume?.stream?.addonLink }
                    }
                    activeStream=opened
                    Screen.Playing(opened,Title(0,play.label,"Addon",if(play.episode!=null)"episode" else "vod",opened.position.seconds,false),false,tracks=resume?.tracks)
                        .also { it.speed=resume?.speed ?: 1f; it.addonSubtitle=resume?.addonSubtitle }
                } catch(e:Exception){
                    stream?.let(::releasePlayback)
                    throw e
                }
            }
        }
    }

    internal fun watchAddon(link:AddonLink,view:AddonBrowser,play:CatalogPlay) {
        val home=state.value as? Screen.Home ?: return
        if(view.scope!=recordingScope()) return
        returnToUnified=UnifiedBrowser(home.member,view.scope,fromCatalog=true,playing=play)
        playAddon(link,unified=view)
    }

    internal fun watchVersion(row:Version,play:CatalogPlay) {
        val home=state.value as? Screen.Home ?: return
        val view=UnifiedBrowser(home.member,recordingScope() ?: return,versions=listOf(row),fromCatalog=true,playing=play)
        state.value=Screen.Unified(view)
        playVersion(row)
    }

    internal fun openCard(card:Card) {
        val home=state.value as? Screen.Home ?: return
        val view=UnifiedBrowser(home.member,recordingScope() ?: return)
        unifiedRequest(view) { _,_ -> discover(view,DiscoveryPage(Section.DETAILS,title=card)) }
    }

    internal fun metadataMenu() {
        val home=state.value as? Screen.Home ?: return
        val view=UnifiedBrowser(home.member,recordingScope() ?: return)
        unifiedRequest(view) { _,_ -> list(view).copy(settings=true) }
    }

    internal fun openUnified() {
        val home = state.value as? Screen.Home ?: return
        val view = UnifiedBrowser(home.member, recordingScope() ?: return)
        unifiedRequest(view) { _, _ ->
            unifiedSources.reconcile(this)
            list(view)
        }
    }

    internal fun openEpisodes(home: Screen.Home, show: ProviderShow) {
        if (state.value === home) openResults(Filter("episode",show.title.take(100).trim(),playlist=show.playlist))
    }
    internal fun openAddonShelf(view:AddonBrowser,item:AddonItem?=null) {
        if(state.value !is Screen.Home || recordingScope()!=view.scope)return
        state.value=Screen.Addons(view)
        if(item!=null)addons.details(item) else addons.choose(requireNotNull(view.catalog))
    }
    internal fun openServerShelf(view:ServerBrowser) {
        if(state.value is Screen.Home && recordingScope()==view.scope)state.value=Screen.Servers(view)
    }
    internal fun openDiscover(section:Section=Section.DISCOVER) {
        val home = state.value as? Screen.Home ?: return
        val view = UnifiedBrowser(home.member, recordingScope() ?: return, discovery = DiscoveryPage())
        unifiedRequest(view) { _, _ ->
            unifiedSources.reconcile(this)
            discover(view, DiscoveryPage(section))
        }
    }

    internal fun explore(next: DiscoveryPage, focus: String, scroll: Int) {
        val view = unifiedView() ?: return
        val current = view.discovery ?: return
        val parent = current.copy(focus=focus,scroll=scroll,
            filter=if (current.section == Section.SEARCH) next.filter else current.filter)
        val request = view.copy(discovery=parent)
        unifiedRequest(request, if (next.chart != null) R.string.chart_error else R.string.unified_failed) { _, _ ->
            discover(request,next.copy(parent=parent))
        }
    }

    // Saved catalog titles may have no scanned editions on this device. Keep
    // discovery navigation separate from playback and re-read the list on Back.
    internal fun openSavedTitle(card: Card, scroll: Int, play: CatalogPlay? = null, manual: Boolean = false): Boolean {
        val film = card.catalogFilm() ?: return false
        val view = unifiedView() ?: return false
        val page = view.discovery ?: return false
        if (view.scope != recordingScope() || page.section != Section.SAVED || card !in page.items) return false
        val episode = play?.episode
        val parent = page.copy(focus=card.id,scroll=scroll)
        cinemaRoute = CinemaRoute(film=play?.film ?: film, season=episode?.season, episodeId=episode?.id, savedList=parent)
        recovery = play?.let { Recovery(it,manual,view.scope) }
        home()
        return true
    }

    internal fun returnToSaved(home: Screen.Home, page: DiscoveryPage) {
        if (state.value !== home || page !== cinemaRoute.savedList) return
        val view = UnifiedBrowser(home.member, recordingScope() ?: return, discovery=page)
        cinemaRoute = CinemaRoute()
        unifiedRequest(view) { _,_ -> discover(view,page) }
    }

    internal fun refreshSaved(focus: String, scroll: Int) {
        val view = unifiedView() ?: return
        val page = view.discovery ?: return
        unifiedRequest(view) { _,_ -> discover(view,page.copy(focus=focus,scroll=scroll)) }
    }

    internal fun savePick(id: String, scroll: Int) {
        val view = unifiedView() ?: return
        val page = view.discovery ?: return
        val card = page.title ?: return
        unifiedRequest(view) { _, _ ->
            discover.set(card,id,id !in page.saved)
            if (id == WATCHLIST) tvChannels.changed()
            view.copy(discovery=page.copy(saved=discover.membership(card),focus=id,scroll=scroll),notice=null,selected=null)
        }
    }

    internal fun saveCollection(name: String, rename: Boolean = false) {
        val view = unifiedView() ?: return
        val page = view.discovery ?: return
        unifiedRequest(view,R.string.collection_invalid) { _, _ ->
            val id = discover.name(name, if (rename) requireNotNull(page.list).id else null,
                if (page.section == Section.ORGANIZE) requireNotNull(page.title) else null)
            discover(view,page.copy(focus=id,list=if (rename) CollectionName(id,name.trim()) else page.list))
        }
    }

    internal fun deleteCollection() {
        val view = unifiedView() ?: return
        val page = view.discovery ?: return
        val list = page.list ?: return
        unifiedRequest(view) { _, _ ->
            discover.deleteList(list.id)
            discover(view,requireNotNull(page.parent))
        }
    }

    internal fun addVersion() {
        val (view, version) = when (val current = state.value) {
            is Screen.Debrid -> with(current.browser) {
                UnifiedBrowser(member, scope) to (selection ?: return).version(scope)
            }
            is Screen.Addons -> with(current.browser) { UnifiedBrowser(member, scope) to version() }
            else -> return
        }
        unifiedRequest(view) { _, _ ->
            save(version)
            unifiedSources.reconcile(this)
            open(list(view), saved(version))
        }
    }

    internal fun unifiedBack() {
        partyOpening?.close()
        partyOpening = null
        val current = state.value as? Screen.Unified ?: return
        action?.cancel()
        val view = current.browser
        if (!current.loading && view.discovery != null && !view.settings && view.links == null && view.editing == null) {
            val parent = view.discovery.parent
            if (parent == null) home() else unifiedRequest(view) { _, _ -> discover(view,parent) }
            return
        }
        val back = if (current.loading) current.browser else view.back()
        if (back == null) home() else state.value = Screen.Unified(back)
    }

    private fun unifiedRequest(view: UnifiedBrowser, failure: Int = R.string.unified_failed,
        task: suspend UnifiedStore.Index.(LibrarySource, (Int) -> Unit) -> UnifiedBrowser) {
        val api = source ?: return
        if (view.scope != recordingScope()) return
        val pending = Screen.Unified(view, true)
        runAction(pending) {
            val result = try {
                withContext(io) {
                    catalog.library(view.scope).task(api) { pending.scanned.value = it }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is SessionStorageError || e is ServerError && e.status == 401) throw e
                view.copy(notice = (e as? AddonFailure)?.messageId ?: failure)
            }
            if (api is Connect) withContext(io) { api.me() }
            Screen.Unified(result)
        }
    }

    internal fun refreshUnified() {
        val view = unifiedView() ?: return
        unifiedRequest(view) { api, report ->
            unifiedSources.reconcile(this)
            val ok = unifiedSources.refresh(this, api, report)
            val refreshed = if (view.discovery == null) list(view, 0) else discover(view, DiscoveryPage())
            refreshed.copy(notice = if (ok) R.string.unified_updated else R.string.unified_partial)
        }
    }

    internal fun unifiedPage(step: Int) {
        val view = unifiedView() ?: return
        if (view.links != null) {
            state.value = Screen.Unified(view.copy(linkPage = view.linkPage + step * UNIFIED_PAGE))
            return
        }
        unifiedRequest(view) { _, _ ->
            if (view.versions.isEmpty()) list(view, view.offset + step * UNIFIED_PAGE)
            else open(view, view.versions.first(), view.start + step * UNIFIED_PAGE)
        }
    }

    internal fun versions(edition: Edition) {
        val view = unifiedView() ?: return
        if (edition in view.page) unifiedRequest(view) { _, _ -> open(view, edition.version) }
    }

    internal fun editVersion(row: Version) {
        val view = unifiedView() ?: return
        if (row in view.versions) state.value = Screen.Unified(view.copy(editing = row, notice = null))
    }

    internal fun correctVersion(input: String) {
        val view = unifiedView() ?: return
        val row = view.editing ?: return
        unifiedRequest(view, R.string.unified_invalid) { _, _ ->
            val changed = correct(row, input)
            val page = view.discovery
            if (page == null) open(list(view), changed) else discover(view,page.copy(title=changed.card(),focus=null))
        }
    }

    internal fun removeVersion() {
        val view = unifiedView() ?: return
        val row = view.editing ?: return
        if (row.source !in setOf(Origin.ADDON, Origin.CLOUD)) return
        unifiedRequest(view) { _, _ ->
            remove(row)
            if (view.discovery == null) list(view) else discover(view,view.discovery)
        }
    }

    internal fun metadataSettings() {
        unifiedView()?.let { state.value = Screen.Unified(it.copy(settings = true, notice = null)) }
    }

    internal fun saveMetadata(values: Map<String, String>, clear: Boolean = false) {
        val view = unifiedView()?.takeIf { it.settings } ?: return
        unifiedRequest(view, R.string.metadata_invalid) { _, _ ->
            updateSettings(values, clear)
            if (view.discovery == null) list(view) else discover(view, DiscoveryPage())
        }
    }

    internal fun toggleQuality() {
        val view = unifiedView() ?: return
        unifiedRequest(view) { _, _ ->
            if("small" in libraryLocks(view.member))return@unifiedRequest view
            preferSmall(!view.small)
            val next = view.copy(small = !view.small)
            if (view.versions.isEmpty()) next else open(next, view.versions.first())
        }
    }

    internal fun fetchMetadata() {
        val view = unifiedView() ?: return
        unifiedRequest(view, R.string.metadata_failed) { _, _ ->
            lookup(view.copy(discovery = view.discovery?.copy(focus = null, scroll = 0), selected = null))
        }
    }

    internal fun playFromMenu(version: Version) {
        val current = state.value
        val member = when (current) {
            is Screen.Home -> current.member
            is Screen.Library -> current.member
            is Screen.Unified -> current.browser.member
            else -> return
        }
        val scope = recordingScope() ?: return
        val browser = (current as? Screen.Unified)?.browser ?: UnifiedBrowser(member,scope)
        state.value = Screen.Unified(browser.copy(versions=listOf(version)))
        playVersion(version)
    }

    internal fun playVersion(row: Version? = null, scroll: Int = 0) {
        val current = unifiedView() ?: return
        val view = current.copy(discovery = current.discovery?.copy(focus = null, scroll = scroll))
        if (row != null && row !in view.versions) return
        val api = source ?: return
        if (view.scope != recordingScope()) return
        action?.cancel()
        state.value = Screen.Unified(view, loading = true, opening = true)
        action = viewModelScope.launch {
            try {
                val choice = withContext(io) {
                    val chosen = row ?: catalog.library(view.scope).versions(view.versions.first().group, 0, view.small).first()
                    unifiedSources.resolve(view, chosen, api)
                }
                ensureActive()
                if (choice is ChoiceOfVersion.Addon && row != null && choice.view.streams.size > 1) {
                    state.value = Screen.Unified(view.copy(links = choice.view, selected = row.id, notice = null))
                    return@launch
                }
                returnToUnified = view.copy(notice = null, selected = row?.id)
                when (choice) {
                    is ChoiceOfVersion.Playlist -> play(choice.item)
                    is ChoiceOfVersion.Folder -> playFile(unified = choice.view)
                    is ChoiceOfVersion.Cloud -> playCloud(unified = choice.view)
                    is ChoiceOfVersion.Server -> playServer(choice.video, false, unified = choice.view)
                    is ChoiceOfVersion.Addon -> playAddon(choice.view.streams.first(), unified = choice.view)
                }
            } catch (e: Exception) {
                ensureActive()
                if (e is SessionStorageError || e is ServerError && e.status == 401) handle(e)
                else if (partyOpening != null) {
                    Toast.makeText(getApplication(), R.string.version_unavailable, Toast.LENGTH_LONG).show()
                    partySources(requireNotNull(partyOpening))
                } else state.value = Screen.Unified(view.copy(notice = R.string.version_unavailable, selected = row?.id))
            }
        }
    }

    internal fun playUnifiedLink(link: AddonLink) {
        val view = unifiedView() ?: return
        val links = view.links ?: return
        if (link !in links.streams || links.scope != recordingScope()) return
        returnToUnified = view.back()
        playAddon(link, unified = links)
    }

    private fun leaveVersion(): UnifiedBrowser? {
        val back = returnToUnified ?: return null
        returnToUnified = null
        returnToServer = null
        returnToFolder = null
        returnToCloud = null
        returnToAddon = null
        return back
    }

    private val folderStore = FolderStore(application, folderKey)
    private val folderIo = Dispatchers.IO.limitedParallelism(1)
    private var returnToFolder: FolderBrowser? = null
    private fun folderView() = (state.value as? Screen.Folders)?.takeUnless { it.loading }?.browser
    internal val folders = FolderActions(folderStore, application.contentResolver, ::folderView,
        { if (submission != null && it.notice != null)
            submission?.complete(getApplication<Application>().getString(it.notice))
          else state.value = Screen.Folders(it) }) { back, scan, request ->
        if (back.scope != recordingScope()) return@FolderActions
        val api = client
        val pending = Screen.Folders(back, true, if (scan) 0 else null)
        runAction(pending) {
            // Drain queued checkpoints before reading file details, including on standalone Back.
            withContext(io) { api?.me() }
            val result = try {
                withContext(folderIo) {
                    var last = SystemClock.elapsedRealtime()
                    request { count ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - last >= 300) {
                            last = now
                            pending.scanned.value = count
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { back.copy(notice = when {
                e is SecurityException -> R.string.folder_denied
                else -> R.string.folder_failed
            }) }
            if (api != null) withContext(io) { api.me() }
            Screen.Folders(result)
        }
    }

    internal fun openFolders() {
        val home = state.value as? Screen.Home ?: return
        folders.open(FolderBrowser(home.member, recordingScope() ?: return))
    }

    internal fun folderBack() {
        val visible = state.value as? Screen.Folders ?: return
        action?.cancel()
        if (visible.loading) state.value = Screen.Folders(visible.browser.copy(notice = R.string.folder_cancelled))
        else visible.browser.back()?.let { state.value = Screen.Folders(it) } ?: home()
    }

    private fun catalogPosition(scope:String,local:Long):Long {
        val play=returnToUnified?.playing ?: return local
        val point=catalog.library(scope).position(play) ?: return local
        return (point.seconds.coerceIn(0.0,31536000.0)*1000).toLong()
    }

    internal fun playFile(restart: Boolean = false, resume: Screen.Playing? = null, unified: FolderBrowser? = null) {
        val view = unified ?: if (resume != null && state.value === resume) returnToFolder else folderView()
        val folder = view?.root ?: return
        val file = view.file ?: return
        if (view.scope != recordingScope() || file.directory || view.page?.items?.contains(file) != true) return
        returnToFolder = view
        activeStream?.let(::releasePlayback)
        val api = client
        progress = null
        runAction(Screen.OpeningPlayback) {
            var slot: Int? = null
            try {
                opening.withLock {
                    try {
                        val access = withContext(folderIo) { folderStore.access(view.scope, folder) }
                        val key = file.key(view.scope, folder)
                        val origin = if (access.kind == FolderKind.DAV) providerOrigin(access.address) else null
                        val ms = withContext(io) {
                            if (api != null) slot = if (origin != null) api.reserveServer(origin) else api.reserveFolder()
                            if (restart) 0L else catalogPosition(view.scope,folderStore.positions.position(key))
                        }
                        val resolver = getApplication<Application>().contentResolver
                        val playback = FolderPlayback(access.kind != FolderKind.DEVICE, file, origin) {
                            access.reader(resolver)
                        }
                        val position = Position(ms / 1000.0, 0)
                        val stream = Stream(playback.uri, position, slot).also { it.folder = playback }
                        if (api == null && origin != null) LocalStreams.acquire(stream)
                        activeStream = stream
                        val title = Title(0, file.name, folder.label, "vod", position.seconds, false)
                        progress = ProgressWriter(if (restart) Position(-1.0, 0) else position) {
                            folderStore.positions.record(key, it)
                        }
                        Screen.Playing(stream, title, restart, tracks = resume?.tracks).also {
                            it.addonSubtitle = resume?.addonSubtitle
                            it.speed = resume?.speed ?: 1f
                        }
                    } catch (e: Exception) {
                        val id = slot
                        if (api != null && id != null) withContext(NonCancellable + io) {
                            runCatching { api.releasePlayback(id) }
                        }
                        throw e
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException || e is SessionStorageError || e is ServerError && e.status == 401) throw e
                returnToFolder = null
                Screen.Folders(view.copy(notice = if (e is ServerError && e.status == 409)
                    R.string.playback_limit else R.string.folder_failed))
            }
        }
    }

    private val cloudStore = DebridStore(application, cloudKey).also { store ->
        viewModelScope.launch(io) { store.migrateProfiles() }
    }
    private val cloudTransport = DebridTransport(cloudEndpoint)
    private val cloudIo = Dispatchers.IO.limitedParallelism(1)
    private var returnToCloud: DebridBrowser? = null
    private fun cloudView() = (state.value as? Screen.Debrid)?.takeUnless { it.loading }?.browser
    internal val debrid = DebridActions(cloudStore, cloudTransport, ::cloudView,
        { state.value = Screen.Debrid(it) }) { back, request ->
        if (back.scope != recordingScope()) return@DebridActions
        val api = client
        runAction(Screen.Debrid(back, loading = true)) {
            if (api != null) withContext(io) { api.me() }
            val result = try {
                withContext(cloudIo) { request() }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { back.copy(notice = e.cloudNotice()) }
            if (api != null) withContext(io) { api.me() }
            Screen.Debrid(result)
        }
    }

    internal fun openDebrid() {
        val home = state.value as? Screen.Home ?: return
        debrid.open(DebridBrowser(home.member, recordingScope() ?: return))
    }

    internal fun debridBack() {
        val visible = state.value as? Screen.Debrid ?: return
        action?.cancel()
        if (visible.loading) state.value = Screen.Debrid(visible.browser)
        else visible.browser.back()?.let { state.value = Screen.Debrid(it) } ?: home()
    }

    internal fun selectCloud(profile: CloudProfile, file: CloudItem, focus: Int) {
        val view = cloudView() ?: return
        if (!view.contains(profile, file) || file.folder) return
        showCloudFile(view.copy(selection = CloudSelection(profile, file), focus = focus, notice = null))
    }

    private fun showCloudFile(view: DebridBrowser) {
        val selection = requireNotNull(view.selection)
        runAction(Screen.Debrid(view, loading = true)) {
            val ms = withContext(io) { cloudStore.positions.position(selection.profile.positionKey(view.scope, selection.file)) }
            Screen.Debrid(view.copy(progress = ms))
        }
    }

    internal fun playCloud(restart: Boolean = false, resume: Screen.Playing? = null, unified: DebridBrowser? = null) {
        val view = unified ?: if (resume != null && state.value === resume) returnToCloud else cloudView()
        val selection = view?.selection ?: return
        val (profile, file) = selection
        if (view.scope != recordingScope() || !view.contains(profile, file)) return
        returnToCloud = view
        activeStream?.let(::releasePlayback)
        val api = client
        progress = null
        runAction(Screen.OpeningPlayback) {
            var slot: Int? = null
            try {
                opening.withLock {
                    try {
                        if (api != null) withContext(io) { api.me() }
                        val address = withContext(cloudIo) {
                            cloudStore.api(view.scope, profile, cloudTransport).resolve(file)
                        }
                        val key = profile.positionKey(view.scope, file)
                        val ms = withContext(io) {
                            if (api != null) slot = api.reserveServer(providerOrigin(address))
                            if (restart) 0L else catalogPosition(view.scope,cloudStore.positions.position(key))
                        }
                        val position = Position(ms / 1000.0, 0)
                        val stream = Stream(address, position, slot).also { it.cloud = selection }
                        if (api == null) LocalStreams.acquire(stream)
                        activeStream = stream
                        val title = Title(0, file.name, profile.service.label, "vod", position.seconds, false)
                        progress = ProgressWriter(if (restart) Position(-1.0, 0) else position) {
                            cloudStore.positions.record(key, it)
                        }
                        Screen.Playing(stream, title, restart, tracks = resume?.tracks).also {
                            it.addonSubtitle = resume?.addonSubtitle
                            it.speed = resume?.speed ?: 1f
                        }
                    } catch (e: Exception) {
                        val id = slot
                        if (api != null && id != null) withContext(NonCancellable + io) {
                            runCatching { api.releasePlayback(id) }
                        }
                        throw e
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException || e is SessionStorageError || e is ServerError && e.status == 401) throw e
                returnToCloud = null
                Screen.Debrid(view.copy(notice = if (e is ServerError && e.status == 409)
                    R.string.playback_limit else e.cloudNotice()))
            }
        }
    }

    internal fun addonDirectory()=AddonDirectory(addonStore,requireNotNull(recordingScope()),client)

    private val addonStore = AddonStore(application, addonKey)
    private val addonIo = Dispatchers.IO.limitedParallelism(1)
    private var returnToAddon: AddonBrowser? = null
    internal val addons = AddonActions(addonStore,
        { (state.value as? Screen.Addons)?.takeUnless { it.loading }?.browser },
        { state.value = Screen.Addons(it) },
        preference={ scope -> SourcePreferences(getApplication(),scope).metadata }) { back, request ->
        runAction(Screen.Addons(back, loading = true)) {
            val result = try {
                withContext(addonIo) { request() }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                back.copy(notice = (e as? AddonFailure)?.messageId ?: R.string.addon_invalid)
            }
            Screen.Addons(result)
        }
    }

    internal fun openAddons() {
        val home = state.value as? Screen.Home ?: return
        addons.open(AddonBrowser(home.member, recordingScope() ?: return))
    }

    internal fun addonBack() {
        val visible = state.value as? Screen.Addons ?: return
        action?.cancel()
        if (visible.loading) state.value = Screen.Addons(visible.browser)
        else visible.browser.back()?.let { state.value = Screen.Addons(it) } ?: home()
    }

    internal fun playAddon(link: AddonLink, restart: Boolean = false, resume: Screen.Playing? = null, unified: AddonBrowser? = null) {
        val view = unified ?: if (resume != null && state.value === resume) returnToAddon
            else (state.value as? Screen.Addons)?.takeUnless { it.loading }?.browser
        val video = view?.video ?: return
        val item = view.item ?: return
        if (link.unsupported!=null || link !in view.streams || link.source !in view.active || view.scope != recordingScope()) return
        link.videoId=video.id
        link.videoType=item.type
        val back = view.copy(focus = view.streams.indexOf(link), notice = null)
        returnToAddon = back
        activeStream?.let(::releasePlayback)
        val api = client
        progress = null
        runAction(Screen.OpeningPlayback) {
            var slot: Int? = null
            try {
                opening.withLock {
                    try {
                        val text = resume?.subtitle ?: view.caption?.let { caption ->
                            withContext(addonIo) {
                                caption.readCaption()
                            }
                        }
                        val key = view.key(addonStore)
                        val ms = withContext(io) {
                            if (restart || item.type == "tv") 0L else catalogPosition(view.scope,addonStore.position(key))
                        }
                        val position = Position(ms / 1000.0, 0)
                        val stream=withContext(io) {
                            if(link.selection!=null)requireNotNull(api).managedPlayback(link.selection,position).also { slot=it.playbackId }
                            else {
                                if (api != null) slot = view.service?.let(api::reserveDirect) ?: api.reserveAddon(view, link)
                                Stream(link.url,position,slot).also { it.addon=link }
                            }
                        }
                        stream.addonLink=link
                        if (api == null) LocalStreams.acquire(stream)
                        activeStream = stream
                        val kind = when (item.type) {
                            "tv" -> "tv"
                            "series" -> "episode"
                            else -> "vod"
                        }
                        val title = Title(0, video.name, link.source.name, kind, position.seconds, false)
                        if (title.canResume) progress = ProgressWriter(if (restart) Position(-1.0, 0) else position) {
                            addonStore.record(key, it)
                        }
                        Screen.Playing(stream, title, restart, tracks = resume?.tracks).also {
                            it.subtitle = text
                            it.addonSubtitle = resume?.addonSubtitle
                            it.speed = resume?.speed ?: 1f
                        }
                    } catch (e: Exception) {
                        val id = slot
                        if (api != null && id != null) withContext(NonCancellable + io) {
                            runCatching { api.releasePlayback(id) }
                        }
                        throw e
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException || e is SessionStorageError || e is ServerError && e.status == 401) throw e
                returnToAddon = null
                Screen.Addons(back.copy(notice = when {
                    e is ServerError && e.status == 409 -> R.string.playback_limit
                    e is ServerError && e.status == 403 -> R.string.addon_changed
                    e is AddonFailure -> e.messageId
                    else -> R.string.addon_failed
                }))
            }
        }
    }

    private val serverIo = Dispatchers.IO.limitedParallelism(1)
    private var returnToServer: ServerBrowser? = null
    internal val servers = ServerBrowserActions(serverAccounts, serverIo,
        { (state.value as? Screen.Servers)?.browser },
        { state.value = Screen.Servers(it) }) { back, request ->
        val api = source ?: return@ServerBrowserActions
        runAction(Screen.Servers(back, loading = true)) {
            if (api is Connect) withContext(io) { api.me() }
            val result = request()
            if (api is Connect) withContext(io) { api.me() }
            result
        }
    }

    internal fun directGroups(row:org.json.JSONObject,complete:(Pair<Playlist,DirectLibrary>?)->Unit){
        val member=(state.value as? Screen.Home)?.member ?: return
        val api=client ?:return
        val scope=uiScope
        viewModelScope.launch {
            val result=try{withContext(io) {
                val shelf=directCatalog.open(api,member,row)
                shelf.local.playlists().single().copy(connection=shelf.service.first) to shelf
            }}catch(e:Exception){if(e is CancellationException)throw e;null}
            if(api===client && scope==uiScope)complete(result)
        }
    }

    internal fun browseDirect(row:org.json.JSONObject,force:Boolean=false,guide:Boolean=false) {
        val member=when(val screen=state.value){is Screen.Home->screen.member;is Screen.Timeline->screen.member;else->return}
        val api=client ?: return
        val scope=recordingScope() ?: return
        val id=row.getInt("id")
        if(row.optString("kind") in directCatalogKinds){
            runAction {
                val shelf=withContext(io){directCatalog.open(api,member,row,force)}
                val list=withContext(io){shelf.local.playlists().single()}
                val next=if(guide)GuidePosition(playlist=list.id) else null
                val result=if(next!=null)readGuidePage(shelf,next,shelf.me())
                    else withContext(io){Screen.Library(shelf.me(),shelf.library(Filter()),Filter(),1,api.origin,row.getString("label"))}
                currentCoroutineContext().ensureActive()
                source=shelf
                filter=Filter()
                timeline=next
                guideParent=null
                atHome=false
                cursors.clear()
                resetFocus()
                result
            }
            return
        }
        runAction {
            withContext(serverIo) {
                val account=api.directAccount(row)
                val libraries=account.api.libraries()
                Screen.Servers(ServerBrowser(member,scope,account=account,libraries=libraries))
            }
        }
    }

    internal fun watchDirectServer(view:ServerBrowser,video:ServerVideo,play:CatalogPlay) {
        if(view.scope!=recordingScope() || state.value !is Screen.Home)return
        returnToUnified=UnifiedBrowser(view.member,view.scope,fromCatalog=true,playing=play)
        playServer(video,false,unified=view)
    }

    internal fun mediaServers() {
        val home = state.value as? Screen.Home ?: return
        servers.open(ServerBrowser(home.member, recordingScope() ?: return))
    }

    internal fun serverBack() {
        val visible = state.value as? Screen.Servers ?: return
        action?.cancel()
        if (visible.loading) state.value = Screen.Servers(visible.browser)
        else if(visible.browser.account?.service!=null && visible.browser.library==null) home()
        else visible.browser.back()?.let { state.value = Screen.Servers(it) } ?: home()
    }

    internal fun playServer(video: ServerVideo, transcode: Boolean, restart: Boolean = false,
                            resume: Screen.Playing? = null, unified: ServerBrowser? = null) {
        val view = unified ?: if (resume != null && state.value === resume) returnToServer
            else (state.value as? Screen.Servers)?.browser
        val account = view?.account ?: return
        val library = view.library ?: return
        if (view.scope != recordingScope() || view.rows?.videos?.none {
                it.id == video.id && it.name == video.name && it.episode == video.episode
            } != false) return
        val back = view.copy(selected = video.id, notice = null)
        returnToServer = back
        activeStream?.let(::releasePlayback)
        val api = client
        progress = null
        runAction(Screen.OpeningPlayback) {
            var slot: Int? = null
            var opened: ServerPlayback? = null
            try {
                opening.withLock {
                    try {
                        if (api != null) withContext(io) { slot = account.service?.let(api::reserveDirect) ?: api.reserveServer(account.origin) }
                        val remote = withContext(serverIo) {
                            account.api.resolve(library, video.id, transcode, video.selectedCut).also { opened = it }
                        }
                        val old = resume?.stream?.external
                        val start = when {
                            restart || old?.finished == true -> 0L
                            old != null && old.started -> old.position
                            else -> withContext(io) { catalogPosition(view.scope,remote.video.ms) }
                        }
                        remote.position = start
                        val stream = Stream(remote.url, Position(start / 1000.0, 0), slot).also { it.external = remote }
                        if (api == null) LocalStreams.acquire(stream)
                        else if(account.service!=null)withContext(io){stream.renew(api)}
                        activeStream = stream
                        Screen.Playing(stream, remote.video.title(), restart, tracks = resume?.tracks).also {
                            it.addonSubtitle = resume?.addonSubtitle
                            it.speed = resume?.speed ?: 1f
                        }
                    } catch (e: Exception) {
                        val id = slot
                        if (api != null && id != null) withContext(NonCancellable + io) {
                            runCatching { api.releasePlayback(id) }
                        }
                        opened?.let { serverIo.dispatch(EmptyCoroutineContext) { runCatching { it.close() } } }
                        throw e
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is SessionStorageError || e is ServerError && e.status == 401) throw e
                returnToServer = null
                Screen.Servers(when {
                    e is MediaDenied -> back.denied()
                    e is ServerError && e.status == 409 -> back.copy(notice = R.string.playback_limit)
                    else -> back.copy(notice = R.string.media_failed)
                })
            }
        }
    }

    internal fun serverReport(playing: Screen.Playing, event: ServerEvent, ms: Long, duration: Long) {
        val remote = playing.stream.external ?: return
        if (state.value !== playing || activeStream !== playing.stream || ms < 0 || remote.finished) return
        if (event == ServerEvent.START) remote.started = true
        if (!remote.started) return
        remote.position = ms
        remote.finished = event == ServerEvent.STOP
        val length = if (duration > 0) duration else remote.video.duration
        rememberPlayback(playing,if(playing.finished) 0 else ms,length,playing.finished)
        viewModelScope.launch {
            try {
                withContext(serverIo) {
                    val positions=remote.server.account.positions
                    if(positions!=null) {
                        if(event!=ServerEvent.START)positions.report(remote.video.id,ms,playing.finished)
                        if(remote.server.account.providerProgress)runCatching {remote.report(event,ms,length)}
                    } else remote.report(event, ms, length)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if(remote.server.account.positions!=null && transientFailure(e))return@launch
                if (state.value === playing && activeStream === playing.stream) serverFailure(playing.stream, e)
            }
        }
    }

    private fun serverFailure(stream: Stream, error: Exception) {
        val view = returnToServer ?: return
        releasePlayback(stream)
        returnToServer = null
        leaveVersion()?.let {
            state.value = Screen.Unified(it.copy(notice = R.string.version_unavailable))
            return
        }
        state.value = Screen.Servers(if (error is MediaDenied) view.denied()
            else view.copy(notice = R.string.media_failed))
    }

    fun reload() {
        partyOpening?.close()
        partyOpening = null
        leaveVersion()?.let { back ->
            action?.cancel()
            activeStream?.let(::releasePlayback)
            progress = null
            if(back.fromCatalog) home() else state.value = Screen.Unified(back)
            return
        }
        returnToFolder?.let { back ->
            action?.cancel()
            activeStream?.let(::releasePlayback)
            returnToFolder = null
            progress = null
            folders.details(back)
            return
        }
        returnToCloud?.let { back ->
            action?.cancel()
            activeStream?.let(::releasePlayback)
            returnToCloud = null
            progress = null
            showCloudFile(back)
            return
        }
        returnToAddon?.let { back ->
            action?.cancel()
            activeStream?.let(::releasePlayback)
            returnToAddon = null
            progress = null
            runAction(Screen.Addons(back, loading = true)) {
                val ms = withContext(io) { addonStore.position(back.key(addonStore)) }
                Screen.Addons(back.copy(progress = ms))
            }
            return
        }
        returnToServer?.let { back ->
            activeStream?.let(::releasePlayback)
            returnToServer = null
            state.value = Screen.Servers(back)
            servers.refresh()
            return
        }
        cancelChannelLookup()
        channels = LiveChannels()
        activeStream?.let(::releasePlayback)
        progress = null
        val api = source
        if (api == null) state.value = Screen.Welcome()
        else runAction { load(api) }
    }

    // A result from a previous login must never be sent to a different server.
    fun startPick(target: PlaylistTarget? = null): Boolean {
        val member = when (val visible = state.value) {
            is Screen.Home -> visible.member
            is Screen.Library -> visible.member
            is Screen.Playlists -> visible.member
            else -> return false
        }
        if (!member.canImport || picker != null) return false
        if (target!=null && state.value !is Screen.Playlists) return false
        picker = Pick(source ?: return false, target)
        return true
    }

    fun finishPick(open: (() -> InputStream?)?) {
        val pick = picker ?: return
        picker = null
        val api = pick.source
        if (api !== source) return
        if (pick.target != null) {
            if (open != null) publishPlaylist(pick.target, file = open)
            return
        }
        if (open == null) {
            reload()
            return
        }
        runAction(Screen.Importing()) {
            val result = withContext(io) {
                if (!api.me().canImport) throw ServerError(403)
                ensureActive()
                requireNotNull(open()).use { input ->
                    api.importPlaylist(input, { count ->
                        if (count % 1000 == 0) {
                            val current = state.value
                            if (current is Screen.Importing) state.compareAndSet(current, Screen.Importing(count))
                        }
                    }) { ensureActive() }
                }
            }
            scopedList = null
            filter = Filter()
            cursors.clear()
            resetFocus()
            Screen.Imported(result)
        }
    }

    private fun links(api: LibrarySource, member: Member) =
        PlaylistLinks(getApplication(), api.origin, member.storageId, playlistKey)

    private fun managePlaylists(
        focusId: Int?, importing: Boolean = false, guide: Boolean = false,
        success: Int? = null,
        change: suspend (LibrarySource, PlaylistLinks, String) -> ImportSummary? = { _, _, _ -> null }
    ) {
        val api = source ?: return
        runAction(if (importing) Screen.Importing(named = true, guide = guide) else Screen.Working) {
            withContext(io) {
                val member = api.me()
                if (!member.canImport && (!member.canEdit || importing)) throw ServerError(403)
                val links = links(api, member)
                val scope = libraryScope(api.origin, member)
                var notice: Int? = null
                val result = try {
                    change(api, links, scope)
                } catch (e: ServerError) {
                    if (e.status != 409) throw e
                    notice = R.string.playlist_stale
                    null
                }
                val candidates = links.snapshot()
                val rows = refresh.decorate(scope, links.list(api.playlists(), candidates))
                Screen.Playlists(member, api.origin, rows, focusId, result, notice ?: success, guide)
            }
        }
    }

    fun playlists() {
        provider = null
        managePlaylists(null)
    }

    fun editPlaylistOrder(row: Playlist? = null) {
        val lists = state.value as? Screen.Playlists ?: return
        val visible = lists.visibleRows
        if (!lists.member.canImport || visible.size < 2 || row != null && row !in visible) return
        if (lists.rows.size > MAX_ORDER_SIZE) {
            state.value = lists.copy(notice = R.string.order_limit)
            return
        }
        val index = visible.indexOfFirst { it.id == (row?.id ?: lists.focusId) }.coerceAtLeast(0)
        state.value = Screen.PlaylistOrder(lists, OrderDraft(visible, index, row != null))
    }

    fun cancelPlaylistOrder() {
        val editor = state.value as? Screen.PlaylistOrder ?: return
        state.value = editor.lists.copy(focusId = editor.draft.selectedId)
    }

    fun savePlaylistOrder() {
        val editor = state.value as? Screen.PlaylistOrder ?: return
        val draft = editor.draft
        if (!editor.lists.member.canImport || draft.moving || !draft.changed) return
        val expected = editor.lists.rows.map { it.id }
        val order = editor.lists.orderedIds(draft.rows)
        managePlaylists(draft.selectedId, success = R.string.order_saved) { api, _, _ ->
            api.reorderPlaylists(expected, order)
            null
        }
    }

    fun openPlaylist(row: Playlist) {
        if (!row.enabled || (state.value as? Screen.Playlists)?.rows?.contains(row) != true) return
        scopedList = row
        search("", "")
    }

    fun libraryBack() {
        if (previous()) return
        val row = scopedList ?: return home()
        scopedList = null
        atHome = true
        managePlaylists(row.id)
    }

    private fun providerRequest(back: Screen, load: suspend () -> Screen) {
        runAction(Screen.Connecting(back)) {
            try {
                load()
            } catch (e: Exception) {
                if (e is CancellationException || e is ServerError || e is SessionStorageError) throw e
                val notice = when (e) {
                    is ProviderExpired -> R.string.provider_expired
                    is ProviderDenied -> R.string.provider_denied
                    else -> R.string.provider_error
                }
                when (back) {
                    is Screen.Provider -> back.copy(notice = notice)
                    is Screen.Playlists -> back.copy(notice = notice, result = null)
                    else -> throw e
                }
            }
        }
    }

    internal fun testProvider(account: CatalogAccount? = null, saved: Playlist? = null) {
        val lists = state.value as? Screen.Playlists ?: return
        val api = source ?: return
        if (saved != null && (!(saved.xtream || saved.portal) || saved !in lists.rows)) return
        providerRequest(lists) { connectedProvider(lists,api,account,saved) }
    }

    internal suspend fun connectProvider(account:CatalogAccount) {
        val lists = state.value as? Screen.Playlists ?: return
        val api = source ?: return
        val next=connectedProvider(lists,api,account,null)
        if(state.value===lists && source===api) state.value=next
    }

    private suspend fun connectedProvider(lists:Screen.Playlists,api:LibrarySource,
            account:CatalogAccount?,saved:Playlist?):Screen.Provider {
            val connected = withContext(io) {
                val member = api.me()
                if (!member.canImport) throw ServerError(403)
                val login = account ?: links(api, member).account(requireNotNull(saved), fresh = true).first
                login.test()
                login
            }
            val app = getApplication<Application>()
            if (connected is Portal) {
                val root = Choice(Catalog.LIVE, app.getString(R.string.portal))
                val options = withContext(io) { connected.browse(root, 0) { ensureActive() } }
                provider = connected
                return Screen.Provider(lists, root, options, portal = true)
            }
            provider = connected

            return Screen.Provider(lists, null, Choices(listOf(
                Choice(Catalog.LIVE, app.getString(R.string.live_tv)),
                Choice(Catalog.MOVIES, app.getString(R.string.movies)),
                Choice(Catalog.SERIES, app.getString(R.string.tv_series)),
                Choice(Catalog.RADIO, app.getString(R.string.radio))
            )))
    }

    fun browseProvider(item: Choice, page: Int = 0) {
        val current = state.value as? Screen.Provider ?: return
        val account = provider ?: return
        val paging = item == current.parent
        if (!paging && item !in current.options.rows) return
        val focus = current.options.rows.indexOf(item).coerceAtLeast(0)
        val back = if (paging) current else current.copy(focus = focus, notice = null)
        providerRequest(back) {
            val options = withContext(io) { account.browse(item, page) { ensureActive() } }
            Screen.Provider(current.lists, item, options, page, if (paging) current.previous else back,
                portal = current.portal)
        }
    }

    fun providerBack() {
        when (val current = state.value) {
            is Screen.Connecting -> {
                action?.cancel()
                state.value = current.back
            }
            is Screen.Provider -> {
                if (current.previous == null) playlists() else state.value = current.previous
            }
            else -> Unit
        }
    }

    internal fun importProvider(name: String, parts: Int) {
        val current = state.value as? Screen.Provider ?: return
        val account = provider ?: return
        require(parts in 1..15 && playlistName.matches(name))
        if (submission == null) provider = null
        importSource(PlaylistTarget(name, parts=if(current.portal) 1 else parts),null,null,
            account to Choice(Catalog.LIVE,name,"all",parts))
    }

    internal fun changeParts(row: Playlist, parts: Int) {
        val shown = state.value as? Screen.Playlists ?: return
        if (row !in shown.rows || parts !in 1..15) return
        importSource(PlaylistTarget(row.name,row,parts=parts),null,null,null,expand=true)
    }

    internal suspend fun sourceGroups(row: Playlist,kind: String,query: String,offset: Int,
        change: Pair<String?,Boolean>? = null,revision: Int = row.revision,move:Pair<String,String>?=null,direct:DirectLibrary?=null): GroupChoices {
        if(direct!=null) {
            if(direct.remote!==client || direct.me().profileId!=client?.session?.selected)throw ServerError(403)
            return withContext(io){
                direct.layout.change(row,revision,kind,change,move)
                direct.local.sections(row.id,kind,query,offset)
            }
        }
        val shown = state.value as? Screen.Playlists ?: throw CancellationException()
        val api = source ?: throw CancellationException()
        if(!(if(row.connection==null)shown.member.canImport else shown.member.canEdit)) throw ServerError(403)
        if(shown.rows.none { it.id==row.id && it.handle==row.handle }) throw ServerError(409)
        return withContext(io) {
            if(move!=null)(api as Connect).moveGroup(row.id,revision,kind,move.first,move.second)
            if (change != null) {
                api.chooseGroup(row.id,revision,kind,change.first,change.second)
                refresh.advance(libraryScope(api.origin,shown.member),row.id,revision)
            }
            api.sections(row.id,kind,query,offset)
        }
    }

    fun addSelection(choice: Choice, name: String) {
        val current = state.value as? Screen.Provider ?: return
        val account = provider ?: return
        if (!choice.importable || choice !in current.options.rows || !playlistName.matches(name)) return
        if (submission == null) provider = null
        importSource(PlaylistTarget(name), null, null, account to choice)
    }

    fun scheduleRefresh(row: Playlist, xml: Boolean, hours: Int, clock: ClockSchedule?=null) {
        val shown = state.value as? Screen.Playlists ?: return
        if (!shown.member.canImport || row !in shown.rows || hours !in 0..24) return
        if (if (xml) row.guideRefresh == null else !row.linked) return
        if (hours == 0) {
            val scope = libraryScope(shown.origin, shown.member)
            runAction {
                withContext(io) {
                    refresh.configure(scope, row, xml, 0)
                    shareRefresh(scope,row.id)
                    shown.copy(rows = refresh.decorate(scope, shown.rows), focusId = row.id, result = null)
                }
            }
            return
        }
        managePlaylists(row.id) { api, _, scope ->
            if (api.playlists().none { it.id == row.id && it.enabled && it.revision == row.revision &&
                    it.handle == row.handle }) throw ServerError(409)
            refresh.configure(scope, row, xml, hours,clock=clock)
            shareRefresh(scope,row.id)
            null
        }
    }

    private fun shareRefresh(scope:String,id:Int) {
        val plan=refresh.read("$scope:$id")
        queuePreference("refresh:$id",org.json.JSONObject().put("playlist",plan?.playlist?.hours ?: 0)
            .put("guide",plan?.guide?.hours ?: 0)
            .put("schedule",plan?.playlist?.schedule?.json())
            .put("guideSchedule",plan?.guide?.schedule?.json()))
    }

    fun changePlaylist(row: Playlist, name: String?, enabled: Boolean) {
        if ((state.value as? Screen.Playlists)?.rows?.contains(row) != true) return
        managePlaylists(row.id) { api, _, scope ->
            api.changePlaylist(row, name, enabled)
            refresh.advance(scope, row.id, row.revision, enabled = enabled, remove = name == null)
            null
        }
    }

    fun publishPlaylist(target: PlaylistTarget, url: String? = null, file: (() -> InputStream?)? = null) {
        val shown = state.value as? Screen.Playlists ?: return
        val row = target.previous
        if (row != null && !shown.rows.contains(row)) return
        importSource(target, url, file, null)
    }

    private fun importSource(target: PlaylistTarget, url: String?, file: (() -> InputStream?)?,
                             selected: Pair<CatalogAccount, Choice>?, expand: Boolean = false) {
        val row = target.previous
        managePlaylists(row?.id, importing = true, guide = target.guide) { api, links, scope ->
            publishSource(api,links,scope,target,url,file,selected,expand)
        }
    }

    internal suspend fun importUrl(target:PlaylistTarget,url:String) {
        val lists=state.value as? Screen.Playlists ?: return
        val api=source ?: return
        require(target.previous==null || target.previous in lists.rows)
        val next=withContext(io) {
            val member=api.me()
            if(!member.canImport) throw ServerError(403)
            val links=links(api,member)
            val scope=libraryScope(api.origin,member)
            val result=publishSource(api,links,scope,target,url,null,null,false)
            val snapshot=links.snapshot()
            val rows=refresh.decorate(scope,links.list(api.playlists(),snapshot))
            Screen.Playlists(member,api.origin,rows,target.previous?.id,result)
        }
        if(state.value===lists && source===api) state.value=next
    }

    private suspend fun publishSource(api:LibrarySource,links:PlaylistLinks,scope:String,target:PlaylistTarget,
        url:String?,file:(()->InputStream?)?,selected:Pair<CatalogAccount,Choice>?,expand:Boolean):ImportSummary {
            val row=target.previous
            val job = kotlinx.coroutines.currentCoroutineContext()
            fun report(count: Int) {
                if (count % 1000 == 0) {
                    val current = state.value
                    if (current is Screen.Importing) state.compareAndSet(current, current.copy(committed = count))
                }
            }
            if (target.guide) {
                requireNotNull(row)
                val saved = if (url == null && file == null)
                    refresh.read("$scope:${row.id}")?.takeIf { it.matches(row) } ?: throw ServerError(409)
                    else null
                fun guide(input: InputStream) = api.importGuide(row, input, ::report,
                    { job.ensureActive() }, saved?.keep ?: target.keepUnmatched, saved?.discovered==true)
                val result = if (file != null) requireNotNull(file()).use(::guide)
                    else downloadPlaylist(url ?: refresh.guideUrl(requireNotNull(saved)), ::guide)
                if (saved != null) refresh.finish(saved, true, RefreshResult.UPDATED, refreshTime())
                else refresh.importedGuide(scope, row, url, target.keepUnmatched)
                return result
            }

            val isPortal = selected?.first is Portal || (row?.portal == true && url == null && file == null)
            var guideUrl: String? = null
            fun publish(input: InputStream): Published {
                val reader = input.buffered(32768)
                if (target.parts.includes("live") && !isPortal && selected==null && row?.xtream!=true) {
                    reader.mark(32768)
                    val header = String(reader.readNBytesCompat(16384)).substringBefore('\n')
                    reader.reset()
                    guideUrl=guideFromHeader(header)
                }
                return api.publish(target.copy(portal = isPortal, replayCache = if (selected == null) getApplication<Application>().cacheDir else null), reader, ::report) { job.ensureActive() }
            }
            val result = when {
                file != null -> requireNotNull(file()).use(::publish)
                selected != null || isPortal || (row?.xtream == true && url == null) -> {
                    val (account, original) = selected ?: links.account(requireNotNull(row))
                    val choice = if (expand) Choice(Catalog.LIVE,target.name,"all",target.parts) else original
                    if (account is Xtream && choice.kind==Catalog.LIVE && target.parts.includes("live")) guideUrl = account.guideUrl
                    if (selected == null) account.test()
                    account.playlist(choice, { job.ensureActive() }, ::publish).also {
                        links.save(it.handle, account.serialized(choice), xtream = !isPortal, portal = isPortal)
                    }
                }
                else -> {
                    val link = url ?: links.read(requireNotNull(row).handle)
                    downloadPlaylist(link, ::publish).also { links.save(it.handle, link) }
                }
            }

            if (row != null) refresh.advance(scope, row.id, row.revision, handle = result.handle,
                remove = url != null || file != null)
            val fresh=api.playlists().singleOrNull { it.handle==result.handle }
            if(fresh!=null && file==null) refresh.published(scope,fresh)
            if (guideUrl!=null && (row==null || row.guideRefresh==null || url!=null || file!=null)) {
                if(fresh!=null && fresh.enabled && !fresh.radioOnly) {
                    try {
                        refresh.queueGuide(scope,fresh,requireNotNull(guideUrl))
                        syncGuide(api,scope,fresh.id)
                    } catch (_:Exception) {
                        job.ensureActive()
                        withContext(Dispatchers.Main) {
                            Toast.makeText(getApplication(),"Playlist saved. Check guide settings.",Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            return result.result
    }

    fun cancelImport() {
        val importing = state.value as? Screen.Importing ?: return
        action?.cancel()
        state.value = Screen.Problem(if (importing.named) R.string.named_cancelled else R.string.import_cancelled)
    }

    // Update only the results while the IME owns the editor. readMore checks
    // both the active screen and the source again after the asynchronous read.
    internal suspend fun filterLibrary(screen: Screen.Library, query: String, notice: () -> Unit = {}) {
        val next = screen.filter.copy(query = query, after = 0)
        val page = whileIndexing(notice) { readMore(screen) { it.library(next) } }
        filter = next
        cursors.clear()
        resetFocus()
        screen.filter = next
        screen.page = page
        screen.pageNumber = 1
        screen.pageStarts.clear()
        screen.pageStarts[0] = 0
    }

    fun search(kind: String, query: String) = openResults(Filter(kind,query.trim(),playlist=scopedList?.id))

    private fun openResults(request: Filter) {
        atHome = false
        cursors.clear()
        filter = request
        resetFocus()
        reload()
    }

    fun next(after: Int) {
        cursors.add(filter.after)
        filter = filter.copy(after = after)
        resetFocus()
        reload()
    }

    fun previous(): Boolean {
        if (cursors.isEmpty()) return false
        filter = filter.copy(after = cursors.removeAt(cursors.lastIndex))
        resetFocus()
        reload()
        return true
    }

    private fun queueOnDisconnect(api:LibrarySource,error:java.io.IOException,name:String,value:Any) {
        if(api !is Connect || !api.supportsSync || error is SessionStorageError ||
            (error is ServerError && error.status<500 && error.status!=429))throw error
        catalog.library(requireNotNull(api.recordingScope)).journal.edit(name,value)
        syncNow()
    }

    private fun savePosition(api:LibrarySource,id:Int,point:Position):Position = try {
        api.save(id,point)
    } catch(e:java.io.IOException) {
        queueOnDisconnect(api,e,"progress:$id",org.json.JSONObject().put("seconds",point.seconds)
            .put("revision",point.revision).put("watched",point.watched))
        point
    }

    fun favorite(item: Title) = update { api ->
        try { api.favorite(item.id,!item.favorite) }
        catch(e:java.io.IOException) { queueOnDisconnect(api,e,"favorite:${item.id}",!item.favorite) }
    }
    fun toggleWatched(item: Title) {
        val revision = item.revision ?: return
        if (!item.canResume) return
        val scope=recordingScope()
        fun change(api: LibrarySource) {
            val saved = savePosition(api,item.id,Position(0.0,revision,!item.watched))
            if (scope!=null && api !is DirectLibrary) {
                tvChannels.progress(scope,item,saved)
                val index=catalog.library(scope)
                index.linked(item.id)?.let { play -> index.mark(listOf(play),saved.watched);syncNow() }
            }
        }
        val view = unifiedView()
        if (view == null) update(::change)
        else unifiedRequest(view) { api,_ -> change(api); view }
    }

    fun theme(value:String?,device:Boolean) {
        val visible=state.value as? Screen.Home
        if(visible!=null && !device && client?.supportsSync==true && !visible.member.managed) {
            queuePreference("theme",value)
            val m=visible.member
            state.value=visible.copy(member=m.copy(preferredTheme=value,theme=m.deviceTheme ?: value ?: m.groupTheme ?: m.defaultTheme ?: "dark"))
        } else update { it.setTheme(value,device) }
    }

    private fun update(change: (LibrarySource) -> Unit) {
        val api = source ?: return
        runAction {
            withContext(io) { change(api) }
            load(api)
        }
    }

    fun issueCode() {
        val api = client ?: return
        val previous = when (val visible = state.value) {
            is Screen.Devices -> visible.takeUnless { it.reviewing } ?: return
            is Screen.Pairing -> visible.previous
            else -> return
        }
        runAction(Screen.Issuing(previous)) {
            val deadline = SystemClock.elapsedRealtime() + 120_000L
            val code = withContext(io) { api.issueCode() }
            Screen.Pairing(previous, api.session.origin, code, deadline)
        }
    }

    fun hideCode(notice: Int = R.string.code_hidden) {
        val previous = when (val visible = state.value) {
            is Screen.Pairing -> visible.previous
            is Screen.Issuing -> visible.previous
            else -> return
        }
        action?.cancel()
        state.value = previous.copy(notice = notice)
    }

    fun cancelCode() {
        val api = client ?: return
        val shown = state.value as? Screen.Pairing ?: return
        runAction(Screen.Issuing(shown.previous)) {
            val cancelled = try {
                withContext(io) { api.cancelCode(shown.code) }
            } catch (e: java.io.IOException) {
                if (e is SessionStorageError || (e is ServerError && e.status == 401)) throw e
                return@runAction shown.previous.copy(notice = R.string.cancel_unknown)
            }
            shown.previous.copy(notice = if (cancelled) R.string.code_cancelled else R.string.code_inactive)
        }
    }

    fun devices() = loadDevices()

    fun devicesBack() {
        val shown = state.value as? Screen.Devices ?: return
        if (shown.reviewing) state.value = shown.copy(reviewing = false) else reload()
    }

    fun reviewOthers(shown: Screen.Devices) {
        if (state.value !== shown || shown.reviewing || shown.review == null) return
        state.value = shown.copy(reviewing = true, notice = null, focusId = null)
    }

    fun signOutOthers(shown: Screen.Devices) {
        if (state.value !== shown || !shown.reviewing) return
        val review = shown.review ?: return
        loadDevices { api ->
            api.signOutOthers(review)
            R.string.others_signed_out
        }
    }

    fun changeDevice(device: Device, action: DeviceAction) = loadDevices(device) { api ->
        api.changeDevice(device, action)
        if (action == DeviceAction.STOP) R.string.slots_released else R.string.device_revoked
    }

    fun renameDevice(device: Device, name: String?) = loadDevices(device) { api ->
        api.renameDevice(device.id, name)
        if (name == null) R.string.name_cleared else R.string.name_saved
    }

    private fun loadDevices(device: Device? = null, change: ((Connect) -> Int)? = null) {
        val api = client ?: return
        if (device != null) {
            val shown = state.value as? Screen.Devices ?: return
            if (shown.reviewing || device !in shown.rows) return
        }

        val member = when (val visible = state.value) {
            is Screen.Library -> visible.member
            is Screen.Home -> visible.member
            is Screen.Devices -> visible.member
            else -> return
        }
        runAction {
            withContext(io) {
                val notice = try {
                    change?.invoke(api)
                } catch (e: ServerError) {
                    if (e.status != 409 && e.status != 404) throw e
                    R.string.devices_changed
                }
                Screen.Devices(member, api.devices(), notice, device?.id)
            }
        }
    }

    fun direct(url: String) {
        if (source != null || state.value !is Screen.Welcome) return
        localPosition = 0L
        val stream = Stream(playbackUrl(url), Position(0.0, 0))
        try {
            LocalStreams.acquire(stream)
        } catch (_: ServerError) {
            state.value = Screen.Welcome(R.string.playback_limit)
            return
        }
        activeStream = stream
        state.value = Screen.Playing(stream, null)
    }

    internal val bufferedPause get()=client?.bufferedPause==true
    internal suspend fun pauseStream(playing:Screen.Playing,paused:Boolean) {
        val api=client ?: throw ServerError(401)
        val stream=playing.stream
        check(activeStream===stream && state.value===playing)
        withContext(io) {
            val before=android.os.SystemClock.elapsedRealtime()
            api.pauseStream(requireNotNull(stream.playbackId),paused)
            stream.authorizedUntil=before+45000
        }
    }

    fun releasePlayback(stream: Stream) {
        when (stream) {
            activeStream -> {
                secondStream?.let(::releasePlayback)
                activeStream = null
            }
            secondStream -> secondStream = null
            else -> return
        }
        LocalStreams.release(stream)
        stream.external?.let { remote ->
            serverIo.dispatch(EmptyCoroutineContext) { runCatching { remote.close() } }
        }
        val api = client ?: return
        val id = stream.playbackId ?: return
        // Queue before the next start and let teardown finish even when the
        // activity closes and viewModelScope is cancelled. Lost releases expire.
        io.dispatch(EmptyCoroutineContext) { runCatching { api.releasePlayback(id) } }
    }

    internal fun cancelChannelLookup() {
        lookupChannel?.cancel()
        lookupChannel = null
        channelSteps = 0
    }

    internal fun stopPlayer() {
        cancelChannelLookup()
        activeStream?.let(::releasePlayback)
        // Cancel only pending starts. openStream releases a slot granted before cancellation.
        when (val visible = state.value) {
            is Screen.Unified -> if (visible.opening) unifiedBack()
            Screen.OpeningPlayback -> reload()
            is Screen.Tuning -> if (visible.error == null) reload()
            else -> Unit
        }
    }

    internal fun hasLast(item: Title) = channels.lastFrom(item.id) != null || style.optString("lastAction")=="History"

    internal val liveTitle: Title?
        get() = when (val visible = state.value) {
            is Screen.Playing -> visible.title?.takeIf { it.kind == "live" }
            is Screen.Tuning -> visible.title
            else -> null
        }

    internal fun liveScope() = timeline?.request ?: GuidePosition(playlist = scopedList?.id,
        favorites = !atHome && filter.kind == "favorites").request

    internal suspend fun channelInfo(playing: Screen.Playing): Title? {
        val id = playing.title?.id ?: return null
        return readLiveGuide(playing) { api, request -> api.channelInfo(request, id) }
    }

    private suspend fun <T> readLiveGuide(playing: Screen.Playing, read: (LibrarySource, GuideRequest) -> T): T? {
        val api = source ?: return null
        if (state.value !== playing || playing.title?.kind != "live") return null
        val request = liveScope().copy(start = System.currentTimeMillis() / 1000, nowNext = true)
        return try {
            withContext(io) { read(api, request) }.takeIf { state.value === playing }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (state.value === playing && (e is SessionStorageError || e is ServerError && e.status == 401))
                handle(e)
            null
        }
    }

    // Browsing never replaces Screen.Playing. Reads belong to the panel's lifetime.
    internal suspend fun miniGuidePage(playing: Screen.Playing, after: Int? = null,
                                       anchor: Int? = if (after == null) playing.title?.id else null,
                                       selection:GuideRequest?=null): Page? {
        return readLiveGuide(playing) { api, request ->
            api.timeline((selection ?: request).copy(start=request.start,nowNext=true,after = after ?: 0, anchor = anchor))
        }
    }

    internal suspend fun selectLiveChannel(playing: Screen.Playing, id: Int, selection:GuideRequest?=null): Boolean {
        if (state.value !== playing || playing.title?.kind != "live") return false
        if (playing.title.id == id) return true
        // A refresh, group edit or hide may have removed the selected row while browsing.
        val page = miniGuidePage(playing, anchor = id,selection=selection) ?: return false
        val match = page.items.firstOrNull()?.takeIf { it.id == id } ?: return false
        if (selection != null) timeline = selection.atChannel(id)
        play(match)
        return true
    }

    // A null notice means the number was accepted. Keep the current reservation
    // until the exact, visible channel has been resolved in the player's scope.
    internal suspend fun tuneNumber(playing: Screen.Playing, number: Int): Int? {
        if (number !in 1..999999) return R.string.tune_invalid
        val api = source ?: return R.string.channel_lookup_failed
        if (state.value !== playing || playing.title?.kind != "live") return R.string.channel_lookup_failed
        val scope = liveScope()
        val target = try {
            withContext(io) { api.channelByNumber(scope, number) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (state.value === playing && (e is SessionStorageError || e is ServerError && e.status == 401))
                handle(e)
            return if (e is ServerError && e.status == 404) R.string.tune_upgrade else R.string.channel_lookup_failed
        }
        if (state.value !== playing) return R.string.channel_lookup_failed
        if (target?.kind != "live") return R.string.tune_missing
        if (target.id != playing.title.id) play(target)
        return null
    }

    internal fun switchChannel(command: ChannelAction) {
        val api = source ?: return
        val item = liveTitle ?: return

        val prefs=style
        val last = command == ChannelAction.LAST
        val history=last && prefs.optString("lastAction")=="History"
        val anchor=if(last && !history)channels.lastFrom(item.id) ?: return else item.id
        val scope = liveScope()
        val steps = if (last) 0 else (channelSteps + command.step*(if(prefs.optBoolean("reverse"))-1 else 1)).coerceIn(1 - GUIDE_ROWS, GUIDE_ROWS - 1)
        cancelChannelLookup()
        if (!last && steps == 0) return
        channelSteps = steps
        lookupChannel = viewModelScope.launch {
            if (!last) delay(170)
            val target = try {
                withContext(io) {
                    if(history)api.home().liveHistory.firstNotNullOfOrNull { candidate ->
                        if(candidate.id==item.id)null else scope.channelTarget(candidate.id,0,api::timeline)
                    } else scope.channelTarget(anchor,steps,api::timeline) ?: if(!last && prefs.optBoolean("wrap") &&
                        scope.channelTarget(anchor,0,api::timeline)!=null) {
                        val edge=scope.copy(anchor=null,after=0,nowNext=true,start=System.currentTimeMillis()/1000)
                        if(steps>0)api.timeline(edge).items.firstOrNull()
                        else api.timeline(edge.copy(after=Int.MAX_VALUE)).previous?.let { api.timeline(edge.copy(after=it)).items.lastOrNull() }
                    } else null
                }
            } catch (e: Exception) {
                ensureActive()
                if (liveTitle !== item) return@launch
                channelSteps = 0
                if (e is SessionStorageError || e is ServerError && e.status == 401) handle(e)
                else channelNotice(R.string.channel_lookup_failed)
                return@launch
            }
            if (liveTitle !== item) return@launch
            channelSteps = 0
            lookupChannel = null
            if (target != null) start(target,false,quietTune=!last) else channelNotice(R.string.channel_boundary)
        }
    }

    private fun channelNotice(message: Int) {
        android.widget.Toast.makeText(getApplication(), message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun backupKey(id: Int): String? {
        val scope = if (standalone) localScope else client?.accountScope ?: return null
        return "backup:$scope:$id"
    }

    private val backups = application.getSharedPreferences("live-backups", android.content.Context.MODE_PRIVATE)

    internal fun backup(playing: Screen.Playing): Int? {
        val key = backupKey(playing.title?.id ?: return null) ?: return null
        if(client?.profile?.has("profileId")==true)return style.optJSONObject("backupChannels")?.optJSONObject(playing.title.id.toString())?.optInt("id")?.takeIf { it>0 }
        return backups.getInt(key, 0).takeIf { it > 0 }
    }

    private fun GuideRequest.atChannel(id: Int) = GuidePosition(playlist = playlist, group = group,
        favorites = favorites, channel = id, anchor = id)

    // No saved scope means the original guide, including backups from older builds.
    // Zero is an explicit choice of all playlists, independent of the primary filter.
    internal fun backupSelection(playing: Screen.Playing): GuideRequest? {
        val key = backupKey(playing.title?.id ?: return null) ?: return null
        if(client?.profile?.has("profileId")==true){
            val entry=style.optJSONObject("backupChannels")?.optJSONObject(playing.title.id.toString()) ?: return null
            if(!entry.has("playlist"))return null
            return GuideRequest(System.currentTimeMillis()/1000,playlist=entry.optInt("playlist").takeIf {it>0},
                group=entry.optString("group").takeIf {it.isNotBlank()},favorites=entry.optBoolean("favorites"))
        }
        val playlist = backups.getInt("$key:playlist", -1)
        if (playlist < 0) return null
        return GuideRequest(System.currentTimeMillis() / 1000, playlist = playlist.takeIf { it > 0 },
            group = backups.getString("$key:group", null), favorites = backups.getBoolean("$key:favorites", false))
    }

    internal suspend fun chooseBackup(playing: Screen.Playing, id: Int, selection: GuideRequest?): Title? {
        if (playing.title?.id == id) return null
        val match = readLiveGuide(playing) { api, request ->
            api.channelInfo(selection?.copy(start = request.start) ?: request, id)
        } ?: return null
        if (match.id != id || match.kind != "live") return null
        return match.takeIf { setBackup(playing, id, selection) }
    }

    internal fun setBackup(playing: Screen.Playing, id: Int?, selection: GuideRequest? = null): Boolean {
        if (state.value !== playing || playing.title?.kind != "live" || playing.title.id == id) return false
        val key = backupKey(playing.title.id) ?: return false
        if(client?.profile?.has("profileId")==true){
            val choices=style.optJSONObject("backupChannels") ?: org.json.JSONObject()
            choices.put(playing.title.id.toString(),id?.let {org.json.JSONObject().put("id",it).apply {
                if(selection!=null)put("playlist",selection.playlist ?: 0).put("group",selection.group).put("favorites",selection.favorites)
            }})
            return setProfileOption("backupChannels",choices)
        }
        backups.edit {
            if (id == null) remove(key) else putInt(key, id)
            if (id != null && selection != null) {
                putInt("$key:playlist", selection.playlist ?: 0)
                putString("$key:group", selection.group)
                putBoolean("$key:favorites", selection.favorites)
            } else {
                remove("$key:playlist")
                remove("$key:group")
                remove("$key:favorites")
            }
        }
        return true
    }

    internal suspend fun addChannel(playing: Screen.Playing, item: Title, selection:GuideRequest?=null): Stream? {
        val api = source ?: return null
        if (state.value !== playing || playing.title?.kind != "live" || item.kind != "live" ||
            playing.title.id == item.id || activeStream !== playing.stream || secondStream != null) return null
        val scope = (selection ?: liveScope()).copy(start = System.currentTimeMillis() / 1000)
        val stream = try {
            openStream(api, item, scope, null, null, null, playing.stream)?.first ?: return null
        } catch (e: Exception) {
            if (state.value === playing && (e is SessionStorageError || e is ServerError && e.status == 401)) handle(e)
            throw e
        }
        if (state.value !== playing || activeStream !== playing.stream || secondStream != null ||
            !playing.stream.canShareWith(stream)) {
            LocalStreams.release(stream)
            if (api is Connect) stream.playbackId?.let { id ->
                withContext(NonCancellable + io) { runCatching { api.releasePlayback(id) } }
            }
            throw ServerError(409)
        }
        secondStream = stream
        return stream
    }

    internal fun tryNextLiveLink(playing:Screen.Playing):Boolean {
        val api=source as? AddonLive ?: return false
        val item=playing.title ?: return false
        val alternatives=playing.stream.liveAlternatives
        if(state.value!==playing || activeStream!==playing.stream || alternatives.isEmpty() ||
            item.kind!="live" || playing.replay!=null || secondStream!=null)return false
        val request=liveScope().copy(start=System.currentTimeMillis()/1000)
        releasePlayback(playing.stream)
        runAction(Screen.Tuning(item)) {
            val (stream,selected)=openStream(api,item,request,null,null,null,alternatives=alternatives)
                ?: return@runAction Screen.Tuning(item,R.string.guide_selection_lost)
            activeStream=stream
            Screen.Playing(stream,selected).also { it.backupAttempt=playing.backupAttempt }
        }
        return true
    }

    internal fun liveFailed(playing: Screen.Playing) {
        val title = playing.title ?: return
        if (state.value !== playing) return
        if (playing.replay != null) {
            val api = source ?: return
            val guide = timeline ?: return
            releasePlayback(playing.stream)
            runAction { readGuidePage(api, guide).copy(notice = R.string.replay_unavailable) }
            return
        }
        if (title.kind != "live") return
        releasePlayback(playing.stream)
        val backup = backup(playing)
        if (playing.backupAttempt || backup == null || backup == title.id) {
            state.value = Screen.Tuning(title, R.string.failed)
            return
        }
        cancelChannelLookup()
        val api = source ?: return
        val selection = backupSelection(playing)
        val scope = selection ?: liveScope().copy(start = System.currentTimeMillis() / 1000)
        runAction(Screen.Tuning(title)) {
            val (stream, alternate) = try {
                openStream(api, title.copy(id = backup), scope, null, null, null)
            } catch (e: ServerError) {
                if (e.status == 409) return@runAction Screen.Tuning(title, R.string.playback_limit)
                throw e
            } ?: return@runAction Screen.Tuning(title, R.string.failed)
            activeStream = stream
            if (selection != null) timeline = selection.atChannel(alternate.id)
            Toast.makeText(getApplication(), getApplication<Application>().getString(
                R.string.backup_start, alternate.title), Toast.LENGTH_SHORT).show()
            Screen.Playing(stream, alternate).also { it.backupAttempt = true }
        }
    }

    // Accessed only from the serialized opening path. Cache capabilities,
    // never account details or playback URLs. Refresh rotates the handle.
    private val formatSupport = mutableMapOf<String, Pair<Long, Set<Delivery>>>()
    private val formatPrefs = application.getSharedPreferences("channel-formats", android.content.Context.MODE_PRIVATE)

    private fun formatKey(api: LibrarySource, id: Int): String? {
        val scope = when (api) {
            is LocalLibrary -> api.localScope
            is DirectLibrary -> api.local.localScope
            else -> (api as? Connect)?.accountScope ?: return null
        }
        return "$scope:$id"
    }

    internal fun rememberFormat(playing: Screen.Playing, choice: Delivery?) {
        if (state.value !== playing || playing.title?.kind != "live" || playing.timeshift) return
        val api = source ?: return
        val key = formatKey(api, playing.title.id) ?: return
        if(api is Connect && api.profile?.has("profileId")==true){
            val values=style.optJSONObject("channelFormats") ?: org.json.JSONObject()
            setProfileOption("channelFormats",values.put(playing.title.id.toString(),choice?.name))
            return
        }
        formatPrefs.edit { if (choice == null) remove(key) else putString(key, choice.name) }
    }

    private fun loadFormats(api: LibrarySource, id: Int, stream: Stream) {
        val formats = stream.formats
        val wanted = if (api is Connect && api.profile?.has("profileId") == true)
            style.optJSONObject("channelFormats")?.optString(id.toString())
        else formatKey(api, id)?.let { formatPrefs.getString(it, null) }
        if (formats.primary != null) {
            val handle = when (api) {
                is LocalLibrary -> api.liveHandle(id)
                is DirectLibrary -> api.local.localScope
                else -> stream.liveHandle
            }
            if (handle != null) {
                val now = SystemClock.elapsedRealtime()
                try {
                    val member = if (api is LocalLibrary) api.localScope else (api as? Connect)?.playlistMember
                    val account = if (api is DirectLibrary) api.xtream
                        else member?.let { PlaylistLinks(getApplication(), api.origin, it, playlistKey).xtream(handle) }
                    val base = account?.liveBase(stream.url)
                    if (base != null) {
                        val available = formatSupport[handle]?.takeIf { it.first > now }?.second
                            ?: account.outputFormats().also {
                                if (formatSupport.size >= 32) formatSupport.clear()
                                formatSupport[handle] = (now + 900_000L) to it
                            }
                        for (type in available) formats.choices.putIfAbsent(type, "$base." + type.extension)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (formatSupport.size >= 32) formatSupport.clear()
                    formatSupport[handle] = (now + 60_000L) to emptySet()
                }
            }
        }
        formats.selectLive(wanted)
    }

    // Cancellation can arrive after the server granted a slot but before dispatch
    // back to Main. Finish releasing that slot before another start can run.
    private suspend fun openStream(api: LibrarySource, item: Title,
                                   scope: GuideRequest?, replay: Replay?,
                                   playlist: Int?, from: EpisodeStep?, primary: Stream? = null,
                                   shift: Boolean = false, saved: Recording? = null,
                                   alternatives:List<AddonLink> = emptyList()): Pair<Stream, Title>? = opening.withLock {
        var acquired: Stream? = null
        try {
            val result = withContext(io) {
                // Details may have stayed open through an import. Check the original filters
                // immediately before reserving playback, without a round trip to Main.
                val selected = if (scope == null) item else
                    api.channelInfo(scope, item.id) ?: return@withContext null
                ensureActive()
                if (shift || saved != null) {
                    val file = saved?.let {
                        if (recordingScope(api.origin, api.me()) != it.scope || recordings.get(it.id) != it || it.pending)
                            throw ServerError(403)
                        val index = java.io.File(recordings.folder(it), "index.m3u8")
                        if (!index.isFile) failCapture(RecordingStatus.INTERRUPTED)
                        android.net.Uri.fromFile(index).toString()
                    }
                    val stream = saved?.openStream(getApplication(), api, file, localKey)
                        ?: api.capture(selected.id)
                    acquired = stream
                    return@withContext stream to selected
                }
                if (replay != null) {
                    val stream = api.replay(selected.id, replay)
                    acquired = stream
                    return@withContext stream to selected.copy(kind = "replay", title = replay.show.title)
                }
                if (selected.kind == "episode") {
                    val stream = api.episode(selected, playlist, from)
                    acquired = stream
                    return@withContext stream to selected.copy(seconds = stream.position.seconds,
                        revision = stream.position.revision, watched = stream.position.watched)
                }
                if(api is AddonLive && alternatives.isNotEmpty()) {
                    val stream=api.tune(alternatives)
                    acquired=stream
                    return@withContext stream to selected
                }
                val channelList = scope?.playlist.takeIf { selected.kind == "live" }
                api.liveStream(selected.id, channelList) { handle, reference ->
                    if (primary?.portal == true) throw ServerError(409)
                    val storage = links(api, api.me())
                    try {
                        storage.resolve(handle, reference)
                    } catch (e: Exception) {
                        if (e is CancellationException || e is ProviderDenied || e is ProviderExpired) throw e
                        throw PortalUnavailable()
                    }
                }.also { stream ->
                    acquired = stream
                    if (selected.kind == "live" && api !is AddonLive && !stream.portal)
                        loadFormats(api, selected.id, stream)
                } to selected
            }
            if ((api is LocalLibrary || api is AddonLive && api.parent is LocalLibrary) && result != null) LocalStreams.acquire(result.first)
            return@withLock result
        } catch (e: CancellationException) {
            val id = acquired?.playbackId
            if (id != null) withContext(NonCancellable + io) {
                runCatching { ((api as? DirectLibrary)?.remote ?: (api as? AddonLive)?.parent as? Connect ?: api as? Connect)?.releasePlayback(id) }
            }
            throw e
        }
    }

    fun replay(item: Title, show: Programme) {
        val guide = state.value as? Screen.Timeline ?: return
        if (item.kind != "live" || item !in guide.page.items || show !in item.guide) return
        start(item, false, Replay(guide.position.playlist, show))
    }

    internal fun startSubtitlePick(item: Title): Boolean {
        val visible = state.value
        if (!item.canResume || subtitlePicker != null) return false
        val listed = when (visible) {
            is Screen.Library -> item in visible.page.items
            is Screen.Home -> with(visible.shelves) {
                item in ongoing || item in favorites || item in recent || item in history
            }
            else -> false
        }
        if (!listed) return false
        subtitlePicker = SubtitlePick(source ?: return false, visible, item)
        return true
    }

    internal fun finishSubtitlePick(open: (() -> InputStream?)?) {
        val pick = subtitlePicker ?: return
        subtitlePicker = null
        if (open == null || source !== pick.source || state.value !== pick.screen) return
        start(pick.item, false, document = open)
    }

    fun reopen(playing: Screen.Playing) {
        if (state.value !== playing) return
        playing.party?.let { if (it.closed) reload() else partySources(it); return }
        if(source is AddonLive && playing.title?.kind=="live") {
            start(playing.title,false,resume=playing)
            return
        }
        playing.stream.managed?.let {
            if(playing.catalogPlay==null) {
                playing.stream.addonLink?.let { link -> playAddon(link,resume=playing) }
                return
            }
            watchManaged(it,playing.catalogPlay ?: return,recordingScope() ?: return,playing)
            return
        }
        if (playing.stream.folder != null) {
            playFile(resume = playing)
            return
        }
        if (playing.stream.cloud != null) {
            playCloud(resume = playing)
            return
        }
        playing.stream.addon?.let {
            playAddon(it, resume = playing)
            return
        }
        playing.stream.external?.let {
            playServer(it.video, it.transcode, resume = playing)
            return
        }
        if (playing.title == null) {
            if (activeStream == null) {
                try { LocalStreams.acquire(playing.stream) }
                catch (_: ServerError) {
                    state.value = Screen.Welcome(R.string.playback_limit)
                    return
                }
                activeStream = playing.stream
            }
            return
        }
        start(playing.title, false, playing.replay, resume = playing,
            shift = playing.timeshift, saved = playing.recording)
    }

    internal suspend fun episodeProgress(film: Film): Map<String, Float> {
        val scope = recordingScope() ?: return emptyMap()
        return withContext(io) { catalog.library(scope).episodeProgress(film) }
    }

    internal suspend fun episodeImages(playing: Screen.Playing): CinemaNetwork? {
        val scope = recordingScope() ?: return null
        val api = source ?: return null
        if (state.value !== playing || playing.catalogPlay == null) return null
        return withContext(io) {
            CinemaNetwork(catalog.library(scope), true)
        }
    }

    internal suspend fun availableEpisodes(playing:Screen.Playing):List<Episode> {
        val api=source ?: return emptyList()
        val playlist=playing.stream.episodes?.playlist ?: return emptyList()
        val id=playing.title?.id ?: return emptyList()
        return withContext(io) {
            val result=mutableListOf<Episode>()
            var after=0
            do {
                ensureActive()
                val batch=when(api) {
                    is LocalLibrary -> api.episodes(id,playlist,after)
                    is Connect -> api.episodes(id,playlist,after)
                    is DirectLibrary -> api.local.episodes(id,playlist,after)
                    else -> emptyList()
                }
                if(batch.isEmpty()) break
                val last=batch.last()
                val next=last.season*100000+last.episode
                require(next>after)
                after=next
                result.addAll(batch.distinctBy { it.season to it.episode })
            } while(batch.size==200)
            result
        }
    }

    internal fun pickEpisode(playing:Screen.Playing,target:Episode) {
        if(state.value!==playing) return
        val film=playing.catalogPlay?.film
        if(film!=null) {
            val episode=film.episodes.find { it.season==target.season && it.number==target.episode } ?: return
            cinemaRoute=cinemaRoute.copy(film=film,season=episode.season,episodeId=episode.id)
            pendingEpisode=PendingEpisode(episode)
            reload()
        } else if(target.id>0 && target.id!=playing.title?.id) {
            start(Title(target.id,target.title,"","episode",0.0,false),false,episodePlaylist=target.playlist)
        }
    }

    internal fun advanceCatalog(playing:Screen.Playing,target:Installment) {
        if(state.value!==playing)return
        val play=playing.catalogPlay ?: return
        cinemaRoute=cinemaRoute.copy(film=play.film,season=target.season,episodeId=target.id)
        pendingEpisode=PendingEpisode(target,play.provider,manual=play.provider==null)
        reload()
    }

    internal fun switchEpisode(playing: Screen.Playing, next: Boolean) {
        if (playing.party != null) return
        if (state.value !== playing || playing.title?.kind != "episode") return
        val order = playing.stream.episodes ?: return
        val target = (if (next) order.next else order.previous) ?: return
        returnToUnified?.let { back ->
            val film=back.playing?.film ?: return@let
            val episode=film.episodes.firstOrNull { it.season==target.season && it.number==target.episode }
            returnToUnified=back.copy(playing=episode?.let { CatalogPlay(film,it) })
        }
        val item = Title(target.id, target.title, "", "episode", 0.0, false)
        start(item, false, episodePlaylist = target.playlist, from = EpisodeStep(playing.title.id, order.playlist, next))
    }

    internal fun recordingScope(): String? = if (standalone) localScope else client?.recordingScope

    internal fun timeshiftFailed(playing: Screen.Playing, reason: RecordingStatus) {
        if (state.value !== playing || !playing.timeshift) return
        releasePlayback(playing.stream)
        state.value = Screen.Tuning(requireNotNull(playing.title), reason.label)
    }

    internal fun shift(playing: Screen.Playing) {
        if (playing !== state.value || !playing.stream.recordable) return
        start(playing.title ?: return, false, shift = true)
    }

    internal fun watch(row: Recording) {
        if (row.pending || row.scope != recordingScope()) return
        start(Title(row.media, row.title, "", "recording", 0.0, false), false, saved = row)
    }

    internal suspend fun reviewRecording(id: Int): Boolean {
        val api = source ?: return false
        val allowed = withContext(io) { api.canCapture(id) }
        return source === api && allowed
    }

    internal suspend fun scheduleRecording(plan: Recording, playing: Screen.Playing?) {
        val api = source ?: throw ServerError(403)
        if (plan.scope != recordingScope()) throw ServerError(403)
        val booking = withContext(io) {
            plan.verify(api)
            recordings.preflight(plan)
            plan.copy(direct = (api as? DirectLibrary)?.recordingSource(plan.media))
        }
        if (api !== source || playing != null && playing !== state.value) throw ServerError(403)
        // Release before an immediate job competes for the same provider slot.
        if (playing != null && plan.start <= epochSeconds()) reload()
        withContext(io) { recordings.schedule(booking) }
    }

    fun play(item: Title, restart: Boolean = false) {
        if (item.kind != "replay") start(item, restart)
    }

    private fun start(item: Title, restart: Boolean, replay: Replay? = null,
                      resume: Screen.Playing? = null, document: (() -> InputStream?)? = null,
                      episodePlaylist: Int? = resume?.stream?.episodes?.playlist ?: scopedList?.id,
                      from: EpisodeStep? = null, shift: Boolean = false, saved: Recording? = null,quietTune:Boolean=false) {
        if (restart && !item.canRestart) return
        val api = source ?: return
        cancelChannelLookup()
        activeStream?.let(::releasePlayback)
        val position = if (replay != null) timeline ?: return else (state.value as? Screen.Timeline)?.position
        val pending = if (item.kind == "live" && replay == null) Screen.Tuning(item) else Screen.OpeningPlayback
        val previous = state.value
        runAction(pending) {
            val external = if (document == null) resume?.subtitle else try {
                withContext(Dispatchers.IO) {
                    requireNotNull(document()).use { ExternalSubtitle.read(it) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(getApplication(), R.string.subtitle_invalid, Toast.LENGTH_LONG).show()
                return@runAction previous
            }
            val scope = if (item.kind == "live" || replay != null)
                position?.request?.copy(start = System.currentTimeMillis() / 1000) else null
            val opened = try {
                openStream(api, item, scope, replay, episodePlaylist, from, shift = shift, saved = saved)
            } catch (e: ServerError) {
                when {
                    item.kind == "episode" && (e.status == 412 || e.status == 404) ->
                        return@runAction Screen.Problem(R.string.episode_changed)
                    scope != null && api is AddonLive && e.status == 404 ->
                        return@runAction Screen.Tuning(item,error=R.string.addon_no_streams)
                    scope != null && e.status == 404 -> null
                    e.status == 409 && pending is Screen.Tuning ->
                        return@runAction pending.copy(error = R.string.playback_limit)
                    e.status == 409 -> return@runAction Screen.Problem(R.string.playback_limit)
                    else -> throw e
                }
            }
            val (stream, selected) = opened ?: return@runAction readGuidePage(api, requireNotNull(position))
                .copy(notice = if (replay != null) R.string.replay_unavailable else R.string.guide_selection_lost)

            activeStream = stream
            if (restart && stream.position.revision != item.revision) {
                releasePlayback(stream)
                return@runAction Screen.Problem(R.string.conflict)
            }
            if(item.canResume) {
                val scope=recordingScope()
                if(scope!=null)withContext(io) {
                    // An unavailable optional catalog must not prevent native playlist playback.
                    runCatching {
                        val index=catalog.library(scope)
                        val play=returnToUnified?.playing ?: if(api !is DirectLibrary)index.linked(item.id) else null
                        if(play!=null) {
                            stream.linkedPlay=play
                            if(!restart)stream.catalogPosition=index.position(play)
                        }
                    }
                    ensureActive()
                }
            }
            val owner = if (api is Connect || api is LocalLibrary) recordingScope() else null
            progress = if (item.canResume) ProgressWriter(stream.position) {
                val saved = savePosition(api,item.id,it)
                if (owner != null) tvChannels.progress(owner,item,saved)
                saved
            } else null
            Screen.Playing(stream, selected, restart, replay, resume?.replayPosition ?: 0, resume?.tracks).also {
                it.quietTune=quietTune
                it.timeshift = shift
                it.recording = saved
                it.subtitle = external
                it.addonSubtitle = resume?.addonSubtitle
                it.speed = resume?.speed ?: 1f
                it.backupAttempt = resume?.backupAttempt == true
            }
        }
    }

    fun markPlayed(playing: Screen.Playing) {
        if (playing.stream.managed != null || playing.stream.folder != null || playing.stream.cloud != null || playing.stream.addon != null || playing.stream.external != null || playing.replay != null || playing.recording != null) return
        val title = playing.title ?: return
        if (state.value !== playing) return
        if (title.kind == "live") {
            channels.started(title.id)
            val last=liveScope()
            val device=custom.device(uiScope)
            val tuned=GuidePosition(playlist=last.playlist,group=last.group,favorites=last.favorites).encodeScope(title)
            custom.saveDevice(uiScope,device.put("lastTuned",tuned))
            val guide = timeline
            if (guide != null && guide.channel != title.id)
                timeline = guide.page(0).copy(anchor = title.id, channel = title.id)
        }
        val api = source ?: return
        val live = title.kind == "live"
        if (!live && api !is LocalLibrary && api !is DirectLibrary) return
        viewModelScope.launch {
            try {
                withContext(io) {
                    if (api is DirectLibrary) api.started(title.id,live)
                    else if (api is LocalLibrary) api.played(title.id, live)
                    else if (api is Connect) playing.stream.playbackId?.let(api::liveStarted)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Recent channels is best-effort in both modes. Keep session failures fatal.
                if (state.value === playing && ((!live && api is LocalLibrary) || e is SessionStorageError ||
                    e is ServerError && e.status == 401)) handle(e)
            }
        }
    }

    private fun catalogCheckpoint(playing:Screen.Playing,milliseconds:Long,duration:Long):ContinueItem? {
        val selection=playing.catalogPlay ?: playing.stream.linkedPlay ?: return null
        val seconds=if(duration>0)duration/1000 else playing.title?.duration?.toLong() ?: 0L
        val media=if(source is DirectLibrary)0 else playing.title?.id ?: 0
        return ContinueItem(selection,milliseconds/1000,media,seconds)
    }

    private fun saveCatalogCheckpoint(scope:String,item:ContinueItem,watched:Boolean) {
        runCatching {
            catalog.library(scope).progress(item,watched)
            tvChannels.changed()
            syncNow()
        }
    }

    private fun rememberPlayback(playing:Screen.Playing,milliseconds:Long,duration:Long,watched:Boolean) {
        val scope=recordingScope() ?: return
        val item=catalogCheckpoint(playing,milliseconds,duration) ?: return
        io.dispatch(EmptyCoroutineContext) { saveCatalogCheckpoint(scope,item,watched) }
    }

    fun checkpoint(milliseconds: Long, watched: Boolean = false, duration: Long = 0) {
        val playing=state.value as? Screen.Playing
        val writer=progress
        val time=if(watched)0L else milliseconds
        val scope=recordingScope()
        val item=playing?.let { catalogCheckpoint(it,time,duration) }
        // Capture the profile and source before navigation. Commit on the same serial
        // dispatcher as playback release so Back cannot read a stale checkpoint.
        viewModelScope.launch {
            try {
                withContext(io) {
                    val accepted=writer?.record(time / 1000.0,watched) ?: true
                    if(accepted && scope!=null && item!=null)saveCatalogCheckpoint(scope,item,watched)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (progress === writer) handle(e)
            }
        }
    }

    fun resume() {
        if (picker != null || subtitlePicker != null) return
        when (val visible = state.value) {
            is Screen.Playing -> if (visible.finished) reload() else reopen(visible)
            is Screen.Library, is Screen.Home, is Screen.Timeline -> reload()
            is Screen.Servers -> if (!visible.loading && visible.browser.system == null) servers.refresh()
            is Screen.Devices -> devices()
            is Screen.Playlists -> playlists()
            else -> Unit
        }
    }

    fun verifySession() {
        val visible = state.value
        if (checking) return
        // A pending server action already validates Connect before and after the provider request.
        if (visible is Screen.Servers && visible.loading) return
        if (visible is Screen.Servers && visible.browser.account != null) {
            val view = visible.browser
            val api = client
            checking = true
            viewModelScope.launch {
                try {
                    if (api != null) withContext(io) { api.me() }
                    val available = withContext(serverIo) { requireNotNull(view.account).api.libraries() }
                    if (state.value === visible && available != view.libraries) {
                        state.value = Screen.Servers(if (view.library != null && view.library !in available)
                            view.denied() else view.copy(libraries = available))
                    }
                } catch (e: Exception) {
                    if (state.value !== visible || e is CancellationException) return@launch
                    if (e is ServerError || e is SessionStorageError) handle(e)
                    else state.value = Screen.Servers(if (e is MediaDenied) view.denied()
                        else view.root().copy(notice = R.string.media_failed))
                } finally { checking = false }
            }
            return
        }
        val folder = (visible as? Screen.Playing)?.stream?.folder
        if (folder != null && !folder.network) {
            viewModelScope.launch {
                val granted = withContext(folderIo) {
                    runCatching { folder.reader().use { (it as? DeviceFolder)?.checkGrant() } }.isSuccess
                }
                if (!granted && state.value === visible) {
                    returnToFolder = returnToFolder?.copy(notice = R.string.folder_denied)
                    reload()
                }
            }
        }
        val external = (visible as? Screen.Playing)?.stream?.external
        if (external != null) {
            val stream = visible.stream
            val api = client
            checking = true
            viewModelScope.launch {
                try {
                    try {
                        if (api != null) withContext(io) {
                            if (stream.playbackId != null && activeStream === stream) stream.renew(api)
                            else api.me()
                        }
                    } catch (e: Exception) {
                        if (state.value === visible && !transientFailure(e)) handle(e)
                        return@launch
                    }
                    withContext(serverIo) { external.server.checkAccess(external.library, external.video.id) }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (state.value === visible) serverFailure(stream, e)
                } finally { checking = false }
            }
            return
        }
        val local = source as? LocalLibrary
        if (local != null && visible is Screen.Playing && (visible.timeshift || visible.recording != null)) {
            checking = true
            viewModelScope.launch {
                try {
                    val allowed = withContext(io) { local.canCapture(requireNotNull(visible.title).id) }
                    if (!allowed && state.value === visible) handle(CaptureFailure(RecordingStatus.DENIED))
                } catch (e: Exception) {
                    if (state.value === visible) handle(e)
                } finally { checking = false }
            }
        }
        val api = client ?: return
        if (visible !is Screen.Addons && visible !is Screen.Unified && visible !is Screen.Folders && visible !is Screen.Debrid && visible !is Screen.Servers && visible !is Screen.LogoEditor && visible !is Screen.ChannelMove && visible !is Screen.Hidden &&
            visible !is Screen.ChannelEditor && visible !is Screen.ChannelGroups && visible !is Screen.GuideEditor && visible !is Screen.Home && visible !is Screen.GuideLookup && visible !is Screen.Timeline && visible !is Screen.Library && visible !is Screen.Playing &&
            visible !is Screen.PlaylistOrder && visible !is Screen.Provider && visible !is Screen.Playlists && visible !is Screen.Devices && visible !is Screen.Pairing) return
        val stream = activeStream
        val playbackId = stream?.playbackId
        val extra = secondStream
        checking = true
        viewModelScope.launch {
            try {
                if (visible is Screen.Pairing) {
                    val remaining = withContext(io) { api.remaining(visible.code) }
                    if (state.value === visible && remaining <= 0) hideCode(R.string.code_inactive)
                    return@launch
                }
                if (playbackId != null) {
                    withContext(io) {
                        stream.renew(api)
                        (source as? DirectLibrary)?.flush()
                    }
                    if (extra != null && secondStream === extra) {
                        try {
                            withContext(io) { extra.renew(api) }
                        } catch (failure: Exception) {
                            if (secondStream === extra || failure is CancellationException) throw failure
                        }
                    }
                    return@launch
                }
                val current = withContext(io) { api.me() }
                val direct=source as? DirectLibrary
                if(current.profileId>0 && direct!=null){
                    val allowed=withContext(io) { api.services().any { row->row.optInt("id")==direct.service.first &&
                        row.optInt("revision")==direct.service.second && row.optBoolean("enabled") && row.optString("mode")=="direct" } }
                    if(state.value!==visible || source!==direct)return@launch
                    if(!allowed || current.profileId!=direct.me().profileId || current.canEdit!=direct.me().canEdit){
                        home()
                        return@launch
                    }
                    withContext(io){direct.flush()}
                    return@launch
                }
                if (state.value === visible && current.profileId==0 && api.profile?.has("profileId")==true) {
                    val viewers=withContext(io){api.viewers()}
                    if(state.value === visible) {
                        reset()
                        source=api
                        state.value=Screen.Profiles(viewers,false)
                    }
                    return@launch
                }
                if (state.value === visible) state.value = when (visible) {
                    is Screen.Home -> visible.copy(member = current)
                    is Screen.Library -> visible.copy(member = current)
                    is Screen.Timeline -> visible.copy(member = current)
                    is Screen.LogoEditor -> visible.copy(guide = visible.guide.copy(member = current))
                    is Screen.ChannelMove -> visible.copy(guide = visible.guide.copy(member = current))
                    is Screen.Hidden -> visible.copy(guide = visible.guide.copy(member = current))
                    is Screen.ChannelEditor -> visible.copy(guide = visible.guide.copy(member = current))
                    is Screen.ChannelGroups -> visible.copy(guide = visible.guide.copy(member = current))
                    is Screen.GuideLookup -> visible.copy(guide = visible.guide.copy(member = current))
                    is Screen.GuideEditor -> if (current.canImport) visible.copy(guide = visible.guide.copy(member = current))
                        else Screen.Problem(R.string.denied)
                    is Screen.Devices -> visible.copy(member = current)
                    is Screen.Provider -> if (current.canImport) visible else {
                        provider = null
                        Screen.Problem(R.string.denied)
                    }
                    is Screen.PlaylistOrder -> if (current.canImport)
                        visible.copy(lists = visible.lists.copy(member = current)) else Screen.Problem(R.string.denied)
                    is Screen.Playlists -> if (current.canImport || current.canEdit) visible.copy(member = current)
                        else Screen.Problem(R.string.denied)
                    else -> visible
                }
            } catch (e: Exception) {
                if (state.value !== visible || activeStream !== stream) return@launch
                // Temporary connectivity loss must not evict an in-progress editor.
                if (stream == null && transientFailure(e) && visible !is Screen.Pairing) return@launch
                if (visible is Screen.Folders) action?.cancel()
                // The independent guide read shows the retry notice. Keep the last page navigable.
                if (visible is Screen.Timeline && canRetryGuide(e)) return@launch
                if (transientFailure(e) && (playbackId!=null || visible is Screen.Home || visible is Screen.Library || visible is Screen.Playlists || visible is Screen.Unified))return@launch
                if (stream != null && e is ServerError && e.status == 404) {
                    releasePlayback(stream)
                    progress = null
                    state.value = Screen.Problem(R.string.playback_expired)
                } else handle(e)
            } finally {
                checking = false
            }
        }
    }
}
