package dev.nuvora.player

import android.app.AlertDialog
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import java.text.DateFormat
import java.util.Date

internal fun addonView(design: Design, state: Screen.Addons, model: LibraryModel,
                       present: AlertDialog.Builder.() -> Unit): View = with(design) {
    val view = state.browser
    val actions = model.addons
    val catalog = view.catalog
    val source = view.source
    val item = view.item
    val video = view.video
    val preview = view.preview
    fun label(id: Int) = context.getString(id)
    val heading = video?.name ?: item?.name ?: catalog?.name ?: source?.name ?: preview?.name ?: label(R.string.addons)
    val body = column()
    var focus: View? = null
    fun note(value: String, prominent: Boolean = false) {
        with(body) { stack(text(value, if (prominent) 18 else 15, prominent), 4) }
    }
    fun action(title: String, primary: Boolean = false, callback: () -> Unit) {
        val control = button(title, primary, callback)
        with(body) { stack(control, 8) }
        if (focus == null) focus = control
    }

    // Only inflate one short batch, even for long episode lists and catalogs.
    fun choices(count: Int, symbol: Int, caption: (Int) -> String, choose: (Int) -> Unit) {
        if (count == 0) return
        val group = column()
        with(body) { stack(group, 0) }
        fun batch(selected: Int, initial: Boolean) {
            group.removeAllViews()
            val first = selected / 20 * 20
            val end = minOf(first + 20, count)
            for (index in first until end) {
                val control = button(caption(index)) { choose(index) }.apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setCompoundDrawablesRelative(icon(symbol, accent, 24), null, null, null)
                    compoundDrawablePadding = dp(14)
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                }
                with(group) { stack(control, 8) }
                if (index == selected) {
                    if (initial) focus = control
                    else control.post { control.requestFocusFromTouch() }
                }
            }
            if (count > 20) with(group) {
                stack(row().apply {
                    if (first > 0) flex(button(label(R.string.previous)) { batch(first - 20, false) })
                    flex(text("${first + 1}–$end / $count", 14).apply { gravity = Gravity.CENTER })
                    if (end < count) flex(button(label(R.string.next)) { batch(end, false) })
                })
            }
        }
        batch(view.focus.coerceIn(0, count - 1), true)
    }

    fun about(addon: Addon) {
        if (addon in view.active) addon.logo?.let { url ->
            val image = ProgrammeArtwork(design) {
                try { downloadArtwork(url) } catch (_: Exception) { null }
            }
            body.addView(image, LinearLayout.LayoutParams(dp(96), dp(64)))
        }
        note(listOfNotNull(addon.origin, addon.version, addon.author).joinToString(" · "), true)
        addon.description?.let { note(it) }
        note(addon.resources.map { it.name }.distinct().joinToString("  ·  "))
    }

    fun stream(link: AddonLink) {
        if (view.progress < 1000) model.playAddon(link)
        else AlertDialog.Builder(context).setTitle(link.name).setItems(arrayOf(
            context.getString(R.string.resume, DateUtils.formatElapsedTime(view.progress / 1000)),
            label(R.string.restart))) { _, index -> model.playAddon(link, index == 1) }
            .setNegativeButton(android.R.string.cancel, null).present()
    }

    val screen = column().apply {
        stack(row().apply {
            addView(button(label(R.string.back)) { model.addonBack() })
            flex(text(heading, 21, true).apply { maxLines = 2 }, gap = 14)
        }, 0)
    }
    if (state.loading) {
        with(screen) { flex(text(label(R.string.working)).apply { gravity = Gravity.CENTER }) }
        return@with screen
    }
    view.notice?.let {
        with(body) { stack(text(label(it)).apply {
            setTextColor(accent)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }) }
    }
    if (view.issues.isNotEmpty()) note(context.getString(R.string.addon_partial, view.issues.joinToString(", ")))
    when {
        preview != null -> {
            about(preview)
            note(label(R.string.addon_intro))
            action(label(if (view.replacing == null) R.string.addon_install else R.string.addon_replace), true, actions::install)
        }
        view.form -> {
            note(label(R.string.addon_trust))
            view.replacing?.let { note(context.getString(R.string.addon_same, it.name, it.origin)) }
            val url = input(R.string.addon_url, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, 4096)
            with(body) { stack(url) }
            action(label(R.string.addon_check), true) {
                val address = url.text.toString()
                url.text.clear()
                actions.review(address)
            }
            focus = url
        }
        video != null -> {
            val captions = view.captions
            if (captions.isNotEmpty()) action(context.getString(R.string.addon_caption,
                view.caption?.name ?: label(R.string.addon_default))) {
                val options = listOf(label(R.string.addon_default)) + captions.map {
                    "${it.name} · ${it.source.name}\n${it.origin}"
                }
                AlertDialog.Builder(context).setTitle(heading).setItems(options.toTypedArray()) { _, index ->
                    actions.select(captions.getOrNull(index - 1))
                }.setNegativeButton(android.R.string.cancel, null).present()
            }
            if (view.streams.isEmpty()) note(label(R.string.addon_no_streams))
            choices(view.streams.size, R.drawable.ic_movie, { index ->
                val link = view.streams[index]
                "${link.name} · ${link.source.name}\n${link.origin}"
            }) { stream(view.streams[it]) }
            action(label(R.string.refresh)) { actions.resolve(video) }
            if (item?.type in listOf("movie","series")) action(label(R.string.unified_add)) { model.addVersion() }
        }
        item != null -> {
            item.year?.let { note(it, true) }
            item.description?.let { note(it) }
            if (item.videos.isEmpty()) action(label(R.string.addon_sources), true) {
                actions.resolve(AddonVideo(item.id, item.name))
            }
            else choices(item.videos.size, R.drawable.ic_episode, { item.videos[it].name }) {
                actions.resolve(item.videos[it])
            }
            view.page?.rows?.find { it.id == item.id }?.let { row ->
                action(label(R.string.refresh)) { actions.details(row) }
            }
        }
        view.page != null -> {
            val rows = view.page.rows
            if (rows.isEmpty()) note(label(R.string.addon_none))
            choices(rows.size, R.drawable.ic_movie, { i ->
                listOfNotNull(rows[i].name, rows[i].year).joinToString(" · ")
            }) { actions.details(rows[it]) }
            if (view.offsets.size > 1) action(label(R.string.previous)) { actions.browse(view, step = -1) }
            if (catalog?.pages == true && rows.isNotEmpty())
                action(label(R.string.next)) { actions.browse(view, step = 1) }
            action(label(R.string.refresh)) { actions.browse(view) }
        }
        catalog != null -> {
            val values = view.filters.toMutableMap()
            val fields = catalog.extra.filter { it.name != "skip" }.associateWith { field ->
                val hint = field.name + if (field.required) " *" else ""
                note(hint)
                if (field.options.isEmpty()) {
                    val box = input(R.string.search)
                    box.hint = hint
                    box.setText(values[field.name])
                    with(body) { stack(box) }
                    if (focus == null) focus = box
                    box
                } else {
                    val options = if (field.required) field.options else listOf("") + field.options
                    val picker = button(values[field.name] ?: hint) {}
                    picker.setOnClickListener {
                        AlertDialog.Builder(context).setTitle(hint)
                            .setItems(options.map { it.ifBlank { "—" } }.toTypedArray()) { _, i ->
                                values[field.name] = options[i]
                                picker.text = options[i].ifBlank { hint }
                            }.setNegativeButton(android.R.string.cancel, null).present()
                    }
                    with(body) { stack(picker) }
                    if (focus == null) focus = picker
                    null
                }
            }
            action(label(R.string.addon_browse), true) {
                for ((field, box) in fields) if (box != null) values[field.name] = box.text.toString()
                actions.browse(view, values)
            }
        }
        source != null -> {
            val row = view.rows.first { it.addon == source }
            val index = view.rows.indexOf(row)
            val allowed = view.policy.permits(source.origin)
            about(source)
            note(context.getString(R.string.addon_order, index + 1) + " · " +
                context.getString(R.string.addon_last, DateFormat.getDateTimeInstance().format(Date(row.success))))
            if (row.managed) note(label(R.string.addon_required))
            if (!allowed) note(label(R.string.addon_blocked))
            if (row.failed) note(label(R.string.addon_network))
            if (allowed && row.enabled) {
                if (source.catalogs.isEmpty()) note(label(R.string.addon_no_catalog))
                choices(source.catalogs.size, R.drawable.ic_library, { index ->
                    val entry = source.catalogs[index]
                    "${entry.name} · ${entry.type}"
                }) { actions.choose(source.catalogs[it]) }
            }
            if (allowed) action(label(R.string.addon_update)) { actions.edit(AddonActions.Edit.UPDATE) }
            if (!row.managed) {
                if (allowed) action(label(R.string.addon_edit)) { actions.form() }
                if (allowed) action(label(if (row.enabled) R.string.playlist_disable else R.string.playlist_enable)) {
                    actions.edit(AddonActions.Edit.TOGGLE)
                }
                if (view.rows.getOrNull(index - 1)?.managed == false)
                    action(label(R.string.addon_up)) { actions.edit(AddonActions.Edit.UP) }
                if (index < view.rows.lastIndex)
                    action(label(R.string.addon_down)) { actions.edit(AddonActions.Edit.DOWN) }
                action(label(R.string.playlist_remove)) {
                    AlertDialog.Builder(context).setMessage(context.getString(R.string.addon_remove, source.name))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.playlist_remove) { _, _ -> actions.edit(AddonActions.Edit.REMOVE) }.present()
                }
            }
        }
        else -> {
            note(label(R.string.addon_intro))
            if (view.rows.isEmpty()) note(label(R.string.addon_empty), true)
            for (address in view.missing) note(context.getString(R.string.addon_missing, addonOrigin(address)))
            choices(view.rows.size, R.drawable.ic_library, { index ->
                val row = view.rows[index]
                val status = when {
                    !view.policy.permits(row.addon.origin) -> R.string.addon_blocked
                    row.managed -> R.string.addon_required
                    row.enabled -> R.string.addon_on
                    else -> R.string.addon_off
                }
                val failed = if (row.failed) " · " + label(R.string.addon_warning) else ""
                "${index + 1}   ${row.addon.name} · ${label(status)}$failed\n${row.addon.origin}"
            }) { actions.manage(view.rows[it].addon) }
            if (view.rows.count { !it.managed } < 12 && (view.policy.personal || view.policy.rules.containsValue("allowed")))
                action(label(R.string.addon_enter), true) { actions.form() }
            action(label(R.string.refresh)) { actions.open(view.root()) }
            action(label(R.string.addon_clear)) {
                AlertDialog.Builder(context).setMessage(R.string.addon_clear_prompt)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.addon_clear) { _, _ -> actions.clear() }.present()
            }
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
