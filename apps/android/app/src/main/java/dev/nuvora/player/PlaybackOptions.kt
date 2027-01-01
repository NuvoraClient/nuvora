package dev.nuvora.player

import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import android.graphics.Color
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PlaybackOptions(
    private val design: Design,
    private val engine: ExoPlayer,
    private val info: PlaybackInfo,
    private val video: VideoView?,
    private val timing: VideoTiming,
    private val episodes: Episodes? = null,
    private val switchEpisode: (Boolean) -> Unit = {},
    private val liveActions: () -> Map<Int, () -> Unit> = { emptyMap() },
    private val formats: StreamFormats? = null,
    private val active: () -> Delivery? = { null },
    private val choose: (Delivery?) -> Unit = {},
    private val sources: (() -> Unit)? = null,
    private val commands: Player = engine,
    private val save: (VideoSettings) -> Unit
) : ComponentDialog(design.context), Player.Listener {
    private val body = design.column()
    private val heading = design.text("", 18, true)
    private val close = design.button("") { back() }
    private var page = R.string.player_options
    private var chapters: Button? = null
    private val fields = mutableMapOf<Int, TextView>()
    private val refresh = object : Runnable {
        override fun run() {
            if (page != R.string.stats_title || !isShowing) return
            stats()
            body.postDelayed(this, 1000)
        }
    }

    init {
        onBackPressedDispatcher.addCallback { back() }
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        setCanceledOnTouchOutside(true)
        with(design) {
            setContentView(column().apply {
                background = control(design.background)
                val inset = dp(16)
                setPadding(inset, inset, inset, inset)
                addView(row().apply {
                    flex(heading)
                    addView(close)
                })
                stack(body, 6)
            })
        }
    }

    override fun onStart() {
        super.onStart()
        engine.addListener(this)
        window?.apply {
            setLayout(minOf(design.dp(448), context.resources.displayMetrics.widthPixels - design.dp(24)), WRAP)
            if (design.wide) {
                setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
                // Keep the TV video surface visible without a full-window dim layer.
                if (design.tv) {
                    clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    setWindowAnimations(0)
                } else setDimAmount(.45f)
            }
        }
        if (video == null) statistics() else menu()
    }

    override fun onStop() {
        body.removeCallbacks(refresh)
        engine.removeListener(this)
        super.onStop()
    }

    private fun back() {
        if (page == R.string.player_options || video == null) dismiss() else menu(page)
    }

    private fun display(title: Int, content: View, focus: View) {
        body.removeCallbacks(refresh)
        body.removeAllViews()
        fields.clear()
        page = title
        heading.setText(title)
        close.setText(if (title == R.string.player_options || video == null) R.string.mini_close else R.string.back)
        body.addView(content, MATCH, WRAP)
        if (design.tv) focus.post {
            if (focus.isInTouchMode) focus.requestFocusFromTouch() else focus.requestFocus()
        }
    }

    private fun change(next: VideoSettings) {
        timing.settings = next
        video?.applyPicture(next)
        save(next)
    }

    private fun menu(returnTo: Int = 0): Unit = with(design) {
        val rows = column()
        val updates = mutableListOf<() -> Unit>()
        fun update(next: VideoSettings) {
            change(next)
            updates.forEach { it() }
        }
        fun adjust(label: Int, limits: IntProgression, read: (VideoSettings) -> Int,
                   apply: (VideoSettings, Int) -> VideoSettings) {
            val name = context.getString(label)
            val value = text("", 15, true).apply {
                gravity = Gravity.CENTER
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            fun step(delta: Int) = button(if (delta > 0) "+" else "−") {
                val current = timing.settings
                val next = read(current) + delta
                if (next in limits.first..limits.last) update(apply(current, next))
            }
            val minus = step(-limits.step)
            val plus = step(limits.step)
            updates.add {
                val amount = read(timing.settings)
                val formatted = when {
                    label == R.string.picture_zoom -> "$amount%"
                    amount == 0 -> context.getString(R.string.delay_zero)
                    else -> context.getString(R.string.delay_value, amount)
                }
                value.text = formatted
                fun Button.describe(action: Int, available: Boolean) {
                    contentDescription = context.getString(R.string.adjust_value, context.getString(action), name, formatted)
                    isEnabled = available
                    alpha = if (available) 1f else .45f
                }
                val wasMinus = minus.hasFocus()
                val wasPlus = plus.hasFocus()
                minus.describe(R.string.decrease, amount > limits.first)
                plus.describe(R.string.increase, amount < limits.last)
                if (wasMinus && !minus.isEnabled) plus.requestFocus()
                if (wasPlus && !plus.isEnabled) minus.requestFocus()
            }
            rows.stack(text(name, 14), 4)
            rows.stack(row().apply {
                addView(minus, dp(60), WRAP)
                flex(value)
                addView(plus, dp(60), WRAP)
            }, 0)
        }

        var first: View? = sources?.let { open ->
            button(context.getString(R.string.show_sources)) {
                dismiss()
                open()
            }.also { rows.stack(it, 0) }
        }
        for ((label, run) in liveActions()) {
            val action = button(context.getString(label)) {
                dismiss()
                run()
            }
            if (first == null) first = action
            rows.stack(action, 5)
        }
        val jump = button("") { chapterList() }
        chapters = jump
        updateChapters()
        rows.stack(jump, 0)
        val stream = formats?.let { available ->
            button(context.getString(R.string.format_active, active()?.label ?: context.getString(R.string.track_auto))) {
                streamTypes(available)
            }.also { rows.stack(it, 6) }
        }
        val stats = button(context.getString(R.string.stats_title)) { statistics() }
        rows.stack(stats, 6)
        fun episode(item: Episode, next: Boolean) {
            val label = context.getString(if (next) R.string.episode_next else R.string.episode_previous)
            val number = context.getString(R.string.episode_number, item.season, item.episode)
            rows.stack(button("$label · $number\n" + item.title) {
                dismiss()
                switchEpisode(next)
            }.apply {
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, 6)
        }
        episodes?.next?.let { episode(it, true) }
        episodes?.previous?.let { episode(it, false) }
        rows.stack(text(context.getString(R.string.player_options_help), 14))
        adjust(R.string.audio_delay, VideoSettings.audioRange, { it.audioMs }) { old, ms -> old.copy(audioMs = ms) }
        adjust(R.string.subtitle_delay, VideoSettings.subtitleRange, { it.subtitleMs }) { old, ms -> old.copy(subtitleMs = ms) }
        val ratio = button("") { ratios() }
        val crop = button("") { update(timing.settings.copy(crop = !timing.settings.crop)) }
        updates.add {
            val settings = timing.settings
            ratio.text = context.getString(R.string.track_preference,
                context.getString(R.string.aspect_ratio), context.getString(settings.ratio.label))
            crop.text = context.getString(R.string.track_preference, context.getString(R.string.picture_crop),
                context.getString(if (settings.crop) R.string.crop_on else R.string.auto_off))
        }
        rows.stack(ratio)
        rows.stack(crop, 6)
        adjust(R.string.picture_zoom, VideoSettings.zoomRange, { it.zoom }) { old, zoom -> old.copy(zoom = zoom) }
        rows.stack(button(context.getString(R.string.video_reset)) { update(VideoSettings()) })
        updates.forEach { it() }
        display(R.string.player_options, scroll(rows).apply { isFillViewport = false }, when (returnTo) {
            R.string.aspect_ratio -> ratio
            R.string.stats_stream_type -> stream ?: stats
            R.string.stats_title -> stats
            else -> first ?: if (jump.isEnabled) jump else stats
        })
    }

    fun showFormats() {
        show()
        formats?.let { streamTypes(it) }
    }
    private fun streamTypes(available: StreamFormats) = with(design) {
        val rows = column()
        var focus: View = close
        fun option(type: Delivery?) {
            val selected = type == available.preferred
            val label = type?.label ?: context.getString(R.string.track_auto)
            val name = if (type != null && type == active()) context.getString(R.string.format_playing, label) else label
            val item = button(if (selected) "✓  $name" else name, selected) {
                dismiss()
                choose(type)
            }
            rows.stack(item, 6)
            if (selected) focus = item
        }
        option(null)
        available.choices.keys.forEach(::option)
        rows.stack(text(context.getString(if (available.choices.size == 1) R.string.format_only else R.string.format_hint), 14))
        display(R.string.stats_stream_type, scroll(rows), focus)
    }

    private fun ratios() = with(design) {
        val rows = column()
        var target: View = close
        for (ratio in VideoRatio.entries) {
            val current = ratio == timing.settings.ratio
            val choice = button(context.getString(ratio.label), current) {
                change(timing.settings.copy(ratio = ratio))
                menu(R.string.aspect_ratio)
            }
            if (current) {
                target = choice
                choice.contentDescription = context.getString(R.string.track_selected, choice.text)
                choice.setCompoundDrawablesRelative(null, null, icon(R.drawable.ic_check, textColor), null)
            }
            rows.stack(choice, 5)
        }
        display(R.string.aspect_ratio, scroll(rows).apply { isFillViewport = false }, target)
    }

    private fun updateChapters() {
        val label = when {
            engine.playerError != null -> R.string.failed
            engine.currentTracks.isEmpty && (engine.playbackState == Player.STATE_IDLE ||
                engine.playbackState == Player.STATE_BUFFERING) -> R.string.track_loading
            engine.chapters().isEmpty() -> R.string.no_chapters
            !commands.canJump() -> R.string.cannot_seek
            else -> R.string.chapters
        }
        chapters?.apply {
            setText(label)
            isEnabled = label == R.string.chapters
            alpha = if (isEnabled) 1f else .65f
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_TRACKS_CHANGED, Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_AVAILABLE_COMMANDS_CHANGED, Player.EVENT_PLAYER_ERROR, Player.EVENT_PLAYBACK_STATE_CHANGED)) {
            if (page == R.string.player_options) updateChapters()
            else if (page == R.string.chapters && (!commands.canJump() || engine.chapters().isEmpty())) menu()
        }
    }

    private fun chapterList() = with(design) {
        val points = engine.chapters()
        if (!commands.canJump() || points.isEmpty()) return@with updateChapters()
        val selected = points.indexOfLast { it.position <= engine.currentPosition }
        val list = ListView(context).apply {
            selector = control()
            adapter = object : BaseAdapter() {
                override fun getCount() = points.size
                override fun getItem(position: Int) = points[position]
                override fun getItemId(position: Int) = points[position].position
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val point = points[position]
                    val title = point.title.ifBlank { context.getString(R.string.chapter_title, position + 1) }
                    val label = context.getString(R.string.track_preference,
                        DateUtils.formatElapsedTime(point.position / 1000), title)
                    return (convertView as? TextView ?: text("", 16, true)).apply {
                        text = label
                        setTextColor(if (position == selected) accent else textColor)
                        minHeight = dp(52)
                        setPadding(dp(12), dp(6), dp(12), dp(6))
                        gravity = Gravity.CENTER_VERTICAL
                        contentDescription = if (position == selected)
                            context.getString(R.string.track_selected, label) else label
                    }
                }
            }
            setOnItemClickListener { _, _, index, _ ->
                if (commands.jumpTo(points[index])) dismiss() else menu()
            }
            setSelection(selected.coerceAtLeast(0))
        }
        display(R.string.chapters, list, list)
    }

    private fun statistics() = with(design) {
        val rows = column()
        display(R.string.stats_title, scroll(rows).apply { isFillViewport = false }, close)
        for (key in listOf(R.string.stats_playback, R.string.stats_stream_type, R.string.stats_container, R.string.stats_bitrate,
                R.string.stats_video, R.string.stats_video_format, R.string.stats_picture,
                R.string.stats_frames, R.string.stats_audio, R.string.stats_sound, R.string.stats_buffer,
                R.string.stats_transfer, R.string.stats_estimate, R.string.stats_start, R.string.video_decoder,
                R.string.audio_output, R.string.display_output, R.string.display_hdr, R.string.decoder_hdr)) {
            fields[key] = text("", 16, true).apply {
                background=control()
                setPadding(dp(14),dp(10),dp(14),dp(10))
            }.also { rows.stack(it, 6) }
        }
        stats()
        if (info.profiles == null) lifecycleScope.launch {
            val profiles = withContext(Dispatchers.IO) { runCatching { hdrDecoderProfiles() }.getOrNull() }
            info.profiles = profiles?.joinToString()?.ifEmpty { context.getString(R.string.hdr_none) }
                ?: context.getString(R.string.stats_missing)
        }
        body.postDelayed(refresh, 1000)
    }

    private fun stats() {
        val readings = info.lines(design.context, engine).toMap()
        fields.forEach { (key, field) ->
            val value = readings[key]
            field.visibility = if (value == null) View.GONE else View.VISIBLE
            if (value != null) {
                val name=context.getString(key)
                val label=name+"\n"+value
                if(field.text.toString()!=label) field.text=android.text.SpannableString(label).apply {
                    setSpan(android.text.style.ForegroundColorSpan(design.accent),0,name.length,0)
                    setSpan(android.text.style.RelativeSizeSpan(.85f),0,name.length,0)
                }
            }
        }
    }
}
