package dev.nuvora.player

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.extractor.metadata.Chapter

internal fun streamCodec(mime:String?,codecs:String?):String? {
    val tag = dolbyCodec(codecs)?.get(1)?.lowercase() ?: codecs?.substringBefore('.')?.lowercase()
    return when {
        tag == "dvhe" || tag == "dvh1" -> "HEVC (H.265)"
        tag == "dvav" || tag == "dva1" -> "AVC (H.264)"
        tag == "dav1" -> "AV1"
        mime == "video/mpeg2" -> "MPEG-2"
        mime == "video/x-vnd.on2.vp8" -> "VP8"
        mime == "video/mp4v-es" -> "MPEG-4 Visual"
        mime=="video/hevc" || tag in setOf("hvc1","hev1") -> "HEVC (H.265)"
        mime=="video/avc" || tag in setOf("avc1","avc3") -> "AVC (H.264)"
        mime=="video/av01" || tag=="av01" -> "AV1"
        mime=="video/x-vnd.on2.vp9" || tag=="vp09" -> "VP9"
        mime=="audio/eac3-joc" -> "Dolby Digital Plus (Atmos)"
        mime=="audio/eac3" -> "Dolby Digital Plus"
        mime=="audio/ac3" -> "Dolby Digital"
        mime=="audio/true-hd" -> "Dolby TrueHD"
        mime=="audio/mp4a-latm" -> "AAC"
        else -> null
    }
}

internal data class ChapterPoint(val position: Long, val title: String, val end: Long? = null)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun chapterPoints(tracks: Tracks, periodStart: Long, duration: Long): List<ChapterPoint> {
    val points = sortedMapOf<Long, ChapterPoint>()
    for (group in tracks.groups) {
        for (index in 0 until group.length) {
            val data = group.getTrackFormat(index).metadata ?: continue
            for (i in 0 until data.length()) {
                val chapter = data[i] as? Chapter ?: continue
                if (chapter.isHidden || chapter.startTimeMs < 0) continue
                val time = chapter.startTimeMs + periodStart
                if (time < 0 || duration != C.TIME_UNSET && time >= duration) continue
                val title = chapter.title?.value?.take(160)?.trim().orEmpty()
                val end = chapter.endTimeMs.takeUnless { it == C.TIME_UNSET }?.plus(periodStart)
                if (points[time]?.title.isNullOrEmpty()) points[time] = ChapterPoint(time, title, end)
            }
        }
    }
    return points.values.toList()
}

internal fun Player.chapters(): List<ChapterPoint> {
    if (!isCommandAvailable(Player.COMMAND_GET_TRACKS) || !isCommandAvailable(Player.COMMAND_GET_TIMELINE))
        return emptyList()
    val timeline = currentTimeline
    if (timeline.isEmpty) return emptyList()
    val start = timeline.getPeriod(currentPeriodIndex, Timeline.Period()).positionInWindowMs
    return chapterPoints(currentTracks, start, duration)
}

internal fun Player.canJump() = playerError == null && !isPlayingAd &&
    isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)

internal fun Player.jumpTo(point: ChapterPoint): Boolean {
    if (!canJump() || point !in chapters()) return false
    seekTo(point.position)
    return true
}

