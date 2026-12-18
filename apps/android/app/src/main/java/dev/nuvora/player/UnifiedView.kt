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
        else -> label(R.string.unified)
    }
    val screen = column().apply {
        stack(row().apply {
            addView(button(label(if (state.loading) android.R.string.cancel else R.string.back)) { model.unifiedBack() })
            flex(text(heading, 21, true), gap = 14)
        }, 0)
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

    val body = column()
    var focus: View? = null
    fun note(value: String, strong: Boolean = false) = with(body) { stack(text(value, if (strong) 18 else 15, strong), 4) }
    fun action(title: String, primary: Boolean = false, selected: Boolean = false, iconId: Int? = null,
               click: () -> Unit) {
        val control = button(title, primary, click)
        if (iconId != null) with(control) {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setCompoundDrawablesRelative(icon(iconId, accent, 24), null, null, null)
            compoundDrawablePadding = dp(14)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        with(body) { stack(control, 8) }
        if (focus == null || selected) focus = control
    }
    fun page(offset: Int, size: Int) {
        if (offset > 0) action(label(R.string.previous)) { model.unifiedPage(-1) }
        if (size > UNIFIED_PAGE) action(label(R.string.next)) { model.unifiedPage(1) }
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
                "language" to R.string.metadata_language, "imdbOrigin" to R.string.metadata_origin,
                "imdb" to R.string.metadata_imdb).mapValues { (key, id) ->
                if (key == "imdbOrigin") note(label(R.string.metadata_imdb_hint))
                note(label(id) + if (key in view.configured) " · " + label(R.string.metadata_saved) else "")
                val type = if (key in listOf("language", "imdbOrigin")) InputType.TYPE_TEXT_VARIATION_URI
                    else InputType.TYPE_TEXT_VARIATION_PASSWORD
                input(id, InputType.TYPE_CLASS_TEXT or type, 2048).also { field ->
                    with(body) { stack(field, 0) }
                    if (focus == null) focus = field
                }
            }
            action(label(R.string.guide_save), true) {
                val changes = fields.mapValues { it.value.text.toString() }
                fields.values.forEach { it.text.clear() }
                model.saveMetadata(changes)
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
            links.drop(view.linkPage).take(UNIFIED_PAGE).forEach { link ->
                action("${link.name} · ${link.source.name}\n${link.origin}", iconId = R.drawable.ic_play) {
                    model.playUnifiedLink(link)
                }
            }
            page(view.linkPage, links.size - view.linkPage)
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
            action(label(R.string.guide_save), true) { model.correctVersion(key.text.toString()) }
            action(label(R.string.unified_separate)) { model.correctVersion("separate") }
            action(label(R.string.guide_reset)) { model.correctVersion("") }
            if (edit.source in setOf(Origin.ADDON, Origin.CLOUD)) action(label(R.string.unified_remove)) { model.removeVersion() }
        }
        current != null -> {
            val info = view.details
            val title = info?.title?.takeIf { it.isNotBlank() } ?: current.title
            val summary = column().apply {
                stack(text(title, 22, true), 0)
                if (info != null) {
                    if (info.description.isNotBlank()) stack(text(info.description, 15), 4)
                    stack(text(info.credit, 13, true).apply { setTextColor(accent) }, 4)
                }
            }
            if (info?.artwork != null) with(body) {
                stack(row().apply {
                    addView(ImageView(context).apply {
                        setImageBitmap(info.artwork)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, dp(if (wide) 150 else 92), dp(if (wide) 210 else 132))
                    flex(summary, gap = 16)
                })
            } else with(body) { stack(summary) }
            if (MediaMatch.external(current.match, current.episode) != null || current.match.startsWith("custom:"))
                note(context.getString(R.string.unified_match, current.match))
            action(label(R.string.unified_auto), true) { model.playVersion() }
            action(label(if (view.small) R.string.unified_low else R.string.unified_high)) { model.toggleQuality() }
            note(label(R.string.unified_auto_help))
            view.versions.take(UNIFIED_PAGE).forEach { version ->
                val bytes = version.extra.optLong("size")
                val size = if (bytes > 0) " · " + Formatter.formatShortFileSize(context, bytes) else ""
                action(context.getString(R.string.unified_play, version.label) + size + "\n" + version.title,
                    selected = view.selected == version.id, iconId = R.drawable.ic_play) { model.playVersion(version) }
                action(label(R.string.unified_edit)) { model.editVersion(version) }
            }
            page(view.start, view.versions.size)
            if (current.match.startsWith("single:") || current.match.startsWith("provider:") || current.match.startsWith("custom:"))
                note(label(R.string.metadata_needed))
            else action(label(if (info == null) R.string.metadata_lookup else R.string.metadata_refresh)) { model.fetchMetadata() }
        }
        else -> {
            if (view.page.isEmpty()) note(label(R.string.unified_empty), true)
            note(label(R.string.unified_help))
            action(label(R.string.refresh), view.page.isEmpty()) { model.refreshUnified() }
            action(label(R.string.metadata_settings)) { model.metadataSettings() }
            view.page.take(UNIFIED_PAGE).forEachIndexed { index, edition ->
                val row = edition.version
                val count = context.resources.getQuantityString(R.plurals.unified_versions, edition.count, edition.count)
                action(row.title + "\n" + count, selected = row.group == view.focus || index == 0,
                    iconId = if (row.episode) R.drawable.ic_episode else R.drawable.ic_movie) { model.versions(edition) }
            }
            page(view.offset, view.page.size)
        }
    }
    val panel = scroll(body)
    if (wide) screen.addView(panel, LinearLayout.LayoutParams(dp(680).coerceAtMost(
        context.resources.displayMetrics.widthPixels - dp(80)), 0, 1f).apply { gravity = Gravity.CENTER_HORIZONTAL })
    else with(screen) { flex(panel) }
    if (tv) focus?.let { target -> target.post {
        if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
    } }
    screen
}
