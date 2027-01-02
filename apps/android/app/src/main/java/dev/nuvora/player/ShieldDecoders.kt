package dev.nuvora.player

import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.SynchronousMediaCodecAdapter
import java.io.IOException

// Confined to one playback looper. A checked-out decoder belongs exclusively
// to its adapter, so neither a timeout nor a memory trim can close it.
internal class IdleDecoder<T : Any>(private val handler: Handler, private val release: (T) -> Unit) {
    private var idle: Pair<String, T>? = null
    private val expire = Runnable { clear() }

    fun take(name: String): T? {
        val (previous, decoder) = idle ?: return null
        idle = null
        handler.removeCallbacks(expire)
        if (name == previous) return decoder
        release(decoder)
        return null
    }

    fun save(name: String, decoder: T) {
        clear()
        idle = name to decoder
        if (!handler.postDelayed(expire, 10_000)) clear()
    }

    fun clear() {
        val decoder = idle?.second ?: return
        idle = null
        handler.removeCallbacks(expire)
        release(decoder)
    }
}

// Android 11 SHIELD firmware retains a display listener per MediaCodec, even
// after release. During rapid switches reuse just the unconfigured codecs.
// Do not retain the Media3 adapter, input format, surface or playback callbacks.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ShieldDecoders(val looper: Looper) : MediaCodecAdapter.Factory {
    private val handler = Handler(looper)
    private val audio = IdleDecoder(handler, MediaCodec::release)
    private val video = IdleDecoder(handler, MediaCodec::release)
    private val standard = SynchronousMediaCodecAdapter.Factory()

    fun clearIdle() {
        handler.post {
            audio.clear()
            video.clear()
        }
    }

    override fun createAdapter(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        val info = configuration.codecInfo
        if (Looper.myLooper() !== looper || info.secure || configuration.crypto != null ||
            configuration.format.drmInitData != null ||
            configuration.mediaFormat.containsKey("feature-" + CodecCapabilities.FEATURE_TunneledPlayback))
            return standard.createAdapter(configuration)

        val slot = when {
            MimeTypes.isAudio(info.mimeType) -> audio
            MimeTypes.isVideo(info.mimeType) -> video
            else -> return standard.createAdapter(configuration)
        }
        val cached = slot.take(info.name)
        if (cached != null) {
            try {
                return configure(configuration, slot, cached)
            } catch (_: IOException) {
                // The Media3 factory releases a codec when configuration fails.
            } catch (_: RuntimeException) {
                // Retry once with a fresh codec before normal decoder fallback.
            }
        }
        return configure(configuration, slot, null)
    }

    private fun configure(configuration: MediaCodecAdapter.Configuration, slot: IdleDecoder<MediaCodec>,
                          cached: MediaCodec?): MediaCodecAdapter {
        val name = configuration.codecInfo.name
        val factory = object : SynchronousMediaCodecAdapter.Factory() {
            lateinit var decoder: MediaCodec
            override fun createCodec(configuration: MediaCodecAdapter.Configuration): MediaCodec =
                (cached ?: super.createCodec(configuration)).also { decoder = it }
        }
        val adapter = factory.createAdapter(configuration)
        val decoder = factory.decoder
        return object : MediaCodecAdapter by adapter {
            private var released = false

            override fun release() {
                if (released) return
                released = true
                if (Looper.myLooper() !== looper) return adapter.release()
                try {
                    decoder.setOnFrameRenderedListener(null, null)
                    // Stop first, as in Media3, to detach the output synchronously.
                    decoder.stop()
                    decoder.reset()
                } catch (_: RuntimeException) {
                    decoder.release()
                    return
                }
                slot.save(name, decoder)
            }
        }
    }
}
