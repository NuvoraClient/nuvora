package dev.nuvora.player

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.net.toUri
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnDetach
import androidx.core.view.doOnAttach
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model by viewModels<LibraryModel>()
    private val screens by lazy { Screens(this, model, ::schedule, ::chooseSubtitle, ::choosePlaylist) }
    private val diagnosticDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if(uri!=null) lifecycleScope.launch {
            val report = BetaDiagnostics.summary(this@MainActivity)
            val saved=withContext(Dispatchers.IO) {
                runCatching { requireNotNull(contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(report) } }.isSuccess
            }
            Toast.makeText(this@MainActivity,if(saved) R.string.diagnostic_saved else R.string.diagnostic_failed,Toast.LENGTH_LONG).show()
        }
    }

    private val updates by lazy { AppUpdates(this, model) }
    private val channelVisibility = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        model.tvChannels.visibilityResult(result.resultCode == RESULT_OK)
    }
    internal fun offerChannel(row: TvRow, channel: PublishedChannel, added: Boolean) {
        if (Build.VERSION.SDK_INT < 26 || channel.visible) return
        model.tvChannels.requested(row,channel.id,added)
        try {
            channelVisibility.launch(Intent(android.media.tv.TvContract.ACTION_REQUEST_CHANNEL_BROWSABLE)
                .putExtra(android.media.tv.TvContract.EXTRA_CHANNEL_ID,channel.id))
        } catch (_: ActivityNotFoundException) {
            model.tvChannels.visibilityResult(true)
            Toast.makeText(this,"Choose this channel in your TV launcher settings.",Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            model.tvChannels.visibilityResult(false)
        }
    }
    internal fun showUpdates() = updates.settings()
    override fun onPostResume() {
        super.onPostResume()
        updates.resumePermission()
    }

    internal fun showAbout() {
        val report=BetaDiagnostics.summary(this)
        android.app.AlertDialog.Builder(this).setTitle(R.string.about_nuvora)
            .setMessage(getString(R.string.about_details,report,"https://github.com/NuvoraClient/nuvora/releases"))
            .setNeutralButton(R.string.about_licenses) { _,_ ->
                val notices=assets.list("licenses").orEmpty().sorted().joinToString("\n\n") { name ->
                    assets.open("licenses/$name").bufferedReader().use { it.readText() }
                }
                android.app.AlertDialog.Builder(this).setTitle(R.string.about_licenses).setMessage(notices)
                    .setPositiveButton(android.R.string.ok,null).show()
            }
            .setPositiveButton(R.string.export_diagnostics) { _,_ ->
                try { diagnosticDocument.launch("nuvora-diagnostics.txt") }
                catch (_:android.content.ActivityNotFoundException) {
                    Toast.makeText(this,R.string.diagnostic_picker,Toast.LENGTH_LONG).show()
                }
            }.setNegativeButton(R.string.about_releases) { _,_ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/NuvoraClient/nuvora/releases".toUri()))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this,"github.com/NuvoraClient/nuvora/releases",Toast.LENGTH_LONG).show()
                }
            }.show()
    }

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val entry = model.permissionRequest
        model.permissionRequest = null
        if (entry != null) {
            if (allowed) saveReminder(entry)
            else Toast.makeText(this, R.string.reminder_blocked, Toast.LENGTH_LONG).show()
        }
    }

    private fun schedule(entry: Reminder) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            model.permissionRequest = entry
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else saveReminder(entry)
    }

    private fun saveReminder(entry: Reminder) {
        Toast.makeText(this, Reminders.save(this, entry), Toast.LENGTH_LONG).show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openPending(model.screen.value)
    }

    private fun openPending(state: Screen) {
        if (state === Screen.Working || state === Screen.OpeningPlayback ||
            state is Screen.Importing || state is Screen.Connecting) return
        if (intent?.action == Intent.ACTION_VIEW) {
            val request = model.tvChannels.request(intent)
            setIntent(Intent(Intent.ACTION_MAIN))
            if (request != null) model.openPreview(request)
            return
        }
        val action = intent?.action?.takeIf { it.startsWith(Reminders.OPEN) } ?: return
        intent.action = null
        model.openReminder(action.removePrefix(Reminders.OPEN))
    }

    private var backgroundScope:String?=null
    private val backgroundPicker=registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val scope=backgroundScope
        backgroundScope=null
        if(uri!=null && scope!=null && scope==model.uiScope)lifecycleScope.launch {
            val success=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    require(uri.scheme==ContentResolver.SCHEME_CONTENT)
                    val bitmap=requireNotNull(contentResolver.openInputStream(uri)).use { readImage(it,1600) }
                    val file=android.util.AtomicFile(backgroundFile(scope))
                    val output=file.startWrite()
                    try {
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,output))
                        file.finishWrite(output)
                    }catch(error:Exception){ file.failWrite(output);throw error }
                }.isSuccess
            }
            if(model.uiScope==scope) {
                if(success)model.redrawHome() else Toast.makeText(this@MainActivity,"Choose a PNG, JPEG or WebP under 2 MB",Toast.LENGTH_LONG).show()
            }
        }
    }
    private fun backgroundFile(scope:String)=java.io.File(noBackupFilesDir,"wall-"+syncHash(scope))
    internal fun chooseBackground(clear:Boolean) {
        if(clear) {
            android.util.AtomicFile(backgroundFile(model.uiScope)).delete()
            model.redrawHome()
        }else {
            backgroundScope=model.uiScope
            try { backgroundPicker.launch(arrayOf("image/jpeg","image/png","image/webp")) }
            catch(_:ActivityNotFoundException){ Toast.makeText(this,"No file picker installed",Toast.LENGTH_SHORT).show() }
        }
    }
    private fun backdrop(design:Design) {
        val file=backgroundFile(model.uiScope)
        if(!file.exists())return
        val image=android.widget.ImageView(this).apply {
            scaleType=android.widget.ImageView.ScaleType.CENTER_CROP
            alpha=1f-design.options.optInt("dim",50).coerceIn(0,90)/100f
            val radius=design.options.optInt("blur").coerceIn(0,32).toFloat()
            if(Build.VERSION.SDK_INT>=31 && radius>0)setRenderEffect(android.graphics.RenderEffect.createBlurEffect(radius,radius,android.graphics.Shader.TileMode.CLAMP))
        }
        root.addView(image,MATCH,MATCH)
        val job=lifecycleScope.launch {
            val bitmap=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                android.graphics.BitmapFactory.decodeFile(file.path)
            }
            image.setImageBitmap(bitmap)
        }
        image.doOnDetach { job.cancel() }
    }

    private val backupFolder=registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if(uri!=null && model.standalone) {
            val backups=OfflineBackups(this,model.uiScope)
            lifecycleScope.launch {
                val result=runCatching { withContext(Dispatchers.IO) { backups.directory(uri) } }
                Toast.makeText(this@MainActivity,if(result.isSuccess)"Backup folder saved" else "Folder access unavailable",Toast.LENGTH_LONG).show()
            }
        }
    }
    internal fun chooseBackupFolder() {
        try { backupFolder.launch(null) }
        catch(_:ActivityNotFoundException) {
            Toast.makeText(this,"No folder picker available. Use app storage for manual backups.",Toast.LENGTH_LONG).show()
        }
    }

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        model.folders.finishPick(it)
    }

    private fun chooseFolder() {
        if (!model.folders.startPick()) return
        try {
            folderPicker.launch(null)
        } catch (_: ActivityNotFoundException) {
            model.folders.finishPick(null)
            Toast.makeText(this, R.string.folder_no_picker, Toast.LENGTH_LONG).show()
        }
    }

    private val logoPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == ContentResolver.SCHEME_CONTENT) {
            val resolver = application.contentResolver
            model.finishLogoPick { resolver.openInputStream(uri) }
        } else model.finishLogoPick(null)
    }

    private fun chooseLogo() {
        if (!model.startLogoPick()) return
        try {
            logoPicker.launch(arrayOf("image/png", "image/jpeg", "image/webp"))
        } catch (_: ActivityNotFoundException) {
            model.finishLogoPick(null)
            Toast.makeText(this, R.string.logo_no_picker, Toast.LENGTH_LONG).show()
        }
    }

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == ContentResolver.SCHEME_CONTENT) {
            val resolver = application.contentResolver
            screens.finishFile { resolver.openInputStream(uri) }
        } else screens.finishFile(null)
    }

    private fun choosePlaylist(target: PlaylistTarget?) {
        if (!model.startPick(target)) return
        try {
            picker.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            screens.finishFile(null)
            Toast.makeText(this, if (model.standalone) R.string.no_local_picker else R.string.no_picker, Toast.LENGTH_LONG).show()
        }
    }

    private val subtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val resolver = application.contentResolver
        if (uri == null) model.finishSubtitlePick(null)
        else model.finishSubtitlePick {
            if (uri.scheme == ContentResolver.SCHEME_CONTENT) resolver.openInputStream(uri) else null
        }
    }

    private fun chooseSubtitle(item: Title) {
        if (!model.startSubtitlePick(item)) return
        try {
            // Document providers frequently report SRT as plain text or binary.
            subtitlePicker.launch(arrayOf("*/*"))
        } catch (error: RuntimeException) {
            if (error !is ActivityNotFoundException && error !is SecurityException) throw error
            model.finishSubtitlePick(null)
            Toast.makeText(this, R.string.subtitle_no_picker, Toast.LENGTH_LONG).show()
        }
    }

    private lateinit var root: FrameLayout
    private var playback: Playback? = null
    private var channelInfo: ChannelInfo? = null
    private var miniGuide: MiniGuide? = null
    private var channelPad: ChannelPad? = null
    private var stopped = false
    private var quick: QuickChannels? = null
    private var multi: Multiview? = null
    private var pipChrome: ((Boolean) -> Unit)? = null
    private var enteringPip = false
    private var layoutWidth = 0
    private var resizeVideo: (() -> Unit)? = null
    private var audio: Job? = null
    private var audioButton: android.widget.Button? = null
    private val stopAudio: () -> Unit = {
        if (audio != null) leavePlayer()
    }
    private val audioListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (!player.playWhenReady || player.playbackState == Player.STATE_ENDED ||
                player.playerError != null && playback?.reconnecting != true) {
                if (stopped) {
                    root.post { if (playback?.engine === player) stopAudio() }
                } else disableAudio()
            }
        }
    }

    private fun disableAudio() {
        audio?.cancel()
        audio = null
        audioButton?.setText(R.string.background_listen)
        playback?.engine?.apply {
            removeListener(audioListener)
            setWakeMode(C.WAKE_MODE_NONE)
        }
        LiveAudioService.finish(this, stopAudio)
    }

    private fun toggleAudio(video: Playback) {
        if (audio != null) return disableAudio()
        val engine = video.engine
        if (!engine.isPlaying || !engine.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) ||
            !LiveAudioService.start(this, stopAudio)) {
            Toast.makeText(this, R.string.background_failed, Toast.LENGTH_LONG).show()
            return
        }
        multi?.hide()
        engine.setWakeMode(C.WAKE_MODE_NETWORK)
        engine.addListener(audioListener)
        audioButton?.setText(R.string.background_disable)
        Toast.makeText(this, R.string.background_ready, Toast.LENGTH_SHORT).show()
        audio = lifecycleScope.launch {
            launch {
                while (true) {
                    delay(10000)
                    if (stopped) model.verifySession()
                }
            }
            model.screen.collect { state ->
                if (stopped && video.state !== state) {
                    release()
                    model.stopPlayer()
                }
            }
        }
    }

    private fun pictureInPicture(video: Playback) {
        if (Build.VERSION.SDK_INT < 26 || !Design(this).supportsLivePip()) return
        if (!video.engine.isPlaying) {
            Toast.makeText(this, R.string.start_first, Toast.LENGTH_SHORT).show()
            return
        }
        disableAudio()
        multi?.hide()
        model.cancelChannelLookup()
        val bounds = android.graphics.Rect()
        video.view.getGlobalVisibleRect(bounds)
        val params = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
            .setSourceRectHint(bounds).apply {
                // Home still stops ordinary playback. PiP is an explicit action.
                if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(false)
            }.build()
        enteringPip = true
        if (!runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)) {
            enteringPip = false
            Toast.makeText(this, R.string.pip_failed, Toast.LENGTH_LONG).show()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        enteringPip = false
        pipChrome?.invoke(isInPictureInPictureMode)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        playback?.windowChanged(isInMultiWindowMode)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // PiP resizing must not restart the engine. Other screens still need
        // their ordinary resource and layout selection on rotation.
        if (enteringPip || isInPictureInPictureMode) return
        if (playback != null && resizeVideo != null) {
            layoutWidth = newConfig.screenWidthDp
            resizeVideo?.invoke()
            root.requestApplyInsets()
        } else if (layoutWidth != newConfig.screenWidthDp && rendered !is Screen.Tuning &&
            rendered !== Screen.OpeningPlayback) recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        layoutWidth = resources.configuration.screenWidthDp
        stopped = savedInstanceState != null
        var touching = false
        root = object : FrameLayout(this) {
            private val tuning get() = model.screen.value.let { it is Screen.Tuning && it.error == null }

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                touching = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
                dismissOutsideEditor(event)
                return tuning || super.dispatchTouchEvent(event)
            }

            override fun dispatchKeyEvent(event: KeyEvent) =
                mappedKey(event) || handleChannelKey(event) || (!tuning && super.dispatchKeyEvent(event))
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = WindowInsetsCompat.toWindowInsetsCompat(insets, view)
                .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            if (immersive) view.setPadding(0,0,0,0)
            else view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) {
            val info = channelInfo
            if (info?.isVisible == true) {
                info.hide()
                return@addCallback
            }
            val pad = channelPad
            if (pad?.isVisible == true) {
                pad.hide()
                return@addCallback
            }
            val guide = miniGuide
            if (guide?.isVisible == true) {
                guide.hide()
                return@addCallback
            }
            if (dismissControls?.invoke()==true) return@addCallback
            if (multi?.showing == true) {
                multi?.hide()
                return@addCallback
            }
            when (model.screen.value) {
                is Screen.Profiles -> model.leaveProfiles()
                is Screen.Playing, is Screen.Tuning, Screen.OpeningPlayback -> leavePlayer()
                is Screen.Pairing, is Screen.Issuing -> model.hideCode()
                is Screen.ConfirmPair, Screen.CheckingCode -> model.dismissReview()
                is Screen.Importing -> model.cancelImport()
                is Screen.Home -> if (!model.settingsBack() && model.cinemaBack?.invoke()!=true) { if (model.standalone) model.exitLocal() else finish() }
                is Screen.Unified -> model.unifiedBack()
                is Screen.Folders -> model.folderBack()
                is Screen.Debrid -> model.debridBack()
                is Screen.Addons -> model.addonBack()
                is Screen.Servers -> model.serverBack()
                is Screen.PlaylistOrder -> model.cancelPlaylistOrder()
                is Screen.ChannelGroups -> model.leaveChannelGroups()
                is Screen.ChannelMove -> model.cancelChannelMove()
                is Screen.LogoEditor -> model.cancelLogo()
                is Screen.Hidden -> model.leaveHidden()
                is Screen.ChannelEditor -> model.cancelChannelEdit()
                is Screen.GuideEditor -> model.cancelGuideEdit()
                is Screen.GuideLookup -> model.leaveLookup()
                is Screen.Timeline -> model.closeGuide()
                Screen.Working -> if (model.inGuide) model.closeGuide() else finish()
                is Screen.Problem -> if (model.inGuide) model.closeGuide() else if (model.standalone) model.reload() else finish()
                is Screen.Devices -> model.devicesBack()
                is Screen.Playlists, is Screen.Imported -> model.reload()
                is Screen.Library -> model.libraryBack()
                is Screen.Provider, is Screen.Connecting -> model.providerBack()
                else -> finish()
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    model.screen.collectLatest { state ->
                        openPending(state)
                        if (model.screen.value !== state) return@collectLatest
                        // Let a quick local transition finish before drawing its loading page.
                        if((state===Screen.Working || state===Screen.OpeningPlayback) &&
                            (rendered is Screen.Home || rendered is Screen.Library)) delay(160)
                        if (state !== playback?.state && !(state === rendered && screens.pickingFile)) render(state)
                        if (state is Screen.Home) updates.poll()
                        if (state is Screen.Welcome) state.incompatibleOrigin?.let(updates::blocked)
                        if (state is Screen.Library) followGuide(root, model, state)
                    }
                }
                launch {
                    while (true) {
                        delay(10000)
                        val guide = model.screen.value as? Screen.Timeline ?: continue
                        model.refreshGuide(guide) {
                            hasWindowFocus() && !screens.dialogOpen && !touching &&
                                (root.isInTouchMode || currentFocus is GuideGrid || guide.page.items.isEmpty())
                        }
                    }
                }
                launch {
                    Reminders.alerts.collect { entry ->
                        val time = model.style.clock(this@MainActivity)
                            .format(java.util.Date(entry.show.start * 1000))
                        Toast.makeText(this@MainActivity, getString(R.string.reminder_title, time),
                            Toast.LENGTH_LONG).show()
                    }
                }
                while (true) {
                    updates.poll()
                    Reminders.checkDue(application)
                    delay(10000)
                    model.verifySession()
                }
            }
        }
    }

    // Opening a panel may leave no focused child until layout. Consume a release
    // that bypassed the player tree without repeating the action on key down.
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        handleChannelKey(event) || super.onKeyUp(keyCode, event)

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun handleChannelKey(event: KeyEvent): Boolean {
        if (isInPictureInPictureMode) return false
        val video = playback
        // The live surface replaces Media3's controller, so it must also route media keys.
        if(video!=null && broadcastTap!=null && event.keyCode in listOf(
                KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
            if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0) {
                val play=when(event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY -> true
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> false
                    else -> !video.engine.playWhenReady
                }
                video.engine.playWhenReady=play
            }
            return true
        }
        if (video?.view is PlayerView && (event.keyCode == KeyEvent.KEYCODE_CAPTIONS ||
                event.keyCode == KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) video.showTracks()
            return true
        }
        val info = channelInfo
        if (info != null && event.keyCode == KeyEvent.KEYCODE_INFO) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                channelPad?.hide()
                miniGuide?.hide()
                if (info.isVisible) info.hide() else info.show()
            }
            return true
        }
        if (channelPad?.handle(event) == true) return true
        val guide = miniGuide
        if (guide!=null && event.keyCode==KeyEvent.KEYCODE_DPAD_LEFT && !guide.isVisible &&
            info?.isVisible!=true && (video?.view?.hasFocus()==true || currentFocus===broadcastTap) &&
            (video?.view as? PlayerView)?.isControllerFullyVisible!=true) {
            if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0) guide.show()
            return true
        }
        if (guide != null && event.keyCode == KeyEvent.KEYCODE_GUIDE) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                channelPad?.hide()
                info?.hide()
                if (guide.isVisible) guide.hide() else guide.show()
            }
            return true
        }
        if(event.keyCode==KeyEvent.KEYCODE_DPAD_UP || event.keyCode==KeyEvent.KEYCODE_DPAD_DOWN) {
            if(broadcastTap==null || currentFocus!==broadcastTap || info?.isVisible==true ||
                guide?.isVisible==true || channelPad?.isVisible==true || multi?.showing==true) return false
            if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount%3==0)
                model.switchChannel(if(event.keyCode==KeyEvent.KEYCODE_DPAD_UP) ChannelAction.UP else ChannelAction.DOWN)
            return true
        }
        val command = when (event.keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP -> ChannelAction.UP
            KeyEvent.KEYCODE_CHANNEL_DOWN -> ChannelAction.DOWN
            KeyEvent.KEYCODE_LAST_CHANNEL -> ChannelAction.LAST
            else -> return false
        }
        if (model.liveTitle == null) return false
        info?.hide()
        channelPad?.hide()
        guide?.hide()
        if (event.action == KeyEvent.ACTION_DOWN && (command != ChannelAction.LAST || event.repeatCount == 0))
            model.switchChannel(command)
        return true
    }

    private val remote by lazy { RemoteControl(root,model) }
    private var episodeShortcut:(()->Unit)?=null
    private var replayingKey=false
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    // Only physical remote keys reach this path. Gesture Back stays on the AndroidX dispatcher.
    @android.annotation.SuppressLint("GestureBackNavigation")
    private fun mappedKey(event:KeyEvent):Boolean {
        if(replayingKey || isInPictureInPictureMode || currentFocus is android.widget.EditText)
            return false
        val video=playback
        val screen=when(val state=model.screen.value){
            is Screen.Home -> if((model.screen.value as? Screen.Home)?.settingsPage==null)"Home" else null
            is Screen.Timeline -> if(currentFocus is GuideGrid)"TV guide" else null
            is Screen.Playing -> when {
                miniGuide?.isVisible==true || multi?.showing==true || channelInfo?.isVisible==true || channelPad?.isVisible==true -> null
                state.title?.kind=="live" -> if(currentFocus===broadcastTap && broadcastTap!=null)"Live player" else null
                (video?.view as? PlayerView)?.isControllerFullyVisible==false -> "Movie or episode"
                else -> null
            }
            else -> null
        }
        val code=event.keyCode
        if(remote.handle(event,screen,::remoteAction){
            if(code==KeyEvent.KEYCODE_BACK)onBackPressedDispatcher.onBackPressed()
            else {
                replayingKey=true
                try {
                    root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,code))
                    root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,code))
                } finally { replayingKey=false }
            }
        })return true
        return false
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun remoteAction(name:String){
        when(val state=model.screen.value){
            is Screen.Home -> {
                val key=when(name){"Live TV"->"live";"My list"->"list";else->name.lowercase()}
                val target=root.findViewWithTag<View>("destination:$key")
                if(target!=null)target.performClick() else when(key){
                    "list"->model.openDiscover(Section.SAVED)
                    "favorites"->model.search("favorites","")
                    "recordings"->screens.showRecordings(Design(this,state.member.theme,model.style))
                    "live"->model.enterLive()
                    else->{ model.cinemaRoute=CinemaRoute(name);model.redrawHome() }
                }
            }
            is Screen.Timeline -> {
                val pos=state.position
                val grid=currentFocus as? GuideGrid ?: return
                when(name){
                    "Groups"->grid.sidebar?.invoke()
                    "Programme details"->grid.performLongClick()
                    "Favorites"->model.moveGuide(pos.filter())
                    else->model.moveGuide(pos.jump(when(name){
                        "Next day"->pos.time+86400
                        "Previous day"->pos.time-86400
                        else->System.currentTimeMillis()/1000
                    }))
                }
            }
            is Screen.Playing -> playback?.let { video->
                val engine=video.controls
                when(name){
                    "Channel up"->model.switchChannel(ChannelAction.UP)
                    "Channel down"->model.switchChannel(ChannelAction.DOWN)
                    "Last channel"->model.switchChannel(ChannelAction.LAST)
                    "Mini guide"->miniGuide?.show()
                    "Multiview"->video.liveActions()[R.string.multiview]?.invoke()
                    "Playback options"->video.showOptions()
                    "Stream type"->video.showFormats()
                    "Tracks","Subtitles"->video.showTracks()
                    "Play or pause"->if(engine.playWhenReady)engine.pause() else engine.play()
                    "Rewind"->engine.seekBack()
                    "Fast forward"->engine.seekForward()
                    "Playback speed"->video.speed?.button?.performClick()
                    "Episodes"->episodeShortcut?.invoke()
                    "Next episode","Previous episode"->{video.save();model.switchEpisode(state,name=="Next episode")}
                    else->Unit
                }
            }
            else->Unit
        }
    }

    private fun leavePlayer() {
        release()
        model.reload()
    }

    private fun release() {
        resizeVideo=null
        episodeShortcut=null
        dismissControls=null
        quick?.dismiss()
        quick = null
        multi?.hide()
        multi = null
        disableAudio()
        audioButton = null
        pipChrome = null
        channelInfo?.hide()
        channelInfo = null
        channelPad?.hide()
        channelPad = null
        miniGuide?.hide()
        miniGuide = null
        playback?.release()
        playback = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private var dismissControls:(()->Boolean)?=null
    private var broadcastTap:View?=null
    private var immersive=false
    private var rendered: Screen? = null
    private fun render(state: Screen) {
        (root.findFocus() as? android.widget.EditText)?.hideKeyboard()
        val previous = rendered
        rendered = state
        broadcastTap=null
        // Keep the guide in place until the player takes over. A channel switch
        // still needs to release the previous decoder and detach its controls.
        if (state is Screen.Tuning && state.error == null) {
            screens.dismissDialog()
            if (playback != null) {
                release()
                root.removeAllViews()
            }
            return
        }
        immersive=state is Screen.Playing && state.title?.kind!="radio"
        WindowCompat.getInsetsController(window,root).apply {
            systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (immersive) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
        root.requestApplyInsets()
        release()
        screens.dismissDialog()
        root.removeAllViews()
        if (isInPictureInPictureMode && state !is Screen.Playing) {
            finish()
            return
        }
        val sensitive = state is Screen.Welcome || state is Screen.Profiles || state is Screen.Unified && state.browser.settings || state is Screen.Folders && state.browser.form != null ||
            state is Screen.Pairing || state is Screen.Debrid && state.browser.linking != null ||
            state is Screen.Addons && state.browser.form || state is Screen.Servers && state.browser.system != null
        if (sensitive) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val design = Design(this, when (state) {
            is Screen.Pairing -> state.previous.member.theme
            is Screen.Issuing -> state.previous.member.theme
            is Screen.Unified -> state.browser.member.theme
            is Screen.Folders -> state.browser.member.theme
            is Screen.Debrid -> state.browser.member.theme
            is Screen.Addons -> state.browser.member.theme
            is Screen.Servers -> state.browser.member.theme
            is Screen.Home -> state.member.theme
            is Screen.ChannelGroups -> state.guide.member.theme
            is Screen.ChannelMove -> state.guide.member.theme
            is Screen.LogoEditor -> state.guide.member.theme
            is Screen.Hidden -> state.guide.member.theme
            is Screen.ChannelEditor -> state.guide.member.theme
            is Screen.GuideEditor -> state.guide.member.theme
            is Screen.GuideLookup -> state.guide.member.theme
            is Screen.Timeline -> state.member.theme
            is Screen.Library -> state.member.theme
            is Screen.Devices -> state.member.theme
            is Screen.PlaylistOrder -> state.lists.member.theme
            is Screen.Playlists -> state.member.theme
            is Screen.Provider -> state.lists.member.theme
            else -> "dark"
        },model.style)
        CinemaNetwork.configure(this,design.options.optString("performance"))
        root.setBackgroundColor(design.background)
        if(state is Screen.Home || state is Screen.Timeline)backdrop(design)
        val content = when (state) {
            is Screen.Profiles -> screens.profiles(state,design)
            is Screen.Welcome -> screens.welcome(state.message)
            is Screen.ConfirmPair -> screens.confirmPair(state)
            is Screen.Unified -> unifiedView(design, state, model)
            is Screen.Folders -> screens.folders(state, design, ::chooseFolder)
            is Screen.Debrid -> screens.debrid(state, design)
            is Screen.Addons -> screens.addons(state, design)
            is Screen.Servers -> screens.servers(state, design)
            is Screen.Home -> screens.home(state, design).also { model.refreshDue() }
            is Screen.Timeline -> screens.timeline(state, design)
            is Screen.ChannelGroups -> screens.channelGroups(state, design)
            is Screen.ChannelMove -> channelMoveView(design, state, model)
            is Screen.LogoEditor -> logoEditorView(design, state, model, ::chooseLogo)
            is Screen.Hidden -> hiddenView(design, state, model)
            is Screen.ChannelEditor -> channelEditorView(design, state, model)
            is Screen.GuideEditor -> guideEditorView(design, state, model)
            is Screen.GuideLookup -> guideLookupView(design, state, model)
            is Screen.Library -> screens.library(state, design)
            is Screen.Devices -> screens.devices(state, design)
            is Screen.PlaylistOrder -> playlistOrderView(design, state.draft, model::savePlaylistOrder, model::cancelPlaylistOrder)
            is Screen.Playlists -> screens.playlists(state, design)
            is Screen.Provider -> screens.provider(state, design)
            is Screen.Connecting -> screens.connecting()
            is Screen.Problem -> screens.problem(state.message)
            is Screen.Playing -> player(state, design)
            is Screen.Tuning -> tuningView(design, state, model, ::leavePlayer)
            is Screen.Importing -> screens.importStatus(null, state.committed, state.named, state.guide)
            is Screen.Imported -> screens.importStatus(state.result)
            is Screen.Pairing -> pairingView(design, state, model)
            Screen.Working -> design.loadingCircle()
            Screen.CheckingCode, is Screen.Issuing, Screen.OpeningPlayback ->
                design.text(getString(R.string.working)).apply { gravity = Gravity.CENTER }
        }
        val gutter = when (state) {
            is Screen.Playing, is Screen.Home, is Screen.Profiles -> 0
            else -> design.dp(if (design.tv) 32 else 16)
        }
        root.addView(content, FrameLayout.LayoutParams(MATCH, MATCH).apply {
            setMargins(gutter, gutter / 2, gutter, gutter / 2)
        })
        // Updates to the current screen (including progress and guide refreshes)
        // should never replay a navigation transition.
        if (state is Screen.Home || state is Screen.Library || state is Screen.Unified ||
            state is Screen.Playlists || state is Screen.Profiles || state is Screen.Timeline) {
            val settingsChanged = state is Screen.Home && previous is Screen.Home &&
                previous.settingsPage != state.settingsPage
            if (previous != null && (previous.javaClass != state.javaClass || settingsChanged))
                design.reveal(content, back = state is Screen.Home && state.settingsPage == null)
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun player(state: Screen.Playing, design: Design): View = with(design) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val status = text(getString(R.string.loading)).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val video = Playback(design, state, model) { message ->
            status.visibility = if (message == null) View.GONE else View.VISIBLE
            if (message != null) status.setText(message)
        }
        playback = video
        if (video.view !is PlayerView) return@with column().apply {
            val bar = row().apply {
                addView(button(context.getString(R.string.back), click = ::leavePlayer))
                flex(text(context.getString(R.string.radio), 18, true), gap = 12)
                addView(button(context.getString(R.string.stats_title), click = video::showOptions))
            }
            addView(bar)
            flex(video.view)
            audioButton = button(context.getString(R.string.background_listen)) { toggleAudio(video) }
            addView(audioButton, MATCH, WRAP)
        }
        val heading=state.title?.let { title ->
            title.copy(title=state.catalogPlay?.label ?: if(title.kind=="episode") cleanEpisodeName(title.title) else title.title)
        }
        val episodeMenu:(()->Unit)?=if(video.party == null && (state.catalogPlay?.episode!=null || state.stream.episodes!=null))
            ({ design.episodePicker(video.view,state,model,video::save) {
                watchFraction(video.engine.currentPosition.toDouble(),video.engine.duration,state.finished)
            } }) else null
        episodeShortcut=episodeMenu
        val header = playerHeader(design, heading, state.title?.let(model::hasLast) == true,
            ::leavePlayer, model::switchChannel, { miniGuide?.show() }, { channelPad?.show() },
            video::showTracks, video.speed, video::showOptions,episodeMenu,video.party?.let { it::show })
        val details=header.findViewWithTag<android.widget.TextView>("stream-details")
        val liveProgress=header.findViewById<View>(R.id.live_progress)
        header.doOnAttach {
            val updates=lifecycleScope.launch {
                while(true) {
                    if(header.isVisible) {
                        details.text=video.summary()
                        if (liveProgress!=null) {
                            val now=System.currentTimeMillis()/1000
                            liveProgress.showFraction(state.title?.programmeAt(now)?.elapsed(now))
                        }
                    }
                    delay(1000)
                }
            }
            header.doOnDetach { updates.cancel() }
        }
        val area = if (wide) row() else column()
        fun resizeArea() {
            val sideBySide = design.wide
            area.orientation = if(sideBySide) android.widget.LinearLayout.HORIZONTAL else android.widget.LinearLayout.VERTICAL
            for(i in 0 until area.childCount) {
                val child=area.getChildAt(i)
                child.layoutParams=android.widget.LinearLayout.LayoutParams(
                    if(sideBySide) 0 else MATCH, if(sideBySide) MATCH else 0, 1f)
            }
            area.requestLayout()
        }
        resizeVideo = ::resizeArea
        val viewport = FrameLayout(context).apply { addView(video.view, MATCH, MATCH) }
        fun dock(view: View, weight: Float) {
            area.addView(view, android.widget.LinearLayout.LayoutParams(
                if (wide) 0 else MATCH, if (wide) MATCH else 0, weight))
        }
        dock(viewport, if (wide) 1.4f else .65f)
        val broadcast=state.title?.kind in setOf("live","tv") && !state.timeshift
        val player = FrameLayout(context).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(area,MATCH,MATCH)
            addView(status,FrameLayout.LayoutParams(WRAP,WRAP,Gravity.CENTER))
            header.background=android.graphics.drawable.GradientDrawable().apply {
                setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(design.background,240))
                cornerRadius=dp(18).toFloat()
            }
            header.setPadding(dp(if(wide) 20 else 12),dp(10),dp(if(wide) 20 else 12),dp(12))
            val margin=dp(if(wide) 24 else 10)
            if (broadcast) addView(header,FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM).apply {
                setMargins(margin,0,margin,margin)
            })
            video.view.requestFocus()
        }
        state.catalogPlay?.takeIf { video.party == null }?.let { play ->
            video.engine.addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    player.post {
                        if (!player.isAttachedToWindow || video.reconnecting || model.screen.value !== state ||
                            video.engine.playerError == null) return@post
                        status.isVisible=false
                        video.view.hideController()
                        val recovery=catalogRecovery(play,model,state,status.text.toString())
                        player.addView(scroll(recovery),FrameLayout.LayoutParams(
                            minOf(dp(470),player.width-dp(32)),WRAP,Gravity.CENTER))
                        recovery.getChildAt(2).requestFocus()
                    }
                }
            })
        }
        var showBroadcast:()->Unit={}
        if (broadcast) {
            video.view.useController=false
            val station=requireNotNull(state.title)
            val label=text("●  LIVE",14,true).apply {
                setTextColor(accent)
                maxLines=2
            }
            val pause=button("Pause") {
                if(video.engine.playWhenReady) video.engine.pause() else video.engine.play()
            }
            val strip=row().apply { addView(pause); flex(label,gap=12) }
            header.stack(strip,6)
            // The header has already lost its View handler when the parent
            // detaches. Use the same queue to post and cancel the timer so
            // a previous channel cannot steal focus from the next one.
            val controls = android.os.Handler(mainLooper)
            val hide=Runnable {
                header.isVisible=false
                if(header.isAttachedToWindow && !isInPictureInPictureMode && tv && multi?.showing!=true &&
                    miniGuide?.isVisible!=true && channelPad?.isVisible!=true && channelInfo?.isVisible!=true)
                    broadcastTap?.requestFocus()
            }
            fun reveal() {
                controls.removeCallbacks(hide)
                header.isVisible=true
                if(video.engine.playWhenReady) controls.postDelayed(hide,4200)
            }
            dismissControls={
                val visible=header.isVisible
                if(visible) hide.run()
                visible
            }
            val tap=LiveSurface(context,dp(60),model::switchChannel).apply {
                isFocusable=true
                contentDescription=station.title
                setOnClickListener {
                    if(header.isVisible && !tv) hide.run() else {
                        reveal()
                        if(tv) pause.post { if(header.isVisible) pause.requestFocus() }
                    }
                }
            }
            broadcastTap=tap
            showBroadcast={ reveal(); tap.requestFocus() }
            viewport.addView(tap,MATCH,MATCH)
            val listener=object: Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int) {
                    pause.text=if(playWhenReady) "Pause" else "Play"
                    if((!playWhenReady || header.isVisible) && !isInPictureInPictureMode && miniGuide?.isVisible!=true &&
                        channelPad?.isVisible!=true && channelInfo?.isVisible!=true) reveal()
                }
            }
            video.engine.addListener(listener)
            val update=lifecycleScope.launch {
                while(true) {
                    val guide=model.channelInfo(state) ?: station
                    header.findViewWithTag<android.widget.TextView>("live-source")?.text=guide.liveSource(context)
                    repeat(30) {
                        val now=System.currentTimeMillis()/1000
                        val current=guide.programmeAt(now)
                        val next=guide.guide.firstOrNull { it.start>now }
                        val playing=video.engine.playWhenReady
                        pause.text=if(playing) "Pause" else "Play"
                        val badge=when {
                            !playing -> "Paused"
                            video.engine.currentLiveOffset>30000L -> "Delayed"
                            else -> "●  LIVE"
                        }
                        val clock=options.clock(context)
                        fun time(t:Long)=clock.format(java.util.Date(t*1000))
                        label.text=listOfNotNull(badge,current?.let { "${time(it.start)}–${time(it.stop)}  ${it.title}" },
                            next?.let { "Next  ${time(it.start)}  ${it.title}" },
                            current?.description?.takeIf(String::isNotBlank)).joinToString("   ·   ")
                        delay(1000)
                    }
                }
            }
            player.doOnAttach { player.doOnDetach { controls.removeCallbacks(hide); update.cancel(); video.engine.removeListener(listener) } }
            val focus=android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _,_ ->
                if(header.hasFocus() && !isInPictureInPictureMode) reveal()
            }
            player.doOnAttach {
                player.viewTreeObserver.addOnGlobalFocusChangeListener(focus)
                player.doOnDetach { player.viewTreeObserver.removeOnGlobalFocusChangeListener(focus) }
            }
            tap.post {
                if (tv && !state.quietTune && header.isShown) pause.requestFocus()
                else tap.requestFocus()
            }
            if(state.quietTune) hide.run() else reveal()
        } else {
            if(state.timeshift) header.stack(text("Time shift",14,true))
            video.view.setControllerAnimationEnabled(false)
            video.view.controllerShowTimeoutMs=4200
            val panel=video.view.findViewById<android.widget.LinearLayout>(R.id.playback_panel)
            panel.background=android.graphics.drawable.GradientDrawable().apply {
                setColor(0xf209090f.toInt())
                cornerRadius=dp(18).toFloat()
            }
            header.setPadding(dp(6),dp(10),dp(6),0)
            panel.addView(header,0,android.widget.LinearLayout.LayoutParams(MATCH,WRAP))
            val progress=panel.findViewById<View>(androidx.media3.ui.R.id.exo_progress)
            (progress as? androidx.media3.ui.DefaultTimeBar)?.apply {
                setPlayedColor(brandAccent)
                setScrubberColor(android.graphics.Color.WHITE)
                setBufferedColor(0x66ffffff)
                setUnplayedColor(0x33ffffff)
            }
            val actions=header.findViewWithTag<android.widget.LinearLayout>("player-actions")
            val tools=(0 until actions.childCount).map { actions.getChildAt(it) }.filterIsInstance<android.widget.Button>()
            for(tool in tools) {
                tool.id=View.generateViewId()
                tool.nextFocusDownId=progress.id
                tool.setOnFocusChangeListener { _, focused -> if(focused) progress.nextFocusUpId=tool.id }
            }
            for((left,right) in tools.zipWithNext()) {
                left.nextFocusRightId=right.id
                right.nextFocusLeftId=left.id
            }
            progress.nextFocusUpId=tools.last().id
            val guestAction = if (tv && state.party?.host == false)
                tools.firstOrNull { it.contentDescription == context.getString(R.string.party_title) } else null
            fun focusGuestControls() {
                guestAction?.post { if (header.isShown && !header.hasFocus()) guestAction.requestFocus() }
            }
            for(id in listOf(androidx.media3.ui.R.id.exo_play_pause,androidx.media3.ui.R.id.exo_rew_with_amount,
                androidx.media3.ui.R.id.exo_ffwd_with_amount)) panel.findViewById<View>(id).nextFocusUpId=progress.id
            var updateTime: (() -> Unit)? = null
            val clock = if (state.title?.canResume == true) text("",if(tv) 18 else 15,true).apply {
                tag = "playback-clock"
                gravity=Gravity.END
                isFocusable=false
                setTextColor(android.graphics.Color.WHITE)
                setPadding(dp(12),dp(6),dp(12),dp(6))
                background=design.panel(0xbb000000.toInt(),12)
                player.addView(this,FrameLayout.LayoutParams(WRAP,WRAP,Gravity.TOP or Gravity.RIGHT).apply {
                    topMargin=dp(if(tv) 24 else 12)
                    rightMargin=topMargin
                })
                fun tick() {
                    if (!isShown) return
                    val next=playbackClock(context, System.currentTimeMillis(), video.engine.duration,
                        video.engine.currentPosition, video.engine.playbackParameters.speed, options)
                    if(text.toString()!=next)text=next
                }
                updateTime = ::tick
                val listener=object:Player.Listener {
                    override fun onEvents(player:Player, events:Player.Events) { tick() }
                }
                doOnAttach {
                    video.engine.addListener(listener)
                    val updates=lifecycleScope.launch { while(true) { tick(); delay(1000) } }
                    doOnDetach { updates.cancel(); video.engine.removeListener(listener) }
                }
            } else null
            fun positionSkip() = video.controlsInset(if(header.isVisible) panel.height+dp(12) else 0)
            panel.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> positionSkip() }
            video.view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener {
                header.isVisible=it==View.VISIBLE
                clock?.isVisible=header.isVisible && !isInPictureInPictureMode
                if (header.isVisible) {
                    updateTime?.invoke()
                    focusGuestControls()
                }
                positionSkip()
            })
            header.isVisible=video.view.isControllerFullyVisible
            if (header.isVisible) focusGuestControls()
            clock?.isVisible=header.isVisible
            dismissControls={
                val visible=header.isVisible || video.view.isControllerFullyVisible
                if(visible) {
                    video.view.hideController()
                    header.isVisible=false
                    video.view.requestFocus()
                }
                visible
            }
        }
        if (state.title?.kind != "live") return@with player
        pipChrome = { pip ->
            header.isVisible = !pip
            video.view.useController = !pip && !broadcast
            if (!pip) { if(broadcast) showBroadcast() else video.view.requestFocus() }
        }
        if (isInPictureInPictureMode) pipChrome?.invoke(true)
        val multiviewScope = PlayerScope(model)
        val backupScope = PlayerScope(model, model.backupSelection(state))
        fun picker(purpose: Int) {
            model.cancelChannelLookup()
            val pickerScope = if (purpose == R.string.multiview) multiviewScope else backupScope
            quick = QuickChannels(design, lifecycleScope, purpose, state.title.id, model.backup(state),
                { after -> model.miniGuidePage(state, after,selection=pickerScope.selection) }) { item ->
                when (purpose) {
                    R.string.backup_choose -> {
                        val match = model.chooseBackup(state, item.id, pickerScope.selection)
                        if (match == null) false else {
                            Toast.makeText(context, getString(R.string.backup_saved, match.title), Toast.LENGTH_SHORT).show()
                            true
                        }
                    }
                    else -> {
                        val stream = model.addChannel(state, item,pickerScope.selection)
                        if (stream == null) false else {
                            disableAudio()
                            val pair = multi ?: Multiview(design, video, model).also {
                                multi = it
                                dock(it.pane, if (wide) 1.4f else .65f)
                            }
                            dismissControls?.invoke()
                            pair.show(item, stream)
                            true
                        }
                    }
                }
            }.also {
                it.scopes(pickerScope)
                it.show()
            }
        }
        video.liveActions = {
            buildMap {
                if (state.stream.recordable) {
                    if (!state.timeshift) put(R.string.rec_shift) { model.shift(state) }
                    else put(R.string.rec_live) {
                        video.engine.seekToDefaultPosition()
                        video.engine.play()
                    }
                    put(R.string.rec_now) { screens.record(design, state.title, playing = state) }
                    put(R.string.rec_manual) { screens.record(design, state.title, playing = state, manual = true) }
                }
                if (multi?.showing == true) put(R.string.multiview_close) { multi?.hide() }
                else put(R.string.multiview) {
                    if (video.engine.isPlaying) picker(R.string.multiview)
                    else Toast.makeText(context, R.string.start_first, Toast.LENGTH_SHORT).show()
                }
                if (supportsLivePip()) put(R.string.pip) { pictureInPicture(video) }
                put(if (audio == null) R.string.background_listen else R.string.background_disable) { toggleAudio(video) }
                put(R.string.backup_choose) { picker(R.string.backup_choose) }
                if (model.backup(state) != null) put(R.string.backup_clear) { model.setBackup(state, null) }
            }
        }
        FrameLayout(context).apply {
            addView(player, MATCH, MATCH)
            var previous: View? = null
            fun panel(open: Boolean, docked: Boolean = true) {
                if (open) {
                    if (docked) multi?.hide()
                    model.cancelChannelLookup()
                    previous = currentFocus
                }
                header.isVisible = !open || !docked
                val blocked = if (docked) viewport else player
                blocked.descendantFocusability = if (open) ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    else ViewGroup.FOCUS_AFTER_DESCENDANTS
                video.view.useController = !open && !broadcast
                if (!open) {
                    if(broadcast) showBroadcast()
                    if (previous?.requestFocus()!=true && !broadcast) video.view.requestFocus()
                    previous = null
                }
            }
            val guideScope=PlayerScope(model)
            val guide = MiniGuide(design,lifecycleScope,state.title.id,
                { after -> model.miniGuidePage(state,if(guideScope.selection!=null) after ?: 0 else after,
                    selection=guideScope.selection) },
                { id -> model.selectLiveChannel(state,id,guideScope.selection) }) { panel(it) }
            guide.scopes(guideScope)
            val info = ChannelInfo(design, lifecycleScope, state.title, { model.channelInfo(state) }) {
                panel(it, docked = false)
            }
            val pad = ChannelPad(design, lifecycleScope, { model.tuneNumber(state, it) }) { open ->
                if (open) {
                    guide.hide()
                    info.hide()
                }
                panel(open)
            }
            miniGuide = guide
            channelPad = pad
            channelInfo = info
            for(view in listOf(guide,pad)) {
                view.setBackgroundColor(design.background)
                addView(view,FrameLayout.LayoutParams(if(wide) dp(370) else MATCH,MATCH,Gravity.START))
            }
            addView(info, MATCH, MATCH)
        }
    }

    override fun onStart() {
        model.synchronize(true)
        if (stopped) model.refreshDue()
        val retained = playback
        if (stopped && retained != null && audio != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            LiveAudioService.audioOnly(false)
            retained.audioOnly(false)
            model.verifySession()
        } else if (stopped && intent?.action != Intent.ACTION_VIEW &&
            intent?.action?.startsWith(Reminders.OPEN) != true) model.resume()
        stopped = false
        super.onStart()
    }

    override fun onPause() {
        remote.cancel()
        // Do not restore an issued code on return or accept a late response.
        playback?.cancelCountdown()
        model.hideCode()
        model.dismissReview()
        super.onPause()
    }

    override fun onStop() {
        model.synchronize(false)
        if (!screens.pickingFile) screens.dismissDialog()
        stopped = true
        val retained = playback
        if (audio != null && !isFinishing && !isChangingConfigurations && retained?.engine?.playWhenReady == true) {
            model.cancelChannelLookup()
            quick?.dismiss()
            channelInfo?.hide()
            channelPad?.hide()
            miniGuide?.hide()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            retained.audioOnly(true)
            LiveAudioService.audioOnly(true)
        } else {
            release()
            model.stopPlayer()
        }
        ShieldPlayback.clearIdle()
        super.onStop()
    }

    override fun onTrimMemory(level:Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            CinemaNetwork.clear()
            ShieldPlayback.clearIdle()
        }
    }

    override fun onDestroy() {
        screens.dismissDialog()
        if (playback != null) {
            release()
            model.stopPlayer()
        }
        ShieldPlayback.clearIdle()
        super.onDestroy()
    }
}
