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
                       present: AlertDialog.Builder.() -> AlertDialog): View = with(design) {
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
    fun action(title: String, primary: Boolean = false, callback: () -> Unit): android.widget.Button {
        val control = button(title, primary, callback)
        with(body) { stack(control, 8) }
        if (focus == null) focus = control
        return control
    }

    // Bind long episode lists in small batches as the viewer scrolls.
    fun choices(count: Int, symbol: Int, caption: (Int) -> String, choose: (Int) -> Unit) {
        if (count == 0) return
        val group = column()
        with(body) { stack(group, 0) }
        fun batch(selected: Int, initial: Boolean) {
            val first = if (initial) 0 else selected
            val end = minOf(selected + 20, count)
            for (index in first until end) {
                val control = button(caption(index)) { choose(index) }.apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setCompoundDrawablesRelative(icon(symbol, accent, 24), null, null, null)
                    compoundDrawablePadding = dp(14)
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                }
                with(group) { stack(control, 8) }
                if (initial && index == selected) focus = control
            }
            if (end < count) group.loadAtEnd { batch(end,false) }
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
            if(preview.options().containsKey("search")) note("Enabled search catalogs receive your search terms.")
            action(label(if (view.replacing == null) R.string.addon_install else R.string.addon_replace), true, actions::install)
            action("Choose what to import") { context.addonOptions(preview) { filters,playlist -> actions.configure(preview,filters,playlist) } }
        }
        view.form -> {
            note(label(R.string.addon_trust))
            view.replacing?.let { note(context.getString(R.string.addon_same, it.name, it.origin)) }
            val url = input(R.string.addon_url, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, 4096)
            with(body) { stack(url) }
            val check = action(label(R.string.addon_check), true) {
                val address = url.text.toString()
                context.confirmHttp(address) {
                    url.submitForm(model) { actions.review(address) }
                }
            }
            action("Open publisher configuration") {
                val address=runCatching { addonAddress(url.text.toString().trim()) }.getOrNull()
                if(address==null)url.error="Enter a manifest URL"
                else context.confirmHttp(address) {
                    val uri=android.net.Uri.parse(address.removeSuffix("manifest.json")+"configure")
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,uri)) }
                        .onFailure { url.error="Configure this addon in a browser and paste the resulting manifest URL" }
                }
            }
            editorSequence(listOf(url),url) { check.performClick() }
            focus = url
        }
        video != null -> {
            val captions = view.captions
            if (captions.isNotEmpty()) action(context.getString(R.string.addon_caption,
                view.caption?.name ?: label(R.string.addon_default))) {
                fun show(title: String, rows: List<CaptionRow>) {
                    captionDialog(title, rows, present)
                }
                val groups = captionGroups(emptyList(), captions, view.caption, {}, actions::select, origins = true)
                val reset = CaptionRow(label(R.string.addon_default), view.caption == null) { actions.select(null) }
                show(label(R.string.track_subtitles), listOf(reset) + groups.map { group ->
                    val only = group.rows.singleOrNull()
                    if (only != null) CaptionRow(captionTitle(group.language) + "\n" + only.label, only.selected, only.key, only.choose)
                    else CaptionRow(group.label, group.selected) { show(captionTitle(group.language), group.rows) }
                })
            }
            if (view.streams.isEmpty()) note(label(R.string.addon_no_streams))
            choices(view.streams.size, R.drawable.ic_movie, { index ->
                val link = view.streams[index]
                listOfNotNull(link.unsupported?.let { "Unavailable · $it" },link.name+" · "+link.source.name,
                    link.detail,link.origin.takeIf { link.source.proxy==null }).joinToString("\n")
            }) { if(view.streams[it].unsupported==null)stream(view.streams[it]) }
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
            action(label(R.string.refresh)) { actions.browse(state.browser) }
            fun append(items:List<AddonItem>,start:Int) {
                val end=minOf(items.size,20)
                items.take(end).forEachIndexed { i,row ->
                    val tile = action(listOfNotNull(row.name,row.year).joinToString(" · ")) { actions.details(row) }
                    if (catalog?.standard == true && source != null) tile.setOnLongClickListener { anchor ->
                        val card = Card(if (row.type == "series") VideoKind.SHOW else VideoKind.MOVIE,
                            row.catalogId(source),row.name,row.year?.trim()?.take(4)?.let(Discovery::year))
                        anchor.indexedTitleMenu(design,model,card) { actions.details(row) }
                    }
                    if (i+start==view.focus) focus=tile
                }
                if (end<items.size) {
                    if (view.focus>=start+end) append(items.drop(end),start+end)
                    else body.loadAtEnd { append(items.drop(end),start+end) }
                } else if (catalog?.pages==true && items.isNotEmpty() && state.browser.page?.count!=0)
                    loadMore(body) { append(model.moreAddon(state),start+items.size) }
            }
            append(rows,0)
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
                        if(field.limit>1) {
                            val picks=values[field.name].orEmpty().split(",").filter { it in field.options }.toMutableSet()
                            AlertDialog.Builder(context).setTitle(hint)
                                .setMultiChoiceItems(field.options.toTypedArray(),field.options.map { it in picks }.toBooleanArray()) { dialog,i,on->
                                    val option=field.options[i]
                                    if(!on)picks.remove(option)
                                    else if(picks.size<field.limit)picks.add(option)
                                    else (dialog as AlertDialog).listView.setItemChecked(i,false)
                                }.setPositiveButton("Apply"){_,_->
                                    values[field.name]=picks.joinToString(",")
                                    picker.text=values[field.name]?.ifBlank { hint }
                                }.setNegativeButton(android.R.string.cancel,null).present()
                        } else AlertDialog.Builder(context).setTitle(hint)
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
            val browse = action(label(R.string.addon_browse), true) {
                for ((field, box) in fields) if (box != null) values[field.name] = box.text.toString()
                val input = fields.values.firstOrNull { it != null }
                if (input == null) actions.browse(view, values)
                else input.submitForm(model) { actions.browse(view, values) }
            }
            val editors = fields.values.filterNotNull()
            editorSequence(editors, focus as? KeyboardInput, android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                browse.performClick()
            }
        }
        source != null -> {
            val row = view.rows.first { it.addon == source }
            val index = view.rows.indexOf(row)
            about(source)
            action("Choose what to import") { context.addonOptions(source) { filters,playlist -> actions.configure(source,filters,playlist) } }
            note(context.getString(R.string.addon_order, index + 1) + " · " +
                context.getString(R.string.addon_last, DateFormat.getDateTimeInstance().format(Date(row.success))))
            if (row.failed) note(label(R.string.addon_network))
            if (row.enabled) {
                if (source.catalogs.isEmpty()) note(label(R.string.addon_no_catalog))
                choices(source.catalogs.size, R.drawable.ic_library, { index ->
                    val entry = source.catalogs[index]
                    "${entry.name} · ${entry.type}"
                }) { actions.choose(source.catalogs[it]) }
            }
            action(label(R.string.addon_update)) { actions.edit(AddonActions.Edit.UPDATE) }
            action(label(R.string.addon_edit)) { actions.form() }
            action(label(if (row.enabled) R.string.playlist_disable else R.string.playlist_enable)) {
                actions.edit(AddonActions.Edit.TOGGLE)
            }
            if (index > 0)
                action(label(R.string.addon_up)) { actions.edit(AddonActions.Edit.UP) }
            if (index < view.rows.lastIndex)
                action(label(R.string.addon_down)) { actions.edit(AddonActions.Edit.DOWN) }
            action(label(R.string.playlist_remove)) {
                AlertDialog.Builder(context).setMessage(context.getString(R.string.addon_remove, source.name))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.playlist_remove) { _, _ -> actions.edit(AddonActions.Edit.REMOVE) }.present()
            }
        }
        else -> {
            note(label(R.string.addon_intro))
            if (view.rows.isEmpty()) note(label(R.string.addon_empty), true)
            choices(view.rows.size, R.drawable.ic_library, { index ->
                val row = view.rows[index]
                val status = when {
                    row.enabled -> R.string.addon_on
                    else -> R.string.addon_off
                }
                val failed = if (row.failed) " · " + label(R.string.addon_warning) else ""
                "${index + 1}   ${row.addon.name} · ${label(status)}$failed\n${row.addon.origin}"
            }) { actions.manage(view.rows[it].addon) }
            if (view.rows.size < 12)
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
