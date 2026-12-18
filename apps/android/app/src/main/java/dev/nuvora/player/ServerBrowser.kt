package dev.nuvora.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive

internal data class ServerBrowser(
    val member: Member, val scope: String, val accounts: List<ServerAccount> = emptyList(),
    val account: ServerAccount? = null, val libraries: List<ServerLibrary> = emptyList(),
    val library: ServerLibrary? = null, val page: Int = 0, val rows: ServerPage? = null,
    val selected: String? = null, val system: MediaSystem? = null, val address: String = "",
    val nearby: List<NearbyServer> = emptyList(), val pin: PlexPin? = null,
    val plex: List<ServerAccount> = emptyList(), val notice: Int? = null
) {
    fun root() = ServerBrowser(member, scope, accounts)
    fun back(): ServerBrowser? = when {
        library != null -> copy(library = null, rows = null, selected = null, page = 0, notice = null)
        account != null || system != null -> root()
        else -> null
    }
    fun denied() = root().copy(notice = R.string.media_denied)
    fun refresh(): ServerBrowser {
        if (account == null) return copy(notice = null)
        val available = account.api.libraries()
        val current = library?.let { row -> available.find { it.id == row.id } ?: throw MediaDenied() }
        return copy(libraries = available, library = current, notice = null,
            rows = current?.let { account.api.page(it, page) })
    }
}

internal class ServerBrowserActions(
    private val store: ServerAccounts, private val io: CoroutineDispatcher,
    private val current: () -> ServerBrowser?, private val show: (ServerBrowser) -> Unit,
    private val run: (ServerBrowser, suspend () -> Screen) -> Unit
) {
    fun open(root: ServerBrowser) = load(root) { root.copy(accounts = store.read(root.scope)) }

    private fun load(back: ServerBrowser, get: CoroutineScope.() -> ServerBrowser) {
        run(back) {
            val result = try {
                withContext(io) { get() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: MediaDenied) {
                back.denied()
            } catch (_: Exception) {
                back.copy(notice = R.string.media_failed)
            }
            Screen.Servers(result)
        }
    }

    fun add(system: MediaSystem) {
        val root = current() ?: return
        show(root.root().copy(system = system))
    }

    fun discover() {
        val form = current() ?: return
        val system = form.system ?: return
        load(form) {
            if (system != MediaSystem.PLEX) {
                val nearby = discoverLocal(system)
                form.copy(nearby = nearby, notice = if (nearby.isEmpty()) R.string.media_none else null)
            } else if (form.pin == null) form.copy(pin = PlexPin.create(), notice = null)
            else {
                val choices = form.pin.servers()
                form.copy(plex = choices, notice = if (choices.isEmpty()) R.string.plex_empty else null)
            }
        }
    }

    fun choose(server: NearbyServer) {
        val form = current() ?: return
        if (server in form.nearby) show(form.copy(address = server.address, nearby = emptyList(), notice = null))
    }

    fun login(address: String, name: String, password: String) {
        val form = current() ?: return
        val system = form.system ?: return
        link(form) { authenticateServer(system, address, name, password) }
    }

    fun select(account: ServerAccount) {
        val view = current() ?: return
        if (account in view.plex) link(view) { account }
        else if (account in view.accounts) load(view) { view.root().copy(account = account).refresh() }
    }

    private fun link(form: ServerBrowser, login: () -> ServerAccount) {
        load(form) {
            val account = login()
            val opened = form.root().copy(account = account).refresh()
            ensureActive()
            val accounts = store.read(form.scope).filterNot {
                it.system == account.system && it.origin == account.origin && it.user == account.user &&
                    (it.system != MediaSystem.PLEX || it.token == account.token)
            } + account
            store.save(form.scope, accounts)
            opened.copy(accounts = accounts)
        }
    }

    fun remove(account: ServerAccount) {
        val view = current() ?: return
        if (account !in view.accounts) return
        load(view) {
            val rows = store.read(view.scope).filterNot { it.device == account.device && it.origin == account.origin }
            store.save(view.scope, rows)
            view.root().copy(accounts = rows)
        }
    }

    fun refresh() {
        val view = current() ?: return
        if (view.account == null) open(view.root()) else load(view) { view.refresh() }
    }

    fun browse(library: ServerLibrary, page: Int = 0) {
        val view = current() ?: return
        if (library !in view.libraries || page < 0) return
        load(view) { view.copy(library = library, page = page, selected = null).refresh() }
    }
}
