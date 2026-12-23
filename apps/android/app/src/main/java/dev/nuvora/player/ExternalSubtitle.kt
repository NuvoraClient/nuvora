package dev.nuvora.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleExtractor
import androidx.media3.extractor.text.SubtitleParser
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_BYTES = 1024 * 1024
private const val MAX_CUES = 5000
private const val MAX_BLOCK = 8192
private const val CLOCK = "(?:[0-9]{2,3}:)?[0-5][0-9]:[0-5][0-9]"
private val srtTime = Regex("""$CLOCK,[0-9]{3}\s+-->\s+$CLOCK,[0-9]{3}""")
private val vttTime = Regex("""$CLOCK\.[0-9]{3}\s+-->\s+$CLOCK\.[0-9]{3}(?:\s+.*)?""")

// Document grants are temporary. Keep the bounded copy with this player only,
// so seeking and replacing a server reservation never reopen the provider.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ExternalSubtitle private constructor(private val bytes: ByteArray, val format: Format,
    val cues: List<androidx.media3.extractor.text.CuesWithTiming>) {
    // Select before prepare so the first cue is available even when it starts at zero.
    fun preferFile(parameters: TrackSelectionParameters): TrackSelectionParameters = parameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .setPreferredTextLanguages()
        .setPreferredTextRoleFlags(0)
        .setSelectUndeterminedTextLanguage(false)
        .setPreferredTextLabels(requireNotNull(format.label))
        .build()

    fun merge(context: Context, item: MediaItem, factory: DefaultMediaSourceFactory = DefaultMediaSourceFactory(mediaData(context, item))): MergingMediaSource {
        val video = factory.createMediaSource(item)
        val text = ProgressiveMediaSource.Factory(
            DataSource.Factory { ByteArrayDataSource(bytes) },
            ExtractorsFactory {
                arrayOf(SubtitleExtractor(DefaultSubtitleParserFactory().create(format), format))
            }
        ).createMediaSource(MediaItem.fromUri("memory:///subtitles"))
        return MergingMediaSource(video, text)
    }

    companion object {
        suspend fun read(input: InputStream): ExternalSubtitle {
            val job = currentCoroutineContext()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                job.ensureActive()
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - output.size()))
                if (count < 0) break
                require(count > 0 && output.size() + count <= MAX_BYTES)
                output.write(buffer, 0, count)
            }
            val bytes = output.toByteArray()
            val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
            require('\u0000' !in text)
            val header = text.lineSequence().first()
            val vtt = header == "WEBVTT" || header.startsWith("WEBVTT ") || header.startsWith("WEBVTT\t")
            val timing = if (vtt) vttTime else srtTime
            // Bound individual cue and metadata blocks before Media3 expands markup.
            var block = 0
            var times = 0
            for (line in text.lineSequence()) {
                job.ensureActive()
                if (line.isEmpty()) {
                    block = 0
                    continue
                }
                if (!vtt && block == 0) require(line.trim().toIntOrNull() != null)
                block += line.length + 1
                require(block <= MAX_BLOCK)
                if ("-->" in line) {
                    times++
                    require(times <= MAX_CUES && timing.matches(line.trim()))
                }
            }
            require(times > 0)
            val format = Format.Builder().setId("nuvora-subtitle-file")
                .setLabel(if (vtt) "WebVTT file" else "SRT file")
                .setSampleMimeType(if (vtt) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP)
                .build()
            // Reject empty or unusable tracks before requesting a playback slot.
            val cues = mutableListOf<androidx.media3.extractor.text.CuesWithTiming>()
            var visible = false
            DefaultSubtitleParserFactory().create(format).parse(bytes, SubtitleParser.OutputOptions.allCues()) {
                job.ensureActive()
                require(it.startTimeUs >= 0 && it.durationUs > 0 && it.cues.size <= 8)
                cues.add(it)
                if (it.cues.any { cue -> !cue.text.isNullOrBlank() }) visible = true
            }
            require(visible)
            return ExternalSubtitle(bytes, format, cues)
        }
    }
}
