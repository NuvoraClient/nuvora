package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.Color
import android.content.Context
import android.view.Gravity
import android.widget.Button
import androidx.core.content.edit
import androidx.core.graphics.drawable.toDrawable
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters
import java.util.Locale

// Empty means leave the player's system-aware default alone. Other values are
// ISO language codes, except for the two explicit subtitle modes.
internal data class TrackDefaults(val audio: String = "", val subtitles: String = "") {
    companion object {
        const val FORCED = "forced"
        const val OFF = "off"
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun applyTo(base: TrackSelectionParameters): TrackSelectionParameters {
        val builder = base.buildUpon()
        if (audio.isNotEmpty()) builder.setPreferredAudioLanguage(audio)
        when (subtitles) {
            "" -> Unit
            OFF -> builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            else -> {
                // With no requested text language, Media3 selects forced text matching
                // the selected audio. Exclude ordinary default and unlabelled tracks.
                builder.setPreferredTextLanguage(subtitles.takeUnless { it == FORCED })
                    .setPreferredTextRoleFlags(0)
                    .setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .setSelectUndeterminedTextLanguage(false)
                    .setSelectTextByDefault(false)
            }
        }
        return builder.build()
    }
}

private val languageCodes by lazy { Locale.getISOLanguages().toSet() }

internal class TrackPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("track-defaults", Context.MODE_PRIVATE)

    fun read(scope: String): TrackDefaults {
        val audio = prefs.getString("audio:$scope", null)
        val text = prefs.getString("text:$scope", null)
        return TrackDefaults(audio?.takeIf { it in languageCodes }.orEmpty(), text?.takeIf {
            it == TrackDefaults.FORCED || it == TrackDefaults.OFF || it in languageCodes
        }.orEmpty())
    }

    fun save(scope: String, defaults: TrackDefaults) = prefs.edit {
        putString("audio:$scope", defaults.audio.ifEmpty { null })
        putString("text:$scope", defaults.subtitles.ifEmpty { null })
    }
}

private val languages by lazy {
    languageCodes.associateWith { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH) }
        .entries.sortedBy { it.value }.associate { it.toPair() }
}

internal fun trackDefaultsDialog(
    design: Design, saved: TrackDefaults, present: (AlertDialog.Builder) -> AlertDialog, save: (TrackDefaults) -> Unit
) = with(design) {
    var draft = saved
    val locales = context.resources.configuration.locales
    val preferred = (0 until locales.size()).map { locales[it].language }.toSet()
    val ordered = languages.filterKeys { it in preferred } + languages
    val choices = mapOf("" to context.getString(R.string.track_auto))
    val subtitles = choices + mapOf(
        TrackDefaults.FORCED to context.getString(R.string.track_forced_only),
        TrackDefaults.OFF to context.getString(R.string.auto_off)
    ) + ordered
    val audio = choices + ordered
    fun editor(focusText: Boolean) {
        fun picker(text: Boolean): Button {
            val options = if (text) subtitles else audio
            val selected = if (text) draft.subtitles else draft.audio
            val title = if (text) R.string.track_subtitles else R.string.track_audio
            val label = context.getString(R.string.track_preference, context.getString(title), options[selected])
            return button(label) {
                val keys = options.keys.toList()
                present(AlertDialog.Builder(context).setTitle(title)
                    .setSingleChoiceItems(options.values.toTypedArray(), keys.indexOf(selected)) { _, index ->
                        draft = if (text) draft.copy(subtitles = keys[index]) else draft.copy(audio = keys[index])
                        editor(text)
                    }
                    .setOnCancelListener { editor(text) })
            }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
        }
        val sound = picker(false)
        val captions = picker(true)
        lateinit var dialog: AlertDialog
        val body = column().apply {
            background = control(design.background)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            stack(text(context.getString(R.string.track_defaults), 19, true), 0)
            stack(text(context.getString(R.string.track_defaults_help), 14), 0)
            stack(sound)
            stack(captions)
            stack(text(context.getString(R.string.track_forced_help), 14), 4)
            stack(row().apply {
                flex(button(context.getString(R.string.guide_reset)) {
                    draft = TrackDefaults()
                    editor(false)
                })
                flex(button(context.getString(android.R.string.cancel)) { dialog.dismiss() }, gap = 8)
                flex(button(context.getString(R.string.guide_save), true) {
                    save(draft)
                    dialog.dismiss()
                }, gap = 8)
            }, 14)
        }
        dialog = present(AlertDialog.Builder(context).setView(scroll(body).apply { isFillViewport = false }))
        dialog.window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        dialog.window?.setLayout(minOf(dp(460), context.resources.displayMetrics.widthPixels - dp(32)), WRAP)
        if (tv) {
            val target = if (focusText) captions else sound
            target.post {
                if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
            }
        }
    }
    editor(false)
}
