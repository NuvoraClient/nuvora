package dev.nuvora.player

import android.app.Activity
import android.os.Build
import android.view.Display
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.video.FixedFrameRateEstimator
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import kotlin.math.abs
import kotlin.math.round

internal data class OutputMode(val id: Int, val width: Int, val height: Int, val hz: Float)

private fun Display.Mode.output() = OutputMode(modeId, physicalWidth, physicalHeight, refreshRate)

// Keep 23.976 distinct from 24 (and 59.94 from 60). Prefer an exact
// resolution when available, otherwise match cadence at the original size.
internal fun matchMode(match: DisplayMatch, original: OutputMode, modes: List<OutputMode>,
                       width: Int, height: Int, fps: Float): OutputMode? {
    if (match != DisplayMatch.RATE && match != DisplayMatch.SOURCE) return null
    fun source(mode: OutputMode) = match == DisplayMatch.SOURCE && mode.width == width && mode.height == height
    fun compatible(hz: Float): Boolean {
        if (fps !in 1f..240f) return abs(hz - original.hz) < .01f
        val multiple = round(hz / fps)
        return multiple >= 1 && abs(hz - multiple * fps) < .01f
    }
    return modes.filter {
        (source(it) || it.width == original.width && it.height == original.height) && compatible(it.hz)
    }.minWithOrNull(compareByDescending<OutputMode> { source(it) }
        .thenByDescending { it.id == original.id }.thenBy { it.hz })
}

@Suppress("DEPRECATION")
internal fun Display.hdrTypes(): IntArray = if (Build.VERSION.SDK_INT >= 34) mode.supportedHdrTypes
    else hdrCapabilities.supportedHdrTypes

internal fun hdrName(type: Int) = when (type) {
    Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
    Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
    Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
    Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
    else -> null
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun Format.requiredHdr() = when {
    sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION -> Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION
    colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> Display.HdrCapabilities.HDR_TYPE_HDR10
    colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> Display.HdrCapabilities.HDR_TYPE_HLG
    else -> null
}

// A disruptive HDMI switch can remove passthrough until a new player is
// created. Keep seamless hints only unless PCM is active or a supported
// local audio alternative is available for automatic selection.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun Tracks.canSwitchDisplay(encoding: Int?, manualAudio: Boolean): Boolean {
    if (!isTypeSelected(C.TRACK_TYPE_AUDIO)) return true
    if (encoding != null && Util.isEncodingLinearPcm(encoding)) return true
    if (manualAudio) return false
    return groups.any { group ->
        group.type == C.TRACK_TYPE_AUDIO && (0 until group.length).any { index ->
            !group.isTrackSelected(index) && group.isTrackSupported(index) &&
                when (group.getTrackFormat(index).sampleMimeType) {
                    MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_RAW, MimeTypes.AUDIO_MPEG -> true
                    else -> false
                }
        }
    }
}

// Media3 supplies seamless Surface frame rate hints. Only an explicit
// preference may also request a disruptive window mode switch.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class DisplayMatching(
    private val activity: Activity, private val player: ExoPlayer, private val match: DisplayMatch,
    private val frameFormat: FrameFormat
) : AnalyticsListener {
    private val window = activity.window
    private val root = window.decorView
    private val previous = window.attributes.preferredDisplayModeId
    private val initial = root.display?.mode?.output()
    private var released = false
    var measuredFps = Format.NO_VALUE.toFloat()
        private set

    // Some Matroska streams omit the nominal rate. Estimate it from actual
    // presentation timestamps on the playback thread, independent of speed.
    private val estimator = FixedFrameRateEstimator { estimate ->
        root.post {
            if (!released) {
                measuredFps = estimate
                schedule()
            }
        }
    }
    private var measuredFormat: Format? = null
    private val frames = VideoFrameMetadataListener { timestampUs, _, format, output ->
        frameFormat.frame(format, output)
        if (measuredFormat !== format) {
            measuredFormat = format
            estimator.onFormatChanged(format.frameRate)
        }
        if (format.frameRate <= 0) estimator.onNextFrame(timestampUs * 1000)
    }

    init {
        player.setVideoFrameMetadataListener(frames)
    }

    // HDMI renegotiation can briefly remove a receiver. If Media3 cannot
    // restore sound or select an alternative, give up the mode once per play.
    private var requested = previous
    private var audioEncoding: Int? = null
    private var protectAudio = false
    private var reverted = false
    private val checkAudio = Runnable {
        if (protectAudio && !player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) {
            reverted = true
            restore()
        }
    }
    private val update = Runnable {
        if (!player.isPlaying || !player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO) ||
            activity.isInMultiWindowMode) restore()
        else request(target() ?: previous)
    }

    private fun target(): Int? {
        val original = initial ?: return null
        val display = root.display ?: return null
        val format = player.videoFormat ?: return null
        val manual = player.trackSelectionParameters.overrides.values.any { it.type == C.TRACK_TYPE_AUDIO }
        if (!player.currentTracks.canSwitchDisplay(audioEncoding, manual)) return null
        val hdr = format.requiredHdr()
        val modes = display.supportedModes.filter {
            hdr == null || Build.VERSION.SDK_INT < 34 || hdr in it.supportedHdrTypes
        }
        val rotated = format.rotationDegrees % 180 != 0
        val best = matchMode(match, original, modes.map { it.output() },
            if (rotated) format.height else format.width,
            if (rotated) format.width else format.height,
            (format.frameRate.takeIf { it > 0 } ?: measuredFps) * player.playbackParameters.speed)
        return best?.id?.takeUnless { it == original.id }
    }

    private fun request(id: Int) {
        if (id == requested) return
        root.removeCallbacks(checkAudio)
        protectAudio = id != previous && player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
        val params = window.attributes
        params.preferredDisplayModeId = id
        window.attributes = params
        requested = id
    }

    fun release() {
        released = true
        player.clearVideoFrameMetadataListener(frames)
        restore()
    }

    fun schedule() {
        if (match != DisplayMatch.RATE && match != DisplayMatch.SOURCE) return
        root.removeCallbacks(update)
        if (!reverted && player.isPlaying) root.postDelayed(update, 800)
    }

    fun restore() {
        root.removeCallbacks(update)
        request(previous)
    }

    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime,
                                         audioTrackConfig: AudioSink.AudioTrackConfig) {
        audioEncoding = audioTrackConfig.encoding
        if (requested == previous) schedule()
    }

    override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format,
                                           decoderReuseEvaluation: DecoderReuseEvaluation?) = schedule()

    override fun onEvents(player: Player, events: AnalyticsListener.Events) {
        if (protectAudio && events.contains(AnalyticsListener.EVENT_TRACKS_CHANGED)) {
            root.removeCallbacks(checkAudio)
            if (!player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) root.postDelayed(checkAudio, 4000)
        }
        if (player.playerError != null || player.playbackState == Player.STATE_ENDED ||
            !player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO) || activity.isInMultiWindowMode) restore()
        else if (events.containsAny(AnalyticsListener.EVENT_IS_PLAYING_CHANGED,
                AnalyticsListener.EVENT_PLAYBACK_PARAMETERS_CHANGED, AnalyticsListener.EVENT_VIDEO_SIZE_CHANGED)) schedule()
    }
}
