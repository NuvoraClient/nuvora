package dev.nuvora.player

import android.graphics.Color
import android.view.Gravity
import android.widget.FrameLayout
import androidx.media3.common.text.Cue
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView

internal enum class SubtitleSize(val percent: Int) {
    AUTO(0), SMALL(75), NORMAL(100), LARGE(125), LARGER(150), LARGEST(200)
}

internal enum class SubtitleStyle(val label: Int) {
    AUTO(R.string.track_auto),
    OUTLINE(R.string.caption_outline),
    WHITE_ON_BLACK(R.string.caption_white),
    YELLOW_ON_BLACK(R.string.caption_yellow),
    BLACK_ON_WHITE(R.string.caption_black)
}

internal data class SubtitleAppearance(
    val size: SubtitleSize = SubtitleSize.AUTO,
    val style: SubtitleStyle = SubtitleStyle.AUTO
) {
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun applyTo(view: SubtitleView) = with(view) {
        val automatic = style == SubtitleStyle.AUTO
        setApplyEmbeddedStyles(automatic)
        setApplyEmbeddedFontSizes(size == SubtitleSize.AUTO)
        if (size == SubtitleSize.AUTO) setUserDefaultTextSize()
        else setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * size.percent / 100f)

        if (automatic) {
            setUserDefaultStyle()
        } else {
            val white = context.getColor(R.color.caption_white)
            val black = context.getColor(R.color.caption_black)
            val foreground = when (style) {
                SubtitleStyle.BLACK_ON_WHITE -> black
                SubtitleStyle.YELLOW_ON_BLACK -> context.getColor(R.color.caption_yellow)
                else -> white
            }
            val background = when (style) {
                SubtitleStyle.BLACK_ON_WHITE -> white
                SubtitleStyle.OUTLINE -> Color.TRANSPARENT
                else -> black
            }
            val edge = if (style == SubtitleStyle.OUTLINE) CaptionStyleCompat.EDGE_TYPE_OUTLINE
                else CaptionStyleCompat.EDGE_TYPE_NONE
            setStyle(CaptionStyleCompat(foreground, background, Color.TRANSPARENT, edge, black, null))
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun Design.subtitlePreview(appearance: SubtitleAppearance) = FrameLayout(context).apply {
    background = control()
    clipToOutline = true
    addView(Panorama(context), MATCH, MATCH)
    // Crop the top of a taller caption area so the sample stays readable even
    // in the short phone preview. Use the same height-relative sizing as video.
    val captions = SubtitleView(context)
    appearance.applyTo(captions)
    val sample = context.getString(R.string.caption_sample)
    captions.setCues(listOf(Cue.Builder().setText(sample).build()))
    captions.contentDescription = context.getString(R.string.caption_preview, sample)
    addView(captions, FrameLayout.LayoutParams(MATCH, dp(300), Gravity.BOTTOM))
}
