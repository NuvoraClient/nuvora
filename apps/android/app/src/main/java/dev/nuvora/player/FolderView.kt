package dev.nuvora.player

import android.app.AlertDialog
import android.text.InputType
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.doOnDetach
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

internal fun folderView(design: Design, state: Screen.Folders, model: LibraryModel, choose: () -> Unit,
                        present: AlertDialog.Builder.() -> Unit): View = with(design) {
    val view = state.browser
    val actions = model.folders
    val folder = view.root
    val file = view.file
    fun label(id: Int) = context.getString(id)
    fun kind(type: FolderKind) = label(when (type) {
        FolderKind.SMB -> R.string.folder_smb
        FolderKind.DAV -> R.string.folder_dav
        FolderKind.DEVICE -> R.string.folder_device
    })
    val title = file?.name ?: view.directory?.name ?: view.form?.let(::kind) ?: folder?.label ?: label(R.string.folders)
    val screen = column().apply {
        stack(row().apply {
            addView(button(label(if (state.loading) android.R.string.cancel else R.string.back)) { model.folderBack() })
            flex(text(title, 21, true).apply { maxLines = 2 }, gap = 14)
        }, 0)
    }
    if (state.loading) {
        val message = text(label(R.string.working)).apply { gravity = Gravity.CENTER }
        with(screen) { flex(message) }
        val observer = (context as? LifecycleOwner)?.lifecycleScope?.launch {
            state.scanned.collect { if (it != null) message.text = context.getString(R.string.folder_scanning, it) }
        }
        message.doOnDetach { observer?.cancel() }
        return@with screen
    }
    val body = column()
    var focus: View? = null
    fun note(value: String) = with(body) { stack(text(value, 15), 6) }
    fun action(title: String, primary: Boolean = false, selected: Boolean = false, iconId: Int? = null,
               callback: () -> Unit): android.widget.Button {
        val control = button(title, primary, callback)
        if (iconId != null) with(control) {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setCompoundDrawablesRelative(icon(iconId, accent, 24), null, null, null)
            compoundDrawablePadding = dp(14)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        with(body) { stack(control, 8) }
        if (focus == null || selected) focus = control
        return control
    }
    view.notice?.let {
        with(body) { stack(text(label(it)).apply {
            setTextColor(accent)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }) }
    }
    when {
        file != null && folder != null -> {
            note(folder.label)
            if (file.size > 0) note(Formatter.formatFileSize(context, file.size))
            if (view.progress >= 1000) {
                action(context.getString(R.string.resume, DateUtils.formatElapsedTime(view.progress / 1000)), true) {
                    model.playFile()
                }
                action(label(R.string.restart)) { model.playFile(restart = true) }
            } else action(label(R.string.play_now), true) { model.playFile() }
        }
        view.page != null -> {
            if (view.page.items.isEmpty()) note(label(R.string.folder_empty))
            fun append(items: List<FolderItem>, start: Int) {
                items.forEachIndexed { index, item ->
                    val size = if (item.directory || item.size <= 0) "" else " · " + Formatter.formatShortFileSize(context, item.size)
                    action(item.name.take(300) + size, selected = start + index == view.focus,
                        iconId = if (item.directory) R.drawable.ic_library else R.drawable.ic_movie) {
                        if (item.directory) actions.browse(item) else actions.select(item)
                    }
                }
                if (items.isNotEmpty() && state.browser.page?.more == true) loadMore(body) {
                    append(model.moreFolder(state),start+items.size)
                }
            }
            append(view.page.items,0)
        }
        folder != null && view.form == null -> {
            note(kind(folder.kind) + " · " + context.getString(R.string.folder_count, folder.count))
            if (folder.count == 0) note(label(R.string.folder_empty))
            action(label(R.string.folder_browse), true) { actions.browse() }
            action(label(R.string.folder_rescan)) { actions.rescan() }
            if (folder.kind != FolderKind.DEVICE)
                action(label(R.string.folder_relink)) { actions.reconnect() }
            action(label(R.string.playlist_remove)) {
                AlertDialog.Builder(context).setMessage(context.getString(R.string.folder_remove, folder.label))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.playlist_remove) { _, _ -> actions.remove() }.present()
            }
            if (folder.kind == FolderKind.DEVICE) note(label(R.string.folder_restore))
        }
        view.form != null -> {
            val smb = view.form == FolderKind.SMB
            note(label(if (smb) R.string.folder_smb_hint else R.string.folder_dav_hint))
            val address = input(if (smb) R.string.folder_share else R.string.folder_url,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, 2048)
            address.setText(view.address)
            val user = input(R.string.username).apply { setText(view.user) }
            if (folder != null) {
                address.isEnabled = false
                user.isEnabled = false
            }
            val password = input(R.string.password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, 1024)
            with(body) {
                stack(address)
                stack(user)
                stack(password)
            }
            val scan = action(label(R.string.folder_scan), true) {
                val secret = password.text.toString()
                context.confirmHttp(address.text.toString()) {
                    password.submitForm(model) { actions.link(address.text.toString(), user.text.toString(), secret) }
                }
            }
            val initial = if (view.address.isEmpty()) address else password
            editorSequence(listOf(address,user,password).filter { it.isEnabled },initial) { scan.performClick() }
            focus = initial
        }
        else -> {
            note(label(R.string.folder_intro))
            if (view.roots.isEmpty()) note(label(R.string.folder_none))
            view.roots.forEachIndexed { index, root ->
                action(root.label + " · " + kind(root.kind), selected = index == view.focus,
                    iconId = R.drawable.ic_library) { actions.manage(root) }
            }
            action(label(R.string.folder_device), view.roots.isEmpty(), callback = choose)
            if(view.scope.offlineScope())action(label(R.string.folder_smb)) { actions.begin(FolderKind.SMB) }
            if(view.scope.offlineScope())action(label(R.string.folder_dav)) { actions.begin(FolderKind.DAV) }
            action(label(R.string.refresh)) { actions.open(view) }
        }
    }
    val panel = scroll(body)
    if (wide) screen.addView(panel, LinearLayout.LayoutParams(dp(620).coerceAtMost(
        context.resources.displayMetrics.widthPixels - dp(80)), 0, 1f).apply { gravity = Gravity.CENTER_HORIZONTAL })
    else with(screen) { flex(panel) }
    if (tv) focus?.let { target -> target.post {
        if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
    } }
    screen
}
