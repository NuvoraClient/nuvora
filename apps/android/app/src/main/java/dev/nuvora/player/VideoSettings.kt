package dev.nuvora.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter

internal enum class VideoRatio(val label: Int, val aspect: Float) {
    SOURCE(R.string.track_auto, 0f),
    STANDARD(R.string.ratio_standard, 4f / 3),
    WIDE(R.string.ratio_wide, 16f / 9),
    CINEMA(R.string.ratio_cinema, 2.35f)
}

internal data class VideoSettings(
    val audioMs: Int = 0,
    val subtitleMs: Int = 0,
    val ratio: VideoRatio = VideoRatio.SOURCE,
    val crop: Boolean = false,
    val zoom: Int = 100
) {
    companion object {
        val audioRange = -1000..1000 step 50
        val subtitleRange = -5000..5000 step 100
        val zoomRange = 100..200 step 10
    }
}

// Media3 uses the audio sink as its clock. Advance picture and captions together
// to delay sound relative to the picture, then apply the independent text delay.
// Leave audio, seeks, the public media clock and progress reporting untouched.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class VideoTiming(initial: VideoSettings) {
    val frameFormat = FrameFormat()
    @Volatile var settings = initial
    @Volatile var hasAudio = false
    @Volatile var decodeForSpeed = false

    fun offsetUs(type: Int): Long {
        val current = settings
        val audio = if (hasAudio) current.audioMs else 0
        return when (type) {
            C.TRACK_TYPE_VIDEO -> audio * 1000L
            C.TRACK_TYPE_TEXT -> (audio - current.subtitleMs) * 1000L
            else -> 0L
        }
    }

    fun factory(context: Context, output: OutputSettings, codecs: MediaCodecAdapter.Factory? = null): RenderersFactory {
        val base = OutputRenderers(context, output, codecs) { decodeForSpeed }
        return RenderersFactory { handler, video, audio, text, metadata ->
            base.createRenderers(handler, video, audio, text, metadata).map { renderer ->
                when (renderer.trackType) {
                    C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_TEXT -> TimedRenderer(renderer)
                    else -> renderer
                }
            }.toTypedArray()
        }
    }

    private inner class TimedRenderer(renderer: Renderer) : ForwardingRenderer(renderer) {
        private fun monitored(formats: Array<out Format>, stream: SampleStream): SampleStream =
            if (trackType == C.TRACK_TYPE_VIDEO && formats.any { it.sampleMimeType == MimeTypes.VIDEO_H265 })
                HdrSamples(stream, frameFormat) else stream

        override fun enable(config: RendererConfiguration, formats: Array<out Format>, stream: SampleStream,
                            position: Long, joining: Boolean, mayRender: Boolean, start: Long, offset: Long,
                            period: MediaPeriodId) =
            super.enable(config, formats, monitored(formats, stream), position, joining, mayRender, start, offset, period)

        override fun replaceStream(formats: Array<out Format>, stream: SampleStream, start: Long, offset: Long,
                                   period: MediaPeriodId) =
            super.replaceStream(formats, monitored(formats, stream), start, offset, period)

        // ExoPlayer checks the original stream by identity during track changes.
        override fun getStream(): SampleStream? = super.getStream()?.let { (it as? HdrSamples)?.source ?: it }

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
            super.render(positionUs + offsetUs(trackType), elapsedRealtimeUs)

        override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long) =
            super.getDurationToProgressUs(positionUs + offsetUs(trackType), elapsedRealtimeUs)
    }
}
