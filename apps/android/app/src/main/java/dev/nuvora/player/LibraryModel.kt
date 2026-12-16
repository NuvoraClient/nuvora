package dev.nuvora.player

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data class Welcome(val message: Int? = null) : Screen
    data object Working : Screen
    data object Importing : Screen
    data class Imported(val result: ImportSummary) : Screen
    data class Problem(val message: Int) : Screen
    data class Home(val member: Member, val shelves: Shelves, val origin: String) : Screen
    data class Library(
        val member: Member, val page: Page, val filter: Filter, val pageNumber: Int, val origin: String
    ) : Screen
    data class Devices(
        val member: Member, val rows: List<Device>, val notice: Int? = null, val focusId: Int? = null
    ) : Screen
    data object CheckingCode : Screen
    class ConfirmPair(val origin: String, val username: String, val code: String) : Screen
    class Issuing(val previous: Devices) : Screen
    class Pairing(val previous: Devices, val origin: String, val code: String, val deadline: Long) : Screen
    class Playing(val stream: Stream, val title: Title?, val restart: Boolean = false) : Screen
}

// Calls are serialized on the same IO lane as navigation and session changes.
// Stop on an ambiguous write rather than retrying a stale revision.
class ProgressWriter(initial: Position, private val send: (Position) -> Position) {
    private var saved = initial
    private var stopped = false

    fun record(seconds: Double) {
        if (stopped || !seconds.isFinite() || seconds < 0 || seconds == saved.seconds) return
        try {
            saved = send(saved.copy(seconds = seconds))
        } catch (e: Exception) {
            stopped = true
            throw e
        }
    }
}

