package dev.nuvora.player

import android.app.Dialog
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.Window
import androidx.core.graphics.drawable.toDrawable
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.ui.DefaultTrackNameProvider

// The group and index together identify a track. Labels and languages need not be unique.
internal data class TrackOption(val label: String, val selected: Boolean, val selection: TrackSelectionOverride?) {
    fun applyTo(parameters: TrackSelectionParameters): TrackSelectionParameters {
        val type = selection?.type ?: C.TRACK_TYPE_TEXT
        val builder = parameters.buildUpon().setTrackTypeDisabled(type, selection == null)
        if (selection == null) builder.clearOverridesOfType(type) else builder.setOverrideForType(selection)
        return builder.build()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun trackOptions(design: Design, tracks: Tracks, type: Int): List<TrackOption> {
    val context = design.context
    val names = DefaultTrackNameProvider(context.resources)
    val rows = buildList {
        for (group in tracks.groups) {
            if (group.type != type) continue
            for (index in 0 until group.length) {
                if (!group.isTrackSupported(index)) continue
                val format = group.getTrackFormat(index)
                val label = listOf(names.getTrackName(format),format.trackDetails())
                    .filter(String::isNotBlank).distinct().joinToString(" · ")
                val forced = format.selectionFlags and C.SELECTION_FLAG_FORCED != 0
                add(TrackOption(if (forced) context.getString(R.string.track_forced, label) else label,
                    group.isTrackSelected(index), TrackSelectionOverride(group.mediaTrackGroup, index)))
            }
        }
    }
    if (rows.isEmpty()) return rows
    val counts = rows.groupingBy { it.label }.eachCount()
    val result = mutableListOf<TrackOption>()
    if (type == C.TRACK_TYPE_TEXT) {
        result.add(TrackOption(context.getString(R.string.auto_off), !tracks.isTypeSelected(type), null))
    }
    rows.forEachIndexed { index, row ->
        result.add(if (counts[row.label] == 1) row else
            row.copy(label = context.getString(R.string.track_number, row.label, index + 1)))
    }
    return result
}

internal fun trackMenu(design: Design, tracks: Tracks, loading: Boolean, failed: Boolean,
                       close: () -> Unit, captions: AddonCaptions? = null, choose: (TrackOption) -> Unit) = with(design) {
    val exit = button(context.getString(R.string.mini_close), click = close)
    val list = column()
    var first: View? = null
    var active: View? = null
    fun section(type: Int, title: Int, empty: Int) {
        list.stack(text(context.getString(title), 15, true).apply { setTextColor(accent) })
        val options = trackOptions(design, tracks, type)
        if (options.isEmpty()) {
            val message = if (tracks.containsType(type)) R.string.track_unsupported else empty
            list.stack(text(context.getString(message)), 0)
        }
        for (option in options) {
            val row = button(option.label, option.selected) { choose(option) }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                if (option.selected) {
                    setCompoundDrawablesRelative(null, null, icon(R.drawable.ic_check, textColor), null)
                    contentDescription = context.getString(R.string.track_selected, option.label)
                }
            }
            if (first == null) first = row
            if (active == null && option.selected) active = row
            list.stack(row, 5)
        }
    }
    if (failed || loading) {
        list.stack(text(context.getString(if (failed) R.string.failed else R.string.track_loading)))
    } else {
        section(C.TRACK_TYPE_AUDIO, R.string.track_audio, R.string.track_none_audio)
        section(C.TRACK_TYPE_TEXT, R.string.track_subtitles, R.string.track_none_subtitles)
        if(captions!=null) list.stack(button(captions.label) { close(); captions.show() },5)
        if(tracks.containsType(C.TRACK_TYPE_VIDEO)) section(C.TRACK_TYPE_VIDEO,R.string.stats_video,R.string.track_unsupported)
    }
    column().apply {
        background = control(design.background)
        val inset = dp(if (tv) 20 else 16)
        setPadding(inset, inset, inset, inset)
        addView(row().apply {
            flex(text(context.getString(R.string.track_menu), 19, true))
            addView(exit)
        })
        addView(scroll(list).apply { isFillViewport = false }, MATCH, WRAP)
        if (tv) {
            val target = active ?: first ?: exit
            target.post {
                if (target.isInTouchMode) target.requestFocusFromTouch() else target.requestFocus()
            }
        }
    }
}

internal class TrackDialog(private val design: Design, private val player: Player, private val captions:AddonCaptions?=null) :
    Dialog(design.context), Player.Listener {
    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        setCanceledOnTouchOutside(true)
    }

    override fun onStart() {
        super.onStart()
        player.addListener(this)
        render()
    }

    override fun onStop() {
        player.removeListener(this)
        super.onStop()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.contains(Player.EVENT_TRACKS_CHANGED) || events.contains(Player.EVENT_PLAYER_ERROR) ||
            (player.currentTracks.isEmpty && events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED))) render()
    }

    private fun render() {
        val tracks = player.currentTracks
        val loading = tracks.isEmpty && player.playbackState == Player.STATE_BUFFERING
        val content = trackMenu(design, tracks, loading, player.playerError != null, ::dismiss,captions) { choice ->
            if (tracks == player.currentTracks) {
                if(choice.selection==null || choice.selection.type==C.TRACK_TYPE_TEXT) captions?.clear()
                player.trackSelectionParameters = choice.applyTo(player.trackSelectionParameters)
                dismiss()
            } else render()
        }
        setContentView(content)
        window?.setLayout(minOf(design.dp(420), context.resources.displayMetrics.widthPixels - design.dp(32)), WRAP)
    }
}