// No URLs, metadata dumps, session IDs or exception messages in diagnostics.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PlaybackInfo(private val broadcast: Boolean = false, val frameFormat: FrameFormat = FrameFormat()) : AnalyticsListener {
    private val began = SystemClock.elapsedRealtime()
    private var startupMs: Long? = null
    private var decoder: String? = null
    private var audioTrack: AudioSink.AudioTrackConfig? = null
    var profiles: String? = null
    private var segmentContainer: String? = null
    val passthrough get()=audioTrack?.encoding?.let { !Util.isEncodingLinearPcm(it) }==true
    private var bytes=0L
    private var samplePosition=C.TIME_UNSET
    private var measuredMbps:Double?=null
    private var continuous: ContinuousBitrate? = null

    fun beginLiveSource(adaptive: Boolean): ContinuousBitrate? {
        // Reconnecting and switching to HLS reuse this player. Detach the old counter.
        continuous = if (adaptive) null else ContinuousBitrate()
        segmentContainer = null
        measuredMbps = null
        bytes = 0
        samplePosition = C.TIME_UNSET
        networkMbps = null
        estimateMbps = null
        return continuous
    }

    private fun measuredRate(player: ExoPlayer) = continuous?.read(player) ?: measuredMbps

    private fun videoFormat(context: Context, video: Format): String =
        frameFormat.name(video) ?: context.getString(R.string.stats_assumed_sdr)

    fun summary(context: Context, player: ExoPlayer, fps: Float?): String {
        val video=player.videoFormat ?: player.currentTracks.active(C.TRACK_TYPE_VIDEO)
        val audio=player.audioFormat ?: player.currentTracks.active(C.TRACK_TYPE_AUDIO)
        return streamSummary(video, audio, broadcast, measuredRate(player), fps, video?.let { videoFormat(context, it) })
    }

    override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
        if (isPlaying && startupMs == null) startupMs = (eventTime.realtimeMs - began).coerceAtLeast(0)
    }

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
                                           initializedTimestampMs: Long, initializationDurationMs: Long) {
        decoder = decoderName
    }

    override fun onVideoDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
        if (decoder == decoderName) decoder = null
    }

    override fun onAudioDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
        audioTrack = null
    }

    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
        audioTrack = audioTrackConfig
    }

    override fun onAudioTrackReleased(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
        if (audioTrack === audioTrackConfig) audioTrack = null
    }

    override fun onLoadCompleted(eventTime:AnalyticsListener.EventTime,
        loadEventInfo:androidx.media3.exoplayer.source.LoadEventInfo,
        mediaLoadData:androidx.media3.exoplayer.source.MediaLoadData) {
        if (mediaLoadData.dataType == C.DATA_TYPE_MEDIA &&
            mediaLoadData.trackType in listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_DEFAULT)) {
            segmentContainer = containerName(loadEventInfo.uri, null, mediaLoadData.trackFormat?.containerMimeType)
        }
        if(!broadcast || continuous != null || mediaLoadData.dataType!=C.DATA_TYPE_MEDIA || loadEventInfo.bytesLoaded<=0 ||
            mediaLoadData.mediaStartTimeMs<0 || mediaLoadData.mediaEndTimeMs<=mediaLoadData.mediaStartTimeMs) return
        val duration=mediaLoadData.mediaEndTimeMs-mediaLoadData.mediaStartTimeMs
        measuredMbps=loadEventInfo.bytesLoaded*.008/duration
    }

    private var networkMbps: Double? = null
    private var estimateMbps: Double? = null

    override fun onBandwidthEstimate(
        eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long
    ) {
        if (totalLoadTimeMs <= 0 || totalBytesLoaded <= 0) return
        // Divide bytes by buffered media time, not by transfer time on a bursty connection.
        if(broadcast && continuous == null) {
            val end=eventTime.currentPlaybackPositionMs+eventTime.totalBufferedDurationMs
            if(samplePosition==C.TIME_UNSET || end<samplePosition) { samplePosition=end; bytes=0 }
            else {
                bytes+=totalBytesLoaded
                if(end-samplePosition>=4000) {
                    measuredMbps=bytes*.008/(end-samplePosition)
                    samplePosition=end
                    bytes=0
                }
            }
        }
        networkMbps = totalBytesLoaded * .008 / totalLoadTimeMs
        estimateMbps = bitrateEstimate.takeIf { it > 0 }?.div(1_000_000.0)
    }

    fun lines(context: Context, player: ExoPlayer): List<Pair<Int, String>> = with(context) {
        val missing = getString(R.string.stats_missing)
        fun rate(value: Double?) = value?.let { getString(R.string.stats_mbps, it) } ?: missing
        fun codec(format: Format?): String {
            if (format == null) return missing
            streamCodec(format.sampleMimeType,format.codecs)?.let { return it }
            if (format.sampleMimeType == "video/dolby-vision") return missing
            val name = format.sampleMimeType?.substringAfter('/')?.takeIf { it.matches(codecName) }
            val description = format.codecs?.takeIf { it.matches(codecName) }
            return listOfNotNull(name, description).distinct().joinToString(" · ").ifEmpty { missing }
        }
        val state = when {
            player.playerError != null -> R.string.failed
            player.playbackState == Player.STATE_ENDED -> R.string.stats_ended
            player.playbackState == Player.STATE_IDLE -> R.string.stats_stopped
            player.playbackState != Player.STATE_READY -> R.string.stats_buffering
            player.isPlaying -> R.string.stats_playing
            else -> R.string.auto_paused
        }
        val video = player.videoFormat ?: player.currentTracks.groups.firstNotNullOfOrNull { group ->
            if(group.type!=C.TRACK_TYPE_VIDEO) null else (0 until group.length)
                .firstOrNull { group.isTrackSelected(it) }?.let { group.getTrackFormat(it) }
        }
        // Passthrough may bypass the decoder and leave audioFormat unset.
        val audio = player.audioFormat ?: player.currentTracks.groups.firstNotNullOfOrNull { group ->
            if (group.type != C.TRACK_TYPE_AUDIO) null
            else (0 until group.length).firstOrNull { group.isTrackSelected(it) }?.let { group.getTrackFormat(it) }
        }
        val counters = player.videoDecoderCounters
        counters?.ensureUpdated()
        val time = DateUtils.formatElapsedTime(player.currentPosition.coerceAtLeast(0) / 1000)
        buildList {
            add(R.string.stats_playback to if(broadcast) "Live · "+getString(state) else getString(R.string.stats_progress,
                getString(state), time, player.playbackParameters.speed))
            val active = player.currentMediaItem?.localConfiguration
            val container = video?.containerMimeType ?: audio?.containerMimeType
            val manifest = player.currentManifest
            val delivery = streamType(active?.uri, active?.mimeType, container, manifest is HlsManifest,
                manifest is androidx.media3.exoplayer.dash.manifest.DashManifest)
            add(R.string.stats_stream_type to (delivery ?: missing))
            val adaptive = delivery == Delivery.HLS.label || delivery == Delivery.DASH.label
            val mediaContainer = if (adaptive) containerName(null, null, container) ?: segmentContainer
                else containerName(active?.uri, active?.mimeType, container)
            add(R.string.stats_container to (mediaContainer ?: missing))
            val bitrate = streamBitrate(video, audio, measuredRate(player))
            if (broadcast || bitrate != null) add(R.string.stats_bitrate to (bitrate ?: missing))
            add(R.string.stats_video to codec(video))
            if (video != null) add(R.string.stats_video_format to videoFormat(context, video))
            if (video != null && video.width > 0 && video.height > 0) {
                val size = "${video.width} × ${video.height}"
                add(R.string.stats_picture to if (video.frameRate > 0)
                    getString(R.string.stats_fps, size, video.frameRate) else size)
            }
            if (counters != null) add(R.string.stats_frames to getString(R.string.stats_counts,
                counters.renderedOutputBufferCount, counters.droppedBufferCount))
            add(R.string.stats_audio to codec(audio))
            if (audio != null && audio.channelCount > 0 && audio.sampleRate > 0)
                add(R.string.stats_sound to getString(R.string.stats_channels, audio.channelCount, audio.sampleRate))
            add(R.string.stats_buffer to getString(R.string.stats_seconds, player.totalBufferedDuration / 1000.0))
            add(R.string.stats_transfer to rate(networkMbps))
            add(R.string.stats_estimate to rate(estimateMbps))
            startupMs?.let { add(R.string.stats_start to getString(R.string.stats_start_ms, it)) }
            decoder?.let { add(R.string.video_decoder to it) }
            audioTrack?.let {
                add(R.string.audio_output to Util.getEncodingString(it.encoding).uppercase(java.util.Locale.ROOT))
            }
            (context as? Activity)?.window?.decorView?.display?.let { display ->
                val mode = display.mode
                add(R.string.display_output to getString(R.string.display_format,
                    mode.physicalWidth, mode.physicalHeight, mode.refreshRate))
                val types = display.hdrTypes().asList().mapNotNull { hdrName(it) }
                add(R.string.display_hdr to types.joinToString().ifEmpty { getString(R.string.hdr_none) })
                add(R.string.decoder_hdr to (profiles ?: getString(R.string.track_loading)))
            }
        }
    }

    private companion object {
        val codecName = Regex("[a-zA-Z0-9._+ -]{1,64}")
    }
}
