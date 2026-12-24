package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.Color
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable

internal fun serverView(
    design: Design, state: Screen.Servers, model: LibraryModel, present: AlertDialog.Builder.() -> Unit
): View = with(design) {
    val view = state.browser
    val actions = model.servers
    val account = view.account
    val system = view.system
    val library = view.library
    fun label(id: Int) = context.getString(id)
    fun ServerAccount.caption() = "${this.system.label} · ${this.label}\n$origin"

    fun details(video: ServerVideo) {
        val options = buildList {
            add(R.string.media_direct)
            add(R.string.media_transcode)
            if (video.ms > 0) {
                add(R.string.restart)
                add(R.string.media_transcode_restart)
            }
        }
        val resume = if (video.ms > 0) "\n" + context.getString(R.string.resume,
            DateUtils.formatElapsedTime(video.ms / 1000)) else ""
        AlertDialog.Builder(context).setTitle(video.name + resume)
            .setItems(options.map(::label).toTypedArray()) { _, index ->
                model.playServer(video, index == 1 || index == 3, index >= 2)
            }.setNegativeButton(android.R.string.cancel, null).present()
    }

    val body = column()
    var focus: View? = null
    fun action(title: String, primary: Boolean = false, callback: () -> Unit): android.widget.Button {
        val button = button(title, primary, callback).apply {
            if (title.contains('\n')) {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setCompoundDrawablesRelative(icon(R.drawable.ic_library, accent, 24), null, null, null)
                compoundDrawablePadding = dp(14)
                setPadding(dp(18), dp(12), dp(18), dp(12))
            }
        }
        with(body) { stack(button, 8) }
        if (focus == null) focus = button
        return button
    }
    val screen = column().apply {
        stack(row().apply {
            addView(button(label(R.string.back)) { model.serverBack() })
            flex(text(library?.name ?: account?.label ?: system?.label ?: label(R.string.media_servers),
                21, true).apply { maxLines = 2 }, gap = 14)
        }, 0)
        if (state.loading) {
            flex(text(label(R.string.working)).apply { gravity = Gravity.CENTER })
            return@apply
        }
        view.notice?.let {
            stack(text(label(it), 14).apply {
                setTextColor(accent)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }, 4)
        }
        if (account == null) {
            if (system == null) {
                with(body) { stack(text(label(R.string.media_personal), 14)) }
                view.accounts.forEach { saved ->
                    action(saved.caption()) {
                        AlertDialog.Builder(context).setTitle(saved.caption())
                            .setItems(arrayOf(label(R.string.media_browse), label(R.string.playlist_remove))) { _, index ->
                                if (index == 0) actions.select(saved)
                                else AlertDialog.Builder(context).setMessage(context.getString(R.string.media_forget, saved.label))
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .setPositiveButton(R.string.playlist_remove) { _, _ -> actions.remove(saved) }.present()
                            }.setNegativeButton(android.R.string.cancel, null).present()
                    }
                }
                with(body) { stack(text(label(R.string.media_add), 18, true), 18) }
                if (view.accounts.size >= 32) with(body) { stack(text(label(R.string.media_full))) }
                else for (type in MediaSystem.entries) action(type.label) { actions.add(type) }
            } else {
                val plex = system == MediaSystem.PLEX
                if (view.pin != null) with(body) {
                    stack(text(context.getString(R.string.plex_link, view.pin.code), 20, true))
                }
                action(label(when {
                    view.pin != null -> R.string.plex_check
                    plex -> R.string.plex_signin
                    else -> R.string.media_find
                }), true, actions::discover)
                for (choice in view.nearby) action("${choice.name}\n${choice.address}") { actions.choose(choice) }
                for (choice in view.plex) action(choice.caption()) { actions.select(choice) }
                val address = input(R.string.server, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, 512)
                address.setText(view.address)
                val user = input(if (plex) R.string.media_name else R.string.username, limit = 128)
                val secret = input(if (plex) R.string.media_token else R.string.password,
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, 2048)
                with(body) {
                    stack(text(label(R.string.media_trust), 14))
                    stack(address)
                    stack(user)
                    stack(secret)
                }
                val login = action(label(R.string.login)) {
                    val origin = runCatching { mediaOrigin(address.text.toString()) }.getOrNull()
                    val name = user.text.toString().trim()
                    when {
                        origin == null -> address.error = label(R.string.server)
                        name.isEmpty() -> user.error = user.hint
                        plex && secret.text.isBlank() -> secret.error = secret.hint
                        else -> {
                            val password = secret.text.toString()
                            context.confirmHttp(origin) {
                                secret.submitForm(model) { actions.login(origin, name, password) }
                            }
                        }
                    }
                }
                val initial = if (address.text.isBlank()) address else user
                editorSequence(listOf(address,user,secret), if (focus == null) initial else null) { login.performClick() }
                if (focus == null) focus = initial
            }
            val panel = scroll(body)
            if (wide) addView(panel, LinearLayout.LayoutParams(dp(580).coerceAtMost(
                context.resources.displayMetrics.widthPixels - dp(80)), 0, 1f).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }) else flex(panel)
        } else {
            val rows = view.rows
            val videos = rows?.videos.orEmpty().toMutableList()
            val count = if (library == null) view.libraries.size else videos.size
            val list = ListView(context).apply {
                divider = Color.TRANSPARENT.toDrawable()
                dividerHeight = dp(8)
                selector = control(Color.TRANSPARENT)
                setDrawSelectorOnTop(true)
                adapter = object : BaseAdapter() {
                    override fun getCount() = if (library == null) count else videos.size
                    override fun getItem(position: Int) = position
                    override fun getItemId(position: Int) = position.toLong()
                    override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                        val row = recycled as? LinearLayout ?: titleRow()
                        val video = videos.getOrNull(position)
                        val symbol = when {
                            video == null -> R.drawable.ic_library
                            video.episode -> R.drawable.ic_episode
                            else -> R.drawable.ic_movie
                        }
                        (row.getChildAt(0) as TextView).apply {
                            text = video?.name ?: view.libraries[position].name
                            compoundDrawablePadding = dp(10)
                            setCompoundDrawablesRelative(icon(symbol, accent), null, null, null)
                        }
                        (row.getChildAt(1) as TextView).text = when {
                            video == null -> account.system.label
                            video.ms > 0 -> context.getString(R.string.resume, DateUtils.formatElapsedTime(video.ms / 1000))
                            video.watched -> label(R.string.watched)
                            video.duration > 0 -> DateUtils.formatElapsedTime(video.duration / 1000)
                            else -> label(R.string.play)
                        }
                        return row
                    }
                }
                setOnItemClickListener { _, _, index, _ ->
                    if (library == null) actions.browse(view.libraries[index]) else details(videos[index])
                }
            }
            if (count > 0) {
                flex(list, gap = 10)
                focus = list
                list.post { list.setSelection(videos.indexOfFirst { it.id == view.selected }.coerceAtLeast(0)) }
            } else flex(scroll(text(label(R.string.media_empty))))
            if (library != null) list.loadOnScroll({ state.browser.rows?.more == true }) {
                val page = state.browser.page + 1
                val batch = model.readMore(state) { account.api.page(library,page) }
                val known = videos.mapTo(mutableSetOf()) { it.id }
                videos.addAll(batch.videos.filter { known.add(it.id) })
                state.browser = state.browser.copy(page=page,rows=batch.copy(videos=videos.toList()))
            }
            stack(button(label(R.string.refresh), click = actions::refresh))
        }
    }
    if (tv) focus?.let { target -> target.post {
        if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
    } }
    screen
}
