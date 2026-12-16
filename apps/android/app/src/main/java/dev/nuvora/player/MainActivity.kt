package dev.nuvora.player

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model by viewModels<LibraryModel>()
    private val screens by lazy { Screens(this, model, ::choosePlaylist) }
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == ContentResolver.SCHEME_CONTENT) {
            val resolver = application.contentResolver
            model.finishPick { resolver.openInputStream(uri) }
        } else model.finishPick(null)
    }

    private fun choosePlaylist(target: PlaylistTarget?) {
        if (!model.startPick(target)) return
        try {
            picker.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            model.finishPick(null)
            Toast.makeText(this, if (model.standalone) R.string.no_local_picker else R.string.no_picker, Toast.LENGTH_LONG).show()
        }
    }

    private lateinit var root: FrameLayout
    private var playback: Playback? = null
    private var stopped = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep the other sign-in options visible until the viewer selects an input.
        if (Design(this).tv) {
            window.setSoftInputMode(
                window.attributes.softInputMode or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
            )
        }
        stopped = savedInstanceState != null
        root = FrameLayout(this)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = WindowInsetsCompat.toWindowInsetsCompat(insets, view)
                .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) {
            when (model.screen.value) {
                is Screen.Playing -> leavePlayer()
                is Screen.Pairing, is Screen.Issuing -> model.hideCode()
                is Screen.ConfirmPair, Screen.CheckingCode -> model.dismissReview()
                is Screen.Importing -> model.cancelImport()
                is Screen.Home -> if (model.standalone) model.exitLocal() else finish()
                is Screen.GuideEditor -> model.cancelGuideEdit()
                is Screen.GuideLookup -> model.leaveLookup()
                is Screen.Timeline -> model.closeGuide()
                Screen.Working -> if (model.inGuide) model.closeGuide() else finish()
                is Screen.Problem -> if (model.inGuide) model.closeGuide() else if (model.standalone) model.reload() else finish()
                is Screen.Playlists, is Screen.Imported, is Screen.Devices -> model.reload()
                is Screen.Library -> model.libraryBack()
                is Screen.Provider, is Screen.Connecting -> model.providerBack()
                else -> finish()
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    model.screen.collectLatest { state ->
                        render(state)
                        if (state is Screen.Library) followGuide(root, model, state)
                    }
                }
                while (true) {
                    delay(10000)
                    model.verifySession()
                }
            }
        }
    }

    private fun leavePlayer() {
        release()
        model.reload()
    }

    private fun release() {
        playback?.release()
        playback = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun render(state: Screen) {
        release()
        screens.dismissDialog()
        root.removeAllViews()
        if (state is Screen.Pairing) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val design = Design(this, when (state) {
            is Screen.Pairing -> state.previous.member.theme
            is Screen.Issuing -> state.previous.member.theme
            is Screen.Home -> state.member.theme
            is Screen.GuideEditor -> state.guide.member.theme
            is Screen.GuideLookup -> state.guide.member.theme
            is Screen.Timeline -> state.member.theme
            is Screen.Library -> state.member.theme
            is Screen.Devices -> state.member.theme
            is Screen.Playlists -> state.member.theme
            is Screen.Provider -> state.lists.member.theme
            else -> "dark"
        })
        root.setBackgroundColor(design.background)
        val content = when (state) {
            is Screen.Welcome -> screens.welcome(state.message)
            is Screen.ConfirmPair -> screens.confirmPair(state)
            is Screen.Home -> screens.home(state, design)
            is Screen.Timeline -> screens.timeline(state, design)
            is Screen.GuideEditor -> guideEditorView(design, state, model)
            is Screen.GuideLookup -> guideLookupView(design, state, model)
            is Screen.Library -> screens.library(state, design)
            is Screen.Devices -> screens.devices(state, design)
            is Screen.Playlists -> screens.playlists(state, design)
            is Screen.Provider -> screens.provider(state, design)
            is Screen.Connecting -> screens.connecting()
            is Screen.Problem -> screens.problem(state.message)
            is Screen.Playing -> player(state, design)
            is Screen.Importing -> screens.importStatus(null, state.committed, state.named, state.guide)
            is Screen.Imported -> screens.importStatus(state.result)
            is Screen.Pairing -> pairingView(design, state, model)
            Screen.CheckingCode, is Screen.Issuing, Screen.Working -> design.text(getString(R.string.working)).apply { gravity = Gravity.CENTER }
        }
        val gutter = if (state is Screen.Playing || state is Screen.Home) 0 else design.dp(if (design.tv) 32 else 16)
        root.addView(content, FrameLayout.LayoutParams(MATCH, MATCH).apply {
            setMargins(gutter, gutter / 2, gutter, gutter / 2)
        })
    }

    private fun player(state: Screen.Playing, design: Design): View = with(design) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val status = text(getString(R.string.loading)).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val video = Playback(this@MainActivity, state, model) { message ->
            status.visibility = if (message == null) View.GONE else View.VISIBLE
            if (message != null) status.setText(message)
        }
        playback = video
        column().apply {
            addView(row().apply {
                addView(button(getString(R.string.back)) { leavePlayer() })
                flex(text(state.title?.title ?: getString(R.string.player), 16, true).apply {
                    maxLines = 1
                }, gap = 12)
            })
            flex(video.view)
            addView(status)
            video.view.requestFocus()
        }
    }

    override fun onStart() {
        if (stopped) model.resume()
        stopped = false
        super.onStart()
    }

    override fun onPause() {
        // Do not restore an issued code on return or accept a late response.
        model.hideCode()
        model.dismissReview()
        super.onPause()
    }

    override fun onStop() {
        screens.dismissDialog()
        stopped = true
        release()
        super.onStop()
    }
}
