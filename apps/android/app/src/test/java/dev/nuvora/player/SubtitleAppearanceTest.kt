package dev.nuvora.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View.MeasureSpec
import android.view.accessibility.CaptioningManager
import androidx.core.content.edit
import androidx.media3.common.text.Cue
import androidx.media3.ui.SubtitleView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SubtitleAppearanceTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val cue = Cue.Builder().setText("Beyond the ridge").build()

    private fun render(appearance: SubtitleAppearance, sample: Cue = cue): Bitmap {
        val view = SubtitleView(context)
        appearance.applyTo(view)
        view.setCues(listOf(sample))
        view.measure(MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(360, MeasureSpec.EXACTLY))
        view.layout(0, 0, 640, 360)
        return Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun Bitmap.rows(color: Int): Int {
        val pixels = IntArray(width)
        return (0 until height).count { y ->
            getPixels(pixels, 0, width, 0, y, width, 1)
            color in pixels
        }
    }

    @Test fun automaticReadsAndroidCaptionsAndEachOverrideLeavesTheOtherSettingAlone() {
        // Only Robolectric's simulated settings provider is changed.
        val manager = context.getSystemService(CaptioningManager::class.java)
        shadowOf(manager).setEnabled(true)
        Settings.Secure.putFloat(context.contentResolver, "accessibility_captioning_font_scale", 2f)
        Settings.Secure.putInt(context.contentResolver, "accessibility_captioning_preset", 2)
        val system = manager.userStyle.foregroundColor
        assertNotEquals(Color.WHITE, system)
        val automatic = render(SubtitleAppearance())
        val normal = render(SubtitleAppearance(size = SubtitleSize.NORMAL))
        val outline = render(SubtitleAppearance(style = SubtitleStyle.OUTLINE))
        assertTrue(normal.rows(system) > 0)
        assertTrue(automatic.rows(system) > normal.rows(system) * 1.5)
        assertTrue(outline.rows(Color.WHITE) > normal.rows(system) * 1.5)
        assertEquals(0, outline.rows(system))
    }

    @Test fun textSizeInACueIsHonoredOnAutomaticAndOverriddenByExplicitSizes() {
        val tiny = cue.buildUpon().setTextSize(0.03f, Cue.TEXT_SIZE_TYPE_FRACTIONAL).build()
        assertTrue(render(SubtitleAppearance(), tiny).rows(Color.WHITE) <
            render(SubtitleAppearance()).rows(Color.WHITE))
        val sizes = SubtitleSize.entries.filter { it != SubtitleSize.AUTO }.map { size ->
            val appearance = SubtitleAppearance(size)
            val image = render(appearance, tiny)
            assertTrue(image.sameAs(render(appearance)))
            image.rows(Color.WHITE)
        }
        assertTrue(sizes.zipWithNext().all { (a, b) -> b > a })
    }

    @Test fun sizeAloneKeepsEmbeddedColorsAndAStylePresetReplacesThem() {
        val text = SpannableString("Caption").apply {
            setSpan(ForegroundColorSpan(Color.GREEN), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val styled = cue.buildUpon().setText(text).build()
        val larger = SubtitleAppearance(SubtitleSize.LARGER)
        assertTrue(render(larger, styled).rows(Color.GREEN) > 0)
        val custom = render(larger.copy(style = SubtitleStyle.YELLOW_ON_BLACK), styled)
        assertEquals(0, custom.rows(Color.GREEN))
        assertTrue(custom.rows(context.getColor(R.color.caption_yellow)) > 0)
        assertTrue(custom.rows(Color.BLACK) > 0)
    }

    @Test fun existingLanguagesSurviveMissingOrUnknownAppearanceOptions() {
        val storage = context.getSharedPreferences("track-defaults", Context.MODE_PRIVATE)
        storage.edit {
            putString("audio:local", "en")
            putString("text:local", "fr")
        }
        val preferences = TrackPreferences(context)
        val legacy = TrackDefaults("en", "fr")
        assertEquals(legacy, preferences.read("local"))
        storage.edit {
            putString("size:local", "invalid")
            putString("style:local", "unknown")
        }
        assertEquals(legacy, preferences.read("local"))
        preferences.save("local", TrackDefaults())
        assertFalse(storage.contains("size:local") || storage.contains("style:local"))
    }
}
