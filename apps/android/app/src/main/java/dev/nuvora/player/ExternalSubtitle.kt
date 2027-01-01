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
import java.io.PushbackInputStream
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
    val cues: List<androidx.media3.extractor.text.CuesWithTiming>, private val images: PgsSubtitle? = null) {
    val bitmap get() = images != null
    private val byStart = cues.indices.sortedBy { cues[it].startTimeUs }
    // A long cue can overlap several later cues. Keep parser order for rendering.
    private val latestEnd = LongArray(cues.size).also { ends ->
        for (i in byStart.indices) {
            val cue = cues[byStart[i]]
            ends[i] = maxOf(if (i == 0) 0L else ends[i-1], cue.endTimeUs)
        }
    }

    inner class Cursor {
        private val bitmaps = images?.Cursor()
        private var lower = Long.MAX_VALUE
        private var upper = Long.MIN_VALUE
        private var visible = emptyList<androidx.media3.common.text.Cue>()

        fun at(now: Long): List<androidx.media3.common.text.Cue> {
            if (bitmaps != null) return bitmaps.at(now)
            if (now >= lower && now < upper) return visible
            // Binary search also covers seeks and changes in subtitle delay.
            var lo = 0
            var hi = byStart.size
            while (lo < hi) {
                val mid = (lo + hi) / 2
                if (latestEnd[mid] <= now) lo = mid + 1 else hi = mid
            }
            lower = now
            upper = Long.MAX_VALUE
            val active = mutableListOf<Int>()
            for (i in lo until byStart.size) {
                val cue = cues[byStart[i]]
                if (cue.startTimeUs > now) {
                    upper = minOf(upper, cue.startTimeUs)
                    break
                }
                if (now < cue.endTimeUs) {
                    active.add(byStart[i])
                    upper = minOf(upper, cue.endTimeUs)
                }
            }
            active.sort()
            visible = active.flatMap { cues[it].cues }
            return visible
        }
    }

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
        suspend fun read(input: InputStream) = parse(input, currentCoroutineContext())

        fun parse(stream: InputStream, job: kotlin.coroutines.CoroutineContext): ExternalSubtitle {
            val input = PushbackInputStream(stream, 2)
            val first = input.read()
            val second = input.read()
            require(second >= 0)
            input.unread(second)
            input.unread(first)
            if (first == 0x50 && second == 0x47) {
                val format = Format.Builder().setId("nuvora-subtitle-file").setLabel("PGS file")
                    .setSampleMimeType(MimeTypes.APPLICATION_PGS).build()
                return ExternalSubtitle(ByteArray(0), format, emptyList(), PgsSubtitle(input.buffered(), job))
            }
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
            val ass = !vtt && text.lineSequence().any { it.trim().equals("[Events]", true) }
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
                if (ass) {
                    require(line.length <= MAX_BLOCK)
                    if (line.startsWith("Dialogue:")) require(++times <= MAX_CUES)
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
                .setLabel(if (ass) "ASS/SSA file" else if (vtt) "WebVTT file" else "SRT file")
                .setSampleMimeType(if (ass) MimeTypes.TEXT_SSA else if (vtt) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP)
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
