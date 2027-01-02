package dev.nuvora.player

import android.content.Context
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter

internal enum class DisplayMatch(val label: Int) {
    SEAMLESS(R.string.seamless), RATE(R.string.match_rate), SOURCE(R.string.match_source), OFF(R.string.auto_off)
}

internal enum class Decoder(val label: Int) {
    AUTO(R.string.track_auto), HARDWARE(R.string.hardware_first), SOFTWARE(R.string.software_first)
}

internal data class OutputSettings(
    val match: DisplayMatch = DisplayMatch.SEAMLESS,
    val decoder: Decoder = Decoder.AUTO,
    val passthrough: Boolean = true
)

// Preserve Media3's secure/tunneling filters and order within each class.
// Never remove a decoder just because it isn't the viewer's first choice.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun Decoder.selector(base: MediaCodecSelector = MediaCodecSelector.DEFAULT) =
    MediaCodecSelector { mime, secure, tunneling ->
        val available = base.getDecoderInfos(mime, secure, tunneling)
        if (!MimeTypes.isVideo(mime)) available else when (this) {
            Decoder.AUTO -> available
            Decoder.HARDWARE -> available.sortedByDescending { it.hardwareAccelerated }
            Decoder.SOFTWARE -> available.sortedByDescending { it.softwareOnly }
        }
    }

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PcmSink(sink: AudioSink, private val decode:()->Boolean={true}) : ForwardingAudioSink(sink) {
    override fun supportsFormat(format: Format) =
        (!decode() || format.sampleMimeType == MimeTypes.AUDIO_RAW) && super.supportsFormat(format)

    override fun getFormatSupport(format: Format) =
        if (!decode() || format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
        else AudioSink.SINK_FORMAT_UNSUPPORTED
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class OutputRenderers(context: Context, private val output: OutputSettings,
    private val codecs: MediaCodecAdapter.Factory? = null,
    private val speedRequiresPcm:()->Boolean={false}) :
    DefaultRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true)
        setMediaCodecSelector(output.decoder.selector())
    }

    override fun getCodecAdapterFactory() = codecs ?: super.getCodecAdapterFactory()

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
                                enableAudioTrackPlaybackParams: Boolean): AudioSink? {
        // The default sink follows route changes and only bypasses decoding
        // for formats Android can play directly on the current audio path.
        val sink = super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams) ?: return null
        return PcmSink(sink) { !output.passthrough || speedRequiresPcm() }
    }
}
