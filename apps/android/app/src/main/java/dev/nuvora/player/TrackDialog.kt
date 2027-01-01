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
internal data class TrackOption(val label: String, val selected: Boolean, val selection: TrackSelectionOverride?,
                               val language: String? = null) {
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
                val name=names.getTrackName(format)
                val details=buildList {
                    add(format.trackDetails())
                    if (type == C.TRACK_TYPE_TEXT && format.subtitleInfo().sdh) add("SDH")
                    if(format.sampleRate>0) add("${format.sampleRate/1000.0} kHz")
                    if(format.frameRate>0) add("%.2f fps".format(java.util.Locale.ROOT,format.frameRate))
                    if(format.bitrate>0 && !name.contains("bps",true))add("${format.bitrate/1000} kbps")
                    if(format.selectionFlags and C.SELECTION_FLAG_DEFAULT!=0)add("Default")
                }.filter { it.isNotBlank() && !name.contains(it,true) }.distinct()
                val label = listOf(name,details.joinToString(" · ")).filter(String::isNotBlank).joinToString("\n")
                val forced = if (type == C.TRACK_TYPE_TEXT) format.subtitleInfo().forced && !name.contains("forced",true) else format.selectionFlags and C.SELECTION_FLAG_FORCED != 0
                add(TrackOption(if (forced) context.getString(R.string.track_forced, label) else label,
                    group.isTrackSelected(index), TrackSelectionOverride(group.mediaTrackGroup, index), format.language))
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
                       close: () -> Unit, captions: AddonCaptions? = null,
                       focus: Any? = null, picker: CaptionPicker = CaptionPicker(design), choose: (TrackOption) -> Unit) = with(design) {
    val exit = button(context.getString(R.string.mini_close), click = close).apply { tag = "close" }
    val panels=row().apply { gravity=Gravity.TOP }
    val split=wide && context.resources.configuration.screenWidthDp>=760
    val stack=column()
    var list=stack
    var first: View? = null
    var active: View? = null
    fun addChoice(key: Any, label: String, selected: Boolean, click: () -> Unit) {
        val row = button(label, selected, click).apply {
            tag = key
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setSingleLine(false)
            ellipsize = null
            setPadding(dp(12), dp(8), dp(12), dp(8))
            compoundDrawablePadding = dp(6)
            if (selected) {
                setCompoundDrawablesRelative(null, null, icon(R.drawable.ic_check, textColor), null)
                contentDescription = context.getString(R.string.track_selected, label)
            }
        }
        if (first == null) first = row
        if (active == null && selected) active = row
        list.stack(row, 5)
    }
    fun section(type: Int, title: Int, empty: Int) {
        val options = trackOptions(design, tracks, type)
        val heading=text(context.getString(title),16,true).apply { setTextColor(contrast(accent,design.background)) }
        if(split) {
            list=column()
            val panel=column().apply {
                stack(heading,0)
                flex(scroll(list).apply { isFillViewport=false; isVerticalScrollBarEnabled=true },1f,3)
            }
            panels.addView(panel,android.widget.LinearLayout.LayoutParams(0,MATCH,1f).apply {
                if(panels.childCount>0)marginStart=dp(12)
            })
        } else list.stack(heading,8)
        if (type == C.TRACK_TYPE_TEXT && captions != null) {
            val groups = captionGroups(options, captions.options, captions.selected, choose, {
                captions.choose(it)
                close()
            })
            picker.update(groups)
            if (captions.failed) {
                val retry = context.getString(R.string.caption_failed) + " · " + context.getString(R.string.retry)
                addChoice("reload", retry, false, captions::reload)
            }
            if (groups.isNotEmpty() || captions.loading || captions.failed || captions.bitmapFile != null) {
                val off = TrackOption(context.getString(R.string.auto_off),
                    captions.selected == null && !captions.bitmapSelected && !tracks.isTypeSelected(type), null)
                addChoice("off", off.label, off.selected) { choose(off) }
                if (captions.bitmapFile != null) addChoice("pgs", "PGS file", captions.bitmapSelected) {
                    captions.chooseFile()
                    close()
                }
                for (group in groups) {
                    addChoice("lang-" + group.language, group.label, group.selected) { picker.open(group) }
                }
                if (captions.loading) list.stack(text(context.getString(R.string.caption_loading), 14), 4)
                return
            }
        }
        if (options.isEmpty()) {
            val message = if (tracks.containsType(type)) R.string.track_unsupported else empty
            list.stack(text(context.getString(message)), 0)
        }
        for (option in options) {
            addChoice(option.selection ?: "off", option.label, option.selected) { choose(option) }
        }
    }
    if (failed || loading) {
        stack.stack(text(context.getString(if (failed) R.string.failed else R.string.track_loading)))
    } else {
        section(C.TRACK_TYPE_AUDIO, R.string.track_audio, R.string.track_none_audio)
        section(C.TRACK_TYPE_TEXT, R.string.track_subtitles, R.string.track_none_subtitles)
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
        if(split && panels.childCount>0)flex(panels,1f,8)
        else flex(scroll(stack).apply { isFillViewport=false },1f,4)
        if (tv) {
            val target = focus?.let { findViewWithTag<View>(it) } ?: active ?: first ?: exit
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

    private val picker = CaptionPicker(design)

    override fun onStart() {
        super.onStart()
        captions?.changed = ::render
        player.addListener(this)
        render()
    }

    override fun onStop() {
        captions?.changed = null
        picker.dismiss()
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
        val content = trackMenu(design, tracks, loading, player.playerError != null, ::dismiss, captions, currentFocus?.tag, picker) { choice ->
            if (tracks == player.currentTracks) {
                if(choice.selection==null || choice.selection.type==C.TRACK_TYPE_TEXT) captions?.clear()
                player.trackSelectionParameters = choice.applyTo(player.trackSelectionParameters)
                dismiss()
            } else render()
        }
        setContentView(content)
        val metrics=context.resources.displayMetrics
        window?.setLayout(minOf(design.dp(if(design.wide)960 else 540),metrics.widthPixels-design.dp(28)),
            minOf(design.dp(680),metrics.heightPixels-design.dp(40)))
    }
}
