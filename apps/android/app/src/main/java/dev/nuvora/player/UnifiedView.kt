package dev.nuvora.player

import android.text.InputType
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.doOnDetach
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

internal fun unifiedView(design: Design, state: Screen.Unified, model: LibraryModel): View = with(design) {
    val view = state.browser
    val current = view.versions.firstOrNull()
    val edit = view.editing
    fun label(id: Int) = context.getString(id)
    val heading = when {
        view.settings -> label(R.string.metadata_settings)
        edit != null -> label(R.string.unified_edit)
        view.discovery != null -> view.discovery.heading(context)
        else -> label(R.string.unified)
    }
    val screen = column().apply {
        stack(browseHeader(heading,{ model.unifiedBack() },
            if (state.loading) android.R.string.cancel else R.string.back,
            if (state.loading) R.drawable.ic_close else R.drawable.ic_back),0)
    }
    if (state.loading) {
        val message = text(label(R.string.working)).apply { gravity = Gravity.CENTER }
        with(screen) { flex(message) }
        val observer = (context as? LifecycleOwner)?.lifecycleScope?.launch {
            state.scanned.collect { if (it != null) message.text = context.getString(R.string.unified_count, it) }
        }
        message.doOnDetach { observer?.cancel() }
        return@with screen
    }

    if (view.fromCatalog && view.notice != null && view.playing != null) {
        screen.flex(scroll(catalogRecovery(view.playing, model, state, label(view.notice))))
        return@with screen
    }
    val body = column().apply {
        if (view.discovery != null) {
            val inset = dp(if (wide) 12 else 18)
            setPadding(inset,0,inset,dp(22))
        }
    }
    // Backdrop layers match their title slot. A second fill-viewport pass
    // can stretch the image to the entire window and collapse controls below.
    val panel = scroll(body).apply { isFillViewport = false }
    var focus: View? = null
    fun note(value: String, strong: Boolean = false) = with(body) { stack(text(value, if (strong) 18 else 15, strong), 4) }
    fun action(title: String, primary: Boolean = false, selected: Boolean = false, iconId: Int? = null,
               click: () -> Unit): android.widget.Button {
        val control = button(title, primary, click)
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
    fun playback(current: Version) {
        if (MediaMatch.external(current.match, current.episode) != null || current.match.startsWith("custom:"))
            note(context.getString(R.string.unified_match, current.match))
        action(label(R.string.unified_auto), true) { model.playVersion(scroll = panel.scrollY) }
        val quality=label(if (view.small) R.string.unified_low else R.string.unified_high)
        if("small" in view.locked)note("$quality · Managed by administrator") else action(quality) { model.toggleQuality() }
        note(label(R.string.unified_auto_help))
        fun append(source:UnifiedBrowser, start:Int) {
            val end = minOf(source.versions.size, source.start+UNIFIED_PAGE)
            source.versions.subList(start,end).forEach { version ->
                val bytes = version.extra.optLong("size")
                val size = if (bytes > 0) " · " + Formatter.formatShortFileSize(context, bytes) else ""
                action(context.getString(R.string.unified_play, version.label) + size + "\n" + version.title,
                    selected = view.selected == version.id, iconId = R.drawable.ic_play) { model.playVersion(version,panel.scrollY) }
                action(label(R.string.unified_edit)) { model.editVersion(version) }
            }
            if (source.versions.size>end) loadMore(body) { append(model.moreIndex(state,true),end) }
        }
        append(view,0)
    }
    view.notice?.let {
        with(body) { stack(text(label(it)).apply {
            setTextColor(accent)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }) }
    }
    when {
        view.settings -> {
            note(label(R.string.metadata_help))
            val fields = linkedMapOf("tmdb" to R.string.metadata_tmdb, "tvdb" to R.string.metadata_tvdb,
                "pin" to R.string.metadata_pin, "fanart" to R.string.metadata_fanart,
                "omdb" to R.string.metadata_omdb,
                "language" to R.string.metadata_language, "imdbOrigin" to R.string.metadata_origin,
                "imdb" to R.string.metadata_imdb).mapValues { (key, id) ->
                if (key == "imdbOrigin") note(label(R.string.metadata_imdb_hint))
                note(label(id) + if (key in view.configured) " · " + label(R.string.metadata_saved) else "")
                val type = if (key in listOf("language", "imdbOrigin")) InputType.TYPE_TEXT_VARIATION_URI
                    else InputType.TYPE_TEXT_VARIATION_PASSWORD
                input(id, InputType.TYPE_CLASS_TEXT or type, 2048).also { field ->
                    if(key in view.locked) {
                        field.hint="Managed by administrator"
                        field.isEnabled=false
                    }
                    with(body) { stack(field, 0) }
                    if (focus == null) focus = field
                }
            }
            editorSequence(fields.values.filter { it.isEnabled })
            action(label(R.string.guide_save), true) {
                val changes = fields.mapValues { it.value.text.toString() }
                val field = fields.values.firstOrNull { it.text.isNotBlank() } ?: fields.values.first()
                context.confirmHttp(changes["imdbOrigin"]) {
                    field.submitForm(model) { model.saveMetadata(changes) }
                }
            }
            action(label(R.string.guide_reset)) { model.saveMetadata(emptyMap(), true) }
            with(body) {
                stack(ImageView(context).apply {
                    setImageResource(R.drawable.tmdb)
                    scaleType = ImageView.ScaleType.FIT_START
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, 18)
            }
            note(label(R.string.metadata_credit))
        }
        view.links != null -> {
            val links = view.links.streams
            fun append(start:Int) {
                links.drop(start).take(UNIFIED_PAGE).forEach { link ->
                    action("${link.name} · ${link.source.name}\n${link.origin}", iconId = R.drawable.ic_play) {
                        model.playUnifiedLink(link)
                    }
                }
                if (links.size>start+UNIFIED_PAGE) body.loadAtEnd { append(start+UNIFIED_PAGE) }
            }
            append(0)
        }
        edit != null -> {
            note(edit.title, true)
            note(edit.label)
            note(label(R.string.unified_hint))
            note(label(if (edit.episode) R.string.unified_episode else R.string.unified_movie))
            val key = input(R.string.unified_key, limit = 88)
            key.setText((edit.correction ?: edit.automatic)?.takeUnless { it.startsWith("name:") || it.startsWith("provider:") || it == "separate" }.orEmpty())
            with(body) { stack(key) }
            focus = key
            val save = action(label(R.string.guide_save), true) { key.submitForm(model) { model.correctVersion(key.text.toString()) } }
            editorSequence(listOf(key), key) { save.performClick() }
            action(label(R.string.unified_separate)) { model.correctVersion("separate") }
            action(label(R.string.guide_reset)) { model.correctVersion("") }
            if (edit.source in setOf(Origin.ADDON, Origin.CLOUD)) action(label(R.string.unified_remove)) { model.removeVersion() }
        }
        view.discovery != null -> {
            val page = view.discovery
            val config = context.resources.configuration
            val preview = if (page.section == Section.SAVED && page.items.isNotEmpty() &&
                options.optBoolean("hero",true) && config.fontScale * fontScale <= 1.25f &&
                config.screenHeightDp >= if (wide) 470 else 660) {
                val banner = IndexedBanner(design,compact=true)
                screen.stack(banner.view,6)
                banner.follow(model,view.member,page.items.firstOrNull { it.id==page.focus } ?: page.items.first())
            } else null
            focus = DiscoverView(design,body,panel,model,view,preview).render {
                if (current != null) playback(current)
                focus
            }
        }
        current != null -> {
            val info = view.details
            with(body) { stack(summary(current.card(),info)) }
            playback(current)
            credits(body,info)
            if (current.match.startsWith("single:") || current.match.startsWith("provider:") || current.match.startsWith("custom:"))
                note(label(R.string.metadata_needed))
            else action(label(if (info == null) R.string.metadata_lookup else R.string.metadata_refresh)) { model.fetchMetadata() }
        }
        else -> {
            if (view.page.isEmpty()) note(label(R.string.unified_empty), true)
            note(label(R.string.unified_help))
            action(label(R.string.refresh), view.page.isEmpty()) { model.refreshUnified() }
            action(label(R.string.metadata_settings)) { model.metadataSettings() }
            fun append(source:UnifiedBrowser, start:Int) {
                val end=minOf(source.page.size, source.offset+UNIFIED_PAGE)
                source.page.subList(start,end).forEachIndexed { index, edition ->
                    val row = edition.version
                    val count = context.resources.getQuantityString(R.plurals.unified_versions, edition.count, edition.count)
                    action(row.title + "\n" + count, selected = row.group == view.focus || start+index == 0,
                        iconId = if (row.episode) R.drawable.ic_episode else R.drawable.ic_movie) { model.versions(edition) }
                        .setOnLongClickListener {
                            it.indexedTitleMenu(design,model,row.card()) { model.versions(edition) }
                        }
                }
                if (source.page.size>end) loadMore(body) { append(model.moreIndex(state,false),end) }
            }
            append(view,0)
        }
    }
    if (wide) screen.addView(panel, LinearLayout.LayoutParams(dp(if (view.discovery == null) 680 else 880).coerceAtMost(
        context.resources.displayMetrics.widthPixels - dp(80)), 0, 1f).apply { gravity = Gravity.CENTER_HORIZONTAL })
    else with(screen) { flex(panel) }
    focus?.let { target -> target.post {
        if (!tv && target.isInTouchMode) return@post
        if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
        target.requestRectangleOnScreen(android.graphics.Rect(0,0,target.width,target.height),true)
    } }
    screen
}

internal fun Design.catalogRecovery(play: CatalogPlay, model: LibraryModel, state: Screen, message: String) =
    column().apply {
        background = panel()
        setPadding(dp(20),dp(16),dp(20),dp(20))
        stack(text(play.label,21,true).apply { maxLines=2 },0)
        stack(text(message).apply { accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE },4)
        stack(button(context.getString(R.string.retry_play),true) { model.recoverCatalog(state,play,false) })
        stack(button(context.getString(R.string.choose_source)) { model.recoverCatalog(state,play,true) })
    }
