package dev.nuvora.player

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.widget.TextView
import androidx.core.view.doOnDetach
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal fun Design.tvSettings(home: Screen.Home, model: LibraryModel,
    offer: (TvRow, PublishedChannel, Boolean) -> Unit, present: (AlertDialog.Builder) -> AlertDialog) {
    val manager = model.tvChannels
    val scope = recordingScope(home.origin,home.member)
    val status = text("",13).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    val body = column().apply { setPadding(dp(20),dp(10),dp(20),dp(10)) }
    val content = scroll(body).apply { isFillViewport = false }
    val dialog = present(AlertDialog.Builder(context).setView(content))
    dialog.window?.apply {
        setBackgroundDrawable(panel(background,18))
        setLayout(minOf(dp(710),context.resources.displayMetrics.widthPixels - dp(48)),WRAP)
    }
    body.stack(row().apply {
        flex(text(context.getString(R.string.tv_channels),23,true))
        addView(action("Close", R.drawable.ic_close) { dialog.dismiss() })
    },0)
    body.stack(text(context.getString(R.string.tv_row_privacy),14),3)
    val labels = mutableMapOf<TvRow,TextView>()
    val buttons = mutableMapOf<TvRow,View>()
    var installed = emptyMap<TvRow,PublishedChannel>()
    var busy = false
    fun current() = dialog.isShowing && model.screen.value === home && scope == model.recordingScope()
    fun update() {
        val selected = manager.selected(scope)
        for ((channel, badge) in labels) {
            val active = channel in selected
            badge.text = when {
                !active -> "Off"
                installed[channel]?.visible == true -> "On"
                else -> "Hidden"
            }
            badge.setTextColor(if (active) focusInk else secondary)
            buttons[channel]?.contentDescription = "${channel.label} · ${badge.text} · ${channel.hint}"
        }
        status.setText(R.string.tv_row_status)
    }
    fun edit(row: TvRow, enabled: Boolean) {
        if (busy || !current()) return
        val added = row !in manager.selected(scope)
        busy = true
        status.setText(R.string.tv_row_updating)
        model.viewModelScope.launch {
            try {
                val published = manager.change(home,row,enabled)
                installed = manager.channels()
                if (!current()) return@launch
                update()
                if (enabled && published != null && !published.visible) offer(row,published,added)
            } catch (_: Exception) {
                ensureActive()
                if (current()) {
                    update()
                    status.setText(R.string.tv_row_failed)
                }
            } finally { busy = false }
        }
    }
    fun select(channel: TvRow) {
        if (busy) return
        val confirm = AlertDialog.Builder(context).setTitle(channel.label)
            .setNegativeButton(android.R.string.cancel,null)
        if (channel in manager.selected(scope)) {
            confirm.setMessage("Removing this row keeps your progress and lists in Nuvora.")
                .setPositiveButton("Remove channel") { _, _ -> edit(channel,false) }
            if (installed[channel]?.visible != true)
                confirm.setNeutralButton("Show on TV") { _, _ -> edit(channel,true) }
        } else {
            confirm.setMessage(R.string.tv_row_privacy).setPositiveButton("Add channel") { _, _ -> edit(channel,true) }
        }
        confirm.show().ownedBy(body)
    }
    for (channel in TvRow.entries) {
        val label = text("",15,true)
        labels[channel] = label
        val control = row().apply {
            isFocusable = true
            background = control()
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16),dp(10),dp(16),dp(10))
            minimumHeight = targetSize
            flex(column().apply {
                stack(text(channel.label,17,true).apply { setPadding(0,0,0,0) },0)
                stack(text(channel.hint,13).apply { setPadding(0,0,dp(10),0) },3)
            })
            addView(label)
            setOnClickListener { select(channel) }
        }
        body.stack(control,6)
        buttons[channel] = control
    }
    body.stack(status,6)
    update()
    val monitor = model.viewModelScope.launch {
        manager.visibility.collect {
            val channels = runCatching { manager.channels() }.getOrDefault(emptyMap())
            if (current() && !busy) {
                installed = channels
                update()
            }
        }
    }
    body.doOnDetach { monitor.cancel() }
    if (tv) body.post { buttons[TvRow.CONTINUE]?.requestFocus() }
    reveal(content)
}