class LibraryModel @JvmOverloads constructor(
    application: Application,
    private val store: SessionStore = SessionStore(application)
) : AndroidViewModel(application) {
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val state = MutableStateFlow<Screen>(Screen.Working)
    val screen = state.asStateFlow()
    private var client: Connect? = null
    private var progress: ProgressWriter? = null
    private var activeStream: Stream? = null
    private var action: Job? = null
    private var checking = false
    private var picker: Connect? = null
    private var atHome = true
    var homeFocus: String? = null
    var homeOffset = 0
    var focusSearch = false
    private var filter = Filter()
    private val cursors = mutableListOf<Int>()
    var selection = 0
    var topRow = 0
    var topOffset = 0
    var localPosition = 0L

    init {
        viewModelScope.launch {
            val session = try {
                withContext(io) { store.restore() }
            } catch (_: Exception) {
                state.value = Screen.Welcome(R.string.storage_error)
                return@launch
            }
            if (session == null) state.value = Screen.Welcome()
            else {
                client = Connect(session, store::save)
                reload()
            }
        }
    }

    private fun reset() {
        activeStream = null
        client = null
        atHome = true
        homeFocus = null
        homeOffset = 0
        focusSearch = false
        picker = null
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
        progress = null
        if (error is SessionStorageError || (error is ServerError && error.status == 401)) {
            val hadSession = client != null
            reset()
            withContext(io) { store.clear() }
            state.value = Screen.Welcome(when {
                error is SessionStorageError -> R.string.storage_error
                hadSession -> R.string.expired
                else -> R.string.credentials_error
            })
            return
        }
        val message = when {
            error is ServerError && error.status == 413 -> R.string.too_large
            error is ServerError && error.status == 422 -> R.string.invalid_playlist
            error is UnsupportedStream -> R.string.invalid
            error is ServerError && error.status == 409 && client == null -> R.string.device_limit
            error is ServerError && error.status == 409 -> R.string.conflict
            error is ServerError && error.status == 429 -> R.string.throttled
            error is ServerError && error.status == 403 -> R.string.denied
            state.value is Screen.Importing -> R.string.import_failed
            else -> R.string.unavailable
        }
        state.value = if (client == null) Screen.Welcome(message) else Screen.Problem(message)
    }

    private fun runAction(pending: Screen = Screen.Working, block: suspend () -> Screen) {
        action?.cancel()
        state.value = pending
        action = viewModelScope.launch {
            try {
                state.value = block()
            } catch (e: Exception) {
                ensureActive()
                handle(e)
            }
        }
    }

    fun previewPair(origin: String, code: String) {
        if (client != null || state.value !is Screen.Welcome) return
        runAction(Screen.CheckingCode) {
            val username = withContext(io) { Connect.preview(origin, code) }
            Screen.ConfirmPair(origin, username, code)
        }
    }

    fun confirmPair(review: Screen.ConfirmPair) {
        if (client != null || state.value !== review) return
        authenticate {
            val id = installation(getApplication(), review.origin)
            Connect.pair(review.origin, review.code, id, review.username)
        }
    }

    fun dismissReview() {
        if (state.value is Screen.ConfirmPair || state.value === Screen.CheckingCode) {
            action?.cancel()
            state.value = Screen.Welcome()
        }
    }

    fun authenticate(login: () -> Connect) = runAction {
        val connected = withContext(io) { login() }
        try {
            withContext(io) { store.save(connected.session) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            withContext(io) { runCatching { connected.logout() } }
            return@runAction Screen.Welcome(R.string.storage_error)
        }
        val stored = Connect(connected.session, store::save)
        client = stored
        load(stored)
    }

    fun disconnect() {
        val connected = client ?: return
        reset()
        runAction {
            val revoked = withContext(io) {
                store.clear()
                runCatching { connected.logout() }.isSuccess
            }
            Screen.Welcome(if (revoked) null else R.string.local_logout)
        }
    }

    private suspend fun load(api: Connect): Screen {
        val request = filter
        val number = cursors.size + 1
        val home = atHome
        return withContext(io) {
            val member = api.me()
            if (home) Screen.Home(member, api.home(), api.session.origin)
            else Screen.Library(member, api.library(request), request, number, api.session.origin)
        }
    }

    fun home() {
        atHome = true
        focusSearch = false
        reload()
    }

    fun reload() {
        activeStream?.let(::releasePlayback)
        progress = null
        val api = client
        if (api == null) state.value = Screen.Welcome()
        else runAction { load(api) }
    }

    // A result from a previous login must never be sent to a different server.
    fun startPick(): String? {
        val member = when (val visible = state.value) {
            is Screen.Home -> visible.member
            is Screen.Library -> visible.member
            else -> return null
        }
        if (!member.canImport || picker != null) return null
        picker = client
        return picker?.session?.origin
    }

    fun finishPick(open: (() -> InputStream?)?) {
        val api = picker ?: return
        picker = null
        if (api !== client) return
        if (open == null) {
            reload()
            return
        }
        runAction(Screen.Importing) {
            val result = withContext(io) {
                if (!api.me().canImport) throw ServerError(403)
                ensureActive()
                requireNotNull(open()).use { input -> api.importPlaylist(input) { ensureActive() } }
            }
            filter = Filter()
            cursors.clear()
            resetFocus()
            Screen.Imported(result)
        }
    }

    fun cancelImport() {
        if (state.value !is Screen.Importing) return
        action?.cancel()
        state.value = Screen.Problem(R.string.import_cancelled)
    }

    fun search(kind: String, query: String, focusField: Boolean = false) {
        atHome = false
        focusSearch = focusField
        cursors.clear()
        filter = Filter(kind, query.trim())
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

    fun favorite(item: Title) = update { it.favorite(item.id, !item.favorite) }
    fun theme(value: String?, device: Boolean) = update { it.setTheme(value, device) }

    private fun update(change: (Connect) -> Unit) {
        val api = client ?: return
        runAction {
            withContext(io) { change(api) }
            load(api)
        }
    }

    fun issueCode() {
        val api = client ?: return
        val previous = when (val visible = state.value) {
            is Screen.Devices -> visible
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
        if (device != null && (state.value as? Screen.Devices)?.rows?.contains(device) != true) return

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
        if (client != null) return
        localPosition = 0L
        state.value = Screen.Playing(Stream(playbackUrl(url), Position(0.0, 0)), null)
    }

    fun releasePlayback(stream: Stream) {
        if (activeStream !== stream) return
        activeStream = null
        val api = client ?: return
        val id = stream.playbackId ?: return
        // Queue before the next start. Lost releases expire on the server.
        viewModelScope.launch(io) { runCatching { api.releasePlayback(id) } }
    }

    fun play(item: Title, restart: Boolean = false) {
        if (restart && !item.canRestart) return
        val api = client ?: return
        activeStream?.let(::releasePlayback)
        runAction {
            val stream = try {
                withContext(io) { api.stream(item.id) }
            } catch (e: ServerError) {
                if (e.status == 409) return@runAction Screen.Problem(R.string.playback_limit)
                throw e
            }
            activeStream = stream
            if (restart && stream.position.revision != item.revision) {
                releasePlayback(stream)
                return@runAction Screen.Problem(R.string.conflict)
            }
            progress = if (item.canResume) ProgressWriter(stream.position) { api.save(item.id, it) } else null
            Screen.Playing(stream, item, restart)
        }
    }

    fun checkpoint(milliseconds: Long) {
        val writer = progress ?: return
        viewModelScope.launch {
            try {
                withContext(io) { writer.record(milliseconds / 1000.0) }
            } catch (e: Exception) {
                if (progress === writer) handle(e)
            }
        }
    }

    fun resume() {
        if (picker != null) return
        when (val visible = state.value) {
            is Screen.Playing -> visible.title?.let { play(it) }
            is Screen.Library, is Screen.Home -> reload()
            is Screen.Devices -> devices()
            else -> Unit
        }
    }

    fun verifySession() {
        val api = client ?: return
        val visible = state.value
        if (checking) return
        if (visible !is Screen.Home && visible !is Screen.Library && visible !is Screen.Playing &&
            visible !is Screen.Devices && visible !is Screen.Pairing) return
        val stream = activeStream
        val playbackId = stream?.playbackId
        checking = true
        viewModelScope.launch {
            try {
                if (visible is Screen.Pairing) {
                    val remaining = withContext(io) { api.remaining(visible.code) }
                    if (state.value === visible && remaining <= 0) hideCode(R.string.code_inactive)
                    return@launch
                }
                if (playbackId != null) {
                    withContext(io) { api.renewPlayback(playbackId) }
                    return@launch
                }
                val current = withContext(io) { api.me() }
                if (state.value === visible) state.value = when (visible) {
                    is Screen.Home -> visible.copy(member = current)
                    is Screen.Library -> visible.copy(member = current)
                    is Screen.Devices -> visible.copy(member = current)
                    else -> visible
                }
            } catch (e: Exception) {
                if (state.value !== visible || activeStream !== stream) return@launch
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
