package dev.nuvora.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.WrappingMediaSource
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody

// Media3 reads error bodies to EOF before reporting the HTTP status. Some
// live endpoints keep a chunked error open indefinitely. Close that body
// immediately, preserving status and headers for Media3's bounded retries.
private val liveHttp by lazy {
    OkHttpClient.Builder()
        .followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.isSuccessful) response else {
                response.close()
                response.newBuilder().body(ByteArray(0).toResponseBody()).build()
            }
        }.build()
}

// Enabling local HTTP for Connect must not allow a playlist to request an
// arbitrary cleartext segment. Check each Media3 read, including manifests.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun mediaData(context: Context, item: MediaItem? = null, live: Boolean = false,
                       meter: TransferListener? = null): DataSource.Factory {
    val source = item?.localConfiguration?.uri?.toString()
    val grant = source?.let(::lanGrant)
    val plainOrigin = source?.takeIf { it.startsWith("http://", true) }?.let(::providerOrigin)
    val base = when {
        plainOrigin != null -> OkHttpDataSource.Factory(liveHttp.newBuilder()
            .proxy(java.net.Proxy.NO_PROXY).followRedirects(false).build())
        live -> OkHttpDataSource.Factory(liveHttp)
        else -> androidx.media3.datasource.DefaultHttpDataSource.Factory()
    }
    val factory = DefaultDataSource.Factory(context, base)
    if (meter != null) factory.setTransferListener(meter)
    return androidx.media3.datasource.ResolvingDataSource.Factory(factory) { spec ->
        val address = spec.uri.toString()
        if (grant != null) {
            if (lanGrant(address) != grant) throw IOException("Invalid relay address")
        } else if (spec.uri.scheme.equals("http", true)) {
            if (plainOrigin == null || runCatching { providerOrigin(address) }.getOrNull() != plainOrigin)
                throw IOException("Unapproved HTTP origin")
        }
        spec
    }
}

// More load capacity alone cannot help when the player starts just a few
// seconds behind the newest segment. Leave at least a third of the window
// behind the chosen segment, so an advancing playlist won't evict it mid-load.
internal fun LiveBuffer.startPositionUs(durationUs: Long, originalUs: Long): Long {
    if (durationUs <= 0 || originalUs !in 0..durationUs) return originalUs
    val reserveUs = when (this) {
        LiveBuffer.QUICK -> return originalUs
        LiveBuffer.AUTO -> 20_000_000L
        LiveBuffer.STEADY -> 30_000_000L
    }
    return minOf(originalUs, maxOf(durationUs / 3, durationUs - reserveUs))
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ContinuousBitrate : TransferListener {
    // The loader writes bytes. Only the player thread reads the media timeline.
    private val total = AtomicLong()
    private var lastBytes = 0L
    private var lastEndMs = 0L
    private var mbps: Double? = null

    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        if (isNetwork) total.addAndGet(bytesTransferred.toLong())
    }

    // Continuous sources have one progressive timeline. Read its buffered end
    // directly so the playback clock cannot advance between two position reads.
    fun read(player: ExoPlayer) = sample(total.get(), player.bufferedPosition)

    fun sample(bytes: Long, endMs: Long): Double? {
        val duration = endMs - lastEndMs
        // Rounding at an audio/video boundary can move the endpoint back 1 ms.
        if (duration == -1L && bytes >= lastBytes) return mbps
        if (duration < 0 || bytes < lastBytes) {
            mbps = null
        } else {
            if (duration < 4000 || bytes == lastBytes) return mbps
            mbps = (bytes - lastBytes) * .008 / duration
        }
        lastBytes = bytes
        lastEndMs = endMs
        return mbps
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun ExoPlayer.setLiveChannel(context: Context, item: MediaItem, buffer: LiveBuffer,
                                     info: PlaybackInfo? = null, gate:BufferedPause?=null) {
    val local = item.localConfiguration
    val hls = local?.mimeType == androidx.media3.common.MimeTypes.APPLICATION_M3U8
    val dash = local?.mimeType == androidx.media3.common.MimeTypes.APPLICATION_MPD
    val meter = info?.beginLiveSource(hls || dash)
    if (!hls && !dash) {
        val data = mediaData(context, item, meter = meter)
        setMediaSource(DefaultMediaSourceFactory(gate?.wrap(data) ?: data).createMediaSource(item))
        return
    }
    val data = mediaData(context, item, live = true)
    val source = DefaultMediaSourceFactory(gate?.wrap(data) ?: data).createMediaSource(item)
    setMediaSource(if (dash || buffer == LiveBuffer.QUICK) source else LiveWindow(source, buffer))
}

// Adjust only the default tune/reconnect position. A moving window never
// seeks an already playing channel. Preserve explicit starts and low-latency HLS.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class LiveWindow(source: MediaSource, private val buffer: LiveBuffer) : WrappingMediaSource(source) {
    override fun onChildSourceInfoRefreshed(timeline: Timeline) {
        refreshSourceInfo(object : ForwardingTimeline(timeline) {
            override fun getWindow(index: Int, window: Timeline.Window, projectionUs: Long): Timeline.Window {
                super.getWindow(index, window, projectionUs)
                val config = window.liveConfiguration ?: return window
                val playlist = (window.manifest as? HlsManifest)?.mediaPlaylist ?: return window
                if (!window.isDynamic || !window.isSeekable || playlist.hasEndTag ||
                    playlist.startOffsetUs != C.TIME_UNSET || playlist.partTargetDurationUs != C.TIME_UNSET) return window
                val original = window.defaultPositionUs
                val desired = buffer.startPositionUs(window.durationUs, original)
                if (desired >= original) return window
                val start = playlist.segments.firstOrNull { it.relativeStartTimeUs >= desired }?.relativeStartTimeUs
                    ?: return window
                if (start >= original) return window
                window.defaultPositionUs = start
                if (config.targetOffsetMs != C.TIME_UNSET) {
                    window.liveConfiguration = config.buildUpon()
                        .setTargetOffsetMs(config.targetOffsetMs + (original - start) / 1000).build()
                }
                return window
            }
        })
    }
}
