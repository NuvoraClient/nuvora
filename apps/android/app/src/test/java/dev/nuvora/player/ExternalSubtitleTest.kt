package dev.nuvora.player

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionParameters
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExternalSubtitleTest {
    private val srt = "1\r\n00:00:01,250 --> 00:00:02,125\r\nHéllo\r\nworld"
    private val vtt = "WEBVTT\n\nNOTE example\n\ncue-id\n00:01.250 --> 00:02.125 align:start\n字幕"

    private fun read(bytes: ByteArray) = runBlocking { ExternalSubtitle.read(bytes.inputStream()) }

    @Test fun cursorReusesUnchangedCuesAndPreservesOverlapOrderAfterSeeks() {
        val file = read("""WEBVTT

00:01.000 --> 00:08.000
first

00:02.000 --> 00:04.000
second

00:03.000 --> 00:05.000
third
""".toByteArray())
        val cursor = file.Cursor()
        for (second in listOf(-1, 0, 1, 3, 4, 5, 8, 2, 9, 3)) {
            val now = second * 1000000L
            val expected = file.cues.filter { now >= it.startTimeUs && now < it.endTimeUs }.flatMap { it.cues }
            assertEquals(expected, cursor.at(now))
            assertSame(cursor.at(now), cursor.at(now + 100000))
        }
    }

    @Test fun recognizesUtf8CuesWithoutTrustingFileNamesOrContentTypes() {
        for (prefix in listOf("", "\uFEFF")) {
            assertEquals(MimeTypes.APPLICATION_SUBRIP, read((prefix + srt).toByteArray()).format.sampleMimeType)
            assertEquals(MimeTypes.TEXT_VTT, read((prefix + vtt).toByteArray()).format.sampleMimeType)
        }
    }

    @Test fun explicitFileOverridesOffAndKeepsTheAudioLanguageForThisPlayerOnly() {
        val saved = TrackDefaults("de", TrackDefaults.OFF)
        val defaults = saved.applyTo(TrackSelectionParameters.DEFAULT)
        val selection = read(srt.toByteArray()).preferFile(defaults)
        assertTrue(C.TRACK_TYPE_TEXT in defaults.disabledTrackTypes)
        assertFalse(C.TRACK_TYPE_TEXT in selection.disabledTrackTypes)
        assertEquals(listOf("de"), selection.preferredAudioLanguages)
        assertEquals(listOf("SRT file"), selection.preferredTextLabels)
    }

    @Test fun rejectsInvalidEncodingMissingTextAndBrokenTimestamps() {
        for (input in listOf("", "WEBVTT\n\nNOTE only", "1\nwrong\nhello", "WEBVTT\n\nhello",
                srt.substringBefore("Héllo"), "invalid\n\n" + srt, srt.replace("02,125", "01,125"),
                vtt.replace("WEBVTT", "WEBVTTBAD"), vtt.replace("02.125", "62.125"), vtt + "\u0000", vtt + "\n\nwrong --> time\ntest")) {
            assertThrows(Exception::class.java) { read(input.toByteArray()) }
        }
        assertThrows(Exception::class.java) { read(srt.toByteArray() + 0xff.toByte()) }
    }

    @Test fun assAndSsaDialogueFollowTheirOwnFieldOrderAndTimestamps() {
        for (field in listOf("Layer", "Marked")) {
            val script = """[Script Info]
PlayResX: 640
PlayResY: 480
[Events]
Format: $field, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,Hello
"""
            val file = read(script.toByteArray())
            assertEquals(MimeTypes.TEXT_SSA, file.format.sampleMimeType)
            val cursor = file.Cursor()
            assertTrue(cursor.at(999999).isEmpty())
            assertEquals("Hello",cursor.at(1000000).single().text.toString())
            assertTrue(cursor.at(3000000).isEmpty())
        }
    }

    @Test fun supReassemblesImageSegmentsSeeksAndClearsAtPresentationTime() {
        val bytes = java.io.ByteArrayOutputStream()
        val output = java.io.DataOutputStream(bytes)
        fun segment(pts: Int, type: Int, vararg body: Int) {
            output.writeShort(0x5047)
            output.writeInt(pts * 90000)
            output.writeInt(0)
            output.writeByte(type)
            output.writeShort(body.size)
            body.forEach { output.writeByte(it) }
        }
        segment(1, 0x16, 0,16,0,8,0,0,0,128,0,0,1, 0,1,0,0,0,2,0,4)
        segment(1, 0x14, 0,0,1,255,128,128,255)
        segment(1, 0x15, 0,1,0,128,0,0,8,0,2,0,1,1,1)
        segment(1, 0x15, 0,1,0,64,0,0)
        segment(1, 0x80)
        segment(3, 0x16, 0,16,0,8,0,0,1,0,0,0,0)
        segment(3, 0x80)
        val data = bytes.toByteArray()
        val file = read(data)
        assertTrue(file.bitmap)
        val cursor = file.Cursor()
        assertTrue(cursor.at(999999).isEmpty())
        val image = cursor.at(1000000).single()
        assertEquals(2, requireNotNull(image.bitmap).width)
        assertEquals(android.graphics.Color.WHITE, requireNotNull(image.bitmap).getPixel(0,0))
        assertEquals(0.5f, image.line, 0f)
        assertSame(image, cursor.at(2000000).single())
        assertTrue(cursor.at(3000000).isEmpty())
        assertNotNull(cursor.at(1500000).single().bitmap)
        assertThrows(Exception::class.java) { read(data.copyOf(data.size - 1)) }
        assertThrows(Exception::class.java) { read(data.clone().also { it[13] = 127 }) }
    }

    @Test fun limitsDocumentBytesBlockLengthAndCueCount() {
        val oversized = ByteArray(2 * 1024 * 1024).inputStream()
        assertThrows(IllegalArgumentException::class.java) { runBlocking { ExternalSubtitle.read(oversized) } }
        assertEquals(1024 * 1024 - 1, oversized.available())
        assertThrows(IllegalArgumentException::class.java) { read((srt + "x".repeat(8192)).toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { read((srt + "\r\n\r\n").repeat(5001).toByteArray()) }
    }
}
