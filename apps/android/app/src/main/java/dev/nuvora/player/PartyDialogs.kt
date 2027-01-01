package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.core.graphics.drawable.toDrawable
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONObject

internal fun Design.partyDialog(anchor: View, body: LinearLayout): AlertDialog {
    val inset = dp(18)
    body.setPadding(inset, inset, inset, inset)
    val panel = scroll(body).apply {
        isFillViewport = false
        background = panel(this@partyDialog.background, 18)
    }
    val dialog = AlertDialog.Builder(context).setView(panel).create()
    dialog.window?.apply {
        setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (wide) setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
    }
    dialog.show()
    dialog.window?.setLayout(minOf(context.resources.displayMetrics.widthPixels - dp(24), dp(420)), WRAP)
    return dialog.ownedBy(anchor)
}

internal fun Design.joinParty(anchor: View, model: LibraryModel, details: suspend (Film) -> Film,
                              joined: (PartyTicket) -> Unit) {
    val api = model.partyApi ?: return
    val scope = model.recordingScope() ?: return
    val owner = model.screen.value
    val input = input(R.string.party_code, InputType.TYPE_CLASS_NUMBER, 8)
    val message = text(context.getString(R.string.party_prompt), 15)
    var preview: String? = null
    val body = column()
    lateinit var dialog: AlertDialog
    lateinit var submit: android.widget.Button
    fun check() {
        if (!submit.isEnabled) return
        val code = input.text.toString()
        if (!code.matches(Regex("[0-9]{8}"))) {
            input.error = context.getString(R.string.party_code)
            return
        }
        input.hideKeyboard()
        val review = preview != code
        submit.isEnabled = false
        message.text = if (review) context.getString(R.string.party_checking) else context.getString(R.string.party_joining)
        model.viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    api.party("/join", JSONObject().put("code", code).put("preview", review))
                }
                fun current() = model.screen.value === owner && model.partyApi === api &&
                    model.recordingScope() == scope && dialog.isShowing && code == input.text.toString()
                if (review) {
                    if (!current()) return@launch
                    val title = result.getJSONObject("work").partyTitle()
                    message.text = context.getString(R.string.party_preview, title.label, result.getString("name"))
                    preview = code
                    input.isEnabled = false
                    submit.text = context.getString(R.string.party_confirm)
                    submit.isEnabled = true
                    submit.requestFocus()
                } else {
                    val snapshot = PartySnapshot(result)
                    val ticket = PartyTicket(api, scope, snapshot.work, snapshot)
                    var opened = false
                    try {
                        if (!current()) return@launch
                        // Keep the loading and Cancel actions available while the
                        // viewer's own metadata providers resolve episode IDs.
                        ticket.waitForPicker(model.viewModelScope)
                        dialog.setOnDismissListener { if (!opened) ticket.close() }
                        val seed = ticket.play
                        val film = runCatching { details(seed.film) }.getOrDefault(seed.film)
                        ensureActive()
                        if (!current() || ticket.closed) return@launch dialog.dismiss()
                        val episode = seed.episode?.let { e -> film.episodes.singleOrNull { it.id == e.id } ?: e }
                        ticket.play = CatalogPlay(film, episode)
                        dialog.setOnDismissListener(null)
                        dialog.dismiss()
                        joined(ticket)
                        opened = true
                    } finally {
                        if (!opened) ticket.close()
                    }
                }
            } catch (e: Exception) {
                ensureActive()
                message.text = when ((e as? ServerError)?.status) {
                    404 -> context.getString(R.string.party_invalid)
                    409 -> context.getString(R.string.party_full)
                    429 -> context.getString(R.string.party_attempts)
                    else -> context.getString(R.string.party_failed)
                }
                preview = null
                input.isEnabled = true
                submit.text = context.getString(R.string.party_check)
            } finally { submit.isEnabled = true }
        }
    }
    submit = button(context.getString(R.string.party_check), true, ::check)
    body.stack(text(context.getString(R.string.party_join_title), 22, true), 0)
    body.stack(message)
    body.stack(input)
    body.stack(submit)
    body.stack(button(context.getString(android.R.string.cancel)) { dialog.dismiss() })
    dialog = partyDialog(anchor, body)
    editorSequence(listOf(input), input, submit = ::check)
}

internal fun Design.hostParty(anchor: View, model: LibraryModel, play: CatalogPlay,
                              selected: (PartyTicket) -> Unit) {
    val api = model.partyApi ?: return
    val scope = model.recordingScope() ?: return
    lateinit var dialog: AlertDialog
    fun start(resume: Boolean) {
        dialog.dismiss()
        if (model.partyApi === api && scope == model.recordingScope()) {
            selected(PartyTicket(api, scope, play, resume = resume))
        }
    }
    val body = column()
    body.stack(text(context.getString(R.string.party_start), 22, true), 0)
    body.stack(text(play.label, 16))
    body.stack(text(context.getString(R.string.party_source_info), 14))
    val first = button(context.getString(R.string.party_beginning), true) { start(false) }
    body.stack(first)
    val resume = button(context.getString(R.string.party_resume)) { start(true) }
    resume.visibility = View.GONE
    body.stack(resume)
    body.stack(button(context.getString(android.R.string.cancel)) { dialog.dismiss() })
    dialog = partyDialog(anchor, body)
    if (tv) first.requestFocus()
    model.viewModelScope.launch {
        val saved = runCatching { model.titleData(scope) { position(play) } }.getOrNull()
        if (dialog.isShowing && saved != null && !saved.watched && saved.seconds > 0) {
            resume.text = context.getString(R.string.party_resume_at, android.text.format.DateUtils.formatElapsedTime(saved.seconds.toLong()))
            resume.visibility = View.VISIBLE
        }
    }
}
