package dev.nuvora.player

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class FolderBrowser(
    val member: Member, val scope: String, val roots: List<MediaFolder> = emptyList(),
    val root: MediaFolder? = null, val form: FolderKind? = null, val directory: FolderItem? = null,
    val page: FolderPage? = null, val offset: Int = 0, val previous: FolderBrowser? = null,
    val address: String = "", val user: String = "",
    val file: FolderItem? = null, val progress: Long = 0, val focus: Int = 0, val notice: Int? = null
) {
    fun home() = FolderBrowser(member, scope, roots, focus = roots.indexOf(root).coerceAtLeast(0))
    fun back() = when {
        file != null -> copy(file = null, progress = 0, notice = null)
        page != null -> previous
        form != null && root != null -> copy(form = null, address = "", user = "", notice = null)
        root != null || form != null -> home()
        else -> null
    }
}

internal class FolderActions(
    private val store: FolderStore, private val resolver: ContentResolver,
    private val current: () -> FolderBrowser?, private val show: (FolderBrowser) -> Unit,
    private val run: (FolderBrowser, Boolean, suspend ((Int) -> Unit) -> FolderBrowser) -> Unit
) {
    private var picking: FolderBrowser? = null
    fun open(view: FolderBrowser) = run(view, false) { view.home().copy(roots = store.roots(view.scope)) }

    fun manage(folder: MediaFolder) {
        val view = current() ?: return
        if (folder in view.roots) show(view.home().copy(root = folder, focus = 0))
    }

    fun begin(kind: FolderKind) {
        if (kind != FolderKind.DEVICE) current()?.let { show(it.home().copy(form = kind)) }
    }

    fun reconnect() {
        val view = current() ?: return
        val folder = view.root ?: return
        if (folder.kind == FolderKind.DEVICE) return
        run(view, false) {
            val access = store.access(view.scope, folder)
            view.copy(form = access.kind, address = access.address, user = access.user, notice = null)
        }
    }

    fun startPick(): Boolean {
        picking = current()
        return picking != null
    }

    fun finishPick(tree: Uri?) {
        val view = picking
        picking = null
        if (tree == null || view == null || view !== current()) return
        run(view, true) { report ->
            require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree))
            val access = FolderAccess(FolderKind.DEVICE, tree.toString())
            resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                scan(view, access, null, report)
            } finally { releaseUnused(access) }
        }
    }

    private fun releaseUnused(access: FolderAccess) {
        if (access.kind == FolderKind.DEVICE && !store.references(access))
            runCatching { resolver.releasePersistableUriPermission(access.address.toUri(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    fun link(address: String, user: String, password: String) {
        val view = current() ?: return
        val kind = view.form ?: return
        val access = try { networkFolder(kind, address, user, password) }
        catch (_: Exception) {
            show(view.copy(notice = R.string.folder_invalid))
            return
        }
        if (view.root != null && access.id(view.scope) != view.root.id) return
        run(view.copy(address = access.address, user = access.user), true) { report ->
            val uri = access.address.toUri()
            val label = listOfNotNull(uri.authority, uri.lastPathSegment, access.user.takeIf { it.isNotBlank() })
                .joinToString(" / ").take(256)
            scan(view, access, label, report)
        }
    }

    fun rescan() {
        val view = current() ?: return
        val folder = view.root ?: return
        run(view, true) { report -> scan(view, store.access(view.scope, folder), folder.label, report) }
    }

    private suspend fun scan(view: FolderBrowser, access: FolderAccess, label: String?,
                             report: (Int) -> Unit): FolderBrowser {
        val context = currentCoroutineContext()
        val root = access.reader(resolver).use {
            val name = if (it is DeviceFolder) it.label() else requireNotNull(label)
            store.scan(view.scope, access, name, it, { context.ensureActive() }, report)
        }
        return view.home().copy(roots = store.roots(view.scope), root = root, focus = 0)
    }

    fun remove() {
        val view = current() ?: return
        val folder = view.root ?: return
        run(view, false) {
            val access = store.access(view.scope, folder)
            store.remove(view.scope, folder)
            releaseUnused(access)
            view.home().copy(roots = store.roots(view.scope), focus = 0)
        }
    }

    fun browse(item: FolderItem? = null) {
        val view = current() ?: return
        val index = view.page?.items?.indexOf(item) ?: -1
        if (item != null && (index < 0 || !item.directory)) return
        load(view, view.copy(focus = index.coerceAtLeast(0), notice = null), item, 0)
    }

    fun page(step: Int) {
        val view = current() ?: return
        if (step > 0 && view.page?.more != true || step < 0 && view.offset == 0) return
        load(view, view.previous ?: return, view.directory, view.offset + step * FOLDER_PAGE)
    }

    private fun load(view: FolderBrowser, parent: FolderBrowser, dir: FolderItem?, offset: Int) {
        val folder = view.root ?: return
        run(view, false) {
            val page = store.page(view.scope, folder, dir?.path.orEmpty(), offset)
            view.copy(directory = dir, page = page, previous = parent, offset = offset, notice = null, focus = 0)
        }
    }

    fun select(item: FolderItem) {
        val view = current() ?: return
        val index = view.page?.items?.indexOf(item) ?: return
        if (!item.directory && index >= 0) details(view.copy(file = item, focus = index, notice = null))
    }

    fun details(view: FolderBrowser) {
        val file = view.file ?: return
        val folder = view.root ?: return
        run(view, false) { view.copy(progress = store.positions.position(file.key(view.scope, folder))) }
    }
}
