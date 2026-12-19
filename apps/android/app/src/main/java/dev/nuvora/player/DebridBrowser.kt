package dev.nuvora.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class CloudEdit { TOGGLE, UP, DOWN, REMOVE }
internal data class CloudSection(val profile: CloudProfile, val items: List<CloudItem>, val error: Int? = null)
internal data class CloudDirectory(val profile: CloudProfile, val folder: CloudItem?, val page: CloudPage,
    val offset: Int, val parent: DebridBrowser)
internal data class DebridBrowser(
    val member: Member, val scope: String, val accounts: List<CloudProfile> = emptyList(),
    val linking: DebridService? = null, val code: RealCode? = null,
    val account: CloudProfile? = null, val sections: List<CloudSection>? = null,
    val selection: CloudSelection? = null, val progress: Long = 0,
    val directory: CloudDirectory? = null, val focus: Int = 0, val notice: Int? = null,
    val depth: Int = 0
) {
    fun root(selected: CloudProfile? = account) = DebridBrowser(member, scope, accounts,
        focus = accounts.indexOf(selected).coerceAtLeast(0))
    fun back() = when {
        selection != null -> copy(selection = null, progress = 0, notice = null)
        directory != null -> directory.parent
        account != null || linking != null || sections != null -> root()
        else -> null
    }
    fun contains(profile: CloudProfile, item: CloudItem) = profile.enabled &&
        (directory?.profile == profile && item in directory.page.items ||
            sections?.any { it.profile == profile && item in it.items } == true)
}

internal class DebridActions(
    private val store: DebridStore, private val transport: DebridTransport,
    private val current: () -> DebridBrowser?, private val show: (DebridBrowser) -> Unit,
    private val run: (DebridBrowser, suspend () -> DebridBrowser) -> Unit
) {
    private val workers = Dispatchers.IO.limitedParallelism(3)

    fun open(view: DebridBrowser) {
        run(view) { view.root().copy(accounts = store.profiles(view.scope)) }
    }

    fun begin(service: DebridService) {
        val view = current()?.root() ?: return
        val form = view.copy(linking = service)
        if (service == DebridService.REAL) run(view) { form.copy(code = transport.start()) }
        else show(form)
    }

    fun link(input: String = "") {
        val view = current() ?: return
        val service = view.linking ?: return
        run(view) {
            val token = if (service == DebridService.REAL) transport.exchange(requireNotNull(view.code))
                else CloudToken(input.trim())
            val profile = DebridApi(service, token, transport).profile()
            currentCoroutineContext().ensureActive()
            store.link(view.scope, profile, token)
            val rows = store.profiles(view.scope)
            view.root().copy(accounts = rows, account = rows.single { it.matches(profile) }, focus = 0)
        }
    }

    fun manage(profile: CloudProfile) {
        val view = current() ?: return
        if (profile in view.accounts) show(view.root().copy(account = profile, focus = 0))
    }

    fun edit(action: CloudEdit) {
        val view = current() ?: return
        val profile = view.account ?: return
        run(view) {
            store.edit(view.scope, view.accounts, profile, action)
            val rows = store.profiles(view.scope)
            view.root().copy(accounts = rows, account = rows.find { it.matches(profile) }, focus = 0)
        }
    }

    fun check() {
        val view = current() ?: return
        val profile = view.account ?: return
        run(view) {
            store.api(view.scope, profile, transport)
            val rows = store.profiles(view.scope)
            view.copy(accounts = rows, account = rows.single { it.matches(profile) }, notice = R.string.cloud_checked)
        }
    }

    fun combined() {
        val view = current() ?: return
        run(view) {
            val sections = coroutineScope {
                view.accounts.filter { it.enabled }.map { p -> async(workers) {
                    try {
                        val page = store.api(view.scope, p, transport).page(null, 0)
                        CloudSection(p, page.items.take(3))
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { CloudSection(p, emptyList(), e.cloudNotice()) }
                } }.awaitAll()
            }
            view.root().copy(sections = sections, focus = 0)
        }
    }

    fun browse(profile: CloudProfile, folder: CloudItem? = null, focus: Int = 0) {
        val view = current() ?: return
        if (profile !in view.accounts || !profile.enabled ||
            folder != null && (!folder.folder || !view.contains(profile, folder))) return
        load(view, view.copy(notice = null, focus = focus), profile, folder, 0)
    }

    fun page(step: Int) {
        val view = current() ?: return
        val dir = view.directory ?: return
        load(view, dir.parent, dir.profile, dir.folder, if (step==0) 0 else dir.offset + step * CLOUD_PAGE)
    }

    private fun load(view: DebridBrowser, parent: DebridBrowser, profile: CloudProfile, folder: CloudItem?, offset: Int) {
        run(view) {
            require(parent.depth < 32)
            val page = store.api(view.scope, profile, transport).page(folder?.id, offset)
            view.root().copy(directory = CloudDirectory(profile, folder, page, offset, parent),
                depth = parent.depth + 1, focus = 0)
        }
    }
}

internal data class CloudSelection(val profile: CloudProfile, val file: CloudItem)
