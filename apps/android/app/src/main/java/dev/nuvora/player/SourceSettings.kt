package dev.nuvora.player

import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private fun heightLabel(height: Int, auto: String) = when (height) {
    0 -> auto
    2160 -> "4K (2160p)"
    else -> "${height}p"
}

internal fun Design.sourceSettings(home: Screen.Home, model: LibraryModel,
    present: (AlertDialog.Builder) -> AlertDialog) {
    val prefs = model.sourcePreferences(recordingScope(home.origin, home.member))
    val body = column().apply { setPadding(dp(18), dp(10), dp(18), dp(18)) }
    val content = scroll(body).apply {
        background = panel(this@sourceSettings.background, 18)
        isFillViewport = false
    }
    val dialog = present(AlertDialog.Builder(context).setView(content))
    val metrics = context.resources.displayMetrics
    val width = minOf(dp(760), metrics.widthPixels - dp(if (tv) 52 else 20))
    val split = width >= dp(610) && context.resources.configuration.fontScale <= 1.25f
    dialog.window?.apply {
        setBackgroundDrawable(panel(background, 18))
        setLayout(width, WRAP)
    }
    fun show(builder: AlertDialog.Builder) = builder.show().ownedBy(body)
    fun render(focus: String = "sourceMode") {
        val offset = content.scrollY
        val rules = prefs.rules()
        val fields = mutableMapOf<String, View>()
        val reset = if (prefs.device) "Use profile" else "Reset"
        body.removeAllViews()
        val scope = row().apply {
            for (local in listOf(false, true)) {
                val id = if (local) "device" else "profile"
                val pick = button(if (local) "This device" else "Profile", local == prefs.device) {
                    prefs.device = local
                    render(id)
                }.apply { isSelected = local == prefs.device }
                fields[id] = pick
                flex(pick, gap = if (local) 8 else 0)
            }
        }
        body.stack(row().apply {
            flex(text(context.getString(R.string.auto_sources), 22, true))
            if (split) addView(scope, LinearLayout.LayoutParams(dp(262), WRAP).apply { marginEnd = dp(8) })
            addView(action("Close", R.drawable.ic_close) { dialog.dismiss() })
        }, 0)
        if (!split) body.stack(scope, 3)
        body.stack(text(when {
            prefs.device -> "Only changes on this device override the profile. Locked settings always apply."
            home.origin == null -> "Saved for this offline profile. Switch to This device for individual overrides."
            else -> "Use profile settings on all synced devices. Switch to This device for individual overrides."
        }, 14), 2)
        fun entry(key: String, label: String, value: String, edit: () -> Unit): View {
            val locked = prefs.locked(key)
            val status = when {
                locked -> " · Managed by administrator"
                prefs.overridden(key) -> " · Device"
                else -> ""
            }
            return column().apply {
                background = control()
                isFocusable = true
                contentDescription = "$label · $value$status"
                val inset = dp(if (split) 6 else 9)
                setPadding(dp(14), inset, dp(12), inset)
                minimumHeight = targetSize
                stack(text(label + status, 13).apply { setPadding(0,0,0,0) }, 0)
                stack(text(value, 16, true).apply {
                    setPadding(0,0,0,0)
                    if (!locked) setCompoundDrawablesRelative(null, null, icon(R.drawable.ic_chevron, focusInk, 16), null)
                }, 2)
                if (!locked) setOnClickListener { edit() }
                fields[key] = this
            }
        }
        fun <T> choice(key: String, label: String, selected: T, choices: List<T>,
            describe: (T) -> String = { it.toString() }): View = entry(key, label, describe(selected)) {
            show(AlertDialog.Builder(context).setTitle(label)
                .setSingleChoiceItems(choices.map(describe).toTypedArray(), choices.indexOf(selected)) { window, i ->
                    prefs.change(key, choices[i])
                    window.dismiss()
                    render(key)
                }.setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(reset) { _, _ -> prefs.change(key, null); render(key) })
        }
        fun pair(left: View, right: View) {
            if (split) body.stack(row().apply { flex(left); flex(right, gap = 8) }, 7)
            else { body.stack(left, 6); body.stack(right, 6) }
        }
        pair(choice("sourceMode", "Selection", rules.mode, SourceRules.modes),
            choice("sourceWait", "Wait time", rules.waitSeconds, SourceRules.waits) {
                when (it) { 0 -> "First match"; 1 -> "1 second"; else -> "$it seconds" }
            })
        body.stack(text(when (rules.mode) {
            SourceRules.ASK -> "Open the source list for each play request."
            SourceRules.BEST_MATCH -> "Compare resolution, release type, dynamic range, language and codec across providers. Provider order breaks ties."
            else -> "Pick the best version from the first available provider. Show sources lets you take over at any time."
        }, 14), 1)
        pair(choice("sourceQuality", "Preferred resolution", rules.quality, SourceRules.heights) { heightLabel(it, "Auto") },
            choice("sourceHdr", "Dynamic range", rules.hdr, SourceRules.ranges))
        pair(choice("sourceAudio", "Audio language", rules.audio, listOf("") + languages.keys) {
            if (it.isEmpty()) "Use playback language" else languages[it] ?: it
        }, choice("sourceCodec", "Video codec", rules.codec, SourceRules.codecs))
        val remux = "sourceIncludeRemux"
        body.stack(row().apply {
            val locked = prefs.locked(remux)
            val toggle = android.widget.Switch(context).apply {
                background = control()
                minimumHeight = targetSize
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setTextColor(this@sourceSettings.textColor)
                text = "Include Remux" + when {
                    locked -> " · Managed by administrator"
                    prefs.overridden(remux) -> " · Device"
                    else -> ""
                }
                isEnabled = !locked
                isChecked = rules.includeRemux
                setOnCheckedChangeListener { _, enabled ->
                    prefs.change(remux, enabled)
                    render(remux)
                }
            }
            fields[remux] = toggle
            flex(toggle)
            if (!locked) addView(button(reset) {
                prefs.change(remux, null)
                render(remux)
            })
        }, 7)
        body.stack(text("Remux files can use substantially more bandwidth. Automatic playback skips them unless enabled.",14), 1)
        val types = SourceFacts.releaseTypes
        body.stack(entry("sourceReleaseOrder","Release type priority",
            rules.rankedTypes.joinToString(" › ").ifEmpty { "Automatic · No preference" }) {
            priorityEditor("Release type priority", rules.releaseOrder.ifEmpty { types }, types,
                host=body, hideRemux=!rules.includeRemux,reset=reset) {
                prefs.change("sourceReleaseOrder", it?.let { list -> org.json.JSONArray(list) })
                render("sourceReleaseOrder")
            }
        },7)
        body.stack(text("Automatic limits", 18, true).apply { setPadding(0,dp(4),0,0) }, 6)
        val size = rules.maxGB.toBigDecimal().stripTrailingZeros().toPlainString()
        pair(choice("sourceMaxHeight", "Maximum resolution", rules.maxHeight, SourceRules.heights) { heightLabel(it, "Unlimited") },
            entry("sourceMaxGB", "Maximum file size", if (rules.maxGB == 0.0) "Unlimited" else "$size GB") {
                val input = input(R.string.source_size, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL, 7)
                input.setText(size)
                input.selectAll()
                val wrapper = column().apply {
                    setPadding(dp(16), dp(4), dp(16), dp(4))
                    stack(text("Enter up to 1000 GB. Use 0 for unlimited.", 14), 0)
                    stack(input, 4)
                }
                val editor = show(AlertDialog.Builder(context).setTitle(R.string.source_size).setView(wrapper)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setNeutralButton(reset) { _, _ -> prefs.change("sourceMaxGB", null); render("sourceMaxGB") }
                    .setPositiveButton("Save", null))
                editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val number = input.text.toString().replace(',', '.').toBigDecimalOrNull()
                    if (number == null || number.scale() > 2 || number.toDouble() !in 0.0..1000.0) {
                        input.error = "Use 0 to 1000, with up to two decimal places"
                    } else {
                        prefs.change("sourceMaxGB", number.toDouble())
                        editor.dismiss()
                        render("sourceMaxGB")
                    }
                }
            })
        body.stack(text("Unknown or over-limit files stay available for manual selection.", 14), 2)
        body.stack(entry("sourceOrder", "Provider priority", context.getString(R.string.source_order)) {
            val waiting = show(AlertDialog.Builder(context).setMessage("Checking enabled sources…")
                .setNegativeButton(android.R.string.cancel, null))
            model.viewModelScope.launch {
                val sources = try { model.cinema(home).preferenceTabs() } catch (_: Exception) { ensureActive(); null }
                if (!waiting.isShowing || model.screen.value !== home) return@launch
                waiting.dismiss()
                if (sources.isNullOrEmpty()) {
                    Toast.makeText(context, if (sources == null) "Couldn’t check sources" else "No video sources enabled", Toast.LENGTH_LONG).show()
                } else providerOrder(prefs, sources, ::show) { render("sourceOrder") }
            }
        }, 3)
        content.post {
            content.scrollTo(0, offset)
            if (tv && body.isAttachedToWindow) fields[focus]?.requestFocus()
        }
    }
    render()
    reveal(content)
}
