package dev.nuvora.player

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.PlayerView

// Compiled only in the temporary, self-instrumenting TV test package.
class TvCover : Activity()

class TvSmoke : Instrumentation() {
    companion object { lateinit var fixtureOrigin: String }
    private lateinit var args: Bundle
    private lateinit var activity: MainActivity
    private lateinit var model: LibraryModel
    private val root get() = activity.window.decorView as ViewGroup
    private val engine get() = root.descendants.filterIsInstance<PlayerView>().firstOrNull()?.player as? ExoPlayer
    private val results = StringBuilder()
    private var step = "startup"

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        fixtureOrigin = "https://127.0.0.1:${arguments.getString("port")}"
        args = arguments
        start()
    }

    private fun <T> ui(action: () -> T): T {
        var result: Result<T>? = null
        runOnMainSync { result = runCatching(action) }
        return requireNotNull(result).getOrThrow()
    }

    private fun await(label: String, timeout: Long = 15000L, condition: () -> Boolean) {
        step = label
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (!ui(condition)) {
            val problem = model.screen.value as? Screen.Problem
            if (problem != null && problem.message != R.string.playback_expired) {
                results.appendLine(activity.getString(problem.message))
                error("Unexpected problem screen")
            }
            check(SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(100)
        }
        results.appendLine(label)
    }

    // Compare steady software draw cost on identical fixtures. Excludes network and decoding.
    private fun drawMicros(view:View):Long {
        val bitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        return try {
            val canvas=Canvas(bitmap)
            view.draw(canvas)
            List(7) {
                val before=System.nanoTime()
                view.draw(canvas)
                (System.nanoTime()-before)/1000
            }.sorted()[3]
        } finally { bitmap.recycle() }
    }

    private fun loadingHome() = root.descendants.any {
        it is android.widget.ProgressBar && it.isShown && it.contentDescription == activity.getString(R.string.working)
    }

    private fun awaitTestWindow() {
        // On the TV emulator accessibility focus can trail window focus.
        // Never send keys while another package owns the active window.
        val deadline = SystemClock.elapsedRealtime() + 2000
        while (uiAutomation.rootInActiveWindow?.packageName != targetContext.packageName) {
            check(SystemClock.elapsedRealtime() < deadline) { "Test window did not become active" }
            SystemClock.sleep(50)
        }
    }

    private fun holdSelect(vararg actions: String, dismiss: Boolean = true) {
        awaitTestWindow()
        val down = SystemClock.uptimeMillis()
        fun send(action: Int) = sendKeySync(KeyEvent(down, SystemClock.uptimeMillis(),
            action, KeyEvent.KEYCODE_DPAD_CENTER, 0).apply { source = android.view.InputDevice.SOURCE_DPAD })
        send(KeyEvent.ACTION_DOWN)
        SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 300)
        send(KeyEvent.ACTION_UP)
        await("Hold Select offers ${actions.joinToString()}") {
            android.view.inspector.WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                .any { panel -> panel.hasWindowFocus() && actions.all { label ->
                    panel.descendants.filterIsInstance<TextView>().any { it.isShown && it.text == label }
                } }
        }
        if (dismiss) key(KeyEvent.KEYCODE_BACK)
    }

    private fun key(code: Int) {
        check(targetContext.getSystemService(android.os.PowerManager::class.java).isInteractive) {
            "The TV is asleep. Stop sending D-pad events."
        }
        awaitTestWindow()
        val events = uiAutomation.executeShellCommand("input dpad keyevent $code")
        android.os.ParcelFileDescriptor.AutoCloseInputStream(events).use { it.readBytes() }
        waitForIdleSync()
        SystemClock.sleep(120)
    }

    private fun enter(text: String, action: Int? = null) = ui {
        (activity.currentFocus as EditText).apply {
            setText(text)
            setSelection(length())
            // Editors that open the TV keyboard consume D-pad input there.
            if (action != null) {
                check((imeOptions and EditorInfo.IME_MASK_ACTION) == action)
                onEditorAction(action)
            }
        }
        Unit
    }

    // Favorite is beside Play. Only the actions below that row need Down.
    private fun channelAction(steps: Int, label: Int) {
        repeat(steps) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        await(activity.getString(label)) {
            android.view.inspector.WindowInspector.getGlobalWindowViews().any {
                it.hasWindowFocus() && (it.findFocus() as? Button)?.text == activity.getString(label)
            }
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    private fun select(label: Int) {
        await(activity.getString(label)) {
            (activity.currentFocus as? Button)?.text == activity.getString(label)
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    // Route media events to our player only, even if another app owns a media session.
    private fun mediaKey(code: Int) = ui {
        val view = root.descendants.filterIsInstance<PlayerView>().single()
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun exitPlayback() {
        key(KeyEvent.KEYCODE_BACK)
        if (ui { engine != null && model.screen.value is Screen.Playing }) {
            key(KeyEvent.KEYCODE_BACK)
            if (ui { engine != null && model.screen.value is Screen.Playing }) {
                results.appendLine("After Back: controller=${ui { root.descendants.filterIsInstance<PlayerView>().firstOrNull()?.isControllerFullyVisible }} state=${ui { engine?.playbackState }}")
            }
        }
    }

    private fun browseCategories() {
        await("browse individual categories") {
            model.screen.value is Screen.Provider && root.descendants.filterIsInstance<Button>()
                .firstOrNull { it.text == "Browse individual categories" }?.performClick() == true
        }
    }

    private fun frames(label: String) {
        await(label) {
            val player = engine ?: return@await false
            val counters = player.videoDecoderCounters ?: return@await false
            counters.ensureUpdated()
            player.isPlaying && counters.renderedOutputBufferCount >= 24
        }
    }

    private fun pairAccount(origin: String, code: String) {
        ui { model.previewPair(origin, code) }
        await("pairing review") { model.screen.value is Screen.ConfirmPair }
        ui { model.confirmPair(model.screen.value as Screen.ConfirmPair) }
        await("paired library ready") { model.screen.value is Screen.Home && !model.standalone }
    }

    private fun leaveRecordingPlayer() {
        // Back dismisses a visible control panel before leaving fullscreen.
        key(KeyEvent.KEYCODE_BACK)
        if (model.screen.value is Screen.Playing) key(KeyEvent.KEYCODE_BACK)
    }

    // Start just the requested feature with a fresh library or a disposable paired account.
    private fun focused(phase: String) {
        val connected = phase.startsWith("connected-")
        val origin = "https://127.0.0.1:${args.getString("port")}"
        if (phase == "connected-family-return") {
            await("Cold start requires profile selection again") {
                (model.screen.value as? Screen.Profiles)?.viewers?.singleOrNull { it.name=="TV guest" }?.protected==true
            }
            fun select(pin:String) = ui {
                val page=model.screen.value as Screen.Profiles
                model.selectViewer(page,page.viewers.single { it.protected },pin)
            }
            select("")
            await("Empty PIN rejected after restart") { (model.screen.value as? Screen.Profiles)?.error!=null }
            select("1492")
            await("Watch-only access after unlock") {
                (model.screen.value as? Screen.Home)?.member?.let { it.profileName=="TV guest" && !it.canEdit && !it.canImport }==true
            }
            val request=java.net.URL("$origin/fixture/remove-grant").openConnection() as java.net.HttpURLConnection
            try {
                request.requestMethod="POST"
                check(request.responseCode==204)
            } finally { request.disconnect() }
            await("Revoked grant closes only the affected profile") {
                (model.screen.value as? Screen.Profiles)?.viewers?.singleOrNull()?.protected==false
            }
            ui {
                val page=model.screen.value as Screen.Profiles
                model.selectViewer(page,page.viewers.single(),"")
            }
            await("Original profile settings preserved") {
                model.screen.value is Screen.Home && model.trackDefaults().rewindSeconds==60 && model.style.optString("side")=="Right"
            }
            ui { model.disconnect() }
            await("Signed out") { model.screen.value is Screen.Welcome }
            return
        }
        if (phase.endsWith("-recording-restore")) {
            if (!connected) {
                await("welcome after restart") { model.screen.value is Screen.Welcome }
                ui { model.openLocal() }
            }
            await("restored account") { model.screen.value is Screen.Home }
            val scope = requireNotNull(model.recordingScope())
            val rows = model.recordings
            val row = rows.list(scope).single()
            check(row.title == "Bulletin")
            results.appendLine("After restart: ${row.status}")
            // The fixture schedules a future programme. Give the finite
            // recording its usual completion window after its start time.
            val untilStart = (row.start * 1000 - System.currentTimeMillis()).coerceIn(0L, 12000L)
            await("scheduled recording finished", untilStart + 15000L) { rows.get(row.id)?.pending == false }
            val saved = requireNotNull(rows.get(row.id))
            val elapsed = System.currentTimeMillis() - row.start * 1000
            results.appendLine("Scheduled ${saved.status} ${saved.bytes} bytes after $elapsed ms")
            check(saved.status == RecordingStatus.COMPLETE)
            val home = model.screen.value as Screen.Home
            await("Home menu ready") {
                root.descendants.filterIsInstance<Button>().singleOrNull {
                    it.text == activity.getString(R.string.settings)
                }?.requestFocus() == true
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            chooseSetting("Recordings",R.string.recordings)
            fun focusedButton() = android.view.inspector.WindowInspector.getGlobalWindowViews()
                .firstOrNull { it.hasWindowFocus() }?.findFocus() as? Button
            await("saved recording takes focus") {
                focusedButton()?.text?.startsWith("Bulletin") == true
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("recording actions") {
                android.view.inspector.WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                    .filter { it.hasWindowFocus() }.flatMap { it.descendants.toList() }
                    .filterIsInstance<Button>().firstOrNull { it.text == activity.getString(R.string.rec_play) }
                    ?.requestFocus() == true
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            frames("saved programme played")
            leaveRecordingPlayer()
            await("back to Home") { model.screen.value is Screen.Home }
            rows.delete(saved)
            ui { model.playlists() }
            fun source() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == "Recorder" }
            await("recording source ready") { source() != null }
            ui { model.changePlaylist(requireNotNull(source()), null, false) }
            await("source removed") { model.screen.value is Screen.Playlists && source() == null }
            ui { if (connected) model.disconnect() else model.exitLocal() }
            await("left library") { model.screen.value is Screen.Welcome }
            return
        }
        await("welcome") { model.screen.value is Screen.Welcome && activity.hasWindowFocus() }
        if (connected) pairAccount(origin, requireNotNull(args.getString("code")))
        else {
            ui { model.openLocal() }
            await("local library ready") { model.screen.value is Screen.Home && model.standalone }
        }
        if (phase == "local-channels") {
            ui { model.saveLocalProfile("TV family","2491",true) }
            await("PIN profile created") { model.screen.value is Screen.Profiles }
            ui {
                val page = model.screen.value as Screen.Profiles
                model.selectViewer(page,page.viewers.single(),"2491")
            }
            await("Profile open") { model.screen.value is Screen.Home }
            previewChannels(origin,false)
            return
        }
        if (phase.endsWith("-sync") || phase=="connected-channels") {
            val home=model.screen.value as Screen.Home
            if(connected) {
                await("Initial sync") { model.syncStatus.value.startsWith("Connected") }
                ui {
                    model.customize(org.json.JSONObject().put("hero",false),listOf("hero"))
                    model.saveTracks(model.scope(home.member),model.trackDefaults().copy(forwardSeconds=30))
                }
                SystemClock.sleep(1500)
                val before=SystemClock.elapsedRealtime()
                java.net.URL("$origin/fixture/synchronize").openStream().close()
                await("Remote update applied") { model.trackDefaults().rewindSeconds==60 && model.style.optString("side")=="Right" }
                results.appendLine("Remote update ms "+(SystemClock.elapsedRealtime()-before))
                ui { model.switchProfiles() }
                await("Connected picker lists both grants") { (model.screen.value as? Screen.Profiles)?.viewers?.size==2 }
                fun unlock(pin:String)=ui{
                    val page=model.screen.value as Screen.Profiles
                    model.selectViewer(page,page.viewers.single { it.name=="TV guest" },pin)
                }
                unlock("1234")
                await("Server rejects incorrect PIN") { (model.screen.value as? Screen.Profiles)?.error!=null }
                unlock("1492")
                await("Connected watch-only profile") {
                    (model.screen.value as? Screen.Home)?.member?.let { it.profileName=="TV guest" && !it.canEdit && !it.canImport }==true
                }
                check(model.recordingScope()!=recordingScope(home.origin,home.member))
                check(model.trackDefaults().rewindSeconds!=60)
                check(!model.style.has("side"))
                if (phase=="connected-channels") {
                    previewChannels(origin,true)
                    return
                }
                if (phase=="connected-family-sync") return
                ui { model.switchProfiles() }
                await("Switch back to first profile") { model.screen.value is Screen.Profiles }
                ui {
                    val page=model.screen.value as Screen.Profiles
                    model.selectViewer(page,page.viewers.single { !it.protected },"")
                }
                await("Original profile settings restored") { model.screen.value is Screen.Home && model.trackDefaults().rewindSeconds==60 && model.style.optString("side")=="Right" }
                ui { model.disconnect() }
            } else {
                await("Default Home shelf") {
                    root.descendants.filterIsInstance<TextView>().any { it.text=="Popular series" && it.isShown }
                }
                val baseline=ui { drawMicros(root) }
                val rows=org.json.JSONArray().put(org.json.JSONObject().put("id","one").put("source","series").put("title","Fixture series"))
                ui {
                    model.customize(org.json.JSONObject().put("shelves",rows).put("hero",false).put("accent","#19AACF"),listOf("shelves","hero","accent"))
                }
                await("Custom shelf visible without hero") {
                    root.descendants.filterIsInstance<TextView>().any { it.text=="Fixture series" } &&
                        root.descendants.filterIsInstance<Button>().none { it.text=="Episodes" }
                }
                results.appendLine("Home median draw us, default $baseline, one row ${ui { drawMicros(root) }}")
                ui {
                    val config=model.custom.device("local")
                    config.put("remote",org.json.JSONObject().put("Home",org.json.JSONObject().put(KeyEvent.KEYCODE_PROG_RED.toString(),"Series")))
                    model.custom.saveDevice("local",config)
                }
                key(KeyEvent.KEYCODE_PROG_RED)
                await("Mapped red button opens Series") { model.cinemaRoute.page=="Series" }
                ui {
                    val time=SystemClock.uptimeMillis()
                    activity.dispatchKeyEvent(KeyEvent(time,time,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BACK,0))
                }
                await("Long Back recovers default controls") { !model.custom.device("local").has("remote") }
                ui { activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_BACK)) }
                val backups=OfflineBackups(targetContext)
                val password=java.util.UUID.randomUUID().toString()
                kotlinx.coroutines.runBlocking {
                    LocalLibrary(targetContext).use { local ->
                        local.publish(PlaylistTarget("Sync fixture"),"#EXTINF:45,Archive fixture\n$origin/movie.mp4".byteInputStream(),{},{})
                        val movie=local.library(Filter(query="Archive fixture")).items.single()
                        local.favorite(movie.id,true)
                    }
                    backups.create(password,backupParts.toSet(),true,false,1,7)
                    val archive=backups.preview(backups.names().first(),password)
                    model.trackPreferences.save("local",TrackDefaults(rewindSeconds=60))
                    LocalLibrary(targetContext).use { local ->
                        local.favorite(local.library(Filter(query="Archive fixture")).items.single().id,false)
                    }
                    model.custom.restore(org.json.JSONObject(),true)
                    backups.restore(archive,password,backupParts.toSet(),true)
                    check(model.style.getString("accent")=="#19AACF" && !model.style.getBoolean("hero"))
                    LocalLibrary(targetContext).use { local ->
                        val movie=local.library(Filter(query="Archive fixture")).items.single()
                        check(movie.favorite && local.stream(movie.id).url=="$origin/movie.mp4")
                    }
                }
                check(model.trackDefaults().rewindSeconds==5)
                results.appendLine("Encrypted local settings restored")
                ui { model.settings("") }
                await("Settings tiles") { root.descendants.any { it.contentDescription=="Profiles" } }
                ui { root.descendants.first { it.contentDescription=="Profiles" }.performClick() }
                await("Switch profile option") { root.descendants.filterIsInstance<Button>().any {it.text=="Switch profile"} }
                ui { model.switchProfiles() }
                await("Offline picker") { model.screen.value is Screen.Profiles }
                ui { model.saveLocalProfile("Test profile","2491",false) }
                await("Added PIN profile") { (model.screen.value as? Screen.Profiles)?.viewers?.size==2 }
                fun select(pin:String) = ui {
                    val page=model.screen.value as Screen.Profiles
                    model.selectViewer(page,page.viewers.single { it.protected },pin)
                }
                select("1234")
                await("Incorrect PIN stays in picker") { (model.screen.value as? Screen.Profiles)?.error!=null }
                select("2491")
                await("Independent empty profile") { (model.screen.value as? Screen.Home)?.member?.profileName=="Test profile" }
                check(!model.style.has("accent"))
                check((model.screen.value as Screen.Home).shelves.favorites.isEmpty())
                results.appendLine("Settings, PIN and isolated profile verified")
                val temporary=requireNotNull(model.recordingScope())
                val file=targetContext.getDatabasePath(offlineDatabase(temporary))
                check(temporary!="local" && file.exists())
                ui { model.deleteLocalProfile(temporary) }
                await("Deleted only the selected Offline profile") {
                    (model.screen.value as? Screen.Profiles)?.viewers?.singleOrNull()?.id=="local" && !file.exists()
                }
                check(OfflineBackups(targetContext).names().isNotEmpty())
                ui { model.leaveProfiles() }
            }
            await("Left test account") { model.screen.value is Screen.Welcome }
            return
        }
        if (phase == "local-priority") {
            priority(origin)
            ui { model.exitLocal() }
            await("left test library") { model.screen.value is Screen.Welcome }
            return
        }
        if (phase.endsWith("-guide-refresh")) {
            await("empty library loads the public catalog layout and artwork") {
                !loadingHome() && root.descendants.filterIsInstance<TextView>().any { it.text=="Popular series" && it.isShown } &&
                    root.descendants.filterIsInstance<android.widget.ImageView>().count { it.isShown && it.drawable is android.graphics.drawable.BitmapDrawable }>=2
            }
            await("Series destination") {
                root.descendants.filterIsInstance<Button>().singleOrNull { it.text=="Series" }?.requestFocus()==true
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            fun posterGrid()=root.descendants.filterIsInstance<android.widget.GridView>().singleOrNull()
            await("series poster") {
                val grid=posterGrid()
                grid!=null && grid.getChildAt(0)?.contentDescription=="Westward" && grid.requestFocus()
            }
            await("poster focus") { posterGrid()?.hasFocus()==true && posterGrid()?.selectedItemPosition==0 }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("series details") { model.cinemaRoute.film?.id=="tt1234567" }
            await("season and episode") {
                val texts=root.descendants.filterIsInstance<TextView>()
                if(texts.any { it.text.contains("Retry") }) error("Metadata request failed")
                texts.any { it.text.contains("Home again") }
            }
            await("season tab without an Episodes button") {
                val buttons=root.descendants.filterIsInstance<Button>()
                buttons.none { it.text=="Episodes" && it.isShown } &&
                    buttons.firstOrNull { it.text=="Season 2" }?.requestFocus()==true
            }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("episode row focus") {
                activity.currentFocus?.contentDescription=="Episode 1 · Home again"
            }
            holdSelect("Mark watched")
            key(KeyEvent.KEYCODE_DPAD_UP)
            await("season tab reachable from episode") { (activity.currentFocus as? Button)?.text=="Season 2" }
            holdSelect("Mark season watched", "Mark season unwatched")
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("back on episode") { activity.currentFocus?.contentDescription=="Episode 1 · Home again" }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("missing episode has an explicit unavailable state") {
                android.view.inspector.WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                    .any { panel -> panel.hasWindowFocus() && panel.descendants.filterIsInstance<TextView>()
                        .any { it.text=="Unavailable in your sources" } }
            }
            val beforeSync = ui {
                val home = model.screen.value as Screen.Home
                model.syncHome(home, home.member, home.shelves.copy(recent = emptyList()), true)
                home
            }
            waitForIdleSync()
            await("background sync leaves the episode picker in place") {
                model.screen.value === beforeSync && !activity.hasWindowFocus()
            }
            key(KeyEvent.KEYCODE_BACK)
            await("Back keeps the original episode focused after sync") {
                activity.hasWindowFocus() && activity.currentFocus?.contentDescription=="Episode 1 · Home again"
            }
            key(KeyEvent.KEYCODE_BACK)
            await("series grid returns") { posterGrid()?.hasFocus()==true }
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            await("sidebar returns to Series") { (activity.currentFocus as? Button)?.text=="Series" }
            key(KeyEvent.KEYCODE_BACK)
            await("Back restores Home") { model.cinemaRoute.page=="Home" && model.cinemaRoute.film==null }
            await("Home receives the deferred update") {
                (model.screen.value as? Screen.Home)?.layout == beforeSync.layout + 1
            }
        }
        if (phase == "connected-lifecycle") return playbackLifecycle(origin)
        if (phase == "connected-direct") return directPlayback(origin)

        if (!phase.endsWith("-folders") && !phase.endsWith("-debrid") && !phase.endsWith("-addons") && !phase.endsWith("-servers") && phase != "connected-devices" && !phase.endsWith("-defaults")) {
            ui { model.playlists() }
            await("sources ready") { model.screen.value is Screen.Playlists }
        }
        when (phase.substringAfter('-')) {
            "unified" -> unified(origin)
            "folders" -> folders(origin)
            "debrid" -> debrid()
            "addons" -> addons(origin)
            "servers" -> servers(origin)
            "devices" -> signOutOthers(origin)
            "track-defaults" -> {
                if (connected) await("profile preferences loaded") { model.syncStatus.value.startsWith("Connected") }
                val home = model.screen.value as Screen.Home
                check(model.trackDefaults() == TrackDefaults())
                // Seed distant language entries through the normal preference
                // path so connected synchronization includes them too.
                ui { model.saveTracks(model.scope(home.member), TrackDefaults("de", "en")) }
                editDefaults(reset = false)
            }
            "controls", "controls-restore" -> {
                val restore = phase.endsWith("-restore")
                videos(origin, "Playback options", { controls(restore) }, "chapters.mp4")
            }
            "output" -> output(origin)
            "recording" -> return recording(origin)
            "advanced" -> advanced(origin)
            "series" -> series(origin)
            "speed" -> videos(origin, "Playback speed", ::speed)
            "seek-defaults" -> editDefaults(reset = false, seek = true)
            "seek" -> {
                await("saved intervals after process restart") { model.trackDefaults() == seekDefaults }
                videos(origin, "Seek intervals", ::seek)
                ui { model.home() }
                await("home before resetting intervals") { model.screen.value is Screen.Home }
                editDefaults(reset = true)
            }
            "tracks" -> tracks(origin)
            "radio" -> radio(origin)
            "catchup" -> catchup(origin)
            "artwork" -> artwork(origin)
            "live" -> channelOrder()
            "mixed", "soak" -> soak(origin)
            "live-focus" -> liveFocus(origin)
            "guide" -> guide()
            "xtream" -> xtream()
            "guide-refresh", "catalog" -> {
                val test = if (phase.endsWith("-catalog")) ::catalog else ::guideRefresh
                if (connected) test(Connect(requireNotNull(SessionStore(targetContext).restore())), origin)
                else LocalLibrary(targetContext).use { test(it, origin) }
            }
            else -> error("Unknown TV feature")
        }
        ui { if (connected) model.disconnect() else model.exitLocal() }
        await("left test library") { model.screen.value is Screen.Welcome }
    }

    private fun folders(origin: String) {
        fun view() = (model.screen.value as? Screen.Folders)?.takeUnless { it.loading }?.browser
        fun focused(label: String) = (activity.currentFocus as? Button)?.text?.startsWith(label) == true
        fun ok() = key(KeyEvent.KEYCODE_DPAD_CENTER)
        ui { model.openFolders() }
        await("empty folders") { view()?.roots?.isEmpty() == true && focused("Device or USB") }
        val tree = android.provider.DocumentsContract.buildTreeDocumentUri(targetContext.packageName + ".drive", "media")
        fun pick() {
            targetContext.grantUriPermission(targetContext.packageName, tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
            ui {
                check(model.folders.startPick())
                model.folders.finishPick(tree)
            }
        }
        val sources = mutableMapOf(FolderKind.DEVICE to "", FolderKind.DAV to "$origin/dav/")
        args.getString("samba")?.let { sources[FolderKind.SMB] = "smb://127.0.0.1:$it/Films/series" }
        for ((kind, address) in sources) {
            if (kind == FolderKind.DEVICE) {
                java.net.URL("$origin/movie.mp4").openStream().use { input ->
                    java.io.File(targetContext.cacheDir, "clip.mp4").outputStream().use { input.copyTo(it) }
                }
                pick()
            } else {
                ui { model.folders.begin(kind) }
                await("network folder form") { view()?.form == kind }
                ui { model.folders.link(address, "viewer", "wrong") }
                await("denied credentials") { view()?.notice != null && view()?.form == kind }
                ui { model.folders.link(address, "viewer", "fixture9") }
            }
            await("$kind scan") { view()?.root?.count == 1 && focused("Browse files") }
            fun browse() {
                ok()
                if (kind == FolderKind.DAV) {
                    await("nested directory") { focused("Series") }
                    ok()
                }
                await("selected file") { focused("clip.mp4") }
                ok()
            }
            browse()
            await("file ready") { focused("Play now") }
            ok()
            frames("$kind playback")
            ui { engine!!.seekTo(12000) }
            await("file seek") { engine?.let { it.isPlaying && it.currentPosition >= 12000 } == true }
            val first = ui { engine }
            mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
            await("paused") { engine?.playWhenReady == false }
            mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
            await("authorized after pause") {
                engine?.let { it.isPlaying && it.currentPosition >= 12000 && it === first } == true
            }
            exitPlayback()
            await("checkpoint") { (view()?.progress ?: 0) >= 12000 && focused("Resume at") }
            key(KeyEvent.KEYCODE_BACK)
            await("file focus restored") { focused("clip.mp4") }
            repeat(if (kind == FolderKind.DAV) 2 else 1) { key(KeyEvent.KEYCODE_BACK) }
            await("manage folder") { focused("Browse files") }
            if (kind == FolderKind.DEVICE) {
                TvDrive.hold = true
                try {
                    ui { model.folders.rescan() }
                    await("scan reading") { TvDrive.reading }
                    key(KeyEvent.KEYCODE_BACK)
                    await("cancelled scan") { view()?.notice == R.string.folder_cancelled }
                } finally { TvDrive.hold = false }
                TvDrive.mounted = false
                ui { model.folders.rescan() }
                await("drive removed") { view()?.notice == R.string.folder_failed }
                TvDrive.mounted = true
                targetContext.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                ui { model.folders.rescan() }
                await("revoked grant") { view()?.notice == R.string.folder_denied }
                key(KeyEvent.KEYCODE_BACK)
                await("one saved folder") { view()?.root == null && view()?.roots?.singleOrNull()?.count == 1 }
                pick()
                await("access restored") { view()?.root?.count == 1 && focused("Browse files") }
            }
            if (kind == FolderKind.DAV) {
                java.net.URL("$origin/fixture/dav-offline").openStream().close()
                try {
                    ui { model.folders.rescan() }
                    await("disconnected inside a subfolder") { view()?.notice == R.string.folder_failed }
                    browse()
                    await("cached file survives failed scan") { focused("Resume at") }
                    repeat(3) { key(KeyEvent.KEYCODE_BACK) }
                    await("retry available") { focused("Browse files") }
                } finally { java.net.URL("$origin/fixture/dav-online").openStream().close() }
            }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            select(R.string.folder_rescan)
            await("rescan") { view()?.root?.count == 1 && focused("Browse files") && view()?.notice == null }
            browse()
            await("resume after rescan") { focused("Resume at") }
            ok()
            frames("$kind resumed")
            check(ui { engine!!.currentPosition >= 12000 })
            exitPlayback()
            await("resumed folder playback closed") { view()?.file != null && engine == null }
            repeat(if (kind == FolderKind.DAV) 4 else 3) { key(KeyEvent.KEYCODE_BACK) }
            await("saved folders") { view()?.root == null && view()?.roots?.any { it.kind == kind } == true }
            if (kind != FolderKind.DEVICE) {
                val root = ui { view()!!.roots.single { it.kind == kind } }
                ui { model.folders.manage(root) }
                await("manage saved connection") { focused("Browse files") }
                repeat(2) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
                select(R.string.folder_relink)
                await("update password") { view()?.user == "viewer" && activity.currentFocus is EditText }
                // The password field opens the TV keyboard. Its Done action
                // submits the form while the D-pad navigates keyboard keys.
                enter("fixture9", EditorInfo.IME_ACTION_DONE)
                await("one saved connection after linking again") {
                    view()?.roots?.singleOrNull { it.kind == kind } == root && focused("Browse files")
                }
                // The IME may consume Back until it finishes closing. A
                // successful Back in the app replaces this screen synchronously.
                val linked = model.screen.value
                key(KeyEvent.KEYCODE_BACK)
                if (model.screen.value === linked) {
                    waitForIdleSync()
                    if (model.screen.value === linked) key(KeyEvent.KEYCODE_BACK)
                }
                await("returned to saved folders") { view()?.root == null && view()?.roots?.contains(root) == true }
            }
        }
        key(KeyEvent.KEYCODE_BACK)
        await("home after playback") { model.screen.value is Screen.Home }
    }

    private fun debrid() {
        fun view() = (model.screen.value as? Screen.Debrid)?.takeUnless { it.loading }?.browser
        fun focused(label: String) = (activity.currentFocus as? Button)?.text?.startsWith(label) == true
        fun ok() = key(KeyEvent.KEYCODE_DPAD_CENTER)
        ui { model.openDebrid() }
        await("empty debrid accounts") { view()?.accounts?.isEmpty() == true && focused("Link account") }
        for (service in DebridService.entries) {
            ui { model.debrid.begin(service) }
            await("link ${service.label}") { view()?.linking == service }
            if (service == DebridService.REAL) {
                await("device approval") { focused("Check approval") && view()?.code?.display == "NUVORA" }
                SystemClock.sleep(5100)
                ok()
            } else ui { model.debrid.link("fixture+key") }
            await("verified ${service.label}") { view()?.account?.service == service && focused("Browse cloud") }
            ok()
            await("cloud folder") { view()?.directory != null && focused("Aurora") }
            ok()
            await("file selection") { view()?.directory?.folder != null && (focused("Aurora.mp4") || focused("North/Aurora")) }
            ok()
            await("play action") { focused("Play now") }
            ok()
            frames("${service.label} playback")
            ui { engine!!.seekTo(12000) }
            await("cloud seek") { engine?.let { it.isPlaying && it.currentPosition >= 12000 } == true }
            val first = ui { engine }
            mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
            await("paused") { engine?.playWhenReady == false }
            mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
            await("authorized after pause") {
                engine?.let { it.isPlaying && it.currentPosition >= 12000 && it === first } == true
            }
            exitPlayback()
            await("cloud checkpoint") { (view()?.progress ?: 0) >= 12000 && focused("Resume at") }
            ok()
            frames("cloud resume")
            check(ui { engine!!.currentPosition >= 12000 })
            exitPlayback()
            await("resume focus") { focused("Resume at") }
            key(KeyEvent.KEYCODE_BACK)
            await("return to file") { focused("Aurora.mp4") || focused("North/Aurora") }
            repeat(3) { key(KeyEvent.KEYCODE_BACK) }
            await("linked accounts") { view()?.account == null && view()?.directory == null && focused("${service.ordinal + 1}   ") }
        }
        key(KeyEvent.KEYCODE_BACK)
        await("home after playback") { model.screen.value is Screen.Home }
        ui { model.openDebrid() }
        await("saved priority") { view()?.accounts?.size == 4 && focused("1   Real-Debrid") }
        key(KeyEvent.KEYCODE_DPAD_UP)
        await("all accounts") { focused("Browse all") }
        ok()
        await("combined results") { view()?.sections?.count { it.items.size == 1 } == 4 }
        repeat(2) { key(KeyEvent.KEYCODE_BACK) }
        await("back to Home") { model.screen.value is Screen.Home }
    }

    private fun addons(origin: String) {
        fun view() = (model.screen.value as? Screen.Addons)?.takeUnless { it.loading }?.browser
        fun focused(label: String) = (activity.currentFocus as? Button)?.text?.startsWith(label) == true
        ui { model.openAddons() }
        await("empty addon library") { view()?.rows?.isEmpty() == true }
        for (name in listOf("offline", "cinema")) {
            ui {
                model.addons.form()
                model.addons.review("$origin/addon/$name/manifest.json")
            }
            await("review $name") { view()?.preview != null && focused("Install") }
            select(R.string.addon_install)
            await("installed $name") { view()?.source?.id == "test.$name" }
            key(KeyEvent.KEYCODE_BACK)
            await("saved $name") { view()?.source == null }
        }
        key(KeyEvent.KEYCODE_BACK)
        await("closed addon manager") { model.screen.value is Screen.Home }
        ui { model.openAddons() }
        await("encrypted addon order") { view()?.rows?.size == 2 && focused("1   Unavailable") }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("catalog focus") { focused("Short films") }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("catalog title") { focused("Aurora") }
        holdSelect("View details","Play","Choose source","Add to My list","Collections","Mark watched")
        await("held addon title retains focus") { focused("Aurora") && view()?.item == null }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("metadata fallback") { view()?.item?.description == "A winter night." && focused("Find sources") }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("stream fallback") { view()?.issues == listOf("Unavailable") && focused("HD") }
        key(KeyEvent.KEYCODE_DPAD_UP)
        await("subtitle chooser") { focused("Addon subtitles") }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("subtitle options") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("English selected") { view()?.caption?.name == "English" && focused("HD") }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        frames("addon MP4")
        await("addon subtitle cue") { engine?.currentCues?.cues?.any { it.text.toString() == "Aurora captions" } == true }
        ui { engine!!.seekTo(12000) }
        await("addon seek") { engine?.let { it.isPlaying && it.currentPosition >= 12000 } == true }
        val first = ui { engine }
        mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        await("addon paused") { engine?.playWhenReady == false }
        mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        await("addon reauthorized") {
            engine?.let { it.isPlaying && it.currentPosition >= 12000 && it === first } == true
        }
        fun closeAddon() {
            if (ui { root.descendants.filterIsInstance<Button>().any { it.isShown &&
                    it.contentDescription == activity.getString(R.string.player_options) } }) key(KeyEvent.KEYCODE_BACK)
            if (model.screen.value is Screen.Playing) key(KeyEvent.KEYCODE_BACK)
        }
        closeAddon()
        await("addon focus and checkpoint") { (view()?.progress ?: 0) >= 12000 && focused("HD") }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("resume menu") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        frames("resumed addon MP4")
        check(ui { engine!!.currentPosition >= 12000 })
        closeAddon()
        await("return to sources") { focused("HD") }
        ui {
            model.addons.select(null)
            model.saveTracks(model.scope(requireNotNull(view()).member), TrackDefaults(subtitles = "en"))
            check(model.trackDefaults().subtitles == "en")
            model.playAddon(requireNotNull(view()).streams.single { it.name == "Adaptive" }, restart = true)
        }
        frames("extensionless addon link redirected to HLS")
        await("automatic English from the addon without opening Tracks") {
            val playing = model.screen.value as? Screen.Playing
            playing?.subtitle == null && playing?.addonSubtitle?.file?.cues?.any { block ->
                block.cues.any { it.text.toString() == "Aurora captions" }
            } == true && C.TRACK_TYPE_TEXT in engine!!.trackSelectionParameters.disabledTrackTypes
        }
        closeAddon()
        await("return to adaptive source") { focused("Adaptive") }
        repeat(5) { key(KeyEvent.KEYCODE_BACK) }
        await("back to Home") { model.screen.value is Screen.Home }
    }


    private fun servers(origin: String) {
        fun view() = (model.screen.value as? Screen.Servers)?.takeUnless { it.loading }?.browser
        fun control(path: String) {
            val request = java.net.URL("$origin/fixture/$path").openConnection() as javax.net.ssl.HttpsURLConnection
            try { check(request.responseCode == 204) } finally { request.disconnect() }
        }
        control("media-reset")
        ui { model.mediaServers() }
        await("empty server list for this library") { view()?.accounts?.isEmpty() == true }
        for (type in MediaSystem.entries) {
            ui {
                model.servers.add(type)
                model.servers.login(origin, "viewer", if (type == MediaSystem.PLEX) "PLEX-test" else "test")
            }
            await("$type library focus") {
                view()?.libraries?.singleOrNull()?.name == "Cinema" && activity.currentFocus is ListView
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("$type movie focus") {
                view()?.rows?.videos?.singleOrNull()?.name == "Test film" && activity.currentFocus is ListView
            }
            holdSelect("View details","Play","Choose source","Add to My list","Collections")
            await("$type title actions keep movie focus") { activity.currentFocus is ListView && activity.hasWindowFocus() }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("$type playback menu") { !activity.hasWindowFocus() }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            frames("$type direct MP4")
            ui { engine!!.seekTo(12000) }
            await("$type seeking") { engine?.let { it.isPlaying && it.currentPosition >= 12000 } == true }
            val first = ui { engine }
            mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
            await("$type paused") { engine?.playWhenReady == false }
            mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
            await("$type authorized resume") {
                engine?.let { it.isPlaying && it.currentPosition >= 12000 && it === first } == true
            }
            exitPlayback()
            await("$type progress and focus") {
                (view()?.rows?.videos?.singleOrNull()?.ms ?: 0) >= 12000 && activity.currentFocus is ListView
            }
            holdSelect("View details","Choose source","Collections",dismiss=false)
            repeat(2) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            fun hasOption(label: String) = android.view.inspector.WindowInspector.getGlobalWindowViews()
                .filterIsInstance<ViewGroup>().any { panel -> panel.hasWindowFocus() &&
                    panel.descendants.filterIsInstance<TextView>().any { it.isShown && it.text.startsWith(label) } }
            await("$type current editions") { hasOption("#1 · 720p") && hasOption("#2 · 1080p") }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("$type resume menu") { hasOption("Transcode on server") }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            frames("$type HLS")
            check(ui { (model.screen.value as Screen.Playing).stream.external?.let {
                it.transcode && it.video.selectedCut == "alternative"
            } == true && engine!!.currentPosition >= 12000 })
            control("revoke-media/$type")
            ui { model.verifySession() }
            await("$type denied, player closed") { view()?.notice == R.string.media_denied && engine == null }
            ui { model.servers.select(requireNotNull(view()).accounts.last()) }
            await("$type cannot reopen") { view()?.notice == R.string.media_denied }
        }
        key(KeyEvent.KEYCODE_BACK)
        await("returned to Home") { model.screen.value is Screen.Home }
    }

    private fun catalog(writer: LibrarySource, origin: String) {
        val account = Xtream(origin, "test user", "sample+pass&key")
        account.test()
        val name = "Catalog test"
        fun source() = writer.playlists().single { it.name == name }
        fun publish(previous: Playlist?, halfway: () -> Unit = {}) {
            var rows = 0
            val start = SystemClock.elapsedRealtime()
            val live = Choice(Catalog.LIVE, name, if (previous == null) "1" else "2")
            val result = account.playlist(live, { if (++rows == 5000) halfway() }) {
                writer.publish(PlaylistTarget(name, previous), it, {}, {})
            }
            check(result.result == ImportSummary(10000, 0) && rows == 10000)
            results.appendLine("Published $rows channels in ${SystemClock.elapsedRealtime() - start} ms")
        }
        step = "catalog import"
        publish(null)
        val row = source()
        val channel = writer.library(Filter(playlist = row.id)).items.first()
        writer.favorite(channel.id, true)
        step = "cancel replacement"
        try {
            publish(row) { throw java.util.concurrent.CancellationException() }
            error("Cancellation ignored")
        } catch (_: java.util.concurrent.CancellationException) {
            check(source() == row)
        }
        fun favorite() = (model.screen.value as? Screen.Library)?.page?.items?.singleOrNull { it.id == channel.id }
        ui { model.search("favorites", "") }
        await("original favorite after cancellation") { favorite()?.title == "Channel 1" }
        ui { model.play(requireNotNull(favorite())) }
        frames("favorite playing before refresh")
        val player = ui { requireNotNull(engine) }
        val before = ui { player.currentPosition }
        var midpoint = before
        publish(row) {
            await("video advancing during refresh") {
                engine === player && player.isPlaying && player.currentPosition > before
            }
            midpoint = ui { player.currentPosition }
        }
        await("same player advances after publication") {
            engine === player && player.isPlaying && player.currentPosition > midpoint
        }
        exitPlayback()
        await("updated favorite after refresh") { favorite()?.title == "Updated 1" }
        writer.changePlaylist(source(), null, false)
        if (writer is LocalLibrary) {
            liveJitter(writer, origin, "error")
            liveJitter(writer, origin, "jitter")
            liveJitter(writer, origin, "recovery")
        }
    }

    private fun liveJitter(writer: LocalLibrary, origin: String, scenario: String) {
        val file = "#EXTINF:-1,Delayed segments\n$origin/rolling/$scenario.m3u8"
        writer.publish(PlaylistTarget("Jitter"),file.byteInputStream(),{}, {})
        val playlist = writer.playlists().single { it.name == "Jitter" }
        val channel = writer.library(Filter(playlist = playlist.id)).items.single()
        ui { model.play(channel) }
        frames("rolling stream started")
        val player = ui { requireNotNull(engine) }
        var stalls = 0
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_BUFFERING) stalls++
            }
        }
        val before = ui {
            player.addListener(listener)
            results.appendLine("Initial live reserve ${player.duration-player.currentPosition} ms, buffered ${player.totalBufferedDuration} ms")
            requireNotNull(player.videoDecoderCounters).renderedOutputBufferCount
        }
        step = "delayed HLS segments ($scenario)"
        val duration = if (scenario == "error") 17500L else 15000L
        SystemClock.sleep(duration)
        ui {
            player.removeListener(listener)
            val frames = requireNotNull(player.videoDecoderCounters).renderedOutputBufferCount - before
            results.appendLine("$scenario recorded $stalls stalls and $frames frames in $duration ms")
            check(engine === player && player.isPlaying)
            if (scenario != "recovery") check(stalls == 0 && frames >= 315)
            else check(stalls <= 1 && frames >= 140)
        }
        exitPlayback()
        await("jitter stream closed") { engine == null }
        writer.changePlaylist(playlist, null, false)
    }

    private val styledTracks = TrackDefaults("de", "en",
        SubtitleAppearance(SubtitleSize.LARGER, SubtitleStyle.YELLOW_ON_BLACK))

    private val seekDefaults = TrackDefaults(rewindSeconds = 10, forwardSeconds = 30)

    private fun chooseSetting(category:String, label:Int) {
        await("Focus $category tile") { root.descendants.firstOrNull { it.contentDescription==category }?.requestFocus()==true }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("Focus setting") {
            root.descendants.filterIsInstance<Button>().firstOrNull { it.text==activity.getString(label) }?.requestFocus()==true
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("Open settings dialog") { !activity.hasWindowFocus() }
    }

    private fun editDefaults(reset: Boolean, forced: Boolean = false, seek: Boolean = false) {
        val home = model.screen.value as Screen.Home
        await("Home settings button focused") {
            if (loadingHome()) return@await false
            val settings = root.descendants.filterIsInstance<Button>().singleOrNull {
                it.isShown && it.text == activity.getString(R.string.settings)
            } ?: return@await false
            if (!settings.hasFocus()) {
                settings.requestFocus()
                return@await false
            }
            activity.hasWindowFocus()
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        chooseSetting("Playback",R.string.track_defaults)
        fun press(label: Int) {
            val text = activity.getString(label)
            step = text
            val node = requireNotNull(uiAutomation.rootInActiveWindow)
                .findAccessibilityNodeInfosByText(text).single { it.text == text }
            if (!node.isFocused) check(node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS))
            key(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        fun choose(steps: Int) {
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            repeat(steps) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        fun moveTo(field: Int) {
            val prefix = activity.getString(field) + " · "
            repeat(8) {
                val reached = ui {
                    android.view.inspector.WindowInspector.getGlobalWindowViews().any {
                        it.hasWindowFocus() && (it.findFocus() as? Button)?.text?.startsWith(prefix) == true
                    }
                }
                if (reached) return
                key(KeyEvent.KEYCODE_DPAD_DOWN)
            }
            error("Playback setting was unreachable")
        }
        if (reset) press(R.string.guide_reset)
        if (seek) {
            moveTo(R.string.seek_rewind)
            choose(1)
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            choose(2)
        } else if (forced) {
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
        } else if (!reset) {
            choose(0)
            moveTo(R.string.caption_size)
            choose(SubtitleSize.LARGER.ordinal)
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            choose(SubtitleStyle.YELLOW_ON_BLACK.ordinal)
            val window = requireNotNull(uiAutomation.rootInActiveWindow)
            check(window.findAccessibilityNodeInfosByText(activity.getString(R.string.caption_sample)).isNotEmpty())
        }
        press(R.string.guide_save)
        val expected = when {
            seek -> seekDefaults
            forced -> TrackDefaults(subtitles = TrackDefaults.FORCED)
            reset -> TrackDefaults()
            else -> styledTracks
        }
        await("saved playback defaults") { activity.hasWindowFocus() && model.trackDefaults() == expected }
        while((model.screen.value as? Screen.Home)?.settingsPage!=null)ui { model.settingsBack() }
    }

    // Draw only the app's subtitle layer. This checks rendered text independently
    // of the saved settings and never captures the display or video surface.
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun checkCaptionRendering() {
        step = "rendered subtitle color and height"
        val image = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        ui {
            val view = requireNotNull(root.descendants.filterIsInstance<PlayerView>().single().subtitleView)
            val canvas = Canvas(image)
            canvas.scale(image.width.toFloat() / view.width, image.height.toFloat() / view.height)
            view.draw(canvas)
        }
        val yellow = activity.getColor(R.color.caption_yellow)
        val row = IntArray(image.width)
        val lines = (0 until image.height).count { y ->
            image.getPixels(row, 0, image.width, 0, y, image.width, 1)
            row.any { it == yellow }
        }
        image.recycle()
        results.appendLine("yellow caption height at 360p: $lines rows")
        // A 150% cue has a 29px em at 360p. Its glyphs should exceed the
        // regular-size text height while staying within one line.
        check(lines in 17..32)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun recording(origin: String) {
        val scope = requireNotNull(model.recordingScope())
        val api = if (model.standalone) null else Connect(requireNotNull(SessionStore(targetContext).restore()))
        fun source() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == "Recorder" }
        val tags = "#EXTINF:-1 nuvora-connections=\"1\","
        val file = "${tags}Rolling\n$origin/rolling/$scope.m3u8\n${tags.dropLast(1)} tvg-id=\"finite\",Finite\n$origin/multi/Finite.m3u8" +
            "\n${tags}Transport\n$origin/transport.ts\n${tags}Fragmented\n$origin/fragmented.m3u8\n${tags}Split\n$origin/split.mpd"
        ui { model.publishPlaylist(PlaylistTarget("Recorder"), file = { file.byteInputStream() }) }
        await("recordable channels imported") { source()?.entries == 5 }
        ui { model.openPlaylist(requireNotNull(source())) }
        await("channel list") { model.screen.value is Screen.Library }
        val items = (model.screen.value as Screen.Library).page.items.associateBy { it.title }
        fun press(label: String) {
            await(label) {
                android.view.inspector.WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                    .filter { it.hasWindowFocus() }.flatMap { it.descendants.toList() }
                    .filterIsInstance<TextView>().firstOrNull { it.isShown &&
                        (it.text.toString().equals(label, true) || it.contentDescription == label)
                    }?.let { if (it is Button) it.requestFocus() else (it.parent as? android.widget.ListView)?.let { list ->
                        list.setSelection(0)
                        list.requestFocus()
                    } } == true
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        ui { model.play(items.getValue("Rolling")) }
        frames("rolling stream")
        press(activity.getString(R.string.player_options))
        press(activity.getString(R.string.rec_shift))
        await("timeshift selected") { (model.screen.value as? Screen.Playing)?.timeshift == true }
        frames("timeshift playing")
        await("enough buffered history") { (engine?.currentPosition ?: 0) > 4000L }
        val player = ui { engine!! }
        ui { player.pause() }
        val (position, duration) = ui { player.currentPosition to player.duration }
        await("buffer grows while paused") { !player.isPlaying && player.duration > duration }
        if (api != null) {
            check(api.devices().single { it.current }.activePlaybacks == 1)
            check((runCatching { api.stream(items.getValue("Finite").id) }.exceptionOrNull() as? ServerError)?.status == 409)
        }
        ui { player.seekBack() }
        await("rewound while paused") { player.currentPosition < position - 1000 && !player.isPlaying }
        ui { player.play() }
        frames("resumed from buffer")
        leaveRecordingPlayer()
        await("left timeshift") { model.screen.value is Screen.Library }
        ui { model.play(items.getValue("Finite")) }
        frames("authorized finite feed")
        press(activity.getString(R.string.player_options))
        press(activity.getString(R.string.rec_now))
        press(activity.getString(R.string.rec_minutes, 15))
        press(activity.getString(R.string.rec_confirm))
        await("returned to library") { model.screen.value is Screen.Library }
        val rows = model.recordings
        await("recording finished") { rows.list(scope).singleOrNull()?.pending == false }
        val row = rows.list(scope).single()
        results.appendLine("Recording ${row.status} ${row.bytes} bytes")
        check(row.status == RecordingStatus.COMPLETE)
        ui { model.watch(row) }
        frames("local recording decoded")
        check(ui { engine!!.currentMediaItem?.localConfiguration?.uri?.scheme } == "file")
        leaveRecordingPlayer()
        await("recording closed") { model.screen.value is Screen.Library }
        rows.delete(row)
        check(rows.list(scope).isEmpty())
        for (name in listOf("Transport", "Fragmented", "Split")) {
            ui { model.play(items.getValue(name)) }
            frames("$name live")
            ui { model.shift(model.screen.value as Screen.Playing) }
            await("$name timeshift selected") {
                (model.screen.value as? Screen.Playing)?.timeshift == true &&
                    engine?.currentMediaItem?.localConfiguration?.uri?.scheme == "file"
            }
            frames("$name timeshift decoded")
            check(ui { engine!!.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) })
            leaveRecordingPlayer()
            await("$name timeshift closed") { model.screen.value is Screen.Library }
            val start = epochSeconds()
            val plan = rows.schedule(Recording(scope, items.getValue(name).id, name, start, start + 60))
            await("$name captured") { rows.get(plan.id)?.pending == false }
            val saved = requireNotNull(rows.get(plan.id))
            results.appendLine("$name ${saved.status} ${saved.bytes} bytes")
            check(saved.status == RecordingStatus.COMPLETE)
            ui { model.watch(saved) }
            frames("$name decoded")
            check(ui { engine!!.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) })
            check(ui { engine!!.currentMediaItem?.localConfiguration?.uri?.scheme } == "file")
            ui { engine!!.seekTo(4200) }
            await("$name seeks with audio") { engine?.isPlaying == true && (engine?.currentPosition ?: 0) > 5000 }
            leaveRecordingPlayer()
            await("$name closed") { model.screen.value is Screen.Library }
            rows.delete(saved)
        }
        ui { model.playlists() }
        await("return to recording playlist") { source() != null }
        val clock = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US)
        val now = System.currentTimeMillis()
        fun time(seconds: Int) = clock.format(java.util.Date(now + seconds * 1000))
        val xml = """<tv>
            <programme channel="finite" start="${time(-60)}" stop="${time(12)}"><title>Current</title></programme>
            <programme channel="finite" start="${time(12)}" stop="${time(300)}"><title>Bulletin</title></programme>
            </tv>"""
        ui { model.publishPlaylist(PlaylistTarget("Recorder", source(), guide = true), file = { xml.byteInputStream() }) }
        await("guide imported") { source()?.revision == 2 }
        ui { model.openGuide(requireNotNull(source())) }
        await("recording guide focused") { activity.currentFocus is GuideGrid }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("selected finite feed") { activity.currentFocus?.contentDescription.toString().contains("Current") }
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        await("future programme") { activity.currentFocus?.contentDescription.toString().contains("Bulletin") }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        press(activity.getString(R.string.rec_guide))
        press(activity.getString(R.string.rec_confirm))
        await("future recording booked") { rows.list(scope).singleOrNull()?.status == RecordingStatus.PLANNED }
    }

    private fun advanced(origin: String) {
        val api = if (model.standalone) null else Connect(requireNotNull(SessionStore(targetContext).restore()))
        fun source() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == "Multiview" }
        fun panel() = android.view.inspector.WindowInspector.getGlobalWindowViews()
            .filterIsInstance<ViewGroup>().singleOrNull { it.hasWindowFocus() && it !== root }
        fun press(name: String) {
            await(name) {
                panel()?.descendants?.filterIsInstance<Button>()?.firstOrNull {
                    it.isEnabled && it.text == name
                }?.requestFocus() == true
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        fun controls()=ui { root.descendants.filterIsInstance<Button>().any {
            it.isShown && it.contentDescription == activity.getString(R.string.player_options)
        } }
        fun hideControls() { if (controls()) key(KeyEvent.KEYCODE_BACK) }
        fun leaveLive() {
            hideControls()
            if(model.screen.value is Screen.Playing) key(KeyEvent.KEYCODE_BACK)
        }
        fun options(label: Int) {
            if(!controls()) key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("options available") {
                activity.hasWindowFocus() && root.descendants.filterIsInstance<Button>().singleOrNull {
                    it.contentDescription == activity.getString(R.string.player_options)
                }?.requestFocus() == true
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            press(activity.getString(label))
        }
        fun slots(count: Int) {
            if (api == null) return
            step = "checking $count slots"
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (api.devices().single { it.current }.activePlaybacks != count) {
                check(SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(100)
            }
            results.appendLine("Confirmed $count slots")
        }
        fun players() = root.descendants.filterIsInstance<PlayerView>().mapNotNull { it.player as? ExoPlayer }.toList()
        val file = listOf("North","South","Offline","Restricted").joinToString("\n") {
            val cap = if (it == "Restricted") 1 else 2
            "#EXTINF:-1 nuvora-connections=\"$cap\",$it\n$origin/multi/$it.m3u8"
        }
        ui { model.publishPlaylist(PlaylistTarget("Multiview"), file = { file.byteInputStream() }) }
        await("multiview playlist ready") { source()?.entries == 4 }
        ui { model.openPlaylist(requireNotNull(source())) }
        await("channels") { model.screen.value is Screen.Library }
        val items = (model.screen.value as Screen.Library).page.items.associateBy { it.title }
        ui { model.play(items.getValue("North")) }
        await("network loss triggers bounded reconnect") {
            root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text == activity.getString(R.string.reconnecting) }
        }
        downloadPlaylist("$origin/recover") { it.read() }
        frames("stream recovered")
        await("stalled HLS segment shows buffering after playback started") {
            root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text == activity.getString(R.string.rebuffering) }
        }
        await("stalled live stream reconnects without a network error") {
            root.descendants.filterIsInstance<TextView>().any { it.isShown && it.text == activity.getString(R.string.reconnecting) }
        }
        frames("automatic recovery after mid-stream stall")
        val first = ui { engine!! }
        options(R.string.multiview)
        press("Playlists and groups")
        press("‹  Playlists")
        press("Multiview")
        press("All channels")
        press("Restricted")
        await("provider limit, first stays active") {
            first.isPlaying && panel()?.descendants?.filterIsInstance<TextView>()?.any {
                it.text == activity.getString(R.string.multiview_limit)
            } == true
        }
        slots(1)
        key(KeyEvent.KEYCODE_BACK)
        fun pair() {
            options(R.string.multiview)
            press("South")
            await("two HLS decoders advancing") {
                val pair = players()
                pair.size == 2 && pair.first() === first && pair.all { player ->
                    player.isPlaying && (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) >= 24
                }
            }
            slots(2)
        }
        fun sound(index: Int) {
            val name = if (index == 0) "North" else "South"
            val other = if (index == 0) "South" else "North"
            await("only $name audio advancing") {
                val pair = players()
                pair.size == 2 && pair.all { it.isPlaying } &&
                    pair[index].currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) &&
                    pair[index].audioFormat != null && pair[1-index].audioFormat == null &&
                    !pair[1-index].currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) &&
                    root.descendants.none { it.isShown && it is TextView && it.text == "South" } &&
                    root.descendants.filterIsInstance<Button>().any {
                        it.text == activity.getString(R.string.multiview_audio, other)
                    }
            }
            val before = ui { players().map { it.videoDecoderCounters!!.renderedOutputBufferCount } }
            await("both videos advancing with $name audio") {
                val pair = players()
                pair.size == 2 && pair.indices.all { pair[it].videoDecoderCounters!!.renderedOutputBufferCount > before[it]+3 }
            }
        }
        pair()
        sound(1)
        val outputs=IntArray(2)
        ui {
            players().forEachIndexed { index, player ->
                player.addAnalyticsListener(object:AnalyticsListener {
                    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime,
                            audioTrackConfig: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) {
                        outputs[index]=audioTrackConfig.encoding
                    }
                })
            }
        }
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        sound(0)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        sound(1)
        val encodings=ui { outputs.map { androidx.media3.common.util.Util.getEncodingString(it) } }
        check(outputs.all { it!=0 })
        results.appendLine("Audio outputs on switch: "+encodings.joinToString())
        hideControls()
        if(ui { players().size==2 }) key(KeyEvent.KEYCODE_BACK)
        await("Back keeps the primary") { players() == listOf(first) && first.audioFormat != null && first.isPlaying }
        slots(1)
        pair()
        ui { model.verifySession() }
        SystemClock.sleep(500)
        slots(2)
        hideControls()
        if(ui { players().size==2 }) key(KeyEvent.KEYCODE_BACK)
        leaveLive()
        await("both players detached") { model.screen.value is Screen.Library && players().isEmpty() }
        slots(0)

        ui { model.play(items.getValue("North")) }
        frames("primary restarted")
        options(R.string.multiview)
        press("Offline")
        await("unavailable secondary releases only its slot") {
            players().singleOrNull()?.isPlaying == true && root.descendants.filterIsInstance<TextView>().any {
                it.isShown && it.text == activity.getString(R.string.multiview_error)
            }
        }
        slots(1)
        hideControls()
        key(KeyEvent.KEYCODE_BACK)
        await("failed pane closed") { root.descendants.filterIsInstance<Button>().none {
            it.isShown && it.text==activity.getString(R.string.multiview_close)
        } }
        key(KeyEvent.KEYCODE_DPAD_UP)
        await("next channel tuned") { model.liveTitle?.title == "South" }
        frames("second channel playing")
        val original = ui { engine!! }
        options(R.string.background_listen)
        val before = ui { original.currentPosition }
        background {
            await("background audio advanced on the same player") {
                original.isPlaying && original.currentPosition > before + 1300 && original.audioFormat != null &&
                    !original.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
            }
            slots(1)
        }
        await("video reattached without a new stream") {
            engine === original && original.isPlaying && original.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
        }
        options(R.string.background_disable)
        leaveLive()
        await("left audio") { model.screen.value is Screen.Library }
        slots(0)
        ui { model.play(items.getValue("Offline")) }
        await("unavailable stream") { model.liveTitle?.title == "Offline" && engine != null }
        options(R.string.backup_choose)
        press("North")
        await("backup saved") { (model.screen.value as? Screen.Playing)?.let { model.backup(it) } == items.getValue("North").id }
        await("failed feed replaced") { model.liveTitle?.title == "North" }
        frames("backup decoded")
        slots(1)
        if (api != null) {
            val stream = ui { engine!! }
            val slot = api.devices().single { it.current }
            options(R.string.background_listen)
            background {
                // The normal periodic check must also apply while the activity is stopped.
                api.changeDevice(slot, DeviceAction.STOP)
                await("background stop honored") {
                    (model.screen.value as? Screen.Problem)?.message == R.string.playback_expired && !stream.isPlaying
                }
            }
            slots(0)
            ui { model.reload() }
        } else leaveLive()
        await("channel list restored") { model.screen.value is Screen.Library }
        key(KeyEvent.KEYCODE_BACK)
        await("playlist restored") { source() != null }
        ui { model.changePlaylist(requireNotNull(source()), null, false) }
        await("playlist removed") { model.screen.value is Screen.Playlists && source() == null }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun output(origin: String) {
        val clips = (0..5).map { "startup/$it.mp4" }
        val formats = listOf("hevc.mp4", "vp9.mkv", "av1.mp4", "ac3.mp4", "eac3.mp4",
            "dts.mkv", "truehd.mkv", "pcm.mp4", "route.mp4", "hdr-plus.mp4")
        val scope = model.scope((model.screen.value as Screen.Playlists).member)
        val file = (clips + formats).joinToString("\n") { "#EXTINF:45,$it\n$origin/$it" }
        fun source() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == "Output" }
        ui { model.publishPlaylist(PlaylistTarget("Output"), file = { file.byteInputStream() }) }
        await("output fixtures imported") { source()?.entries == clips.size + formats.size }
        ui { model.openPlaylist(requireNotNull(source())) }
        fun start(name: String): Long {
            await("ready for $name") { model.screen.value is Screen.Library }
            return ui {
                val item = (model.screen.value as Screen.Library).page.items.single { it.title == name }
                SystemClock.elapsedRealtime().also { model.play(item) }
            }
        }
        results.appendLine("initial ${ui { root.display.mode }}")
        for (clip in clips) {
            val begin = start(clip)
            while (!ui {
                val player = engine ?: return@ui false
                val counters = player.videoDecoderCounters ?: return@ui false
                counters.ensureUpdated()
                player.isPlaying && counters.renderedOutputBufferCount > 0
            }) {
                check(SystemClock.elapsedRealtime() - begin < 15000)
                SystemClock.sleep(10)
            }
            results.appendLine("playing with video in ${SystemClock.elapsedRealtime() - begin} ms")
            frames("24 frames")
            key(KeyEvent.KEYCODE_BACK)
            if (ui { engine != null }) key(KeyEvent.KEYCODE_BACK)
        }
        val initial = ui { root.display.mode }
        var directAc3 = false
        for (fileName in formats) {
            val settings = when (fileName) {
                "hevc.mp4", "vp9.mkv" -> OutputSettings(DisplayMatch.SOURCE, Decoder.HARDWARE)
                "av1.mp4" -> OutputSettings(decoder = Decoder.HARDWARE)
                "route.mp4" -> OutputSettings(DisplayMatch.RATE)
                "pcm.mp4" -> OutputSettings(DisplayMatch.OFF, Decoder.SOFTWARE, false)
                else -> OutputSettings()
            }
            model.trackPreferences.save(scope, TrackDefaults(output = settings))
            await("format library") { model.screen.value is Screen.Library }
            val before = (model.screen.value as Screen.Library).page.items.single { it.title == fileName }
            start(fileName)
            fun warning(label: Int) = root.descendants.filterIsInstance<TextView>().any {
                it.isShown && it.text == activity.getString(label)
            }
            await("video or unsupported format for $fileName") {
                val player = engine ?: return@await false
                // A decoder can accept a track and still fail before the
                // first frame. Keep that distinct from an unsupported track.
                if (warning(R.string.decoder_failed) && player.playerError != null) {
                    results.appendLine("Decoder failure code ${player.playerError?.errorCode}")
                    error("Decoder failed during output check")
                }
                val counters = player.videoDecoderCounters
                counters?.ensureUpdated()
                warning(R.string.video_unsupported) && !player.isPlaying ||
                    player.isPlaying && (counters?.renderedOutputBufferCount ?: 0) >= 30
            }
            // HDMI changes may temporarily remove the audio route. Sample
            // again after the display has had time to renegotiate it.
            SystemClock.sleep(when (settings.match) {
                DisplayMatch.RATE -> 10000
                DisplayMatch.SOURCE -> 3700
                else -> 1200
            })
            val mode = ui { root.display.mode }
            val request = ui { activity.window.attributes.preferredDisplayModeId }
            results.appendLine("active $mode request $request")
            val unsupported = ui { warning(R.string.video_unsupported) }
            val text = outputStats(if (settings.match == DisplayMatch.SOURCE || fileName == "hdr-plus.mp4") 3 else 1)
            results.appendLine(text)
            if (unsupported) {
                check(fileName == "av1.mp4" && text.contains("Stopped") && !text.contains("Player startup"))
                results.appendLine("unsupported AV1 stopped before playback")
            } else {
                check(text.contains("Video decoder") && text.contains("Rendered"))
                val audioSelected = ui { engine?.currentTracks?.isTypeSelected(C.TRACK_TYPE_AUDIO) == true }
                if (audioSelected) check(text.contains("Audio output"))
                else {
                    check(ui { warning(R.string.audio_unsupported) })
                    check(settings.match != DisplayMatch.SOURCE)
                    results.appendLine("no compatible audio track after switching")
                }
                if (fileName == "hdr-plus.mp4") {
                    check("Video format\nHDR10+ · Profile A" in text && "Video codec\nHEVC (H.265)" in text)
                }
                if (fileName == "pcm.mp4") check(text.contains("Audio output\nPCM"))
                if (fileName == "ac3.mp4") directAc3 = text.contains("Audio output\nAC3")
                if (fileName == "route.mp4" && directAc3) {
                    check(audioSelected && text.contains("Audio output\nAC3"))
                    check(request == 0 && mode.modeId == initial.modeId)
                }
                if (settings.match == DisplayMatch.SOURCE) {
                    val rate = if (fileName == "hevc.mp4") 24f else 25f
                    val width = if (fileName == "hevc.mp4") 1920 else 640
                    val modes = ui { root.display.supportedModes }
                    val expected = modes.firstOrNull {
                        it.physicalWidth == width && kotlin.math.abs(it.refreshRate - rate) < .01f
                    } ?: modes.firstOrNull {
                        it.physicalWidth == initial.physicalWidth && kotlin.math.abs(it.refreshRate - rate) < .01f
                    }
                    if (expected != null && kotlin.math.abs(initial.refreshRate - rate) > .01f &&
                        initial.refreshRate % rate > .01f) {
                        check(request == expected.modeId)
                        if (mode.modeId != expected.modeId) results.appendLine("display declined requested mode")
                    }
                }
            }
            key(KeyEvent.KEYCODE_BACK)
            if (ui { engine != null }) key(KeyEvent.KEYCODE_BACK)
            await("original mode after exit") {
                model.screen.value is Screen.Library && activity.window.attributes.preferredDisplayModeId == 0 &&
                    root.display.mode.modeId == initial.modeId
            }
            if (unsupported) {
                val item = (model.screen.value as Screen.Library).page.items.single { it.title == fileName }
                check(!item.watched && item.seconds == 0.0 && item.revision == before.revision)
            }
        }
        model.trackPreferences.save(scope, TrackDefaults())
        await("output library") { model.screen.value is Screen.Library }
        key(KeyEvent.KEYCODE_BACK)
        await("output playlist") { source() != null }
        ui { model.changePlaylist(requireNotNull(source()), null, false) }
        await("output removed") { model.screen.value is Screen.Playlists && source() == null }
        if (model.standalone) decoderFallback(origin)
    }

    // Inject a nonexistent first decoder only in this isolated player. Keep
    // the real platform candidates so Media3 must recover and render frames.
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun decoderFallback(origin: String) {
        val rejected = "OMX.nuvora.unavailable"
        var failed = false
        var opened = ""
        val view = ui { PlayerView(activity).also { root.addView(it, 320, 180) } }
        val player = ui {
            val factory = OutputRenderers(activity, OutputSettings()).setMediaCodecSelector { mime, secure, tunnel ->
                val available = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunnel)
                if (mime != "video/avc" || available.isEmpty()) available else {
                    val real = available.first()
                    val missing = MediaCodecInfo.newInstance(rejected, mime, real.codecMimeType, real.capabilities,
                        true, false, true, false, secure)
                    listOf(missing) + available
                }
            }
            ExoPlayer.Builder(activity, factory).build().apply {
                view.player = this
                addAnalyticsListener(object : AnalyticsListener {
                    override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) {
                        failed = true
                    }
                    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
                                                           initializedTimestampMs: Long, initializationDurationMs: Long) {
                        opened = decoderName
                    }
                })
                setMediaItem(androidx.media3.common.MediaItem.fromUri("$origin/movie.mp4"))
                prepare()
                play()
            }
        }
        try {
            await("decoder initialization failure followed by video") {
                val counters = player.videoDecoderCounters ?: return@await false
                counters.ensureUpdated()
                failed && opened.isNotEmpty() && opened != rejected && counters.renderedOutputBufferCount >= 24
            }
            results.appendLine("recovered with $opened")
        } finally {
            ui {
                view.player = null
                root.removeView(view)
                player.release()
            }
        }
    }

    // Only the generated moving test pattern. No screenshots of the device or user content.
    private fun videoPixels(): Int {
        val surface = ui { root.descendants.filterIsInstance<PlayerView>().single().videoSurfaceView as android.view.SurfaceView }
        val bitmap = android.graphics.Bitmap.createBitmap(64, 36, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            val result = java.util.concurrent.ArrayBlockingQueue<Int>(1)
            android.view.PixelCopy.request(surface, bitmap, { result.add(it) }, android.os.Handler(activity.mainLooper))
            check(result.poll(2, java.util.concurrent.TimeUnit.SECONDS) == android.view.PixelCopy.SUCCESS)
            val pixels = IntArray(64 * 36)
            bitmap.getPixels(pixels, 0, 64, 0, 0, 64, 36)
            return pixels.contentHashCode()
        } finally {
            bitmap.recycle()
        }
    }

    private fun outputStats(repeats: Int = 1): String {
        fun panel() = android.view.inspector.WindowInspector.getGlobalWindowViews()
            .filterIsInstance<ViewGroup>().singleOrNull { it.hasWindowFocus() && it !== root }
        val times = mutableListOf<Long>()
        val motion = mutableListOf<Long>()
        repeat(repeats) { index ->
            val originalMode = ui { root.display.mode.modeId }
            val start = SystemClock.elapsedRealtime()
            ui { root.descendants.filterIsInstance<Button>().single {
                it.contentDescription == activity.getString(R.string.player_options)
            }.performClick() }
            while (!ui { panel()?.findFocus() != null }) {
                check(SystemClock.elapsedRealtime() - start < 3000) { "Playback options lost focus" }
                SystemClock.sleep(10)
            }
            times.add(SystemClock.elapsedRealtime() - start)
            if (repeats > 1) {
                val first = videoPixels()
                val opened = SystemClock.elapsedRealtime()
                do {
                    SystemClock.sleep(120)
                    check(SystemClock.elapsedRealtime() - opened < 1500) { "Video froze under playback options" }
                } while (videoPixels() == first)
                motion.add(SystemClock.elapsedRealtime() - opened)
                if (repeats == 3) SystemClock.sleep(900)
                val mode = ui { root.display.mode.modeId }
                check(mode == originalMode) { "Playback options changed display mode from $originalMode to $mode" }
            }
            if (index + 1 < repeats) key(KeyEvent.KEYCODE_BACK)
        }
        results.appendLine("options focus in ms: $times, motion in ms: $motion")
        check(times.all { it < 1000 }) { "Playback options stalled: $times" }
        ui { panel()!!.descendants.filterIsInstance<Button>().single {
            it.text == activity.getString(R.string.stats_title)
        }.performClick() }
        fun readings() = panel()?.descendants?.filterIsInstance<TextView>()
            ?.filter { it.visibility == android.view.View.VISIBLE }?.joinToString { it.text }.orEmpty()
        await("output readings") {
            val text = readings()
            text.contains("Display mode") && text.contains("HDR decoder profiles") &&
                !text.contains(activity.getString(R.string.track_loading))
        }
        val text = ui { readings() }
        key(KeyEvent.KEYCODE_BACK)
        key(KeyEvent.KEYCODE_BACK)
        return text
    }

    private fun unified(origin: String) {
        val file = """#EXTINF:45,Harbour (2024) 720p
            |$origin/archive.mp4
            |#EXTINF:45,Harbour (2024) 1080p
            |$origin/tracks.mp4
            |#EXTINF:45,Harbour (1961)
            |$origin/old.mp4
            |#EXTINF:45 series-id="reef" season="1" episode="1",Reef S01E01
            |$origin/series/first.mp4
            |#EXTINF:45 series-id="reef" season="2" episode="3",Reef S02E03
            |$origin/series/episode.mp4""".trimMargin()
        fun source() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == "Editions" }
        fun view() = (model.screen.value as? Screen.Unified)?.takeUnless { it.loading }?.browser
        fun focused(label: String) = (activity.currentFocus as? Button)?.text?.startsWith(label) == true
        ui { model.publishPlaylist(PlaylistTarget("Editions"), file = { file.byteInputStream() }) }
        await("versions imported") { source()?.entries == 5 }
        ui { model.home() }
        await("home") { model.screen.value is Screen.Home }
        ui { model.openUnified() }
        select(R.string.refresh)
        await("two versions and one remake") {
            val rows = view()?.page?.filter { it.version.title.startsWith("Harbour") }
            rows?.map { it.count } == listOf(2,1)
        }
        ui { check(root.descendants.filterIsInstance<Button>().single {
            it.text.startsWith("Harbour (2024)")
        }.requestFocus()) }
        holdSelect("View details","Play","Choose source","Add to My list","Collections","Mark watched")
        await("Holding an indexed edition kept the selected work") { focused("Harbour (2024)") }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        select(R.string.unified_auto)
        frames("preferred video")
        ui {
            check((model.screen.value as Screen.Playing).stream.url.endsWith("/tracks.mp4"))
            engine!!.seekTo(12000L)
        }
        await("advanced") { engine!!.currentPosition >= 12000L }
        exitPlayback()
        await("versions restored") { focused("Play automatically") }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("manual version") { focused("Play · Editions") }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        frames("manual video")
        ui { check((model.screen.value as Screen.Playing).stream.url.endsWith("/archive.mp4")) }
        exitPlayback()
        await("back to choices") { focused("Play · Editions") }
        ui { model.editVersion(view()!!.versions.last()) }
        await("correction field") { activity.currentFocus is EditText }
        enter("tmdb:123", EditorInfo.IME_ACTION_DONE)
        await("split versions") { view()?.versions?.singleOrNull()?.correction == "tmdb:123" }
        key(KeyEvent.KEYCODE_BACK)
        await("focus after correction") { focused("Harbour (2024) 720p") }
        ui { model.refreshUnified() }
        await("retained match") { view()?.page?.any { it.version.correction == "tmdb:123" } == true }
        ui { model.versions(view()!!.page.single { it.version.title.endsWith("1080p") }) }
        select(R.string.unified_auto)
        frames("resumed video")
        check(ui { engine!!.currentPosition } >= 11000L)
        exitPlayback()
        await("final versions") { view() != null }
        key(KeyEvent.KEYCODE_BACK)
        await("unified list") { view()?.versions?.isEmpty() == true }
        key(KeyEvent.KEYCODE_BACK)
        await("home before Discover") { model.screen.value is Screen.Home }
        fun focusOn(label: String) {
            await("focus $label") {
                root.descendants.filterIsInstance<Button>().firstOrNull { it.text == label }?.requestFocus() == true
            }
        }
        ui { model.openDiscover() }
        await("Discover") { focused("Advanced search") }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        select(R.string.discover_shows)
        await("series in Discover") { focused("Reef") }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("show with two seasons") { view()?.discovery?.items?.map { it.season } == listOf(1,2) }
        focusOn("Season 1")
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        await("season two") { focused("Season 2") }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("season episodes") { view()?.discovery?.items?.singleOrNull()?.number == 3 }
        focusOn("S2 · E3\nReef S02E03")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        select(R.string.unified_auto)
        frames("Discover episode playback")
        exitPlayback()
        await("episode actions restored") { focused("Play automatically") }
        focusOn("Add to watchlist")
        select(R.string.discover_save)
        await("watchlist saved") { focused("Remove from watchlist") }
        for (target in listOf("S2 · E3","Season 2","Reef","TV shows")) {
            key(KeyEvent.KEYCODE_BACK)
            await("restored $target") { focused(target) }
        }
        focusOn("Watchlist")
        select(R.string.discover_watch)
        await("saved episode") { focused("S2 · E3") }
        holdSelect("View details","Choose source","Remove from My list","Collections","Mark watched")
        await("Holding a saved episode returned to the same item") { focused("S2 · E3") }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("watchlist details") { focused("Play automatically") }
        focusOn("Remove from watchlist")
        select(R.string.discover_unsave)
        await("removed from watchlist") { focused("Add to watchlist") }
        key(KeyEvent.KEYCODE_BACK)
        await("empty watchlist") { view()?.discovery?.items?.isEmpty() == true }
        ui { model.playlists() }
        await("editions playlist") { source() != null }
        ui { model.changePlaylist(requireNotNull(source()),null,false) }
        await("versions removed") { model.screen.value is Screen.Playlists && source() == null }
    }

    private fun videos(origin: String, name: String, test: () -> Unit, movie: String = "tracks.mp4") {
        val file = "#EXTINF:45,Film\n$origin/$movie\n#EXTINF:45,Episode\n$origin/series/episode.mp4"
        fun source() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == name }
        ui { model.publishPlaylist(PlaylistTarget(name), file = { file.byteInputStream() }) }
        await("$name playlist ready") { source()?.entries == 2 }
        ui { model.openPlaylist(requireNotNull(source())) }
        test()
        await("returned to $name library") { model.screen.value is Screen.Library }
        key(KeyEvent.KEYCODE_BACK)
        await("returned to $name playlist") { source() != null }
        ui { model.changePlaylist(requireNotNull(source()), null, false) }
        await("$name playlist removed") { model.screen.value is Screen.Playlists && source() == null }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun priority(origin: String) {
        val scope = requireNotNull(model.recordingScope())
        val providers = listOf("available", "preferred").map { name ->
            Addon("$origin/priority/$name/manifest.json", org.json.JSONObject("""
                {"id":"test.$name","name":"$name","version":"1.0.0",
                 "types":["series"],"resources":["stream"],"catalogs":[]}
            """))
        }
        AddonStore(targetContext).save(scope, providers.map { Installation(it) })
        ui { model.sourcePreferences(scope).save(providers.reversed().map {
            WatchTab(Origin.ADDON, it.identity, it.name)
        }) }
        fun panel() = android.view.inspector.WindowInspector.getGlobalWindowViews()
            .filterIsInstance<ViewGroup>().singleOrNull { it.hasWindowFocus() && it !== root }
        fun press(prefix: String): Long {
            await("focus $prefix") {
                root.descendants.filterIsInstance<Button>().firstOrNull {
                    it.isShown && it.text.startsWith(prefix)
                }?.requestFocus() == true
            }
            val start = SystemClock.elapsedRealtime()
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            return start
        }
        fun playing(file: String) = (model.screen.value as? Screen.Playing)?.stream?.url == "$origin/$file"

        await("Home ready for Select") {
            !loadingHome() && root.descendants.any { it.tag=="destination:search" && it.isShown }
        }
        press("Search")
        await("Catalog keyboard") { activity.currentFocus is EditText }
        val searching = SystemClock.elapsedRealtime()
        ui {
            val field = activity.currentFocus as EditText
            field.setText("Harbour")
            field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
        }
        fun resultsGrid() = root.descendants.filterIsInstance<PosterGrid>().singleOrNull()
        await("Series visible before delayed movie results") {
            val grid = resultsGrid() ?: return@await false
            grid.count==1 && grid.getChildAt(0)?.contentDescription=="Westward" && activity.currentFocus is EditText
        }
        results.appendLine("Search first result ms ${SystemClock.elapsedRealtime()-searching}")
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("Down from Search enters results") { resultsGrid()?.hasFocus()==true }
        key(KeyEvent.KEYCODE_DPAD_UP)
        await("Up returns to the query") { activity.currentFocus is EditText }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("Late movie appends without moving grid selection") {
            val grid = resultsGrid() ?: return@await false
            grid.hasFocus() && grid.count==2 && grid.selectedItemPosition==0 &&
                grid.getChildAt(0)?.contentDescription=="Westward" && grid.getChildAt(1)?.contentDescription=="Harbour lights"
        }
        results.appendLine("Search complete ms ${SystemClock.elapsedRealtime()-searching}")

        press("Series")
        await("Westward poster") {
            val grid = root.descendants.filterIsInstance<android.widget.GridView>().singleOrNull()
            grid != null && grid.getChildAt(0)?.contentDescription == "Westward" && grid.requestFocus()
        }
        key(KeyEvent.KEYCODE_DPAD_UP)
        await("Up from Series opens the filter control") { activity.currentFocus?.contentDescription=="Filters" }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("Catalog filters in one menu") {
            panel()?.descendants?.filterIsInstance<TextView>()?.any { it.text=="Genre · Any" }==true
        }
        key(KeyEvent.KEYCODE_BACK)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("Down from Filters returns to Series") { resultsGrid()?.hasFocus()==true }
        holdSelect("View details","Play","Choose source","Add to My list","Collections",
            "Episode watched status","Season watched status")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        fun playEpisode(): Long {
            await("Selected episode focused without header actions") {
                activity.currentFocus?.tag == "tt1234567:2:1" &&
                    root.descendants.filterIsInstance<Button>().none { it.isShown &&
                        (it.text.startsWith("Resume") || it.text.startsWith("Play") || it.text == "Sources") }
            }
            val start = SystemClock.elapsedRealtime()
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            return start
        }
        await("First episode focused on opening series") { activity.currentFocus?.tag == "tt1234567:2:1" }
        holdSelect("Play","Choose source","Add to My list","Collections","Mark watched","Season watched status")
        playEpisode()
        frames("ranked Play decoded the preferred release")
        ui {
            check(playing("preferred.mp4"))
            engine!!.seekTo(15000)
        }
        await("episode advanced") { engine!!.isPlaying && engine!!.currentPosition >= 15000L }
        exitPlayback()

        val started = playEpisode()
        await("Resume chose the available provider") { playing("movie.mp4") }
        val elapsed = SystemClock.elapsedRealtime() - started
        results.appendLine("Resume opened after $elapsed ms")
        // Includes remote key dispatch, player setup and 100 ms instrumentation polling.
        check(elapsed in 2900L..5500L)
        frames("fallback decoded")
        ui { check(engine!!.currentPosition >= 14000L) }
        exitPlayback()

        playEpisode()
        await("Show sources focused") {
            (panel()?.findFocus() as? Button)?.text == activity.getString(R.string.show_sources)
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("both providers arrive without automatic playback") {
            val rows = panel()?.descendants?.mapNotNull { it.tag as? WatchOption }.orEmpty()
            rows.map { it.tab.name }.toSet() == setOf("available", "preferred")
        }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        frames("manual override decoded")
        ui { check(playing("movie.mp4")) }
        exitPlayback()
        await("back to series details") { model.screen.value is Screen.Home && model.cinemaRoute.film?.id == "tt1234567" }

        fun checkpoint() = root.descendants.firstOrNull {
            it.isShown && it.contentDescription?.toString()?.contains("S2E1") == true && it.isFocusable
        }
        fun passive() = root.descendants.filterIsInstance<Button>().none {
            it.isShown && (it.text.startsWith("Resume") || it.text.startsWith("Play") || it.text=="Sources")
        }
        press("Home")
        await("Continue watching and a passive Home header") {
            checkpoint()?.requestFocus() == true && passive()
        }
        holdSelect("View details","Choose source","Collections","Hide from Continue watching")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("Continue watching opens the right episode without playback") {
            model.cinemaRoute.episodeId == "tt1234567:2:1" && engine == null && panel() == null &&
                activity.currentFocus?.tag == "tt1234567:2:1" && passive()
        }
        SystemClock.sleep(500)
        ui { check(engine == null && panel() == null) }
        holdSelect("Choose source","Collections","Hide from Continue watching")
        playEpisode()
        await("Explicit Resume opened the player") { playing("movie.mp4") }
        exitPlayback()
        await("Back returned to the series page") { model.screen.value is Screen.Home && model.cinemaRoute.film != null }
        key(KeyEvent.KEYCODE_BACK)
        await("Back returned to Continue watching") {
            model.screen.value is Screen.Home && model.cinemaRoute.page == "Home" &&
                checkpoint()?.hasFocus() == true && passive()
        }
        waitForIdleSync()
        val home = ui { model.screen.value as Screen.Home }
        val focus = ui { requireNotNull(root.findFocus()) }
        var recent = home.shelves.recent
        repeat(3) { batch ->
            // Replay the shelf updates from an already accepted episode import.
            val episode = Title((recent.firstOrNull()?.id ?: 0) + 1, "Cached $batch", "", "episode", 0.0, false)
            recent = (listOf(episode) + recent).take(10)
            ui { model.syncHome(home, home.member, home.shelves.copy(recent = recent), false) }
            SystemClock.sleep(1200)
            ui {
                check(model.screen.value === home && root.findFocus() === focus)
                check(engine == null && panel() == null)
            }
        }
        results.appendLine("Quick Back kept Home focus through three episode cache updates and a late provider response")

        // An older checkpoint retains its series background but lacks episode artwork.
        val index = kotlinx.coroutines.runBlocking { model.cinema(home).index }
        val point = index.continuing().single { it.play.film.id == "tt1234567" }
        val summary = point.play.film.copy(background = "$origin/logo.png", episodes=emptyList())
        index.progress(point.copy(play = point.play.copy(film = summary,episode=point.play.episode!!.copy(image=""))))
        ui { model.redrawHome() }
        fun backdrop() = root.descendants.filterIsInstance<android.widget.ImageView>().firstOrNull {
            it.width >= root.width / 2 && it.drawable is android.graphics.drawable.BitmapDrawable
        }
        await("Continue watching loaded the full backdrop") {
            model.screen.value !== home && backdrop() != null && checkpoint()?.requestFocus() == true && passive()
        }
        SystemClock.sleep(750)
        await("Checkpoint uses the matching green episode still") {
            val tile = checkpoint() as? ViewGroup ?: return@await false
            val still = tile.descendants.filterIsInstance<android.widget.ImageView>().firstOrNull()
            val bitmap = (still?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return@await false
            val color = bitmap.getPixel(bitmap.width/2,bitmap.height/2)
            bitmap.width > bitmap.height && android.graphics.Color.green(color)>180 && android.graphics.Color.red(color)<55
        }
        val banner = ui { requireNotNull(backdrop()) }
        val artwork = ui { banner.drawable }
        repeat(2) {
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("Down focused the matching poster") {
                model.cinemaRoute.focus == "tt1234567" && root.findFocus()?.contentDescription == "Westward"
            }
            key(KeyEvent.KEYCODE_DPAD_UP)
            await("Up returned to Continue watching") { checkpoint()?.hasFocus() == true && passive() }
            ui { check(backdrop() === banner && banner.drawable === artwork && engine == null && panel() == null) }
        }
        results.appendLine("Continue watching and the matching poster kept the same loaded backdrop")
        if (CinemaNetwork.canRetainHome) {
            val old = ui { requireNotNull(checkpoint()) }
            val shelves = org.json.JSONArray("""[{"id":"late","title":"Delayed movies","source":"movies","filter":"Lights"}]""")
            ui { model.customize(org.json.JSONObject().put("shelves",shelves), listOf("shelves")) }
            await("Fresh activity row before the custom movie shelf") {
                !old.isAttachedToWindow && checkpoint()?.requestFocus() == true && backdrop() != null
            }
            val saved = ui { requireNotNull(checkpoint()) }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("Episode details while the movie shelf is still pending") {
                model.cinemaRoute.episodeId == "tt1234567:2:1" && engine == null &&
                    activity.currentFocus?.tag == "tt1234567:2:1" && passive()
            }
            fun lateShelf() = root.descendants.filterIsInstance<TextView>().any { it.text=="Delayed movies" }
            ui { check(saved.isAttachedToWindow && !saved.isShown && !lateShelf()) }
            java.net.URL("$origin/fixture/release-shelf").openStream().close()
            // Wait for the same in-flight page to reach the cache before checking
            // that it did not attach to the hidden Home or steal detail focus.
            val response = kotlinx.coroutines.runBlocking { model.cinema(home).net.page(false,"Lights") }
            check(response.films.single().title=="Harbour lights")
            waitForIdleSync()
            ui { check(!lateShelf() && !saved.isShown && engine == null && panel() == null) }
            key(KeyEvent.KEYCODE_BACK)
            await("Back restores the original card and attaches the late custom shelf") {
                lateShelf() && checkpoint() === saved && saved.hasFocus() && passive() && engine == null
            }
        }
        ui { model.settings("") }
        chooseSetting("Playback", R.string.auto_sources)
        await("source selection mode focused") {
            panel()?.findFocus()?.contentDescription?.startsWith("Selection · Provider first")==true
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("Provider first selected") {
            panel()?.descendants?.filterIsInstance<ListView>()?.firstOrNull()?.checkedItemPosition == 0
        }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("Best match selected") { model.sourcePreferences(scope).rules().mode == "Best match" }
        key(KeyEvent.KEYCODE_BACK)
        await("closed source settings") { activity.hasWindowFocus() }
        ui { model.settings(null) }
        await("continue after choosing Best match") { checkpoint()?.requestFocus()==true }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        playEpisode()
        frames("Best match decoded higher resolution from lower-priority provider")
        ui { check(playing("movie.mp4")) }
        exitPlayback()
        ui { model.sourcePreferences(scope).change("sourceMaxHeight",480) }
        playEpisode()
        await("no eligible automatic source opens the manual list") {
            engine == null && panel()?.descendants?.mapNotNull { it.tag as? WatchOption }?.count() == 2 &&
                panel()?.descendants?.filterIsInstance<TextView>()?.any {
                    it.isShown && it.text.startsWith("No verified match")
                } == true
        }
        key(KeyEvent.KEYCODE_BACK)
        await("dismissed fallback") { activity.hasWindowFocus() && engine==null }
    }

    private fun series(origin: String) {
        val file = """#EXTINF:45 series-id="test" season="2" episode="1",Finale
            |$origin/series/episode.mp4
            |#EXTINF:45 series-id="test" season="1" episode="9",Pilot
            |$origin/series/first.mp4""".trimMargin()
        fun source() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == "Series" }
        fun pilot() = (model.screen.value as? Screen.Library)?.page?.items?.singleOrNull { it.title == "Pilot" }
        fun playing() = model.screen.value as? Screen.Playing
        fun panel() = android.view.inspector.WindowInspector.getGlobalWindowViews()
            .filterIsInstance<ViewGroup>().singleOrNull { it.hasWindowFocus() && it !== root }
        fun press(label: Int) {
            await(activity.getString(label)) {
                root.descendants.filterIsInstance<Button>().any { it.isShown && it.text == activity.getString(label) }
            }
            ui { check(root.descendants.filterIsInstance<Button>().single {
                it.text == activity.getString(label)
            }.requestFocus()) }
            select(label)
        }
        fun closeVideo() {
            if(ui { root.descendants.filterIsInstance<Button>().any { it.isShown &&
                it.contentDescription == activity.getString(R.string.player_options) } }) key(KeyEvent.KEYCODE_BACK)
            if(playing()!=null) key(KeyEvent.KEYCODE_BACK)
        }
        fun go(direction: Int) {
            ui { root.descendants.filterIsInstance<PlayerView>().single().showController() }
            ui { check(root.descendants.filterIsInstance<Button>().single {
                it.contentDescription == activity.getString(R.string.player_options)
            }.requestFocus()) }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("episode navigation") { panel() != null }
            ui { check(panel()!!.descendants.filterIsInstance<Button>().single {
                it.text.startsWith(activity.getString(direction))
            }.requestFocus()) }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        ui { model.publishPlaylist(PlaylistTarget("Series"), file = { file.byteInputStream() }) }
        await("series imported") { source()?.entries == 2 }
        ui { model.openPlaylist(requireNotNull(source())) }
        await("pilot available") { pilot() != null }
        ui { model.play(requireNotNull(pilot())) }
        frames("pilot video")
        press(R.string.skip_intro)
        await("intro skipped") { engine!!.currentPosition in 10000L..15000L }
        ui { engine!!.seekTo(39000) }
        await("play next available during credits before countdown") {
            panel()==null && root.descendants.filterIsInstance<Button>().any { it.isShown && it.text.startsWith("Play next") }
        }
        // A successor replaces Skip credits for a chapter that ends at the
        // duration. Let playback finish naturally to exercise the countdown.
        ui { check(root.descendants.filterIsInstance<Button>().none {
            it.isShown && it.text == activity.getString(R.string.skip_credits)
        }) }
        await("countdown focuses cancel") {
            (panel()?.findFocus() as? Button)?.text == activity.getString(android.R.string.cancel)
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("cancelled on the finished episode") {
            activity.hasWindowFocus() && engine?.playbackState == Player.STATE_ENDED
        }
        go(R.string.episode_next)
        await("finale without skip markers or a successor") {
            playing()?.title?.title == "Finale" && engine?.isPlaying == true && playing()?.stream?.episodes?.next == null &&
                root.descendants.filterIsInstance<Button>().none { it.isShown && it.text == "Skip intro" }
        }
        ui { engine!!.seekTo(14000) }
        await("finale positioned") { engine!!.isPlaying && engine!!.currentPosition >= 14000L }
        go(R.string.episode_previous)
        await("replaying pilot") { playing()?.title?.title == "Pilot" && engine?.isPlaying == true }
        ui { engine!!.seekTo(43000) }
        await("second countdown") { panel()?.descendants?.filterIsInstance<Button>()?.any { it.text == "Play now" } == true }
        await("autoplay resumed finale") {
            playing()?.title?.title == "Finale" && engine?.isPlaying == true && engine!!.currentPosition in 14000L..22000L
        }
        ui { engine!!.seekTo(44200) }
        await("final episode ends without countdown") {
            engine?.playbackState == Player.STATE_ENDED && activity.hasWindowFocus() && panel() == null
        }
        closeVideo()
        await("both episodes watched") {
            (model.screen.value as? Screen.Library)?.page?.items?.let { it.size == 2 && it.all { item ->
                item.watched && item.seconds == 0.0
            } } == true
        }
        ui { model.toggleWatched(requireNotNull(pilot())) }
        await("manual unwatched") { pilot()?.watched == false }
        val scope = model.scope((model.screen.value as Screen.Library).member)
        // Use the settings path so connected sync cannot restore the old value.
        val defaults = ui { model.trackDefaults() }
        ui { model.saveTracks(scope, defaults.copy(autoplay = 0)) }
        ui { model.play(requireNotNull(pilot())) }
        frames("autoplay disabled")
        ui { engine!!.seekTo(15000) }
        await("episode ready to checkpoint") { engine!!.isPlaying && engine!!.currentPosition >= 15000L }
        closeVideo()
        await("resume point saved") { (pilot()?.seconds ?: 0.0) >= 15.0 }
        ui { model.play(requireNotNull(pilot()), restart = true) }
        frames("episode restarted")
        ui {
            check(engine!!.currentPosition < 5000)
            engine!!.seekTo(44000)
        }
        await("ended with a successor available") { engine?.playbackState == Player.STATE_ENDED }
        SystemClock.sleep(500)
        ui {
            check(model.trackDefaults().autoplay == 0)
            check(playing()?.stream?.episodes?.next != null)
            check(panel() == null && activity.hasWindowFocus())
        }
        closeVideo()
        await("watched without advancing") { pilot()?.watched == true }
        ui { model.saveTracks(scope, defaults) }
        ui { model.play(requireNotNull(pilot())) }
        frames("season picker pilot")
        ui { engine!!.seekTo(15000) }
        await("pilot advanced before opening picker") { engine!!.currentPosition >= 15000 && engine!!.isPlaying }
        ui { root.descendants.filterIsInstance<PlayerView>().single().showController() }
        await("episode picker button") {
            root.descendants.filterIsInstance<Button>().singleOrNull {
                it.isShown && it.contentDescription=="Seasons and episodes"
            }?.requestFocus()==true
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("selected season focused") { (panel()?.findFocus() as? Button)?.text=="Season 1" }
        fun pilotLevel() = panel()?.descendants?.filterIsInstance<ViewGroup>()?.firstOrNull {
            it.contentDescription?.startsWith("Now playing · E9") == true
        }?.getChildAt(1)?.foreground?.level ?: 0
        await("playing episode shows a partial progress bar") { pilotLevel() in 3000..8500 }
        val level = ui { pilotLevel() }
        await("episode picker progress advances with video") { pilotLevel() > level }
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("first episode focused in season 2") { panel()?.findFocus()?.contentDescription?.startsWith("E1   Finale")==true }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("other season plays") { playing()?.title?.title=="Finale" && engine?.isPlaying==true }
        closeVideo()
        await("returned to episode list") { pilot()!=null }
        key(KeyEvent.KEYCODE_BACK)
        await("back to series") { source() != null }
        ui { model.changePlaylist(requireNotNull(source()), null, false) }
        await("series removed") { model.screen.value is Screen.Playlists && source() == null }
    }

    private fun playVideo(kind: String) {
        await("video library ready") { model.screen.value is Screen.Library }
        ui { model.play((model.screen.value as Screen.Library).page.items.single { it.kind == kind }) }
        frames("$kind video decoded")
        await("$kind starts at normal speed") { engine?.playbackParameters?.speed == 1f }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun checkTiming(current: ExoPlayer, positive: Boolean) {
        val direction = if (positive) "positive" else "negative"
        val frame = java.util.concurrent.atomic.AtomicLong()
        val listener = androidx.media3.exoplayer.video.VideoFrameMetadataListener { timestamp, _, _, _ ->
            frame.set(timestamp / 1000)
        }
        ui { current.setVideoFrameMetadataListener(listener) }
        await("frame and cue offsets match $direction delays") {
            val position = current.currentPosition
            val offset = frame.get() - position
            val cue = current.currentCues.cues.firstOrNull()?.text?.toString()
            val expected = if (positive) position / 1000 else position / 1000 + 2
            val window = if (positive) 200L..500L else 500L..800L
            val range = if (positive) 200L..450L else -400L..-150L
            if (position % 1000 in window && offset in range && cue == "Test caption $expected") {
                results.appendLine("Picture offset $offset ms at $position ms with $cue")
                true
            } else false
        }
        ui { current.clearVideoFrameMetadataListener(listener) }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun controls(restore: Boolean) {
        val expected = VideoSettings(300, 1000, VideoRatio.STANDARD, true, 110)
        fun panel() = android.view.inspector.WindowInspector.getGlobalWindowViews()
            .filterIsInstance<ViewGroup>().singleOrNull { it.hasWindowFocus() && it !== root }
        fun buttons() = panel()?.descendants?.filterIsInstance<Button>().orEmpty()
        fun option() = root.descendants.filterIsInstance<Button>().single {
            it.contentDescription == activity.getString(R.string.player_options)
        }
        fun open() {
            ui { option().requestFocus() }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("playback menu") { panel() != null }
        }
        fun press(label: String, count: Int = 1) {
            step = label
            ui { check(buttons().single { it.text.startsWith(label) || it.contentDescription?.startsWith(label) == true }.requestFocus()) }
            repeat(count) { key(KeyEvent.KEYCODE_DPAD_CENTER) }
        }
        fun close() {
            key(KeyEvent.KEYCODE_BACK)
            await("options focus restored") { activity.hasWindowFocus() && option().hasFocus() }
        }
        if (restore) {
            await("settings survived restart") { model.trackDefaults().video == expected }
            playVideo("episode")
            await("restored crop and zoom") {
                val view = root.descendants.filterIsInstance<PlayerView>().single()
                (view.videoSurfaceView?.scaleX ?: 0f) > 1.1f
            }
            open()
            await("no chapter navigation on episode") {
                buttons().any { it.text == activity.getString(R.string.no_chapters) && !it.isEnabled }
            }
            press("Reset picture")
            val current = ui { requireNotNull(engine) }
            ui {
                current.trackSelectionParameters = current.trackSelectionParameters.buildUpon()
                    .setPreferredTextLanguage("en").build()
            }
            await("episode captions") { current.currentCues.cues.isNotEmpty() }
            press("Decrease, Audio delay", 6)
            press("Decrease, Subtitle delay", 10)
            checkTiming(current, false)
            press("Reset picture")
            await("reset saved") { model.trackDefaults().video == VideoSettings() }
            close()
            exitPlayback()
            return
        }
        await("initial video settings") { model.trackDefaults().video == VideoSettings() }
        playVideo("vod")
        val player = ui { requireNotNull(engine) }
        ui {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setPreferredTextLanguage("en").build()
        }
        await("timed text decoded") { player.currentCues.cues.isNotEmpty() }
        mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        open()
        await("chapter action focused") { (panel()?.findFocus() as? Button)?.text == "Chapters" }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("chapter names from MP4") {
            panel()?.descendants?.filterIsInstance<TextView>()?.any { it.text.endsWith("Second act") } == true
        }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("chapter jump while paused") {
            activity.hasWindowFocus() && option().hasFocus() && !player.playWhenReady && player.currentPosition == 18000L
        }
        open()
        press("Increase, Audio delay", 6)
        press("Increase, Subtitle delay", 10)
        press("Aspect ratio")
        press(activity.getString(R.string.ratio_standard))
        press("Crop to fill")
        press("Increase, Zoom")
        await("timing and picture saved") { model.trackDefaults().video == expected }
        close()
        mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        frames("chapter playback after resume")
        await("selected chapter and settings after resume") {
            val current = engine ?: return@await false
            current === player && current.currentPosition in 18000L..22999L &&
                model.trackDefaults().video == expected
        }
        val current = ui { requireNotNull(engine) }
        checkTiming(current, true)
        open()
        press("Playback statistics")
        await("codec, buffer, transfer and frame statistics") {
            val text = panel()?.descendants?.filterIsInstance<TextView>()?.joinToString { it.text } ?: ""
            text.contains("AVC (H.264)") && text.contains("AAC") && text.contains("Mbps") &&
                text.contains("Buffered ahead") && text.contains("Rendered") && current.isPlaying
        }
        key(KeyEvent.KEYCODE_BACK)
        await("Back restores statistics focus") { (panel()?.findFocus() as? Button)?.text == "Playback statistics" }
        close()
        exitPlayback()
    }

    // Exercise the touch layout against the paused Media3 engine without
    // changing the TV's input configuration or enabling gestures on the TV UI.
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun touchSeek(player: ExoPlayer) {
        val original = ui { root.descendants.filterIsInstance<PlayerView>().single() }
        val touch = ui {
            VideoView(activity, true).apply {
                (original.parent as ViewGroup).addView(this, MATCH, MATCH)
                PlayerView.switchTargetView(player, original, this)
                setControllerAnimationEnabled(false)
                hideController()
            }
        }
        try {
            await("touch view ready") { touch.width > 0 && touch.height > 0 }
            fun doubleTap(fraction: Float) {
                repeat(2) {
                    ui {
                        val now = SystemClock.uptimeMillis()
                        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                            val event = android.view.MotionEvent.obtain(now, now, action,
                                touch.width * fraction, touch.height * .15f, 0)
                            touch.dispatchTouchEvent(event)
                            event.recycle()
                        }
                    }
                    SystemClock.sleep(65)
                }
            }
            doubleTap(.2f)
            await("touch rewind from 20 seconds") { player.currentPosition == 10000L && !player.playWhenReady }
            doubleTap(.2f)
            await("touch rewind stops at zero") { player.currentPosition == 0L && !player.playWhenReady }
            doubleTap(.8f)
            await("touch forward uses 30 seconds") { player.currentPosition == 30000L && !player.playWhenReady }
            doubleTap(.2f)
            await("touch rewind uses 10 seconds") { player.currentPosition == 20000L && !player.playWhenReady }
        } finally {
            ui {
                PlayerView.switchTargetView(player, touch, original)
                (touch.parent as ViewGroup).removeView(touch)
            }
        }
    }

    private fun seek() {
        for (kind in listOf("vod", "episode")) {
            playVideo(kind)
            val player = ui { requireNotNull(engine) }
            mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
            await("$kind paused with saved intervals") {
                !player.playWhenReady && player.seekBackIncrement == 10000L && player.seekForwardIncrement == 30000L
            }
            SystemClock.sleep(1600)
            mediaKey(KeyEvent.KEYCODE_MEDIA_REWIND)
            await("rewind stops at zero") { player.currentPosition == 0L && !player.isPlaying }
            ui {
                val view = root.descendants.filterIsInstance<PlayerView>().single()
                view.showController()
                view.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_play_pause).requestFocus()
            }
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            await("forward control shows 30 seconds") { (activity.currentFocus as? Button)?.text.toString() == "30" }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("forward to 30 seconds while paused") { !player.playWhenReady && player.currentPosition == 30000L }
            repeat(2) { key(KeyEvent.KEYCODE_DPAD_LEFT) }
            await("rewind control shows 10 seconds") { (activity.currentFocus as? Button)?.text.toString() == "10" }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("rewind to 20 seconds while paused") { !player.playWhenReady && player.currentPosition == 20000L }
            if (kind == "episode") touchSeek(player)
            mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
            frames("$kind resumed after seeking")
            await("same player resumes at the selected position") {
                val current = engine ?: return@await false
                current === player && current.currentPosition in 20000L..24999L &&
                    current.seekBackIncrement == 10000L && current.seekForwardIncrement == 30000L
            }
            val current = ui { requireNotNull(engine) }
            // Measure the seek target itself. The playback clock can advance a
            // frame past the nominal duration while the decoders finish.
            var target = -1L
            val listener = object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) target = newPosition.positionMs
                }
            }
            ui { current.addListener(listener) }
            mediaKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            await("fast forward reaches the end") { current.playbackState == Player.STATE_ENDED }
            ui {
                current.removeListener(listener)
                results.appendLine("seek target $target of ${current.duration} ms")
                // The last microsecond of a period rounds down to durationMs - 1.
                check(current.duration - target in 0L..1L)
            }
            exitPlayback()
            await("finished $kind has no resume point") {
                (model.screen.value as? Screen.Library)?.page?.items?.singleOrNull { it.kind == kind }?.seconds == 0.0
            }
        }
    }

    private fun speed() {
        fun control() = root.descendants.filterIsInstance<Button>().single {
            it.contentDescription == activity.getString(R.string.speed_current, it.text)
        }
        fun choose(steps: Int, expected: Float, cancel: Boolean = false) {
            ui {
                root.descendants.filterIsInstance<PlayerView>().single().showController()
            }
            await("bottom controls visible") { control().isShown }
            ui {
                check(root.findViewById<View>(androidx.media3.ui.R.id.exo_settings) == null)
                root.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause).requestFocus()
            }
            key(KeyEvent.KEYCODE_DPAD_UP)
            await("scrubber above Play") { activity.currentFocus?.id == androidx.media3.ui.R.id.exo_progress }
            key(KeyEvent.KEYCODE_DPAD_UP)
            await("actions above scrubber") {
                activity.currentFocus?.contentDescription == activity.getString(R.string.track_menu) || control().hasFocus()
            }
            if (!ui { control().hasFocus() }) key(KeyEvent.KEYCODE_DPAD_LEFT)
            await("speed control reached from Tracks") { control().hasFocus() }
            val original = ui { engine }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("speed menu opened") { !activity.hasWindowFocus() }
            repeat(kotlin.math.abs(steps)) {
                key(if (steps < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN)
            }
            key(if (cancel) KeyEvent.KEYCODE_BACK else KeyEvent.KEYCODE_DPAD_CENTER)
            await("speed $expected and focus restored on same player") {
                activity.hasWindowFocus() && control().hasFocus() && engine === original &&
                    engine?.playbackParameters?.speed == expected && engine?.isPlaying == true
            }
        }
        fun measure(rate: Float) {
            step = "media clock at $rate"
            val player = ui { requireNotNull(engine) }
            val (time, position) = ui { SystemClock.elapsedRealtime() to player.currentPosition }
            SystemClock.sleep(1600)
            val actual = ui {
                check(engine === player && player.isPlaying && player.audioFormat != null)
                (player.currentPosition - position).toFloat() / (SystemClock.elapsedRealtime() - time)
            }
            results.appendLine("media clock at $rate measured $actual")
            check(kotlin.math.abs(rate - actual) < .15f)
        }

        playVideo("vod")
        choose(-1, 1f, cancel = true)
        choose(2, 1.5f)
        measure(1.5f)
        val movie = ui { requireNotNull(engine) }
        mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        await("movie paused") { !movie.playWhenReady }
        val paused = ui { movie.currentPosition }
        val buffered = ui { movie.bufferedPosition }
        SystemClock.sleep(1800)
        ui { check(movie.bufferedPosition>=buffered && movie.currentPosition==paused) }
        mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        frames("movie resumed")
        await("movie resumed from media position at selected speed") {
            val current = engine ?: return@await false
            current === movie && current.currentPosition >= paused &&
                current.playbackParameters.speed == 1.5f
        }
        measure(1.5f)
        if(ui { control().isShown }) key(KeyEvent.KEYCODE_BACK)
        key(KeyEvent.KEYCODE_BACK)
        playVideo("episode")
        choose(-2, .5f)
        measure(.5f)
        background {}
        frames("episode restored after background")
        await("episode retained half speed") { engine?.playbackParameters?.speed == .5f }
        choose(2, 1f)
        measure(1f)
        if(ui { control().isShown }) key(KeyEvent.KEYCODE_BACK)
        key(KeyEvent.KEYCODE_BACK)
    }

    private fun tracks(origin: String) {
        val name = "Track selection"
        fun source() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == name }
        val scope = model.scope((model.screen.value as Screen.Playlists).member)
        await("saved languages and subtitle appearance after process restart") { model.trackDefaults() == styledTracks }
        val file = "#EXTINF:45,Languages\n$origin/tracks.mp4\n#EXTINF:45,Silent\n$origin/movie.mp4?empty" +
            "\n#EXTINF:45,Forced\n$origin/forced.mkv"
        ui { model.publishPlaylist(PlaylistTarget(name), file = { file.byteInputStream() }) }
        await("multitrack playlist ready") { source()?.entries == 3 }
        ui { model.openPlaylist(requireNotNull(source())) }
        fun play(title: String) {
            await("track selection library") { (model.screen.value as? Screen.Library)?.page?.items?.size == 3 }
            ui {
                // Use the entire clip for each independent track scenario.
                val item = (model.screen.value as Screen.Library).page.items.single { it.title == title }
                model.play(item, restart = item.canRestart)
            }
            frames("$title video decoded")
        }
        fun button() = root.descendants.filterIsInstance<Button>().single {
            it.contentDescription == activity.getString(R.string.track_menu)
        }
        fun open() {
            ui {
                root.descendants.filterIsInstance<PlayerView>().single().showController()
                check(button().requestFocus())
            }
            select(R.string.tracks)
            await("track menu opened") { !activity.hasWindowFocus() }
        }
        fun close(code: Int = KeyEvent.KEYCODE_DPAD_CENTER) {
            key(code)
            await("Tracks focus restored") { activity.hasWindowFocus() && button().hasFocus() }
        }
        fun subtitles(language: String? = null, file: String? = null) {
            val tag = if (language == null) "off" else "lang-$language"
            await("subtitle group $tag") {
                android.view.inspector.WindowInspector.getGlobalWindowViews().any { window ->
                    window.hasWindowFocus() && window.findViewWithTag<Button>(tag)?.requestFocus() == true
                }
            }
            if (language != null) {
                key(KeyEvent.KEYCODE_DPAD_CENTER)
                await("subtitle choice for $language") {
                    android.view.inspector.WindowInspector.getGlobalWindowViews().any { window ->
                        val list = window.findFocus() as? ListView
                        val row = list?.selectedView as? TextView
                        window.hasWindowFocus() && list?.count == 1 && row != null &&
                            (file == null || row.text.contains("$file file"))
                    }
                }
            }
            close()
        }
        fun caption() = engine?.currentCues?.cues?.any { it.text.toString().startsWith("Test caption ") } == true
        await("movie list focused") { model.screen.value is Screen.Library && activity.currentFocus is ListView }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("movie details opened") { !activity.hasWindowFocus() }
        // Favorite shares the Play row. Subtitles are directly below it.
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("subtitle file action focused") {
            android.view.inspector.WindowInspector.getGlobalWindowViews().any {
                it.hasWindowFocus() && (it.findFocus() as? Button)?.text == activity.getString(R.string.play_with_subtitles)
            }
        }
        key(KeyEvent.KEYCODE_BACK)
        await("back from subtitle file action") { activity.hasWindowFocus() && activity.currentFocus is ListView }

        // Supply synthetic document results without opening another app on the TV.
        fun pick(document: String?) {
            await("library before subtitle selection") { model.screen.value is Screen.Library }
            ui {
                val item = (model.screen.value as Screen.Library).page.items.single { it.title == "Languages" }
                check(model.startSubtitlePick(item))
                model.finishSubtitlePick(document?.let { { it.byteInputStream() } })
            }
        }
        pick(null)
        await("cancelled subtitle leaves library open") { model.screen.value is Screen.Library && engine == null }
        pick("WEBVTT\n\ninvalid --> timing\nBad cue")
        await("bad subtitle leaves library open") { model.screen.value is Screen.Library && engine == null }
        for ((format, timing) in listOf(
            "SRT" to "1\n00:00:00,000 --> 00:00:44,000",
            "WebVTT" to "WEBVTT\n\n00:00.000 --> 00:44.000"
        )) {
            val label = "External $format"
            fun external() = engine?.currentCues?.cues?.singleOrNull()?.text.toString() == label
            pick("$timing\n$label\n")
            frames("$format video decoded")
            await("$format overrides preferred embedded text") { external() && engine?.audioFormat?.channelCount == 2 }
            checkCaptionRendering()
            val original = ui { requireNotNull(engine) }
            mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
            await("paused with $format") { !original.playWhenReady }
            mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
            frames("video resumed with $format")
            await("$format retained after resume") { external() && engine === original }
            checkCaptionRendering()
            open()
            subtitles("en")
            await("embedded text replaces file") { caption() }
            open()
            subtitles("und", format)
            await("file reselected") { external() }
            open()
            subtitles()
            await("external subtitles off") { engine?.currentTracks?.isTypeSelected(C.TRACK_TYPE_TEXT) == false }
            exitPlayback()
        }
        play("Languages")
        await("preferred German stereo and English timed text") {
            engine?.audioFormat?.channelCount == 2 && caption()
        }
        checkCaptionRendering()
        val player = ui { requireNotNull(engine) }
        val state = model.screen.value
        val before = ui { player.currentPosition }
        val channels = ui { requireNotNull(player.audioFormat).channelCount }
        check(channels in 1..2)
        val alternate = 3 - channels
        open()
        close(KeyEvent.KEYCODE_BACK)
        open()
        key(if (channels == 1) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)
        close()
        await("alternate AAC track decoded on the same player") {
            player.audioFormat?.channelCount == alternate && player.isPlaying && engine === player &&
                player.currentPosition > before && model.screen.value === state
        }
        open()
        subtitles("en")
        await("timed text received during playback") {
            caption() && engine === player && player.isPlaying && model.screen.value === state
        }
        mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        await("paused with tracks") { !player.playWhenReady }
        mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        frames("resumed video with track choices")
        await("audio and subtitles retained on resume") {
            engine?.audioFormat?.channelCount == alternate && caption() &&
                engine === player
        }
        checkCaptionRendering()
        open()
        subtitles()
        await("subtitles off without changing audio") {
            val current = engine ?: return@await false
            !current.currentTracks.isTypeSelected(C.TRACK_TYPE_TEXT) && current.currentCues.cues.isEmpty() &&
                current.audioFormat?.channelCount == alternate && current.isPlaying
        }
        exitPlayback()
        play("Languages")
        await("manual choices stay with the previous player") {
            val current = engine ?: return@await false
            // The caption preference automatically selects a matching native
            // text track. No manual audio choice or disabled text can persist.
            current.audioFormat?.channelCount == 2 && caption() &&
                current.trackSelectionParameters.overrides.values.all { it.type == C.TRACK_TYPE_TEXT } &&
                C.TRACK_TYPE_TEXT !in current.trackSelectionParameters.disabledTrackTypes
        }
        exitPlayback()
        model.trackPreferences.save(scope, TrackDefaults("ja", "ja"))
        play("Languages")
        await("missing preferences fall back to playable audio without unrelated captions") {
            val current = engine ?: return@await false
            current.audioFormat != null && !current.currentTracks.isTypeSelected(C.TRACK_TYPE_TEXT)
        }
        exitPlayback()
        play("Silent")
        open()
        val window = requireNotNull(uiAutomation.rootInActiveWindow)
        for (label in listOf(R.string.track_none_audio, R.string.track_none_subtitles)) {
            check(window.findAccessibilityNodeInfosByText(activity.getString(label)).isNotEmpty())
        }
        // The active video track has focus. Back closes without overriding it.
        close(KeyEvent.KEYCODE_BACK)
        await("video without audio or subtitles stays playable") {
            engine?.isPlaying == true && engine?.trackSelectionParameters?.overrides?.isEmpty() == true
        }
        exitPlayback()
        await("returned to track library") { model.screen.value is Screen.Library }
        key(KeyEvent.KEYCODE_BACK)
        await("returned to track source") { source() != null }
        ui { model.home() }
        await("home before forced subtitles") { model.screen.value is Screen.Home }
        editDefaults(reset = true, forced = true)
        ui { model.playlists() }
        await("playlists after setting forced subtitles") { source() != null }
        ui { model.openPlaylist(requireNotNull(source())) }
        play("Forced")
        await("forced text preferred over the ordinary default") {
            engine?.currentCues?.cues?.any { it.text.toString().startsWith("Forced caption ") } == true
        }
        exitPlayback()
        play("Languages")
        await("forced only excludes ordinary subtitles") {
            engine?.currentTracks?.isTypeSelected(C.TRACK_TYPE_TEXT) == false
        }
        exitPlayback()
        await("returned to library after forced subtitles") { model.screen.value is Screen.Library }
        key(KeyEvent.KEYCODE_BACK)
        await("returned to playlist after forced subtitles") { source() != null }
        ui { model.changePlaylist(requireNotNull(source()), null, false) }
        await("track source removed") { model.screen.value is Screen.Playlists && source() == null }
        ui { model.home() }
        await("home before reset") { model.screen.value is Screen.Home }
        editDefaults(reset = true)
    }

    private fun radio(origin: String) {
        val name = "Music Radio"
        fun source() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == name }
        fun station() = root.descendants.filterIsInstance<RadioView>().singleOrNull()
        fun focused(label: Int) = (activity.currentFocus as? Button)?.text == activity.getString(label)
        fun audio() = await("AAC audio decoded without TV controls") {
            val player = station()?.player as? ExoPlayer ?: return@await false
            val counters = player.audioDecoderCounters ?: return@await false
            counters.ensureUpdated()
            model.liveTitle == null && engine == null && player.isPlaying && player.videoFormat == null &&
                counters.renderedOutputBufferCount > 10 && player.currentPosition >= 500 && focused(R.string.pause)
        }
        ui { model.testProvider(Xtream(origin, "test user", "sample+pass&key")) }
        browseCategories()
        await("provider categories") { (activity.currentFocus as? ListView)?.count == 4 }
        repeat(3) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("only the category containing stations is listed") {
            (model.screen.value as? Screen.Provider)?.options?.rows?.singleOrNull() == Choice(Catalog.RADIO, "Music", "8")
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("review radio import") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_BACK)
        await("review dismissed") { activity.hasWindowFocus() }
        ui { model.addSelection((model.screen.value as Screen.Provider).options.rows.single(), name) }
        await("radio-only playlist") { source()?.let { it.radioOnly && it.entries == 2 && it.xtream } == true }
        val row = requireNotNull(source())
        ui { model.openPlaylist(row) }
        await("station library") { model.screen.value is Screen.Library }
        ui { model.search("radio", "Night") }
        await("radio search") {
            (model.screen.value as? Screen.Library)?.page?.items?.singleOrNull()?.title == "Night FM" &&
                activity.currentFocus is ListView
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("station details") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("unavailable station reports a playback error") { station()?.player?.playerError != null }
        await("unavailable station offers retry") { focused(R.string.retry_channel) }
        // Keep the outage active across automatic Media3 requests until a manual retry.
        downloadPlaylist("$origin/radio-ready") { it.read() }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        audio()
        val first = model.screen.value
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("station paused") { station()?.player?.isPlaying == false && focused(R.string.listen) }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("station resumed") { station()?.player?.isPlaying == true && (model.standalone || model.screen.value !== first) }
        audio()
        key(KeyEvent.KEYCODE_BACK)
        await("Back keeps station selection") {
            (model.screen.value as? Screen.Library)?.filter == Filter("radio", "Night", playlist = row.id) &&
                activity.currentFocus is ListView
        }
        key(KeyEvent.KEYCODE_BACK)
        await("station source restored") { source() != null }
        ui { model.publishPlaylist(PlaylistTarget(row.name, row)) }
        await("radio refresh keeps TV entries out") {
            source()?.let { it.revision > row.revision && it.radioOnly && it.entries == 2 } == true
        }
        ui { model.changePlaylist(requireNotNull(source()), null, false) }
        await("radio playlist removed") { model.screen.value is Screen.Playlists && source() == null }
    }

    private fun catchup(origin: String) {
        val name = "Archive"
        fun source() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == name }
        fun provider() = model.screen.value as? Screen.Provider
        ui { model.testProvider(Xtream(origin, "test user", "sample+pass&key")) }
        await("provider ready") { provider() != null }
        ui { model.browseProvider(requireNotNull(provider()).options.rows.first { it.kind == Catalog.LIVE }) }
        await("live categories") { provider()?.parent?.kind == Catalog.LIVE }
        ui { model.addSelection(requireNotNull(provider()).options.rows.single { it.id == "5" }, name) }
        await("archive channel") { source() != null }
        val clock = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US)
        val now = System.currentTimeMillis() / 60000 * 60000
        fun time(minutes: Int) = clock.format(java.util.Date(now + minutes * 60000))
        val xml = """<tv>
            <programme channel="channel.test" start="${time(-40)}" stop="${time(-10)}"><title>Earlier</title></programme>
            <programme channel="channel.test" start="${time(-10)}" stop="${time(30)}"><title>Current</title></programme>
            </tv>"""
        ui { model.publishPlaylist(PlaylistTarget(name, source(), guide = true), file = { xml.byteInputStream() }) }
        await("archive schedule") { source()?.revision == 2 }
        ui { model.openGuide(requireNotNull(source())) }
        fun selected(title: String) = activity.currentFocus is GuideGrid &&
            activity.currentFocus?.contentDescription.toString().contains(title)
        val earlier = activity.getString(R.string.replay_label, "Earlier")
        await("guide focused on current broadcast") { selected("Current") }
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        await("past broadcast marked for replay") { selected(earlier) }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        fun focused(label: Int) = android.view.inspector.WindowInspector.getGlobalWindowViews()
            .any { it.hasWindowFocus() && (it.findFocus() as? Button)?.text == activity.getString(label) }
        await("Watch live remains the default") { focused(R.string.watch_live) }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("separate replay action") { focused(R.string.replay) }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("selected archive opens") { (model.screen.value as? Screen.Playing)?.replay?.show?.title == "Earlier" }
        frames("archived HLS rendered")
        val initial = model.screen.value
        mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        await("replay paused") { engine?.isPlaying == false }
        mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        await("replay resumed") {
            val state = model.screen.value as? Screen.Playing
            state?.replay?.show?.title == "Earlier" && (model.standalone || state !== initial)
        }
        frames("resumed archive rendered")
        exitPlayback()
        await("Back keeps past programme selected") { selected(earlier) && engine == null }
        key(KeyEvent.KEYCODE_BACK)
        await("archive source restored") { source() != null }
        ui { model.changePlaylist(requireNotNull(source()), null, false) }
        await("archive removed") { model.screen.value is Screen.Playlists && source() == null }
    }

    private fun artwork(origin: String) {
        val name = "Programme images"
        fun source() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == name }
        val file = "#EXTINF:-1 tvg-id=\"art\",Arts\n$origin/live.m3u8?art"
        ui { model.publishPlaylist(PlaylistTarget(name), file = { file.byteInputStream() }) }
        await("artwork channel") { source() != null }
        val clock = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US)
        val now = System.currentTimeMillis()
        fun time(minutes: Int) = clock.format(java.util.Date(now + minutes * 60000))
        val xml = """<tv>
            <programme channel="art" start="${time(-30)}" stop="${time(30)}">
                <title>Gallery</title><icon src="$origin/art/poster"/></programme>
            <programme channel="art" start="${time(30)}" stop="${time(60)}">
                <title>Concert</title><icon src="$origin/art/redirect"/></programme>
            <programme channel="art" start="${time(60)}" stop="${time(90)}">
                <title>Studio</title><icon src="$origin/art/unopened"/></programme></tv>"""
        ui { model.publishPlaylist(PlaylistTarget(name, source(), guide = true), file = { xml.byteInputStream() }) }
        await("three illustrated programmes") { source()?.revision == 2 }
        ui { model.openGuide(requireNotNull(source())) }
        fun selected(title: String) = activity.currentFocus is GuideGrid &&
            activity.currentFocus?.contentDescription.toString().contains(title)
        fun details(title: String, expectPicture: Boolean) {
            await("guide focused on $title") { selected(title) }
            key(KeyEvent.KEYCODE_INFO)
            await("$title keeps Watch live focused with expected artwork state") {
                val panel = android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .filterIsInstance<ViewGroup>().firstOrNull { it.hasWindowFocus() && it !== root } ?: return@await false
                val art = panel.descendants.filterIsInstance<ProgrammeArtwork>().singleOrNull() ?: return@await false
                val picture = art.descendants.filterIsInstance<android.widget.ImageView>().single()
                val bitmap = (picture.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                val ready = if (expectPicture) art.isShown && bitmap?.width == 640 && bitmap.height == 360
                    else art.isShown && bitmap?.width == 144 && bitmap.height == 96
                ready && panel.descendants.filterIsInstance<TextView>().any { it.isShown && it.text == title } &&
                    (panel.findFocus() as? Button)?.text == activity.getString(R.string.watch_live)
            }
            key(KeyEvent.KEYCODE_BACK)
            await("Back keeps $title selected") { activity.hasWindowFocus() && selected(title) }
        }
        details("Gallery", true)
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        details("Concert", false)
        key(KeyEvent.KEYCODE_BACK)
        await("source restored") { source() != null }
        ui { model.changePlaylist(requireNotNull(source()), null, false) }
        await("artwork source removed") { model.screen.value is Screen.Playlists && source() == null }
    }

    private fun guideRefresh(writer: LibrarySource, origin: String) {
        val name = "Refresh fixture"
        fun source() = writer.playlists().single { it.name == name }
        fun current() = model.screen.value as? Screen.Timeline
        fun focused(label: String) = activity.currentFocus is GuideGrid &&
            activity.currentFocus?.contentDescription.toString().contains(label)
        fun publish(prefix: String, previous: Playlist? = null, during: () -> Unit = {}) {
            val file = (1..14).joinToString("\n") {
                "#EXTINF:-1 tvg-id=\"id$it\" group-title=\"News\",$prefix $it\n$origin/live.m3u8?refresh=$it"
            }
            var started = false
            writer.publish(PlaylistTarget(name, previous), file.byteInputStream(), {}, {
                if (!started) {
                    started = true
                    during()
                }
            })
            check(started)
        }
        fun listings(title: String) {
            val clock = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US)
            val now = System.currentTimeMillis()
            fun time(offset: Long) = clock.format(java.util.Date(now + offset))
            val xml = """<tv><programme channel="id13" start="${time(-600000)}" stop="${time(7200000)}">
                <title>$title</title></programme></tv>"""
            check(writer.importGuide(source(), xml.byteInputStream(), {}, {}).processed == 1)
        }
        if (writer is LocalLibrary) {
            val file = (1..1000).joinToString("\n") {
                "#EXTINF:-1 tvg-id=\"id$it\" group-title=\"Group ${it%70}\",Bulk $it\n$origin/live.m3u8?channel=$it"
            }
            val start = SystemClock.elapsedRealtime()
            writer.publish(PlaylistTarget("Bulk"), file.byteInputStream(), {}, {})
            results.appendLine("1,000 channels imported in ${SystemClock.elapsedRealtime()-start} ms")
            fun bulkRow() = writer.playlists().single { it.name=="Bulk" }
            val previous = bulkRow()
            val refresh = SystemClock.elapsedRealtime()
            check(writer.publish(PlaylistTarget("Bulk",previous),file.byteInputStream(),{},{}).result == ImportSummary(1000,0))
            results.appendLine("1,000 unchanged channels refreshed in ${SystemClock.elapsedRealtime()-refresh} ms")
            val guide = buildString {
                append("<tv>")
                for (id in 1..1000) for (hour in 10..19) {
                    append("""<programme channel="id$id" start="20261201${hour}0000 +0000" stop="20261201${hour+1}0000 +0000">""")
                    append("<title>Programme $id at $hour</title></programme>")
                }
                append("</tv>")
            }
            fun measureGuide(label: String, data: String) {
                val row = bulkRow()
                val bytes = data.byteInputStream()
                val began = SystemClock.elapsedRealtime()
                check(writer.importGuide(row,bytes,{}, {}) == ImportSummary(10000,0))
                results.appendLine("10,000 listings $label in ${SystemClock.elapsedRealtime()-began} ms")
            }
            measureGuide("imported",guide)
            measureGuide("unchanged",guide)
            measureGuide("one new title",guide.replace("Programme 1000 at 19","New title"))
            ui { model.playlists() }
            await("bulk playlist available") { (model.screen.value as? Screen.Playlists)?.rows?.any { it.name=="Bulk" }==true }
            val bulk = (model.screen.value as Screen.Playlists).rows.single { it.name=="Bulk" }
            var editor: android.app.AlertDialog?=null
            ui { groupEditor(Design(activity),bulk,model) { show().also { editor=it } } }
            fun toggle(label:String) {
                await("editor shows $label") {
                    (editor!!.window!!.decorView as ViewGroup).descendants.filterIsInstance<Button>()
                        .firstOrNull { it.text.toString().startsWith(label) }?.performClick()==true
                }
            }
            toggle("☑  Group 1 ")
            toggle("◩  All groups")
            toggle("☑  All groups")
            toggle("☐  All groups")
            await("group changes persisted") {
                (editor!!.window!!.decorView as ViewGroup).descendants.filterIsInstance<Button>()
                    .any { it.text.toString().startsWith("☑  Group 1 ") }
            }
            ui { editor!!.dismiss() }
            val stored=writer.playlists().single { it.name=="Bulk" }
            check(stored.revision==bulk.revision+4)
            await("group revisions reloaded") { (model.screen.value as? Screen.Playlists)?.rows?.any { it.revision==stored.revision }==true }
            val deleting=SystemClock.elapsedRealtime()
            writer.changePlaylist(stored,null,false)
            results.appendLine("1,000 channels removed in ${SystemClock.elapsedRealtime()-deleting} ms")
        }
        publish("Original")
        step = "toggle imported channel group"
        val group = writer.sections(source().id,"live","",0).items.single()
        writer.chooseGroup(source().id,source().revision,"live",group.code,false)
        check(!writer.sections(source().id,"live","",0).items.single().enabled)
        writer.chooseGroup(source().id,source().revision,"live",null,true)
        check(writer.sections(source().id,"live","",0).all)
        listings("Morning")
        ui { model.playlists() }
        await("refresh fixture published") { (model.screen.value as? Screen.Playlists)?.rows?.any { it.name == name } == true }
        val row = (model.screen.value as Screen.Playlists).rows.single { it.name == name }
        ui { model.openGuide(row) }
        await("first guide page") { focused("Original 1,") }
        ui {
            val pos = requireNotNull(current()).position
            model.moveGuide(pos.jump(pos.time + 1800).copy(group = "News"))
        }
        await("filtered future window") { current()?.position?.group == "News" && focused("Original 1,") }
        val time = requireNotNull(current()).position.time
        repeat(GUIDE_ROWS) {
            if (ui { current()?.position?.row != GUIDE_ROWS - 1 }) key(KeyEvent.KEYCODE_PAGE_DOWN)
        }
        await("end of first page") { focused("Original 12,") }
        fun hold(direction: Int) = ui {
            val now = SystemClock.uptimeMillis()
            repeat(40) { root.dispatchKeyEvent(KeyEvent(now,now,KeyEvent.ACTION_DOWN,direction,it)) }
            root.dispatchKeyEvent(KeyEvent(now,now,KeyEvent.ACTION_UP,direction,0))
        }
        hold(KeyEvent.KEYCODE_DPAD_DOWN)
        await("held Down crosses the page boundary") { focused("Original 13,") }
        hold(KeyEvent.KEYCODE_DPAD_UP)
        await("held Up crosses the page boundary") { focused("Original 12,") }
        val started = SystemClock.elapsedRealtime()
        publish("Updated", source()) {
            // Turn the page while replacement is in flight, before the writer can commit.
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("consistent second page during playlist replacement") { focused("Original 13,") && focused("Morning") }
        }
        results.appendLine("Page turn and publication took ${SystemClock.elapsedRealtime() - started} ms")
        val channel = requireNotNull(current()?.position?.channel)
        fun retained() = current()?.position?.let {
            it.channel == channel && it.time == time && it.group == "News" && it.playlist == row.id
        } == true
        listings("Bulletin")
        val published = SystemClock.elapsedRealtime()
        await("automatic playlist and XMLTV refresh retains channel, time, group and focus") {
            retained() && focused("Updated 13,") && focused("Bulletin")
        }
        results.appendLine("Updated listings visible after ${SystemClock.elapsedRealtime() - published} ms")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("live card opens with Pause focused") { (activity.currentFocus as? Button)?.text == "Pause" }
        key(KeyEvent.KEYCODE_DPAD_UP)
        await("Up navigates the card without tuning") {
            root.findViewWithTag<ViewGroup>("player-actions")?.hasFocus() == true &&
                (model.screen.value as? Screen.Playing)?.title?.id == channel
        }
        frames("one press tunes the refreshed channel")
        await("fullscreen live video without the seek controller") {
            val view=root.descendants.filterIsInstance<PlayerView>().singleOrNull() ?: return@await false
            !view.useController && view.width==root.width && view.height==root.height &&
                root.descendants.filterIsInstance<Button>().none { it.text=="Tracks" && it.isShown }
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("remote reveals live controls") {
            root.descendants.filterIsInstance<Button>().any { it.text=="Pause" && it.isShown }
        }
        val originalPlayer = ui { requireNotNull(engine) }
        await("pause action focused") { (activity.currentFocus as? Button)?.text=="Pause" }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("paused info card shows channel and group") {
            val labels=root.descendants.filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
            !originalPlayer.playWhenReady && "Updated 13" in labels && "$name · News" in labels && "Play" in labels
        }
        await("live card includes stream format") {
            val label=root.findViewWithTag<TextView>("stream-details").text.toString()
            "640×360" in label && "AAC" in label && "H.264" in label && "fps" in label && "Mbps" in label
        }
        results.appendLine(ui { root.findViewWithTag<TextView>("stream-details").text.toString() })
        key(KeyEvent.KEYCODE_BACK)
        await("Back hides controls without leaving the station") {
            originalPlayer===engine && !originalPlayer.playWhenReady && root.descendants.filterIsInstance<Button>().none { it.text=="Tracks" && it.isShown }
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("play action focused") { (activity.currentFocus as? Button)?.text=="Play" }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("resumed station") { engine?.isPlaying==true }
        val player=ui { requireNotNull(engine) }
        if(ui { root.descendants.filterIsInstance<Button>().any { it.text=="Tracks" && it.isShown } }) key(KeyEvent.KEYCODE_BACK)
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        await("mini guide opens the scope picker") {
            root.descendants.filterIsInstance<Button>().firstOrNull { it.isShown && it.text=="Playlists and groups" }
                ?.performClick()==true
        }
        fun pick(label:String) {
            await("scope picks $label") {
                android.view.inspector.WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                    .firstOrNull { it.hasWindowFocus() && it!==root }?.descendants?.filterIsInstance<Button>()
                    ?.firstOrNull { it.text==label }?.performClick()==true
            }
        }
        pick("‹  Playlists")
        pick(name)
        pick("News")
        await("group starts at first channel while current station keeps playing") {
            activity.hasWindowFocus() && player===engine && player.isPlaying &&
                root.descendants.filterIsInstance<MiniChannelRow>().any { it.isShown && "Updated 1," in it.contentDescription.toString() }
        }
        key(KeyEvent.KEYCODE_BACK)
        if(ui { root.descendants.filterIsInstance<Button>().any { it.text=="Tracks" && it.isShown } }) key(KeyEvent.KEYCODE_BACK)
        val before = ui { player.currentPosition }
        publish("Final", source())
        listings("Sport")
        await("same player advances across both updates") {
            engine === player && player.isPlaying && player.currentPosition > before
        }
        key(KeyEvent.KEYCODE_BACK)
        await("Back restores selection with latest listings") { retained() && focused("Final 13,") && focused("Sport") }
        key(KeyEvent.KEYCODE_INFO)
        await("details open before channel is hidden") { !activity.hasWindowFocus() }
        writer.hideChannel(channel, row.id)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("hidden channel refuses stale Play and explains new selection") {
            current()?.notice == R.string.guide_selection_lost && focused("Final 14,") && engine == null
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        fun awaitFullscreen() = await("D-pad available for channel switching") {
            !root.findViewWithTag<TextView>("stream-details").isShown && engine?.isPlaying == true
        }
        frames("last station starts")
        awaitFullscreen()
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("D-pad down skips the hidden station") { model.liveTitle?.title=="Final 12" && engine!=null }
        frames("previous station decodes")
        awaitFullscreen()
        key(KeyEvent.KEYCODE_DPAD_UP)
        await("D-pad up returns to the last station") { model.liveTitle?.title=="Final 14" && engine!=null }
        frames("next station decodes")
        await("live card auto hides") {
            root.descendants.filterIsInstance<Button>().none { it.text=="Tracks" && it.isShown }
        }
        key(KeyEvent.KEYCODE_BACK)
        await("guide after channel switching") { current()!=null && engine==null }
        writer.changePlaylist(source(), null, false)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun soak(origin: String) {
        val file = "#EXTINF:-1,Station\n$origin/live.m3u8\n#EXTINF:45,Movie\n$origin/movie.mp4"
        ui { model.publishPlaylist(PlaylistTarget("Stability"), file = { file.byteInputStream() }) }
        await("Stability sources") { (model.screen.value as? Screen.Playlists)?.rows?.any { it.name == "Stability" } == true }
        val list = (model.screen.value as Screen.Playlists).rows.single { it.name == "Stability" }
        val start = SystemClock.elapsedRealtime()
        val duration = if (args.getString("phase")=="local-mixed") 1800000L else 7200000L
        // This instrumentation also compiles against the previous APK's sources.
        val shield = Build.VERSION.SDK_INT == 30 && Build.MANUFACTURER.equals("NVIDIA", true) &&
            Build.MODEL.startsWith("SHIELD", true)
        var playbackLooper: android.os.Looper? = null
        var cycles = 0
        do {
            val live = cycles % 2 == 0
            if (live) {
                ui { model.openGuide(list) }
                await("Guide") { activity.currentFocus is GuideGrid && requireNotNull(activity.currentFocus).width > 0 }
                key(KeyEvent.KEYCODE_DPAD_CENTER)
            } else {
                ui { model.openPlaylist(list) }
                await("Movie list") { model.screen.value is Screen.Library }
                ui {
                    val movie = (model.screen.value as Screen.Library).page.items.single { it.kind == "vod" }
                    model.play(movie, restart = movie.canRestart)
                }
            }
            frames("Rendered $cycles")
            if (shield) {
                val current = ui { requireNotNull(engine).playbackLooper }
                check(current.thread.isAlive && (playbackLooper == null || playbackLooper === current))
                playbackLooper = current
            }
            if (!live) ui { requireNotNull(engine).seekTo(0) }
            repeat(3) {
                val count = ui { requireNotNull(engine?.videoDecoderCounters).renderedOutputBufferCount }
                SystemClock.sleep(10000)
                ui {
                    val counters = requireNotNull(engine?.videoDecoderCounters)
                    counters.ensureUpdated()
                    check(counters.renderedOutputBufferCount - count > 120)
                }
            }
            key(KeyEvent.KEYCODE_BACK)
            if (model.screen.value is Screen.Playing) key(KeyEvent.KEYCODE_BACK)
            await("Back to browsing") { engine == null && (model.screen.value is Screen.Timeline || model.screen.value is Screen.Library) }
            ui { if (live) model.closeGuide() else model.libraryBack() }
            await("Playlist picker") { model.screen.value is Screen.Playlists }
            cycles++
            if (cycles % 5 == 0) {
                val handles = java.io.File("/proc/self/fd").list()?.size
                val nativeKiB = android.os.Debug.getNativeHeapAllocatedSize() / 1024
                val sample = "Cycles $cycles PSS KiB ${android.os.Debug.getPss()} FDs $handles Native KiB $nativeKiB"
                results.appendLine(sample)
                sendStatus(0, Bundle().apply { putString("sample", sample) })
            }
        } while (SystemClock.elapsedRealtime() - start < duration)
        results.appendLine("Passed $cycles cycles in ${SystemClock.elapsedRealtime() - start} ms")
    }

    // Do not request browsability from the launcher during instrumentation.
    // The temporary APK only owns the preview channels created in this run.
    private fun previewChannels(origin: String, connected: Boolean) {
        val provider = TvPreviewStore(targetContext)
        var manager = model.tvChannels
        val scope = requireNotNull(model.recordingScope())
        check(manager.supported && manager.selected(scope).isEmpty() && provider.channels().isEmpty())
        fun panel() = android.view.inspector.WindowInspector.getGlobalWindowViews()
            .filterIsInstance<ViewGroup>().singleOrNull { it.hasWindowFocus() && it !== root }
        ui { model.settings("") }
        chooseSetting("Home & navigation",R.string.tv_channels)
        await("Privacy warning before enabling any channel") {
            panel()?.descendants?.filterIsInstance<TextView>()?.any {
                it.text == activity.getString(R.string.tv_row_privacy)
            } == true && panel()?.findFocus()?.contentDescription?.startsWith("Continue watching · Off") == true
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("Adding a new row requires consent") {
            panel()?.descendants?.filterIsInstance<Button>()?.any { it.text=="Add channel" }==true
        }
        key(KeyEvent.KEYCODE_BACK)
        key(KeyEvent.KEYCODE_BACK)
        await("Cancel leaves previews disabled") { activity.hasWindowFocus() && manager.selected(scope).isEmpty() }
        // Intercept the Android visibility dialog so a test never publishes
        // a test row to a household's launcher.
        val request = addMonitor(android.content.IntentFilter(android.media.tv.TvContract.ACTION_REQUEST_CHANNEL_BROWSABLE),
            ActivityResult(Activity.RESULT_CANCELED,null),true)
        try {
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("Channels reopen") { panel()?.findFocus()?.contentDescription?.startsWith("Continue watching · Off")==true }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("Confirm channel request") { panel()?.descendants?.filterIsInstance<Button>()?.any { it.text=="Add channel" }==true }
            ui { check(requireNotNull(panel()).descendants.filterIsInstance<Button>().single { it.text=="Add channel" }.performClick()) }
            await("Declining system visibility rolls back a new channel") {
                request.hits==1 && manager.selected(scope).isEmpty() && provider.channels().isEmpty()
            }
            if (ui { panel()!=null }) key(KeyEvent.KEYCODE_BACK)
        } finally { removeMonitor(request) }
        val home = model.screen.value as Screen.Home
        val index = kotlinx.coroutines.runBlocking { model.cinema(home).index }
        val series = Film("tt1234567","Westward",true,2019)
        val episode = Installment("tt1234567:2:1",2,1,"Home again","","","",null)
        val point = ContinueItem(CatalogPlay(Film("tt1000001","Ridge",false,2018,background="$origin/art/preview"),null),27,0,180)
        index.progress(ContinueItem(CatalogPlay(series,episode),0),watched=true)
        index.progress(point)
        index.discover.set(Card(VideoKind.MOVIE,"name:relay:2018","Relay",2018), WATCHLIST,true)
        ui { model.syncNow() }
        fun change(row: TvRow, enabled: Boolean) = kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                manager.change(model.screen.value as Screen.Home,row,enabled)
            }
        }
        for (row in TvRow.entries) check(change(row,true)!=null)
        data class Published(val title: String, val link: String, val image: String, val ratio: Int, val position: Int,
                             val thumbnail: String?, val thumbnailRatio: Int)
        fun rows(row: TvRow): List<Published> {
            val channel=provider.channels()[row] ?: return emptyList()
            val uri = android.media.tv.TvContract.buildPreviewProgramsUriForChannel(channel.id)
            return requireNotNull(targetContext.contentResolver.query(uri,arrayOf("title","intent_uri","poster_art_uri","poster_art_aspect_ratio","last_playback_position_millis","thumbnail_uri","thumbnail_aspect_ratio"),null,null,null)).use { cursor ->
                buildList { while(cursor.moveToNext()) add(Published(cursor.getString(0),cursor.getString(1),cursor.getString(2),cursor.getInt(3),cursor.getInt(4),
                    cursor.getString(5),cursor.getInt(6))) }
            }
        }
        await("All four unlisted preview rows have the right cards",30000) {
            rows(TvRow.COMBINED).size==2 && rows(TvRow.CONTINUE).singleOrNull()?.title=="Ridge" &&
                rows(TvRow.NEXT).singleOrNull()?.let { it.title.contains("S2E2") && it.image.startsWith("content://") }==true &&
                rows(TvRow.WATCHLIST).singleOrNull()?.let { it.title=="Relay" && it.image.startsWith("content://") }==true
        }
        fun matchingStill(row: TvRow, code: String, matches: (Int) -> Boolean): Boolean {
            val listing = rows(row).firstOrNull { code in it.title } ?: return false
            if (listing.thumbnail != listing.image || listing.thumbnailRatio != listing.ratio ||
                listing.ratio != android.media.tv.TvContract.PreviewPrograms.ASPECT_RATIO_16_9) return false
            return runCatching {
                targetContext.contentResolver.openInputStream(android.net.Uri.parse(listing.image)).use {
                    val card = requireNotNull(android.graphics.BitmapFactory.decodeStream(it))
                    try { card.width == 640 && card.height == 360 && matches(card.getPixel(320,180)) }
                    finally { card.recycle() }
                }
            }.getOrDefault(false)
        }
        await("Next up shows the orange second episode still on both rows",15000) {
            listOf(TvRow.NEXT,TvRow.COMBINED).all { row ->
                matchingStill(row,"S2E2") { pixel ->
                    android.graphics.Color.red(pixel)>210 && android.graphics.Color.green(pixel) in 70..120 &&
                        android.graphics.Color.blue(pixel)<65
                }
            }
        }
        for (row in listOf(TvRow.CONTINUE,TvRow.NEXT,TvRow.COMBINED)) {
            for (listing in rows(row)) {
                check(listing.thumbnail==listing.image && listing.thumbnailRatio==listing.ratio)
                check(listing.ratio == android.media.tv.TvContract.PreviewPrograms.ASPECT_RATIO_16_9)
                if (listing.title == "Ridge") check(listing.position == 27000)
                requireNotNull(targetContext.contentResolver.openInputStream(android.net.Uri.parse(listing.image))).use {
                    val card = requireNotNull(android.graphics.BitmapFactory.decodeStream(it))
                    check(card.width == 640 && card.height == 360)
                }
            }
        }
        results.appendLine("Wide 640×360 activity cards and native resume position")
        val saved = rows(TvRow.WATCHLIST).single()
        val savedIntent = Intent.parseUri(saved.link,Intent.URI_INTENT_SCHEME)
        val savedToken = requireNotNull(manager.request(savedIntent)).token
        check(TvChoices(targetContext).dismiss(TvRow.WATCHLIST,savedToken))
        manager.changed()
        await("Removing a launcher card does not remove it from My list") {
            rows(TvRow.WATCHLIST).isEmpty() && manager.request(savedIntent)==null &&
                index.discover.picks(WATCHLIST,0).any { it.title=="Relay" }
        }
        val next=rows(TvRow.NEXT).single()
        check(next.image.startsWith("content://"+targetContext.packageName+".preview-art/"))
        check(!next.link.contains("tt1234567") && !next.link.contains("Westward") && !next.link.contains(origin))
        requireNotNull(targetContext.contentResolver.openInputStream(android.net.Uri.parse(next.image))).use {
            check(android.graphics.BitmapFactory.decodeStream(it)!=null)
        }
        val link=Intent.parseUri(next.link,Intent.URI_INTENT_SCHEME)
        check(manager.request(link)?.row==TvRow.NEXT)
        val stale=Intent.parseUri(rows(TvRow.CONTINUE).single().link,Intent.URI_INTENT_SCHEME)
        index.dismiss(ResumeKey.of(point))
        manager.changed()
        await("Hiding a checkpoint removes both cards and keeps progress") {
            rows(TvRow.CONTINUE).isEmpty() && rows(TvRow.COMBINED).size==1 &&
                manager.request(stale)==null && index.position(point.play)?.seconds==27.0
        }
        // A local or synced resume may have just the series artwork and episode coordinates.
        val other = Film("tt1234568","Quayside",true,2019,background="$origin/logo.png")
        val resumed = ContinueItem(CatalogPlay(other,episode.copy(id="tt1234568:2:1")),32,0,180)
        index.progress(resumed)
        manager.changed()
        await("Continue watching resolves the green first episode still on both rows",15000) {
            listOf(TvRow.CONTINUE,TvRow.COMBINED).all { row ->
                matchingStill(row,"S2E1") { pixel ->
                    android.graphics.Color.green(pixel)>180 && android.graphics.Color.red(pixel)<55
                }
            }
        }
        index.dismiss(ResumeKey.of(resumed))
        manager.changed()
        await("Episode hidden without disturbing Next up") {
            rows(TvRow.CONTINUE).isEmpty() && rows(TvRow.COMBINED).size==1 && manager.request(link)!=null
        }
        ui { activity.startActivity(link) }
        await("A launcher tap relocks an already open profile") {
            model.screen.value is Screen.Profiles && panel()?.descendants?.filterIsInstance<EditText>()?.any()==true
        }
        fun unlock(pin: String) {
            ui {
                val dialog = requireNotNull(panel())
                dialog.descendants.filterIsInstance<EditText>().first().setText(pin)
                check(dialog.descendants.filterIsInstance<Button>().first { it.text=="Unlock" }.performClick())
            }
        }
        unlock("0000")
        await("Incorrect PIN cannot open TV details") {
            model.screen.value is Screen.Profiles && panel()?.descendants?.filterIsInstance<EditText>()
                ?.firstOrNull()?.error!=null && engine==null
        }
        unlock(if (connected) "1492" else "2491")
        await("Unlock opens the selected episode without playback") {
            model.screen.value is Screen.Home && model.cinemaRoute.episodeId=="tt1234567:2:2" &&
                engine==null && panel()==null
        }
        check(rows(TvRow.WATCHLIST).isEmpty())
        ui { activity.finish() }
        waitForIdleSync()
        await("Closed activity retains previews") { activity.isDestroyed && rows(TvRow.NEXT).size==1 }
        activity = startActivitySync(link) as MainActivity
        model = ui { ViewModelProvider(activity)[LibraryModel::class.java] }
        manager = model.tvChannels
        await("Launcher cold entry protects the requested profile") {
            model.screen.value is Screen.Profiles && panel()?.descendants?.filterIsInstance<EditText>()?.any()==true && engine==null
        }
        unlock(if (connected) "1492" else "2491")
        await("New activity opens episode details after unlock") {
            model.screen.value is Screen.Home && model.cinemaRoute.episodeId=="tt1234567:2:2" && engine==null
        }
        change(TvRow.NEXT,false)
        await("Opting out invalidates the old link") { TvRow.NEXT !in provider.channels() && manager.request(link)==null }
        if (connected) {
            val revoke = java.net.URL("$origin/fixture/remove-grant").openConnection() as java.net.HttpURLConnection
            try { revoke.requestMethod="POST"; check(revoke.responseCode==204) } finally { revoke.disconnect() }
            await("Grant revocation clears TV previews") { model.screen.value is Screen.Profiles && provider.channels().isEmpty() }
            ui { model.leaveProfiles() }
        } else ui { model.exitLocal() }
        await("Signed out with no remaining channels") { model.screen.value is Screen.Welcome && provider.channels().isEmpty() }
    }

    private fun navigation() {
        val info=targetContext.packageManager.getActivityInfo(activity.componentName,0)
        val banner = requireNotNull(info.loadBanner(targetContext.packageManager))
        val launcher = info.loadIcon(targetContext.packageManager)
        // At tvdpi Android scales the 16:9 resource to 213 by 120 pixels.
        check(banner.intrinsicWidth > 0 &&
            kotlin.math.abs(banner.intrinsicWidth * 9 - banner.intrinsicHeight * 16) <= 8)
        check(launcher.intrinsicWidth == launcher.intrinsicHeight)
        check(launcher is android.graphics.drawable.AdaptiveIconDrawable)
        results.appendLine("TV launcher resolved a separate 16:9 banner and adaptive icon")
        await("Welcome") { activity.hasWindowFocus() && model.screen.value is Screen.Welcome }
        ui { model.openLocal() }
        await("Home") { model.screen.value is Screen.Home }
        ui { model.settings("") }
        val names = listOf("Appearance", "Home & navigation", "Playback", "Live TV", "Sources",
            "Metadata", "Remote", "Recordings", "Profiles", "System")
        for ((index, name) in names.withIndex()) {
            if (index > 0) key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("Category $name", 3000) { activity.currentFocus?.contentDescription == name }
            val section = ui { activity.currentFocus }
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            await("Entered $name", 3000) { activity.currentFocus is Button }
            val control = ui {
                val last = root.descendants.filterIsInstance<Button>().last { it.isEnabled && it.isShown }
                check(last.requestFocus())
                last
            }
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            await("Returned to $name", 3000) { activity.currentFocus === section }
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            await("Restored last control in $name", 3000) { activity.currentFocus === control }
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            await("Category retained", 3000) { activity.currentFocus === section }
        }
        ui { model.exitLocal() }
        await("Exit") { model.screen.value is Screen.Welcome }
    }

    private fun sidebarMotion(rail: ShelfRail<*>) {
        val home = ui { root.descendants.filterIsInstance<Button>().single { it.tag == "destination:home" } }
        val first = ui { rail.getChildAt(0) }
        val point = IntArray(2)
        fun View.xOnScreen(): Int { getLocationOnScreen(point); return point[0] }
        val samples = mutableSetOf<Pair<Int,Int>>()
        var frames = 0
        val listener = android.view.ViewTreeObserver.OnPreDrawListener {
            samples.add(home.xOnScreen() to rail.xOnScreen())
            frames++
            true
        }
        fun move(key: Int, target: View) {
            step = "Sidebar ${KeyEvent.keyCodeToString(key)}"
            check(ui { activity.hasWindowFocus() && root.isShown })
            // ViewRootImpl performs default focus traversal for unhandled keys.
            // Sending directly to the decor view bypasses that step.
            val down = SystemClock.uptimeMillis()
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                sendKeySync(KeyEvent(down,SystemClock.uptimeMillis(),action,key,0).apply {
                    source = android.view.InputDevice.SOURCE_DPAD
                })
            }
            ui {
                if (!target.hasFocus()) {
                    val focused = activity.currentFocus
                    results.appendLine("Sidebar focus ${focused?.tag} in row ${focused?.parent === rail}")
                    error("Unexpected sidebar focus")
                }
            }
        }
        step = "Sidebar entry and exit"
        ui { root.viewTreeObserver.addOnPreDrawListener(listener) }
        try {
            for (interval in listOf(250L, 50L, 80L, 250L)) {
                move(KeyEvent.KEYCODE_DPAD_LEFT,home)
                SystemClock.sleep(interval)
                move(KeyEvent.KEYCODE_DPAD_RIGHT,first)
                SystemClock.sleep(interval)
            }
        } finally {
            ui { root.viewTreeObserver.removeOnPreDrawListener(listener) }
        }
        check(frames > 0 && samples.size == 1) { "Sidebar and content moved: $samples" }
        results.appendLine("Sidebar and content anchored across $frames frames")
    }

    private fun verticalPages() {
        val rails = ui { root.descendants.filterIsInstance<ShelfRail<*>>().toList() }
        check(rails.size == 4)
        val frames = mutableListOf<Long>()
        val listener = android.view.Window.OnFrameMetricsAvailableListener { _, frame, _ ->
            frames.add(frame.getMetric(android.view.FrameMetrics.TOTAL_DURATION))
        }
        ui { activity.window.addOnFrameMetricsAvailableListener(listener, android.os.Handler(activity.mainLooper)) }
        try {
            repeat(6) { pass ->
                for (index in (1..3) + (2 downTo 0)) {
                    step = "Vertical pass $pass row $index"
                    ui {
                        val position = rails.indexOfFirst { it.hasFocus() }
                        val key = if (index > position) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
                        root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                        root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
                        check(rails[index].hasFocus()) { "Expected row $index from $position, got ${rails.indexOfFirst { it.hasFocus() }}" }
                    }
                    SystemClock.sleep(if (pass < 3) 260 else 100)
                }
            }
            SystemClock.sleep(360)
        } finally {
            ui {
                activity.window.removeOnFrameMetricsAvailableListener(listener)
                if (frames.isNotEmpty()) {
                    val sorted = frames.sorted()
                    val times = listOf(50,95,99).map { sorted[(sorted.size-1)*it/100]/1000 }
                    results.appendLine("Vertical us frames=$times count=${frames.size} over16ms=${frames.count { it > 16_666_667L }}")
                }
            }
        }
    }

    private fun pages() {
        await("Welcome") { model.screen.value is Screen.Welcome && activity.hasWindowFocus() }
        val profile = if (args.getString("profile") == "low") "Low memory" else "Automatic"
        ui { model.custom.saveDevice("local", model.custom.device("local").put("performance",profile).put("logos",true)) }
        results.appendLine(profile)
        val started = SystemClock.elapsedRealtime()
        ui { model.openLocal() }
        fun movies() = root.descendants.filterIsInstance<ShelfRail<*>>()
            .firstOrNull { (it.heading as? TextView)?.text == "Popular movies" }
        var covered = false
        var homeAt = 0L
        var rowsAt = 0L
        step = "First Home viewport"
        while (!ui {
            val loading = loadingHome()
            if (loading) covered = true
            val age = SystemClock.elapsedRealtime()-started
            if (homeAt == 0L && model.screen.value is Screen.Home) homeAt = age
            if (rowsAt == 0L && movies()?.getChildAt(0)?.isLaidOut == true) rowsAt = age
            !loading && homeAt != 0L && rowsAt != 0L
        }) {
            check(SystemClock.elapsedRealtime() - started < 10000)
            SystemClock.sleep(16)
        }
        results.appendLine("Local open to Home ${SystemClock.elapsedRealtime()-started} ms including fade, covered=$covered, model=$homeAt, row=$rowsAt")
        if (args.getString("phase") == "local-pages-hd") {
            step = "First revealed HD artwork"
            ui {
                val bounds = android.graphics.Rect()
                val visible = root.descendants.filterIsInstance<ArtworkView>().filter {
                    it.isShown && it.getGlobalVisibleRect(bounds)
                }.toList()
                val images = visible.mapNotNull { (it.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap }
                val posters = visible.filter { it.parent?.parent is ShelfRail<*> }
                val ready = posters.count { it.drawable is android.graphics.drawable.BitmapDrawable }
                val side = minOf(1920,CinemaNetwork.backdropSize(targetContext.resources.displayMetrics.widthPixels))
                val complete = ready > 0 && ready == posters.size && images.any { it.width == side } &&
                    images.any { it.width == 800 && it.height == 200 }
                results.appendLine("First reveal $ready/${posters.size} posters, complete=$complete")
                check(covered && (complete || SystemClock.elapsedRealtime()-started >= 2000))
            }
        }
        var stable = 0
        await("Movie posters") {
            val tile = movies()?.getChildAt(0)
            if (tile != null && tile.hasFocus() && tile.isShown) stable++ else {
                stable = 0
                tile?.requestFocusFromTouch()
            }
            stable >= 5
        }
        val rail = ui { requireNotNull(movies()) }
        if (args.getString("phase") == "local-pages-hd") {
            val side = minOf(1920, CinemaNetwork.backdropSize(targetContext.resources.displayMetrics.widthPixels))
            fun images() = root.descendants.filterIsInstance<android.widget.ImageView>()
                .filter { it.isShown && it.alpha >= .99f }
                .mapNotNull { (it.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap }
                .map { it.width to it.height }.toSet()
            await("Decoded ${side}×${side*9/16} backdrop, 800×200 title and 320×480 poster") {
                val sizes = images()
                (side to side*9/16) in sizes && (800 to 200) in sizes && (320 to 480) in sizes
            }
            results.appendLine(ui { "Visible bitmaps ${images()}" })
            await("All four HD rows") { root.descendants.filterIsInstance<ShelfRail<*>>().count { it.childCount > 0 } == 4 }
            verticalPages()
            sidebarMotion(rail)
        }
        val frameTimes = mutableListOf<Long>()
        val keys = mutableListOf<Long>()
        val listener = android.view.Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            frameTimes.add(metrics.getMetric(android.view.FrameMetrics.TOTAL_DURATION))
        }
        val remote = ui { RemoteControl(root, model) }
        val event = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)
        ui { activity.window.addOnFrameMetricsAvailableListener(listener, android.os.Handler(activity.mainLooper)) }
        try {
            for (position in (1..150) + (149 downTo 0)) {
                step = "poster $position"
                if (!ui { rail.hasFocus() }) {
                    results.appendLine(ui { "Focus moved to ${activity.currentFocus?.javaClass?.simpleName}, first ${rail.getChildAdapterPosition(rail.getChildAt(0))}, children ${rail.childCount}" })
                    error("Lost Home focus")
                }
                val deadline = SystemClock.elapsedRealtime() + 5000
                while (!ui { !rail.hasPendingAdapterUpdates() && requireNotNull(rail.adapter).itemCount > position }) {
                    check(SystemClock.elapsedRealtime() < deadline)
                    SystemClock.sleep(16)
                }
                ui {
                    val start = System.nanoTime()
                    check(!remote.handle(event,"Home",{},{}))
                    keys.add(System.nanoTime()-start)
                    val direction = if (rail.getChildAdapterPosition(rail.findFocus()) < position) View.FOCUS_RIGHT else View.FOCUS_LEFT
                    check(rail.findFocus().focusSearch(direction)?.requestFocus(direction)==true)
                    check(rail.getChildAdapterPosition(rail.findFocus())==position)
                }
                SystemClock.sleep(40)
                if (position % 50 == 0) results.appendLine("Poster $position PSS KiB ${android.os.Debug.getPss()}")
            }
        } finally {
            results.appendLine(step)
            ui {
                activity.window.removeOnFrameMetricsAvailableListener(listener)
                fun percentiles(values: List<Long>) = values.sorted().let { sorted ->
                    listOf(50,95,99).map { sorted[(sorted.size - 1)*it/100]/1000 }
                }
                if (frameTimes.isNotEmpty()) results.appendLine("Home us frames=${percentiles(frameTimes)} keys=${percentiles(keys)} count=${frameTimes.size}")
            }
        }
        if (args.getString("phase") == "local-pages-hd") {
            val first = ui { rail.findFocus() }
            ui { check(first.performClick()) }
            await("Title open") { model.cinemaRoute.film != null && !rail.isShown }
            val backAt = SystemClock.elapsedRealtime()
            ui { check(model.cinemaBack?.invoke() == true) }
            while (!ui {
                val row = movies()
                val tile = row?.getChildAt(0) as? ViewGroup
                val art = tile?.getChildAt(0) as? android.widget.ImageView
                row?.isShown == true && tile?.hasFocus() == true &&
                    art?.drawable is android.graphics.drawable.BitmapDrawable &&
                    root.descendants.none { it is android.widget.ProgressBar && it.isShown }
            }) {
                check(SystemClock.elapsedRealtime()-backAt < 5000)
                SystemClock.sleep(16)
            }
            results.appendLine("Detail to focused Home ${SystemClock.elapsedRealtime()-backAt} ms, retained=${ui { movies() === rail }}")
        }
        ui { model.exitLocal() }
        await("Exit") { model.screen.value is Screen.Welcome }
    }

    // Exercise the production Home adapter with a fixed working set, without network variance.
    private fun browsing() {
        await("initial screen") { activity.hasWindowFocus() && model.screen.value is Screen.Welcome }
        var created = 0
        val frames = java.util.concurrent.atomic.AtomicInteger()
        val slow = java.util.concurrent.atomic.AtomicInteger()
        val listener = android.view.Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            frames.incrementAndGet()
            if (metrics.getMetric(android.view.FrameMetrics.TOTAL_DURATION) > 16_666_667L) slow.incrementAndGet()
        }
        val rail = ui {
            val d = Design(activity)
            val heading = d.text("Films", 18, true)
            val row = ShelfRail<Int>(heading, d.dp(130), d.dp(12), {
                created++
                d.column().apply {
                    addView(android.widget.ImageView(activity), d.dp(112), d.dp(168))
                    addView(d.text(""))
                }
            }, { tile, item, _ ->
                tile.tag = item
                (tile.getChildAt(1) as TextView).text = "Film $item"
            }) { tile, _ ->
                (tile.getChildAt(0) as android.widget.ImageView).setImageResource(R.drawable.ic_movie)
            }
            activity.setContentView(d.column().apply {
                addView(heading)
                addView(row, ViewGroup.LayoutParams.MATCH_PARENT, d.dp(220))
            })
            activity.window.addOnFrameMetricsAvailableListener(listener, android.os.Handler(activity.mainLooper))
            row.append((0..499).toList(), 0, 250, null)
            row
        }
        try {
            await("saved position") { rail.findFocus()?.tag == 250 }
            repeat(10) { cycle ->
                for (direction in listOf(1, -1)) {
                    val move = if (direction > 0) View.FOCUS_RIGHT else View.FOCUS_LEFT
                    repeat(24) { i ->
                        val expected = if (direction > 0) 251+i else 273-i
                        ui {
                            val next = requireNotNull(rail.findFocus().focusSearch(move))
                            check(next.requestFocus(move))
                        }
                        step = "focus $expected"
                        val deadline = SystemClock.elapsedRealtime() + 1500
                        do {
                            SystemClock.sleep(32)
                            check(SystemClock.elapsedRealtime() < deadline)
                        } while (!ui { (cycle >= 5 || rail.scrollState == 0) && rail.findFocus()?.tag == expected })
                    }
                }
                val memory = android.os.Debug.MemoryInfo()
                android.os.Debug.getMemoryInfo(memory)
                val heaps = listOf("java-heap","native-heap","graphics").joinToString(" ") {
                    "$it=${memory.getMemoryStat("summary.$it")}"
                }
                results.appendLine("Cycle ${cycle+1} KiB PSS=${memory.totalPss} $heaps cards=${ui { created }} frames=${frames.get()} over16ms=${slow.get()}")
            }
            check(ui { created < 50 })
        } finally {
            ui { activity.window.removeOnFrameMetricsAvailableListener(listener) }
        }
    }

    private fun liveFocus(origin: String) = LocalLibrary(targetContext).use { db ->
        val file = (1..2).joinToString("\n") { "#EXTINF:-1,Station $it\n$origin/live.m3u8?station=$it" }
        ui { model.publishPlaylist(PlaylistTarget("Focus"), file = { file.byteInputStream() }) }
        fun fixture() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == "Focus" }
        await("test playlist published") { fixture() != null }
        val playlist = requireNotNull(fixture())
        ui { model.openGuide(playlist) }
        await("guide ready") { activity.currentFocus is GuideGrid && requireNotNull(activity.currentFocus).width>0 }
        ui {
            val grid=activity.currentFocus as GuideGrid
            val guide=model.screen.value as Screen.Timeline
            val compact=GuideGrid(Design(activity,"dark",org.json.JSONObject().put("guideLayout","Compact")
                .put("timeline",90).put("channelNumbers",true)),guide,{}, { _,_-> },{ _,_-> })
            compact.layout(0,0,grid.width,grid.height)
            results.appendLine("Guide median draw us, default ${drawMicros(grid)}, compact ${drawMicros(compact)}")
        }
        val first = (model.screen.value as Screen.Timeline).page.items.first()
        db.writableDatabase.execSQL("""CREATE TRIGGER fail_visit BEFORE INSERT ON live_history
            WHEN new.media=${first.id} BEGIN SELECT RAISE(ABORT, 'fixture history failure'); END""")
        // Inspect even a screen that is replaced before the next frame is drawn.
        val transitions = mutableListOf<String>()
        fun openingText(views: Sequence<View>) = views.any {
            it is TextView && it.visibility == View.VISIBLE && it.text == activity.getString(R.string.loading)
        }
        val container = ui {
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            (content.getChildAt(0) as ViewGroup).apply {
                setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                    override fun onChildViewRemoved(parent: View, child: View) = Unit
                    override fun onChildViewAdded(parent: View, child: View) {
                        val views = (child as? ViewGroup)?.descendants ?: emptySequence()
                        transitions.add(when {
                            views.none { it is PlayerView } -> "intermediate screen"
                            openingText(views) -> "player with opening text"
                            else -> "player missing opening text"
                        })
                    }
                })
            }
        }
        try {
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("initial live card focus") { (activity.currentFocus as? Button)?.text == "Pause" }
            ui {
                results.appendLine("Guide to player: $transitions")
                check(transitions == listOf("player with opening text"))
            }
            key(KeyEvent.KEYCODE_DPAD_UP)
            await("Up focuses the actions on the same station") {
                root.findViewWithTag<ViewGroup>("player-actions")?.hasFocus() == true &&
                    (model.screen.value as? Screen.Playing)?.title?.id == first.id
            }
            frames("first channel renders")
            await("opening text clears on playback") { !openingText(root.descendants) }
            val player = ui { requireNotNull(engine) }
            val position = ui { player.currentPosition }
            await("playback advances ten seconds despite failed history write") {
                engine === player && player.isPlaying && player.currentPosition >= position + 10000 &&
                    activity.currentFocus is LiveSurface
            }
            check(db.home().liveHistory.none { it.id == first.id })
            key(KeyEvent.KEYCODE_DPAD_UP)
            await("Up tunes silently after the card hides") {
                (model.screen.value as? Screen.Playing)?.title?.title == "Station 2" &&
                    activity.currentFocus is LiveSurface
            }
            frames("second channel renders")
            ui {
                container.setOnHierarchyChangeListener(null)
                results.appendLine("Channel switch: $transitions")
                check(transitions == List(2) { "player with opening text" })
                check(!openingText(root.descendants))
            }
            check(db.home().liveHistory.first().title == "Station 2")
            key(KeyEvent.KEYCODE_BACK)
            await("returned to guide") { activity.currentFocus is GuideGrid }
        } finally {
            db.writableDatabase.execSQL("DROP TRIGGER fail_visit")
        }
        db.changePlaylist(playlist, null, false)
    }

    private fun chooseDialogButton(label: Int) {
        val name = activity.getString(label)
        await("Focus $name") {
            android.view.inspector.WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                .filter { it.hasWindowFocus() }.any { panel ->
                    panel.descendants.filterIsInstance<Button>().any { it.text == name && it.requestFocus() }
                }
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    private fun channelOrder() {
        val originalCount = (model.screen.value as Screen.Playlists).rows.size
        val name = "Temporary stations"
        val link = "https://127.0.0.1:${args.getString("port")}/logo.png"
        val file = (1..3).joinToString("\n") {
            val path = if (it == 3) "missing.m3u8" else "live.m3u8?station=$it"
            val provider = if (it == 2) "demo" else "unlisted$it"
            "#EXTINF:-1 tvg-id=\"$provider\" tvg-logo=\"$link\",Station $it\nhttps://127.0.0.1:${args.getString("port")}/$path"
        }
        fun fixture() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.name == name }
        fun publish(previous: Playlist?) {
            ui { model.publishPlaylist(PlaylistTarget(name, previous), file = { file.byteInputStream() }) }
            await("station file published") { fixture()?.revision == (previous?.revision ?: 0) + 1 }
        }
        publish(null)
        val playlist = requireNotNull(fixture())
        ui { model.openGuide(playlist) }
        await("three channel guide") {
            (model.screen.value as? Screen.Timeline)?.page?.items?.size == 3 && activity.currentFocus is GuideGrid
        }
        key(KeyEvent.KEYCODE_INFO)
        await("channel menu for logo") { !activity.hasWindowFocus() }
        chooseDialogButton(R.string.channel_logo)
        select(R.string.logo_provider)
        await("provider logo preview") {
            (model.screen.value as? Screen.LogoEditor)?.preview?.width == 96
        }
        select(R.string.guide_save)
        fun savedLogo() = (model.screen.value as? Screen.Timeline)?.page?.items
            ?.singleOrNull { it.title == "Station 1" }?.logo?.height == 64
        await("saved channel logo and guide focus") { savedLogo() && activity.currentFocus is GuideGrid }
        key(KeyEvent.KEYCODE_INFO)
        await("channel menu for ordering") { !activity.hasWindowFocus() }
        chooseDialogButton(R.string.move_channel)
        await("move channel opens on original station") {
            model.screen.value is Screen.ChannelMove && (activity.currentFocus as? ListView)?.selectedItemPosition == 0
        }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        select(R.string.order_save)
        val expected = listOf("Station 2", "Station 1", "Station 3")
        fun ordered() = (model.screen.value as? Screen.Timeline)?.page?.items?.map { it.title } == expected
        await("manual channel order and focus restored") {
            val page = (model.screen.value as? Screen.Timeline)?.page
            page?.items?.map { it.title } == expected.drop(1) &&
                activity.currentFocus is GuideGrid &&
                activity.currentFocus?.contentDescription.toString().startsWith("Station 1,")
        }
        // Connected guides can defer the count until after the page is visible.
        val visible = model.screen.value as Screen.Timeline
        val counts = visible.page.total?.let { GuideCounts(it, visible.page.preceding) }
            ?: kotlinx.coroutines.runBlocking { model.guideCounts(visible) }
        check(counts == GuideCounts(3, 1))
        key(KeyEvent.KEYCODE_BACK)
        await("station source retained") { fixture() != null }
        publish(playlist)
        ui {
            model.publishPlaylist(PlaylistTarget(name, requireNotNull(fixture()), guide = true),
                "https://127.0.0.1:${args.getString("port")}/guide.xml.gz")
        }
        await("mini guide schedule") { (model.screen.value as? Screen.Playlists)?.result?.processed == 2 }
        ui { model.openGuide(requireNotNull(fixture())) }
        await("channel order and logo survive refresh") { ordered() && savedLogo() && activity.currentFocus is GuideGrid }
        ui { model.editChannel((model.screen.value as Screen.Timeline).page.items.first()) }
        await("station number editor") { model.screen.value is Screen.ChannelEditor }
        ui {
            (model.screen.value as Screen.ChannelEditor).draft.number = "42"
            model.saveChannel()
        }
        await("assigned station number") {
            (model.screen.value as? Screen.Timeline)?.page?.items?.firstOrNull()?.title == "42 · Station 2" &&
                activity.currentFocus is GuideGrid
        }
        switchChannels()
        key(KeyEvent.KEYCODE_BACK)
        await("station list restored") { fixture() != null }
        checkLiveHistory()
        ui { model.playlists() }
        await("stations after clearing history") { fixture() != null }
        ui { model.changePlaylist(requireNotNull(fixture()), null, false) }
        await("station fixture removed") {
            (model.screen.value as? Screen.Playlists)?.rows?.size == originalCount && fixture() == null
        }
    }

    private fun checkLiveHistory() {
        val expected = listOf("Station 1", "42 · Station 2")
        ui { model.home() }
        await("recent channels exclude failed stations and collapse repeats") {
            (model.screen.value as? Screen.Home)?.shelves?.liveHistory?.take(2)?.map { it.title } == expected
        }
        ui { model.recentChannels() }
        await("recent channel list focused") {
            val library = model.screen.value as? Screen.Library ?: return@await false
            library.filter.kind == "liveHistory" && library.page.items.map { it.title }
                .filter { "Station " in it } == expected && activity.currentFocus is ListView
        }
        ui {
            root.descendants.filterIsInstance<Button>().single {
                it.text == activity.getString(R.string.clear_live_history)
            }.requestFocus()
        }
        select(R.string.clear_live_history)
        await("confirm clearing live history") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_BACK)
        await("cancelling keeps channels") {
            activity.hasWindowFocus() && (model.screen.value as? Screen.Library)?.page?.items?.isNotEmpty() == true
        }
        ui { model.clearLiveHistory(model.screen.value as Screen.Library) }
        await("cleared live history") {
            (model.screen.value as? Screen.Library)?.page?.items?.isEmpty() == true
        }
        key(KeyEvent.KEYCODE_BACK)
        await("home after clearing live history") {
            (model.screen.value as? Screen.Home)?.shelves?.liveHistory?.isEmpty() == true
        }
    }

    private fun switchChannels() {
        fun playing(number: Int) {
            await("tuned station $number") {
                val expected = if (number == 2) "42 · Station 2" else "Station $number"
                (model.screen.value as? Screen.Playing)?.title?.title == expected
            }
            frames("station $number rendered")
        }
        fun channelKey(code: Int) = ui {
            check(root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
            check(root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)))
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        playing(2)
        val original = ui { requireNotNull(engine) }
        val state = model.screen.value
        channelKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        await("live player paused") { !original.playWhenReady }
        val pausedAt=ui { original.currentPosition }
        SystemClock.sleep(1800)
        channelKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        await("same live player continues from buffer") {
            engine===original && state===model.screen.value && original.isPlaying &&
                original.currentPosition in (pausedAt+1)..(pausedAt+1500)
        }
        val position = ui { original.currentPosition }
        fun info() = root.descendants.filterIsInstance<ChannelInfo>().single()
        key(KeyEvent.KEYCODE_INFO)
        await("channel info shows personal number, now, next and progress") {
            val overlay = info()
            val labels = overlay.descendants.filterIsInstance<TextView>().filter { it.isShown }.map { it.text }.toList()
            overlay.isShown && "42 · Station 2" in labels && "Evening news" in labels && "Weather" in labels &&
                overlay.descendants.filterIsInstance<android.widget.ProgressBar>().any { it.isShown && it.progress > 0 } &&
                (activity.currentFocus as? Button)?.text == activity.getString(R.string.mini_close) &&
                engine === original && original.isPlaying && original.currentPosition > position
        }
        key(KeyEvent.KEYCODE_BACK)
        await("info Back restores focus without restarting video") {
            !info().isShown && engine === original && model.screen.value === state && activity.hasWindowFocus()
        }
        ui {
            root.descendants.filterIsInstance<Button>().single {
                it.contentDescription == activity.getString(R.string.mini_guide)
            }.requestFocus()
        }
        select(R.string.mini_guide_short)
        await("mini guide now and next on the playing station") {
            val row = activity.currentFocus as? MiniChannelRow ?: return@await false
            val label = row.contentDescription.toString()
            "Station 2" in label && "Evening news" in label && "Weather" in label && row.height > 0
        }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("missing listing keeps playing") {
            val label = activity.currentFocus?.contentDescription.toString()
            "Station 1" in label && activity.getString(R.string.guide_missing) in label &&
                engine === original && original.isPlaying && original.currentPosition > position &&
                model.screen.value === state
        }
        key(KeyEvent.KEYCODE_BACK)
        await("mini guide Back preserves video and returns focus") {
            activity.currentFocus?.contentDescription == activity.getString(R.string.mini_guide) &&
                model.screen.value === state && engine === original && original.isPlaying
        }
        channelKey(KeyEvent.KEYCODE_GUIDE)
        await("guide key opens on the playing channel") { activity.currentFocus is MiniChannelRow }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        playing(1)
        step = "Info key down and up on the playing station"
        channelKey(KeyEvent.KEYCODE_INFO)
        await("info key opens station without listings") {
            info().isShown && info().descendants.filterIsInstance<TextView>().any {
                it.isShown && it.text == activity.getString(R.string.guide_missing)
            }
        }
        select(R.string.mini_close)
        await("D-pad closes info without stopping video") { !info().isShown && engine?.isPlaying == true }
        channelKey(KeyEvent.KEYCODE_CHANNEL_DOWN)
        playing(2)
        channelKey(KeyEvent.KEYCODE_LAST_CHANNEL)
        playing(1)
        val beforeNumber = ui { requireNotNull(engine) }
        val beforeState = model.screen.value
        ui {
            root.descendants.filterIsInstance<Button>().single {
                it.contentDescription == activity.getString(R.string.tune_open)
            }.requestFocus()
        }
        select(R.string.tune_keypad)
        await("keypad starts on digit one") { (activity.currentFocus as? Button)?.text == "1" }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        key(KeyEvent.KEYCODE_BACK)
        await("cancelled number preserves video and restores keypad button") {
            engine === beforeNumber && beforeNumber.isPlaying && model.screen.value === beforeState &&
                activity.currentFocus?.contentDescription == activity.getString(R.string.tune_open)
        }
        // The last channel's auto-hide deadline can fall after Back. Stay
        // inside the current controls' 4.2 s timeout and check focus again.
        step = "previous channel timer cannot move keypad focus"
        SystemClock.sleep(3000)
        check(ui { activity.currentFocus?.contentDescription == activity.getString(R.string.tune_open) })
        channelKey(KeyEvent.KEYCODE_4)
        select(R.string.tune_confirm)
        await("unknown number preserves video") {
            engine === beforeNumber && beforeNumber.isPlaying && model.screen.value === beforeState &&
                root.descendants.filterIsInstance<TextView>().any { it.text == activity.getString(R.string.tune_missing) }
        }
        channelKey(KeyEvent.KEYCODE_NUMPAD_2)
        select(R.string.tune_confirm)
        playing(2)
        channelKey(KeyEvent.KEYCODE_LAST_CHANNEL)
        playing(1)
        channelKey(KeyEvent.KEYCODE_CHANNEL_UP)
        await("failed live start offers previous station") {
            (model.screen.value as? Screen.Tuning)?.error == R.string.failed
        }
        select(R.string.previous_channel)
        playing(1)
        exitPlayback()
        await("switched channel has guide focus") {
            activity.currentFocus is GuideGrid && activity.currentFocus?.contentDescription.toString().startsWith("Station 1,")
        }
    }

    private fun reorder() {
        val original = (model.screen.value as Screen.Playlists).rows
        check(original.size == 2)
        ui {
            root.descendants.filterIsInstance<Button>().single {
                it.contentDescription == activity.getString(R.string.reorder_playlists)
            }.performClick()
        }
        await("playlist order editor") {
            model.screen.value is Screen.PlaylistOrder && (activity.currentFocus as? ListView)?.selectedItemPosition == 0
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("playlist picked up") { (model.screen.value as? Screen.PlaylistOrder)?.draft?.moving == true }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("playlist moves with D-pad") {
            (model.screen.value as Screen.PlaylistOrder).draft.rows == original.reversed() &&
                (activity.currentFocus as? ListView)?.selectedItemPosition == 1
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        select(R.string.order_save)
        await("saved order and restored moved playlist focus") {
            val state = model.screen.value as? Screen.Playlists
            state?.notice == R.string.order_saved && state.rows == original.reversed() &&
                (activity.currentFocus as? ListView)?.selectedItemPosition == 1
        }
    }

    private fun local(restore: Boolean, upgrade: Boolean = false) {
        await("welcome before local access") { activity.currentFocus is EditText && activity.hasWindowFocus() }
        // Offline mode sits beside the pairing form on the TV welcome screen.
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        select(R.string.open_local)
        await("local home") { model.standalone && model.screen.value is Screen.Home }
        if (!restore) {
            await("offline catalog navigation") {
                root.descendants.filterIsInstance<Button>().any { it.text==activity.getString(R.string.movies) }
            }
            val origin = "https://127.0.0.1:${args.getString("port")}"
            val file = "#EXTM3U\n#EXTINF:45,Local film\n$origin/movie.mp4"
            // Supply a synthetic document without navigating the user's files.
            ui {
                check(model.startPick())
                model.finishPick { file.byteInputStream() }
            }
            await("import on device") { (model.screen.value as? Screen.Imported)?.result?.processed == 1 }
            ui { model.reload() }
            await("local movie") { (model.screen.value as? Screen.Home)?.shelves?.featured?.title == "Local film" }
            val movie = requireNotNull((model.screen.value as Screen.Home).shelves.featured)
            ui { model.favorite(movie) }
            await("saved favorite") { (model.screen.value as? Screen.Home)?.shelves?.favorites?.size == 1 }
            ui { model.play(movie) }
        } else {
            val shelves = (model.screen.value as Screen.Home).shelves
            val movie = shelves.ongoing.single()
            check(movie == shelves.history.single() && movie == shelves.favorites.single())
            check(movie.seconds > 0)
            ui { model.play(movie) }
        }
        frames("local library video")
        val stream = (model.screen.value as Screen.Playing).stream
        check(stream.playbackId == null && (stream.position.seconds > 0) == restore)
        await("resume position saved after first second") { (engine?.currentPosition ?: 0L) >= 1500L }
        exitPlayback()
        await("local playback checkpoint") {
            (model.screen.value as? Screen.Home)?.shelves?.ongoing?.singleOrNull()?.seconds?.let { it > 0 } == true
        }
        if (upgrade) return
        ui { model.playlists() }
        await("playlist list focus") { activity.currentFocus is ListView && model.screen.value is Screen.Playlists }
        fun linked() = (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull { it.linked }
        if (!restore) {
            channelOrder()
            val url = "https://127.0.0.1:${args.getString("port")}/source.m3u?token=fixture"
            ui { model.publishPlaylist(PlaylistTarget("Remote"), url) }
            await("encrypted remote playlist") { linked()?.entries == 1 && activity.currentFocus is ListView }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("playlist options") { !activity.hasWindowFocus() }
            repeat(5) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            fun panel() = android.view.inspector.WindowInspector.getGlobalWindowViews()
                .filterIsInstance<ViewGroup>().singleOrNull { it.hasWindowFocus() && it !== root }
            fun pressSetting(label:String) {
                await(label) {
                    panel()?.descendants?.filterIsInstance<Button>()?.firstOrNull {
                        it.text.toString().equals(label,ignoreCase=true)
                    }?.requestFocus()==true
                }
                key(KeyEvent.KEYCODE_DPAD_CENTER)
            }
            pressSetting("Automatic refresh · Off")
            pressSetting("Minutes · 00")
            await("single value highlighted") { panel()?.descendants?.filterIsInstance<TextView>()?.any { it.text=="One value" }==true }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            repeat(5) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("next local refresh preview") {
                panel()?.descendants?.filterIsInstance<TextView>()?.any { it.text.startsWith("Next run") && it.text.contains("03:05") } == true
            }
            pressSetting("Save")
            await("D-pad schedules daily playlist refresh") { linked()?.refresh?.schedule?.cron=="5 3 * * *" }
            check(targetContext.getSystemService(android.app.job.JobScheduler::class.java)
                .getPendingJob(RefreshStore.JOB)?.isPersisted == true)
            reorder()
        } else {
            val scheduled = requireNotNull(linked())
            await("saved playlist order after process restart") {
                (model.screen.value as Screen.Playlists).rows.last().id == scheduled.id
            }
            check(scheduled.refresh.schedule?.cron=="5 3 * * *")
            val queue = RefreshStore(targetContext)
            queue.configure("local", scheduled, false, 6, refreshTime() - 6 * 3600 - 1)
            val command = "cmd jobscheduler run -f ${targetContext.packageName} ${RefreshStore.JOB}"
            android.os.ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand(command))
                .use { it.readBytes() }
            await("Android JobScheduler publishes the due playlist") {
                queue.plans().singleOrNull()?.playlist?.result == RefreshResult.UPDATED
            }
            ui { model.playlists() }
            await("scheduled playlist refresh after restart") {
                linked()?.refresh?.result == RefreshResult.UPDATED && linked()?.revision == scheduled.revision + 1
            }
            val saved = requireNotNull(linked())
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("moved playlist selected") { (activity.currentFocus as? ListView)?.selectedItemId == saved.id.toLong() }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("playlist actions") { !activity.hasWindowFocus() }
            key(KeyEvent.KEYCODE_BACK)
            ui { model.publishPlaylist(PlaylistTarget(saved.name, saved)) }
            await("refresh after process restart") { linked()?.revision == saved.revision + 1 }
            ui { model.changePlaylist(requireNotNull(linked()), "Updated", false) }
            await("disabled source") { linked()?.enabled == false }
            check(targetContext.getSystemService(android.app.job.JobScheduler::class.java)
                .getPendingJob(RefreshStore.JOB) == null)
            ui { model.changePlaylist(requireNotNull(linked()), null, false) }
            await("removed source") { (model.screen.value as? Screen.Playlists)?.rows?.size == 1 }
            xtream()
            guide()
        }
        key(KeyEvent.KEYCODE_BACK)
        await("shared playback survives playlist changes") {
            (model.screen.value as? Screen.Home)?.shelves?.ongoing?.singleOrNull()?.favorite == true
        }
        key(KeyEvent.KEYCODE_BACK)
        await("exit to welcome") { model.screen.value is Screen.Welcome }
        check(SessionStore(targetContext).restore() == null)
    }

    private fun scheduledGuide(source: Playlist): Playlist {
        fun row() = (model.screen.value as? Screen.Playlists)?.rows?.firstOrNull { it.id == source.id }
        ui { model.scheduleRefresh(source, true, 12) }
        await("scheduled guide") { row()?.guideRefresh?.hours == 12 }
        RefreshWorker(targetContext).run(requireNotNull(row()?.guideRefresh).next)
        ui { model.playlists() }
        await("automatic guide refresh") {
            row()?.revision == source.revision + 1 && row()?.guideRefresh?.result == RefreshResult.UPDATED
        }
        ui { model.scheduleRefresh(requireNotNull(row()), true, 0) }
        await("guide refresh turned off") { row()?.guideRefresh?.hours == 0 }
        return requireNotNull(row())
    }

    private fun guide() {
        val originalCount = (model.screen.value as Screen.Playlists).rows.size
        val origin = "https://127.0.0.1:${args.getString("port")}"
        ui { model.testProvider(Portal("$origin/fixture/portal.php", "02:00:00:00:01:02")) }
        browseCategories()
        await("portal live categories") {
            (model.screen.value as? Screen.Provider)?.portal == true && activity.currentFocus is ListView
        }
        val news = (model.screen.value as Screen.Provider).options.rows.first()
        ui { model.addSelection(news, "Guide") }
        await("portal channels imported") {
            (model.screen.value as? Screen.Playlists)?.rows?.firstOrNull()?.portal == true
        }

        val row = (model.screen.value as Screen.Playlists).rows.first()
        ui { model.publishPlaylist(PlaylistTarget(row.name, row, guide = true, keepUnmatched = true), "$origin/guide.xml.gz") }
        await("gzip guide import") { (model.screen.value as? Screen.Playlists)?.result?.processed == 4 }
        val saved = scheduledGuide((model.screen.value as Screen.Playlists).rows.first())
        ui { model.openPlaylist(saved) }
        await("current and next programmes") {
            val labels = root.descendants.filterIsInstance<android.widget.TextView>().map { it.text.toString() }.toList()
            activity.currentFocus is ListView && labels.any { it.endsWith("Evening news") } && labels.any { it.endsWith("Weather") }
        }
        key(KeyEvent.KEYCODE_BACK)
        await("back to playlists from channel list") { model.screen.value is Screen.Playlists }
        ui { model.openGuide(saved) }
        fun selected(title: String) = activity.currentFocus is GuideGrid &&
            activity.currentFocus?.contentDescription.toString().contains(title)
        await("guide opens on current programme") { selected("Evening news") }
        val today = (model.screen.value as Screen.Timeline).position.time
        key(KeyEvent.KEYCODE_DPAD_UP)
        await("day control focused") { activity.currentFocus is Button }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("day choices") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("tomorrow's guide") {
            selected("No guide information") && (model.screen.value as Screen.Timeline).position.time == guideDays(today)[8]
        }
        key(KeyEvent.KEYCODE_DPAD_UP)
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        select(R.string.guide_now)
        await("jump to now") { selected("Evening news") }
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        await("guide moves to next programme") { selected("Weather") }
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        await("guide moves back") { selected("Evening news") }
        val originalStart = (model.screen.value as Screen.Timeline).page.items.single().guide.first().start
        key(KeyEvent.KEYCODE_INFO)
        await("channel details for mapping") { !activity.hasWindowFocus() }
        channelAction(1, R.string.edit_channel_guide)
        await("guide editor") { model.screen.value is Screen.GuideEditor && activity.currentFocus is EditText }
        enter("reg")
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        select(R.string.guide_id_find)
        await("filtered guide IDs") { (activity.currentFocus as? ListView)?.count == 1 }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("guide offset input") {
            (model.screen.value as? Screen.GuideEditor)?.draft?.channel == "regional" && activity.currentFocus is EditText
        }
        enter("-60")
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        select(R.string.guide_save)
        await("manual ID and offset applied") {
            selected("Regional news") &&
                (model.screen.value as Screen.Timeline).page.items.single().guide.first().start == originalStart
        }
        key(KeyEvent.KEYCODE_DPAD_UP)
        repeat(3) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        select(R.string.all_groups)
        await("channel group picker") {
            android.view.inspector.WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                .firstOrNull { it.hasWindowFocus() && it!==root }?.descendants?.filterIsInstance<Button>()
                ?.firstOrNull { it.text=="News" }?.requestFocus()==true
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("group-scoped timeline") {
            selected("Regional news") && (model.screen.value as Screen.Timeline).position.group == "News"
        }
        key(KeyEvent.KEYCODE_DPAD_UP)
        repeat(4) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        select(R.string.search)
        await("programme title input") { activity.currentFocus is EditText }
        enter("Weat", EditorInfo.IME_ACTION_SEARCH)
        await("programme search results") {
            (model.screen.value as? Screen.GuideLookup)?.hits?.items?.singleOrNull()?.show?.title == "Weather" &&
                activity.currentFocus is ListView
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("search jump retains channel group") {
            selected("Weather") && (model.screen.value as Screen.Timeline).position.group == "News"
        }
        val selectedTime = (model.screen.value as Screen.Timeline).position.time
        key(KeyEvent.KEYCODE_INFO)
        await("guide channel actions") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        frames("portal guide channel playback")
        exitPlayback()
        await("guide restores channel, time and focus") {
            val position = (model.screen.value as? Screen.Timeline)?.position
            selected("Weather") && position?.playlist == saved.id && position.group == "News" && position.time == selectedTime
        }
        reminder("Weather", 2)
        customGroups(3)
        editChannel(4)
        hideAndRestore(5, wholeGroup = true)
        key(KeyEvent.KEYCODE_BACK)
        await("back to sources") { model.screen.value is Screen.Playlists }
        val updated = (model.screen.value as Screen.Playlists).rows.first { it.id == saved.id }
        check(updated.revision == saved.revision + 1)
        ui { model.changePlaylist(updated, null, false) }
        await("guide removed") { (model.screen.value as? Screen.Playlists)?.rows?.size == originalCount }
    }

    private fun editChannel(steps: Int) {
        val original = model.screen.value as Screen.Timeline
        val channel = original.page.items.single()
        key(KeyEvent.KEYCODE_INFO)
        await("channel menu for name and number") { !activity.hasWindowFocus() }
        channelAction(steps, R.string.edit_channel)
        await("channel editor shows provider name") {
            (model.screen.value as? Screen.ChannelEditor)?.label?.original == channel.title && activity.currentFocus is EditText
        }
        enter("Local highlights", EditorInfo.IME_ACTION_NEXT)
        await("channel number field") { (activity.currentFocus as? EditText)?.hint == activity.getString(R.string.number_hint) }
        enter("718", EditorInfo.IME_ACTION_DONE)
        await("renamed channel keeps group and schedule") {
            val current = model.screen.value as? Screen.Timeline
            current?.position?.custom == original.position.custom && current?.page?.items?.singleOrNull() ==
                channel.copy(title = "718 · Local highlights") && activity.currentFocus is GuideGrid
        }
    }

    private fun hideAndRestore(steps: Int, wholeGroup: Boolean) {
        val original = model.screen.value as Screen.Timeline
        val channel = original.page.items.single()
        key(KeyEvent.KEYCODE_INFO)
        await("channel menu for hiding") { !activity.hasWindowFocus() }
        channelAction(steps, R.string.hide_menu)
        await("hide options") {
            uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(activity.getString(R.string.hide_channel))
                ?.isNotEmpty() == true
        }
        if (wholeGroup) key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("hidden entry leaves an empty filtered guide") {
            (model.screen.value as? Screen.Timeline)?.page?.items?.isEmpty() == true
        }
        select(R.string.hidden_entries)
        await("review hidden entry") {
            val entry = (model.screen.value as? Screen.Hidden)?.page?.items?.singleOrNull()
            entry != null && activity.currentFocus is ListView &&
                if (wholeGroup) entry.media == null && entry.name == channel.group
                else entry.media == channel.id && entry.name == channel.title
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("restored from hidden list") {
            (model.screen.value as? Screen.Hidden)?.notice == R.string.entry_restored
        }
        key(KeyEvent.KEYCODE_BACK)
        await("restored channel keeps label, listings and group filter") {
            val current = model.screen.value as? Screen.Timeline
            current?.page?.items?.singleOrNull() == channel && current.position.custom == original.position.custom &&
                activity.currentFocus is GuideGrid
        }
    }

    private fun customGroups(steps: Int) {
        val original = model.screen.value as Screen.Timeline
        val channel = original.page.items.single()
        key(KeyEvent.KEYCODE_INFO)
        await("channel menu for personal groups") { !activity.hasWindowFocus() }
        channelAction(steps, R.string.my_groups)
        fun editor() = (model.screen.value as? Screen.ChannelGroups)?.takeUnless { it.loading }
        await("empty personal groups") {
            editor()?.item == channel && (activity.currentFocus as? Button)?.text == activity.getString(R.string.create_group)
        }
        ui { model.saveChannelGroup(null, "Weekend") }
        await("group created with current channel") {
            editor()?.rows?.singleOrNull()?.member == true && activity.currentFocus is ListView
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("channel removed with D-pad") {
            editor()?.rows?.singleOrNull()?.member == false && activity.currentFocus is ListView
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("channel added with D-pad") {
            editor()?.rows?.singleOrNull()?.member == true && activity.currentFocus is ListView
        }
        key(KeyEvent.KEYCODE_BACK)
        await("back to guide after membership edits") { activity.currentFocus is GuideGrid }
        ui { model.chooseGuideGroup() }
        await("provider categories preserved") {
            (model.screen.value as? Screen.GuideLookup)?.groups?.items?.contains(channel.group) == true &&
                activity.currentFocus is ListView
        }
        key(KeyEvent.KEYCODE_DPAD_UP)
        select(R.string.my_groups)
        await("personal group choices") { editor()?.rows?.singleOrNull()?.name == "Weekend" && activity.currentFocus is ListView }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("personal group actions") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("personal filter applied") {
            val guide = model.screen.value as? Screen.Timeline
            guide?.position?.custom?.name == "Weekend" && guide.page.items.singleOrNull()?.id == channel.id &&
                guide.position.playlist == original.position.playlist && activity.currentFocus is GuideGrid
        }
    }

    private fun reminder(title: String, steps: Int) {
        val original = model.screen.value as Screen.Timeline
        val scope = model.scope(original.member)
        fun toggle(label: Int) {
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("reminder actions for $title") { !activity.hasWindowFocus() }
            channelAction(steps, label)
        }
        toggle(R.string.reminder_set)
        await("saved $title reminder") {
            activity.hasWindowFocus() && Reminders.list(activity, scope).singleOrNull()?.show?.title == title
        }
        val entry = Reminders.list(activity, scope).single()
        val notifications = activity.getSystemService(android.app.NotificationManager::class.java)
        fun posted() = notifications.activeNotifications.firstOrNull { it.tag == entry.id }
        // Advance only our scheduler. Never change the TV clock.
        Reminders.refresh(activity, entry.due)
        await("TV notification for $title") { posted()?.notification?.contentIntent != null }
        requireNotNull(posted()).notification.contentIntent.send()
        await("notification reopens $title in guide") {
            val current = model.screen.value as? Screen.Timeline
            current != null && current !== original && current.position.time == entry.show.start &&
                current.position.playlist == entry.playlist && activity.currentFocus is GuideGrid &&
                activity.currentFocus?.contentDescription.toString().contains(title)
        }
        toggle(R.string.reminder_cancel)
        await("cancelled $title notification and reminder") {
            activity.hasWindowFocus() && Reminders.list(activity, scope).isEmpty() && posted() == null
        }
    }

    private fun formatChecks(channel: Title) {
        fun panel() = android.view.inspector.WindowInspector.getGlobalWindowViews()
            .filterIsInstance<ViewGroup>().singleOrNull { it.hasWindowFocus() && it !== root }
        fun press(label: String) {
            await("select $label") {
                panel()?.descendants?.filterIsInstance<Button>()?.firstOrNull {
                    it.text.toString().startsWith(label)
                }?.performClick() == true
            }
        }
        fun change(label: String, suffix: String) {
            ui { root.descendants.filterIsInstance<Button>().single {
                it.contentDescription == activity.getString(R.string.player_options)
            }.performClick() }
            press("Stream type ·")
            press(label)
            await("tuned $suffix") {
                engine?.currentMediaItem?.localConfiguration?.uri?.lastPathSegment?.endsWith(suffix) == true
            }
            frames("playing $suffix")
        }
        change("HLS", ".m3u8")
        change("MPEG-DASH", ".mpd")
        val dash = outputStats()
        check("Stream type\nMPEG-DASH" in dash && "Container\nMP4" in dash) { "Incorrect DASH statistics: $dash" }
        key(KeyEvent.KEYCODE_BACK)
        if (ui { engine != null }) key(KeyEvent.KEYCODE_BACK)
        await("left DASH") { engine == null }
        ui { model.play(channel) }
        frames("remembered channel choice")
        check("Stream type\nMPEG-DASH" in outputStats())
        change("Automatic", ".ts")
    }

    private fun lateGroupChecks(db: LocalLibrary, origin: String) {
        val file = (1..85).joinToString("\n") {
            "#EXTINF:-1 group-title=\"Group $it\",Station $it\n$origin/live.m3u8?lease=$it"
        }
        val published = db.publish(PlaylistTarget("Late groups"), file.byteInputStream(), {}, {})
        ui { model.playlists() }
        fun list() = (model.screen.value as? Screen.Playlists)?.rows?.firstOrNull { it.handle == published.handle }
        await("group fixture") { list() != null }
        val playlist = requireNotNull(list())
        ui { model.openGuide(playlist) }
        await("guide before restoring group") { model.screen.value is Screen.Timeline }
        ui { model.moveGuide(GuidePosition(playlist = playlist.id, group = "Group 78")) }
        fun panel() = android.view.inspector.WindowInspector.getGlobalWindowViews()
            .filterIsInstance<ViewGroup>().singleOrNull { it.hasWindowFocus() && it !== root }
        fun click(label: String) {
            await("open $label") {
                (panel() ?: root).descendants.filterIsInstance<Button>().firstOrNull {
                    it.isShown && it.text == label
                }?.performClick() == true
            }
        }
        fun restored(place: String, group: String = "Group 78") {
            await("later group visible and focused in $place") {
                val focused = panel()?.findFocus() as? Button
                focused?.text == group && focused.getGlobalVisibleRect(android.graphics.Rect())
            }
            key(KeyEvent.KEYCODE_BACK)
        }
        click("Group 78")
        restored("guide")
        ui { model.play((model.screen.value as Screen.Timeline).page.items.single()) }
        frames("late group station")
        if (ui { root.findViewWithTag<TextView>("stream-details").isShown }) key(KeyEvent.KEYCODE_BACK)
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        click("Playlists and groups")
        restored("mini guide")
        key(KeyEvent.KEYCODE_BACK)
        ui { root.descendants.filterIsInstance<Button>().single {
            it.contentDescription == activity.getString(R.string.player_options)
        }.performClick() }
        click(activity.getString(R.string.multiview))
        click("Playlists and groups")
        click("Group 74")
        await("multiview loads its own group") {
            panel()?.descendants?.filterIsInstance<Button>()?.any { it.text == "Station 74" } == true
        }
        key(KeyEvent.KEYCODE_BACK)
        ui { root.descendants.filterIsInstance<Button>().single {
            it.contentDescription == activity.getString(R.string.player_options)
        }.performClick() }
        click(activity.getString(R.string.multiview))
        click("Late groups · Group 74")
        restored("reopened multiview", "Group 74")
        key(KeyEvent.KEYCODE_BACK)
        key(KeyEvent.KEYCODE_BACK)
        if (ui { engine != null }) key(KeyEvent.KEYCODE_BACK)
        await("back to later group") { model.screen.value is Screen.Timeline }
        key(KeyEvent.KEYCODE_BACK)
        await("left group fixture") { model.screen.value is Screen.Playlists }
        ui { model.changePlaylist(playlist, null, false) }
        await("group fixture removed from playlist screen") {
            model.screen.value is Screen.Playlists && list() == null
        }
    }

    private fun xtream() {
        val originalCount = (model.screen.value as Screen.Playlists).rows.size
        val origin = "https://127.0.0.1:${args.getString("port")}"
        ui { model.testProvider(Xtream(origin, "test user", "sample+pass&key")) }
        browseCategories()
        await("provider connection") {
            model.screen.value is Screen.Provider && (activity.currentFocus as? ListView)?.count == 4
        }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("movie categories") {
            (model.screen.value as? Screen.Provider)?.parent?.kind == Catalog.MOVIES &&
                (activity.currentFocus as? ListView)?.count == 50
        }
        val category = (model.screen.value as Screen.Provider).options.rows.first()
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("provider import review") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_BACK)
        await("review cancelled") { activity.hasWindowFocus() }
        ui { model.addSelection(category, "Films") }
        await("provider source saved") {
            (model.screen.value as? Screen.Playlists)?.rows?.firstOrNull()?.xtream == true
        }
        val saved = (model.screen.value as Screen.Playlists).rows.first()
        ui { model.openPlaylist(saved) }
        await("browse movie source") {
            (model.screen.value as? Screen.Library)?.page?.items?.singleOrNull()?.title == "Demo film" &&
                activity.currentFocus is ListView
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("provider title actions") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        frames("Xtream movie playback")
        val movieStats = outputStats(10)
        check("Stream type\nProgressive" in movieStats && "Container\nMP4" in movieStats &&
            "Video codec\nAVC (H.264)" in movieStats && "Video format\nSDR" in movieStats) { "Incorrect movie statistics: $movieStats" }
        key(KeyEvent.KEYCODE_BACK)
        if (ui { engine != null }) key(KeyEvent.KEYCODE_BACK)
        await("return to movie source") { (model.screen.value as? Screen.Library)?.filter?.playlist == saved.id }
        key(KeyEvent.KEYCODE_BACK)
        await("provider list restored") { model.screen.value is Screen.Playlists }
        ui { model.publishPlaylist(PlaylistTarget(saved.name, saved)) }
        await("provider refresh") {
            (model.screen.value as? Screen.Playlists)?.rows?.firstOrNull()?.revision == saved.revision + 1
        }
        val updated = (model.screen.value as Screen.Playlists).rows.first()
        ui { model.changePlaylist(updated, null, false) }
        await("provider removed") { (model.screen.value as? Screen.Playlists)?.rows?.size == originalCount }
        LocalLibrary(targetContext).use { db ->
            val account = Xtream(origin, "test user", "sample+pass&key")
            val file = (20..21).joinToString("\n") {
                "#EXTINF:-1,Station $it\n$origin/live/test%20user/sample%2Bpass%26key/$it.m3u8"
            }
            val savedLive = db.publish(PlaylistTarget("Sports"), file.byteInputStream(), {}, {})
            val links = PlaylistLinks(targetContext, null, "local", ::playlistKey)
            links.save(savedLive.handle, account.serialized(Choice(Catalog.LIVE, "Sports", "5")), xtream = true)
            val live = db.playlists().single { it.handle == savedLive.handle }
            for ((index, channel) in db.library(Filter(playlist = live.id)).items.withIndex()) {
                ui { model.play(channel) }
                frames(if (index == 0) "automatic MPEG-TS playback" else "HLS fallback after unavailable TS")
                val extension = if (index == 0) ".ts" else ".m3u8"
                check(ui { engine?.currentMediaItem?.localConfiguration?.uri?.lastPathSegment?.endsWith(extension) == true })
                check(db.stream(channel.id).url.endsWith(".m3u8"))
                val type = if (index == 0) "MPEG-TS" else "HLS"
                // The initial live card already owns focus. Center would pause it.
                if (!ui { root.findViewWithTag<TextView>("stream-details").isShown })
                    key(KeyEvent.KEYCODE_DPAD_CENTER)
                await("$type bitrate in live controls") {
                    val details = root.findViewWithTag<TextView>("stream-details")
                    engine?.isPlaying == true && details.isShown && "Mbps" in details.text
                }
                val stats = outputStats(6)
                check("Container\nMPEG-TS" in stats) { "Incorrect container: $stats" }
                check("Stream type\n$type" in stats) { "Incorrect active stream type for $type" }
                val rate = Regex("""Stream bitrate\n≈ ([0-9.,]+) Mbps""").find(stats)?.groupValues?.get(1)
                check(rate != null && rate.replace(',', '.').toDouble() in 0.8..3.0) { "Missing or implausible $type bitrate" }
                results.appendLine("$type ≈ $rate Mbps")
                if (index == 0) formatChecks(channel)
                key(KeyEvent.KEYCODE_BACK)
                if (ui { engine != null }) key(KeyEvent.KEYCODE_BACK)
                await("back from Xtream live channel") { engine == null }
            }
            db.changePlaylist(live, null, false)
            links.forget(savedLive.handle)
            val publishedVod = db.publish(PlaylistTarget("Delivery checks"), """
                #EXTINF:45,Movie HLS
                $origin/live.m3u8
                #EXTINF:45 series-id="test" season="1" episode="1",Episode S01E01
                $origin/channel.mpd
            """.trimIndent().byteInputStream(), {}, {})
            val vod = db.playlists().single { it.handle == publishedVod.handle }
            val titles = db.library(Filter(playlist = vod.id)).items
            check(titles.size == 2)
            for (title in titles) {
                val hls = title.title == "Movie HLS"
                check(title.canResume)
                ui { model.play(title) }
                frames("on-demand " + title.title)
                val readings = outputStats()
                val delivery = if (hls) "HLS" else "MPEG-DASH"
                val container = if (hls) "MPEG-TS" else "MP4"
                check("Stream type\n$delivery" in readings && "Container\n$container" in readings) { readings }
                key(KeyEvent.KEYCODE_BACK)
                if (ui { engine != null }) key(KeyEvent.KEYCODE_BACK)
                await("back from on-demand $delivery") { engine == null }
            }
            db.changePlaylist(vod, null, false)
            lateGroupChecks(db, origin)
        }
    }

    private fun pair() {
        val origin = "https://127.0.0.1:${args.getString("port")}"
        await("initial server focus") { activity.currentFocus is EditText && activity.hasWindowFocus() }
        SystemClock.sleep(800)
        check(ui { ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) == false })
        ui { model.direct("$origin/live.m3u8") }
        frames("standalone H.264 HLS")
        exitPlayback()
        await("returned to sign-in") { activity.currentFocus is EditText }
        enter(origin)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        enter(requireNotNull(args.getString("code")))
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("stay signed in is optional") { (activity.currentFocus as? android.widget.CheckBox)?.isChecked == false }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        select(R.string.pair)
        await("preview without sign-in") { (model.screen.value as? Screen.ConfirmPair)?.username == "viewer" }
        check(SessionStore(targetContext).restore() == null)
        select(R.string.confirm_sign_in)
        await("home with newest movie") {
            (model.screen.value as? Screen.Home)?.shelves?.featured?.title == "Movie"
        }
        ui { model.openGuide() }
        await("connected guide") { activity.currentFocus is GuideGrid }
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        await("upcoming bulletin") { activity.currentFocus?.contentDescription.toString().contains("Bulletin") }
        reminder("Bulletin", 1)
        customGroups(2)
        editChannel(3)
        hideAndRestore(4, wholeGroup = false)
        ui { model.playlists() }
        await("connected playlist") { model.screen.value is Screen.Playlists }
        val station = (model.screen.value as Screen.Playlists).rows.single()
        ui { model.publishPlaylist(PlaylistTarget(station.name, station, guide = true), "$origin/guide.xml.gz") }
        await("connected guide URL") { (model.screen.value as? Screen.Playlists)?.result?.processed == 2 }
        val configured = scheduledGuide((model.screen.value as Screen.Playlists).rows.single())
        ui { model.publishPlaylist(PlaylistTarget("Extra"), "$origin/source.m3u?token=fixture") }
        await("second connected playlist") {
            (model.screen.value as? Screen.Playlists)?.rows?.firstOrNull()?.name == "Extra" &&
                activity.currentFocus is ListView
        }
        reorder()
        val account = Connect(requireNotNull(SessionStore(targetContext).restore()))
        check(account.playlists().first().id == configured.id)
        ui { model.changePlaylist((model.screen.value as Screen.Playlists).rows.last(), null, false) }
        await("connected guide source preserved") {
            (model.screen.value as? Screen.Playlists)?.rows?.singleOrNull() == configured
        }
        channelOrder()
        ui { model.home() }
        await("back home after reminder") { model.screen.value is Screen.Home }
        ui { model.search("","") }
        await("connected library") { (activity.currentFocus as? ListView)?.count == 2 }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("movie selected") { (activity.currentFocus as? ListView)?.selectedItemPosition == 1 }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("title actions") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        frames("managed H.264 MP4")
        val stream = (model.screen.value as Screen.Playing).stream
        val api = Connect(requireNotNull(SessionStore(targetContext).restore()))
        api.renewPlayback(requireNotNull(stream.playbackId))
        mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        await("pause") { engine?.playWhenReady == false }
        val paused = ui { requireNotNull(engine) }
        SystemClock.sleep(1600)
        mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        await("buffer retained through pause") { engine === paused && paused.isPlaying }
        frames("resumed video")
        val resumed = (model.screen.value as Screen.Playing).stream
        check(resumed === stream && resumed.playbackId == stream.playbackId)
        exitPlayback()
        await("selection restored") {
            (activity.currentFocus as? ListView)?.selectedItemPosition == 1 &&
                (model.screen.value as? Screen.Library)?.page?.items?.last()?.seconds?.let { it > 0 } == true
        }
    }

    private fun restart(unavailable: Boolean) {
        await("Keystore restoration after process restart") {
            (model.screen.value as? Screen.Home)?.member?.name == "viewer"
        }
        await("home restores Continue watching") {
            (model.screen.value as? Screen.Home)?.shelves?.ongoing?.singleOrNull()?.title == "Movie"
        }
        // Library-only cards must open the same details as a library result.
        fun card() = root.descendants.filterIsInstance<TextView>()
            .firstOrNull { it.text == "Movie" && (it.parent as? View)?.isFocusable == true }?.parent as? View
        await("continue card accepts remote focus") { card()?.requestFocus() == true }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("library checkpoint opens details without starting playback") {
            !activity.hasWindowFocus() && model.screen.value is Screen.Home && engine == null
        }
        key(KeyEvent.KEYCODE_BACK)
        await("returned to the checkpoint") { activity.hasWindowFocus() && card()?.hasFocus() == true }
        ui { model.search("", "Movie") }
        await("restored movie selected") {
            (model.screen.value as? Screen.Library)?.page?.items?.singleOrNull()?.canRestart == true &&
                activity.currentFocus is ListView
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("resume details") { !activity.hasWindowFocus() }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        await("play from beginning") { (model.screen.value as? Screen.Playing)?.restart == true }
        if (unavailable) await("unavailable movie") { engine?.playerError != null }
        else {
            frames("restarted movie")
            await("restarted movie advanced") { (engine?.currentPosition ?: 0L) >= 1500L }
        }
        exitPlayback()
        await("back to movie after restart") {
            model.screen.value is Screen.Library && activity.currentFocus is ListView
        }
        ui { model.home() }
        await("home card restored") { model.screen.value is Screen.Home && card()?.requestFocus() == true }
    }

    // An opaque, test-only activity triggers Android's actual stop/start callbacks.
    private fun background(whileStopped: () -> Unit) {
        val cover = startActivitySync(Intent(targetContext, TvCover::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            await("stopped activity detached player and cleared screen lock") {
                cover.hasWindowFocus() && activity.lifecycle.currentState == Lifecycle.State.CREATED &&
                    engine == null && activity.window.attributes.flags and FLAG_KEEP_SCREEN_ON == 0
            }
            whileStopped()
        } finally {
            ui { cover.finish() }
        }
        await("returned to foreground") {
            activity.lifecycle.currentState == Lifecycle.State.RESUMED && activity.hasWindowFocus()
        }
    }

    private fun directPlayback(origin: String) {
        fun network(state: String) {
            val request=java.net.URL("$origin/fixture/$state").openConnection() as java.net.HttpURLConnection
            try {
                request.requestMethod="POST"
                check(request.responseCode==204)
            } finally { request.disconnect() }
        }
        val api=Connect(requireNotNull(SessionStore(targetContext).restore()))
        val service=api.services().single()
        val scope=requireNotNull(model.recordingScope())
        fun items()=(model.screen.value as? Screen.Library)?.page?.items.orEmpty()
        ui { model.browseDirect(service) }
        await("Direct catalog downloaded by TV") { items().size==2 }
        val live=items().single { it.kind=="live" }
        val movie=items().single { it.kind=="vod" }
        val now=epochSeconds()
        kotlinx.coroutines.runBlocking {
            model.scheduleRecording(Recording(scope,live.id,live.title,now,now+120),null)
        }
        val rows=model.recordings
        await("Direct recording finished",30000) { rows.list(scope).singleOrNull()?.pending==false }
        val row=rows.list(scope).single()
        results.appendLine("Direct recording ${row.status} ${row.bytes} bytes")
        check(row.direct!=null && row.status==RecordingStatus.COMPLETE)
        ui { model.watch(row) }
        frames("Direct recording decoded")
        check(ui { engine?.currentMediaItem?.localConfiguration?.uri?.scheme }=="file")
        leaveRecordingPlayer()
        await("Returned to Direct library") { items().size==2 }
        rows.delete(row)
        network("offline")
        ui { model.favorite(movie) }
        await("Cached Direct favorite changed during outage") { items().any { it.id==movie.id && it.favorite } }
        val key=service.getInt("id") to service.getInt("revision")
        check((runCatching {api.reserveDirect(key)}.exceptionOrNull() as? ServerError)?.status==503)
        network("online")
        ui { model.verifySession() }
        await("Connection check returned") { !model.checking }
        check(api.directActivity(key,org.json.JSONObject(),false).getJSONArray("items").let { rows ->
            (0 until rows.length()).any { rows.getJSONObject(it).getBoolean("favorite") }
        })
        ui { model.play(movie) }
        frames("Direct movie decoding")
        val deadline=(model.screen.value as Screen.Playing).stream.authorizedUntil
        network("offline")
        await("Authorization expired during server outage",50000) {
            (model.screen.value as? Screen.Problem)?.message==R.string.playback_expired && engine==null
        }
        val drift=SystemClock.elapsedRealtime()-deadline
        results.appendLine("Player detached ${drift} ms after authorization deadline")
        check(drift in 0..2000L)
        network("online")
        ui { model.reload() }
        await("Direct catalog retained after reconnect") { items().any { it.id==movie.id && it.favorite } }
        api.service(key.first,"enabled",org.json.JSONObject().put("enabled",false))
        ui { model.verifySession() }
        await("Disabled connection closes Direct catalog") { model.screen.value is Screen.Home }
        ui { model.disconnect() }
        await("Signed out") { model.screen.value is Screen.Welcome }
    }

    private fun playbackLifecycle(origin: String) {
        val store = SessionStore(targetContext)
        fun current() = Connect(requireNotNull(store.restore()))
        fun sessionId() = current().devices().single { it.current }.id
        val remote = Connect.pair(origin, current().issueCode(), username = "viewer")
        fun device(id: Int) = remote.devices().single { it.id == id }
        fun released(id: Int) {
            step = "waiting for playback release"
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (device(id).activePlaybacks != 0) {
                check(SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(100)
            }
        }
        fun revoke(id: Int) {
            remote.changeDevice(device(id), DeviceAction.REVOKE)
            check(remote.devices().none { it.id == id })
        }
        fun expired(label: String) {
            await(label) { model.screen.value is Screen.Welcome }
            await("Session expiry reported") {
                (model.screen.value as? Screen.Welcome)?.message == R.string.expired
            }
            await("Session expiry visible") {
                root.descendants.filterIsInstance<TextView>().any { it.text == activity.getString(R.string.expired) }
            }
            await("Revocation detaches player and releases screen lock") {
                engine == null && activity.window.attributes.flags and FLAG_KEEP_SCREEN_ON == 0
            }
            check(store.restore() == null)
        }
        try {
            val first = sessionId()
            fun movie() = remote.library(Filter("vod")).items.single()
            val title = movie()
            ui { model.play(title) }
            frames("movie playing before app switch")
            val initial = requireNotNull(device(first).lastPlaybackId)
            background { released(first) }
            frames("movie resumed after app switch")
            val stream = (model.screen.value as Screen.Playing).stream
            val slot = device(first)
            check(slot.activePlaybacks == 1 && slot.lastPlaybackId == stream.playbackId && stream.playbackId != initial)
            check(stream.position.seconds > title.seconds && stream.position.revision > requireNotNull(title.revision))
            results.appendLine("Fresh slot at ${stream.position.seconds} seconds")
            background {
                released(first)
                check(movie().seconds > stream.position.seconds)
                revoke(first)
            }
            expired("revoked while stopped, returned to sign-in")

            pairAccount(origin, remote.issueCode())
            val second = sessionId()
            val live = remote.library(Filter("live")).items.single()
            ui { model.play(live) }
            frames("live HLS playing after pairing again")
            check(device(second).activePlaybacks == 1)
            val start = SystemClock.elapsedRealtime()
            revoke(second)
            // Let the regular foreground renewal discover revocation without app input.
            expired("revoked during live playback, returned to sign-in")
            results.appendLine("Live revocation detected in ${SystemClock.elapsedRealtime() - start} ms")
            background {}
            expired("another app switch kept the player signed out")
        } finally {
            remote.logout()
        }
    }

    private fun signOutOthers(origin: String) {
        val current = Connect(requireNotNull(SessionStore(targetContext).restore()))
        fun devices() = model.screen.value as? Screen.Devices
        fun review(count: Int) {
            await("device list focused") { activity.currentFocus is ListView }
            key(KeyEvent.KEYCODE_DPAD_UP)
            select(R.string.sign_out_others)
            await("review excludes this device and defaults to Cancel") {
                val heading = activity.resources.getQuantityString(R.plurals.review_others, count, count)
                devices()?.reviewing == true && root.descendants.filterIsInstance<TextView>().any { it.text == heading } &&
                    (activity.currentFocus as? Button)?.text == activity.getString(android.R.string.cancel) &&
                    root.descendants.filterIsInstance<ListView>().singleOrNull()?.count == count
            }
        }
        fun confirm() {
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            select(R.string.logout)
        }
        ui { model.devices() }
        review(1)
        key(KeyEvent.KEYCODE_BACK)
        await("Back keeps both devices signed in") { devices()?.reviewing == false && devices()?.rows?.size == 2 }
        review(1)
        val remote = Connect.pair(origin, current.issueCode(), username = "viewer")
        val media = remote.library(Filter("vod")).items.single()
        val slot = requireNotNull(remote.stream(media.id).playbackId)
        val code = remote.issueCode()
        confirm()
        await("new sign-in forces another review") {
            devices()?.notice == R.string.devices_changed && devices()?.rows?.size == 3
        }
        remote.renewPlayback(slot)
        check(remote.remaining(code) > 0)
        review(2)
        confirm()
        await("only the current device remains") {
            devices()?.notice == R.string.others_signed_out && devices()?.rows?.singleOrNull()?.current == true &&
                root.descendants.filterIsInstance<Button>().none { it.text == activity.getString(R.string.sign_out_others) }
        }
        check(current.me().name == "viewer")
        check((runCatching { remote.me() }.exceptionOrNull() as? ServerError)?.status == 401)
    }

    private fun verifySessionActions() {
        ui { model.devices() }
        await("device list after token rotation") {
            (model.screen.value as? Screen.Devices)?.rows?.singleOrNull { it.current } != null
        }
        ui { model.issueCode() }
        await("pairing code issued") { model.screen.value is Screen.Pairing }
        ui { model.cancelCode() }
        await("pairing code cancelled") {
            (model.screen.value as? Screen.Devices)?.notice == R.string.code_cancelled
        }
        ui { model.disconnect() }
        await("signed out") { model.screen.value is Screen.Welcome }
        check(SessionStore(targetContext).restore() == null)
    }

    override fun onStart() {
        val result = runCatching {
            val started = SystemClock.elapsedRealtime()
            activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            results.appendLine("Activity start ${SystemClock.elapsedRealtime() - started} ms")
            model = ui { ViewModelProvider(activity)[LibraryModel::class.java] }
            when (val phase = args.getString("phase")) {
                "local-upgrade", "local-upgrade-restore" -> local(phase.endsWith("-restore"), upgrade = true)
                "local", "local-restore" -> local(phase == "local-restore")
                "local-startup" -> {
                    fun ready(start: Long): Long {
                        while (!ui { activity.hasWindowFocus() && model.screen.value is Screen.Welcome && activity.currentFocus != null }) {
                            check(SystemClock.elapsedRealtime() - start < 10000)
                            SystemClock.sleep(10)
                        }
                        return SystemClock.elapsedRealtime() - start
                    }
                    val first = ready(started)
                    ui { activity.finish() }
                    waitForIdleSync()
                    val warm = SystemClock.elapsedRealtime()
                    activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
                    model = ui { ViewModelProvider(activity)[LibraryModel::class.java] }
                    results.appendLine("Welcome ms first=$first warm=${ready(warm)}")
                }
                "local-navigation" -> navigation()
                "local-pages", "local-pages-hd" -> pages()
                "local-browsing" -> browsing()
                "pair" -> pair()
                "local-mixed", "local-soak", "local-guide", "local-xtream", "local-live", "local-live-focus", "connected-live",
                "local-catalog", "connected-catalog", "connected-devices", "connected-lifecycle",
                "local-controls", "connected-controls", "local-controls-restore", "connected-controls-restore",
                "local-seek-defaults", "connected-seek-defaults", "local-seek", "connected-seek",
                "local-channels", "connected-channels", "local-sync", "connected-sync", "local-unified", "connected-unified",
                "connected-family-sync", "connected-family-return", "connected-direct",
                "local-folders", "connected-folders",
                "local-debrid", "connected-debrid",
                "local-servers", "connected-servers", "local-addons", "connected-addons",
                "local-output", "connected-output",
                "local-recording", "connected-recording", "local-recording-restore", "connected-recording-restore",
                "local-advanced", "connected-advanced",
                "local-priority", "local-series", "connected-series",
                "local-speed", "connected-speed", "local-track-defaults", "connected-track-defaults",
                "local-tracks", "connected-tracks", "local-radio", "connected-radio",
                "local-catchup", "connected-catchup",
                "local-artwork", "connected-artwork", "local-guide-refresh", "connected-guide-refresh" -> focused(phase)
                "unavailable", "restore" -> {
                    val unavailable = phase == "unavailable"
                    restart(unavailable)
                    if (!unavailable) verifySessionActions()
                }
                else -> error("Unknown TV phase")
            }
            ui { activity.finish() }
        }
        result.exceptionOrNull()?.let { error ->
            if (!targetContext.getSystemService(android.os.PowerManager::class.java).isInteractive)
                results.appendLine("The TV entered standby.")
            results.appendLine("Failure during $step: ${error.javaClass.simpleName}")
            results.appendLine(error.stackTrace.firstOrNull { it.fileName == "TvSmoke.kt" })
            if (::model.isInitialized) {
                val current = model.screen.value
                results.appendLine(current.javaClass.simpleName)
                // Report indices only. Avoid URLs, account text and private fields.
                if (current is Screen.Timeline) results.appendLine("Guide offset ${current.page.preceding}, rows ${current.page.items.size}, row ${current.position.row}")
                if (current is Screen.Home) results.appendLine(ui {
                    val labels = root.descendants.filterIsInstance<TextView>().filter { it.text == "Popular series" }
                    val images = root.descendants.filterIsInstance<android.widget.ImageView>()
                        .filter { it.drawable is android.graphics.drawable.BitmapDrawable }
                    "Home loading ${loadingHome()} rows ${labels.count { it.isShown }}/${labels.count()} images ${images.count { it.isShown }}/${images.count()}"
                })
                results.appendLine("Focus ${ui { activity.currentFocus?.javaClass?.simpleName }}")
            }
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", results.toString()) })
    }
}
