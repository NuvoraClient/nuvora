package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.Color
import android.content.Context
import android.view.Gravity
import android.widget.Button
import androidx.core.content.edit
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isEmpty
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters
import java.util.Locale

private val autoplaySeconds = listOf(0, 5, 10, 15)
private val seekSeconds = listOf(5, 10, 15, 20, 30, 60)

// Empty means leave the player's system-aware default alone. Other values are
// ISO language codes, except for the two explicit subtitle modes.
internal enum class SkipMode(val label:String) { BUTTON("Show button"), AUTO("Automatic"), OFF("Disabled") }
internal data class TrackDefaults(
    val audio: String = "", val subtitles: String = "", val appearance: SubtitleAppearance = SubtitleAppearance(),
    val rewindSeconds: Int = 5, val forwardSeconds: Int = 15, val video: VideoSettings = VideoSettings(),
    val autoplay: Int = 10, val buffer: LiveBuffer = LiveBuffer.AUTO,
    val output: OutputSettings = OutputSettings(),
    val skips:Map<Segment,SkipMode> = emptyMap(),
    val subtitleOrder:List<String> = subtitleTypes
) {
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

    fun locks(scope:String)=org.json.JSONObject(prefs.getString("locks:$scope",null) ?: "{}")
    fun policy(scope:String,value:org.json.JSONObject)=prefs.edit { putString("locks:$scope",value.toString()) }
    fun read(scope:String):TrackDefaults {
        val policy=locks(scope)
        return raw(scope).overlay { policy.opt(it) }
    }
    fun raw(scope: String): TrackDefaults {
        val audio = prefs.getString("audio:$scope", null)
        val text = prefs.getString("text:$scope", null)
        val size = prefs.getString("size:$scope", null)
        val style = prefs.getString("style:$scope", null)
        val appearance = SubtitleAppearance(
            SubtitleSize.entries.find { it.name == size } ?: SubtitleSize.AUTO,
            SubtitleStyle.entries.find { it.name == style } ?: SubtitleStyle.AUTO
        )
        val defaults = TrackDefaults()
        fun interval(key: String, fallback: Int) =
            prefs.getInt("$key:$scope", fallback).takeIf { it in seekSeconds } ?: fallback
        val ratio = prefs.getString("ratio:$scope", null)
        fun setting(key: String, range: IntProgression, fallback: Int = 0) =
            prefs.getInt("$key:$scope", fallback).takeIf { it in range } ?: fallback
        val video = VideoSettings(
            setting("audioDelay", VideoSettings.audioRange),
            setting("textDelay", VideoSettings.subtitleRange),
            VideoRatio.entries.find { it.name == ratio } ?: VideoRatio.SOURCE,
            prefs.getBoolean("crop:$scope", false),
            setting("zoom", VideoSettings.zoomRange, 100)
        )
        val output = OutputSettings(
            DisplayMatch.entries.find { it.name == prefs.getString("match:$scope", null) } ?: DisplayMatch.SEAMLESS,
            Decoder.entries.find { it.name == prefs.getString("decoder:$scope", null) } ?: Decoder.AUTO,
            prefs.getBoolean("passthrough:$scope", true)
        )
        return TrackDefaults(audio?.takeIf { it in languageCodes }.orEmpty(), text?.takeIf {
            it == TrackDefaults.FORCED || it == TrackDefaults.OFF || it in languageCodes
        }.orEmpty(), appearance, interval("rewind", defaults.rewindSeconds), interval("forward", defaults.forwardSeconds), video,
            prefs.getInt("autoplay:$scope", defaults.autoplay).takeIf { it in autoplaySeconds } ?: defaults.autoplay,
            LiveBuffer.entries.find { it.name == prefs.getString("buffer:$scope", null) } ?: LiveBuffer.AUTO, output,
            Segment.entries.associateWith { kind ->
                SkipMode.entries.find { it.name==prefs.getString("skip:$kind:$scope",null) } ?: SkipMode.BUTTON
            }.filterValues { it!=SkipMode.BUTTON },
            priorityList(prefs.getString("subtitleTypeOrder:$scope",null)?.let { org.json.JSONArray(it) },subtitleTypes) ?: subtitleTypes)
    }

    fun save(scope:String,value:TrackDefaults) {
        val locks=locks(scope)
        val original=raw(scope).portable()
        saveRaw(scope,value.overlay { if(locks.has(it))original[it] else null })
    }
    fun saveRaw(scope: String, defaults: TrackDefaults) = prefs.edit {
        putString("subtitleTypeOrder:$scope",org.json.JSONArray(defaults.subtitleOrder).toString())
        putString("audio:$scope", defaults.audio.ifEmpty { null })
        putString("text:$scope", defaults.subtitles.ifEmpty { null })
        putString("size:$scope", defaults.appearance.size.takeUnless { it == SubtitleSize.AUTO }?.name)
        putString("style:$scope", defaults.appearance.style.takeUnless { it == SubtitleStyle.AUTO }?.name)
        putString("buffer:$scope", defaults.buffer.name)
        for(kind in Segment.entries) putString("skip:$kind:$scope",defaults.skips[kind]?.name)
        putString("match:$scope", defaults.output.match.name)
        putString("decoder:$scope", defaults.output.decoder.name)
        putBoolean("passthrough:$scope", defaults.output.passthrough)
        putInt("autoplay:$scope", defaults.autoplay)
        putInt("rewind:$scope", defaults.rewindSeconds)
        putInt("forward:$scope", defaults.forwardSeconds)
        putInt("audioDelay:$scope", defaults.video.audioMs)
        putInt("textDelay:$scope", defaults.video.subtitleMs)
        putString("ratio:$scope", defaults.video.ratio.name)
        putBoolean("crop:$scope", defaults.video.crop)
        putInt("zoom:$scope", defaults.video.zoom)
    }
}

