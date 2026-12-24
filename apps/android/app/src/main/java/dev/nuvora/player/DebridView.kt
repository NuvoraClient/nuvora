package dev.nuvora.player

import android.app.AlertDialog
import android.text.InputType
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import java.text.DateFormat
import java.util.Date

internal fun debridView(design: Design, state: Screen.Debrid, model: LibraryModel,
                        present: AlertDialog.Builder.() -> Unit): View = with(design) {
    val view = state.browser
    val actions = model.debrid
    val account = view.account
    val dir = view.directory
    val selection = view.selection
    val service = view.linking
    fun label(id: Int) = context.getString(id)
    val heading = selection?.file?.name ?: dir?.folder?.name ?: dir?.profile?.label ?:
        account?.label ?: service?.label ?: label(if (view.sections == null) R.string.debrid else R.string.cloud_all)
    val screen = column().apply {
        stack(row().apply {
            addView(button(label(R.string.back)) { model.debridBack() })
            flex(text(heading, 21, true).apply { maxLines = 2 }, gap = 14)
        }, 0)
    }
    if (state.loading) {
        with(screen) { flex(text(label(R.string.working)).apply { gravity = Gravity.CENTER }) }
        return@with screen
    }
    val body = column()
    var focus: View? = null
    fun note(value: String, prominent: Boolean = false) {
        with(body) { stack(text(value, if (prominent) 18 else 15, prominent), 4) }
    }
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
    fun files(profile: CloudProfile, items: List<CloudItem>, start: Int = 0) {
        if (items.isEmpty()) note(label(R.string.cloud_empty))
        items.forEachIndexed { index, file ->
            val size = if (file.size > 0) " · " + Formatter.formatShortFileSize(context, file.size) else ""
            val key = start + index
            action(file.name.take(300) + size, selected = view.focus == key,
                iconId = if (file.folder) R.drawable.ic_library else R.drawable.ic_movie) {
                if (file.folder) actions.browse(profile, file, key) else model.selectCloud(profile, file, key)
            }
        }
    }
    view.notice?.let {
        with(body) { stack(text(label(it)).apply {
            setTextColor(accent)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }) }
    }
    when {
        selection != null -> {
            note(selection.profile.label, true)
            note(selection.file.name)
            if (view.progress >= 1000) {
                action(context.getString(R.string.resume, DateUtils.formatElapsedTime(view.progress / 1000)), true) {
                    model.playCloud()
                }
                action(label(R.string.restart)) { model.playCloud(restart = true) }
            } else action(label(R.string.play_now), true) { model.playCloud() }
            action(label(R.string.unified_add)) { model.addVersion() }
        }
        dir != null -> {
            action(label(R.string.refresh)) { actions.page(0) }
            fun append(items:List<CloudItem>, start:Int) {
                if (items.isEmpty() && start>0) return
                files(dir.profile,items,start)
                if (items.isNotEmpty() && state.browser.directory?.page?.more==true) loadMore(body) {
                    append(model.moreCloud(state),start+items.size)
                }
            }
            append(dir.page.items,0)
        }
        view.sections != null -> {
            view.sections.forEachIndexed { i, section ->
                note(section.profile.label, true)
                if (section.error != null) note(label(section.error))
                else files(section.profile, section.items, i * 4)
                action(label(R.string.cloud_browse), selected = view.focus == i * 4 + 3) {
                    actions.browse(section.profile, focus = i * 4 + 3)
                }
            }
            action(label(R.string.refresh)) { actions.combined() }
        }
        view.code != null -> {
            note(label(R.string.cloud_code))
            note(view.code.display, true)
            action(label(R.string.cloud_approve), true) { actions.link() }
        }
        service != null -> {
            note(context.getString(R.string.cloud_link, service.label))
            val key = input(R.string.cloud_key, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, 2048)
            with(body) { stack(key) }
            val link = action(label(R.string.cloud_add), true) {
                val value = key.text.toString()
                key.submitForm(model) { actions.link(value) }
            }
            editorSequence(listOf(key),key) { link.performClick() }
            focus = key
        }
        account != null -> {
            val index = view.accounts.indexOf(account)
            note(account.plan + " · " + context.getString(R.string.addon_order, index + 1), true)
            note(account.until?.let {
                context.getString(if (it > epochSeconds()) R.string.cloud_until else R.string.cloud_ended,
                    DateFormat.getDateTimeInstance().format(Date(it * 1000)))
            } ?: label(R.string.cloud_unknown))
            if (account.enabled) {
                action(label(R.string.cloud_browse), true) { actions.browse(account) }
                action(label(R.string.cloud_check)) { actions.check() }
            }
            action(label(if (account.enabled) R.string.playlist_disable else R.string.playlist_enable)) {
                actions.edit(CloudEdit.TOGGLE)
            }
            if (index > 0) action(label(R.string.addon_up)) { actions.edit(CloudEdit.UP) }
            if (index < view.accounts.lastIndex) action(label(R.string.addon_down)) { actions.edit(CloudEdit.DOWN) }
            action(label(R.string.playlist_remove)) {
                AlertDialog.Builder(context).setMessage(context.getString(R.string.cloud_remove, account.label))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.playlist_remove) { _, _ -> actions.edit(CloudEdit.REMOVE) }.present()
            }
        }
        else -> {
            note(label(R.string.cloud_intro))
            if (view.accounts.isEmpty()) note(label(R.string.cloud_accounts_empty), true)
            else if (view.accounts.any { it.enabled }) {
                note(label(R.string.cloud_priority))
                action(label(R.string.cloud_all), true) { actions.combined() }
            }
            view.accounts.forEachIndexed { i, p ->
                val status = if (p.enabled) p.plan else label(R.string.addon_off)
                action("${i + 1}   ${p.label} · $status", selected = i == view.focus, iconId = R.drawable.ic_library) {
                    actions.manage(p)
                }
            }
            action(label(R.string.cloud_add), view.accounts.isEmpty()) {
                AlertDialog.Builder(context).setTitle(R.string.cloud_add)
                    .setItems(DebridService.entries.map { it.label }.toTypedArray()) { _, i ->
                        actions.begin(DebridService.entries[i])
                    }.setNegativeButton(android.R.string.cancel, null).present()
            }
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