internal val languages by lazy {
    languageCodes.associateWith { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH) }
        .entries.sortedBy { it.value }.associate { it.toPair() }
}

internal fun trackDefaultsDialog(
    design: Design, saved: TrackDefaults, present: (AlertDialog.Builder) -> AlertDialog, locks:Set<String> = emptySet(), save: (TrackDefaults) -> Unit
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
    val sizes = SubtitleSize.entries.associateWith {
        if (it == SubtitleSize.AUTO) context.getString(R.string.track_auto) else "${it.percent}%"
    }
    val styles = SubtitleStyle.entries.associateWith { context.getString(it.label) }
    val intervals = seekSeconds.associateWith { context.resources.getQuantityString(R.plurals.seek_seconds, it, it) }
    val config = context.resources.configuration
    val split = config.screenWidthDp >= 720
    val stacked = config.screenWidthDp < 360 && config.fontScale > 1.15f ||
        config.screenWidthDp < 480 && config.fontScale > 1.5f
    fun editor(focus: Int = R.string.track_audio, offset: Int = 0) {
        val body = column()
        val content = scroll(body).apply { isFillViewport = false }
        lateinit var target: Button
        fun <T> picker(title: Int, options: Map<T, String>, selected: T, change: (T) -> Unit): Button {
            val label = context.getString(R.string.track_preference, context.getString(title), options[selected])
            val field=mapOf(R.string.track_audio to "audio",R.string.track_subtitles to "subtitles",
                R.string.caption_size to "size",R.string.caption_style to "style",R.string.seek_rewind to "rewind",
                R.string.seek_forward to "forward",R.string.episode_autoplay to "autoplay",R.string.live_buffer to "buffer",
                R.string.display_match to "matchDisplay",R.string.video_decoder to "decoder",
                R.string.passthrough to "passthrough")[title] ?: Segment.entries.find { it.label==title }?.setting
            val locked=field!=null && field in locks
            return button(if(locked)"🔒 $label · Managed by administrator" else label) {
                if(locked)return@button
                val keys = options.keys.toList()
                val position = content.scrollY
                present(AlertDialog.Builder(context).setTitle(title)
                    .setSingleChoiceItems(options.values.toTypedArray(), keys.indexOf(selected)) { _, index ->
                        change(keys[index])
                        editor(title, position)
                    }
                    .setOnCancelListener { editor(title, position) })
            }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                if (title == focus) target = this
            }
        }
        val preview = subtitlePreview(draft.appearance)
        val fields = column().apply {
            stack(picker(R.string.track_audio, audio, draft.audio) { draft = draft.copy(audio = it) }, 0)
            stack(picker(R.string.track_subtitles, subtitles, draft.subtitles) { draft = draft.copy(subtitles = it) })
            val locked = "subtitleTypeOrder" in locks
            stack(button("Subtitle type priority · " + draft.subtitleOrder.joinToString(" › ") +
                if (locked) " · Managed by administrator" else "") {
                if (!locked) priorityEditor("Subtitle type priority",draft.subtitleOrder,subtitleTypes,
                    host=body) { order ->
                    draft=draft.copy(subtitleOrder=order ?: subtitleTypes)
                    editor(R.string.track_subtitles, content.scrollY)
                }
            })
            if (draft.subtitles == TrackDefaults.FORCED) {
                stack(text(context.getString(R.string.track_forced_help), 14), 0)
            }
            if (!split) {
                stack(preview, 14)
                preview.layoutParams.height = dp(124)
            }
            stack(picker(R.string.caption_size, sizes, draft.appearance.size) {
                draft = draft.copy(appearance = draft.appearance.copy(size = it))
            })
            stack(picker(R.string.caption_style, styles, draft.appearance.style) {
                draft = draft.copy(appearance = draft.appearance.copy(style = it))
            })
        }
        lateinit var dialog: AlertDialog
        val actions = if (stacked) column() else row()
        fun action(label: Int, primary: Boolean = false, click: () -> Unit) {
            val control = button(context.getString(label), primary, click)
            if (stacked) actions.stack(control, 4)
            else actions.flex(control, gap = if (actions.isEmpty()) 0 else 8)
        }
        action(R.string.guide_reset) {
            draft = TrackDefaults().overlay { if(it in locks)saved.portable()[it] else null }
            editor()
        }
        action(android.R.string.cancel) { dialog.dismiss() }
        action(R.string.guide_save, true) {
            save(draft)
            dialog.dismiss()
        }
        body.apply {
            background = control(design.background)
            setPadding(dp(20), dp(12), dp(20), dp(16))
            stack(text(context.getString(R.string.track_defaults), 19, true), 0)
            stack(text(context.getString(R.string.track_defaults_help), 14), 0)
            if (split) stack(row().apply {
                flex(fields)
                flex(preview, gap = 16)
                preview.layoutParams.height = dp(222)
            }) else stack(fields)
            val rewind = picker(R.string.seek_rewind, intervals, draft.rewindSeconds) {
                draft = draft.copy(rewindSeconds = it)
            }
            val forward = picker(R.string.seek_forward, intervals, draft.forwardSeconds) {
                draft = draft.copy(forwardSeconds = it)
            }
            if (split) stack(row().apply {
                flex(rewind)
                flex(forward, gap = 16)
            }) else {
                stack(rewind)
                stack(forward)
            }
            val countdowns = autoplaySeconds.associateWith {
                if (it == 0) context.getString(R.string.auto_off) else intervals.getValue(it)
            }
            stack(picker(R.string.episode_autoplay, countdowns, draft.autoplay) { draft = draft.copy(autoplay = it) })
            val buffers = LiveBuffer.entries.associateWith { context.getString(it.label) }
            stack(picker(R.string.live_buffer, buffers, draft.buffer) { draft = draft.copy(buffer = it) })
            stack(text("Playback segments",17,true),16)
            stack(text("TheIntroDB receives the title ID, episode number and duration. Disable all four to turn off lookups.",14),0)
            for(kind in Segment.entries) {
                val modes=SkipMode.entries.associateWith { it.label }
                stack(picker(kind.label,modes,draft.skips[kind] ?: SkipMode.BUTTON) { mode ->
                    draft=draft.copy(skips=if(mode==SkipMode.BUTTON)draft.skips-kind else draft.skips+(kind to mode))
                })
            }
            stack(text(context.getString(R.string.output_title), 17, true), 16)
            val modes = DisplayMatch.entries.associateWith { context.getString(it.label) }
            stack(picker(R.string.display_match, modes, draft.output.match) {
                draft = draft.copy(output = draft.output.copy(match = it))
            }, 0)
            stack(text(context.getString(R.string.match_help), 14), 0)
            val decoders = Decoder.entries.associateWith { context.getString(it.label) }
            stack(picker(R.string.video_decoder, decoders, draft.output.decoder) {
                draft = draft.copy(output = draft.output.copy(decoder = it))
            })
            val routes = mapOf(true to context.getString(R.string.track_auto), false to context.getString(R.string.auto_off))
            stack(picker(R.string.passthrough, routes, draft.output.passthrough) {
                draft = draft.copy(output = draft.output.copy(passthrough = it))
            })
            stack(text(context.getString(R.string.passthrough_help), 14), 0)
            stack(actions, 16)
        }
        dialog = present(AlertDialog.Builder(context).setView(content))
        dialog.window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        val width = minOf(dp(if (split) 760 else 460), context.resources.displayMetrics.widthPixels - dp(32))
        dialog.window?.setLayout(width, WRAP)
        if (offset > 0) content.post { content.scrollTo(0, offset) }
        if (tv) {
            target.post {
                if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
            }
        }
    }
    editor()
}
