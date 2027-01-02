package dev.nuvora.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.LruCache
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import kotlin.math.min
import kotlin.random.Random

/** Original landscape for titles without a supplied backdrop. */
internal class Panorama(context: Context) : FrameLayout(context) {
    init { setWillNotDraw(false) }
    private var layers: List<Pair<Path, Paint>> = emptyList()

    // The palette and seed are fixed. Share read-only drawing commands for
    // common sizes so Skia can reuse paths when a screen is recreated.
    private companion object {
        val scenes = LruCache<Pair<Int, Int>, List<Pair<Path, Paint>>>(4)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        layers = if (w == 0 || h == 0) emptyList() else scenes[w to h]
            ?: landscape(w, h).also { scenes.put(w to h, it) }
    }

    private fun landscape(w: Int, h: Int): List<Pair<Path, Paint>> {
        val layers = mutableListOf<Pair<Path, Paint>>()
        val width = w.toFloat()
        val height = h.toFloat()
        val wide = width > height * 1.5f
        val horizon = height * if (wide) 0.68f else 0.48f
        val x = width * if (wide) 0.76f else 0.71f
        val y = horizon * 0.54f
        val radius = min(width, height) * 0.132f
        val random = Random(621)
        fun color(id: Int) = context.getColor(id)
        fun layer(tint: Int, fill: Shader? = null, shape: Path.() -> Unit) {
            layers.add(Path().apply(shape) to Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tint
                shader = fill
            })
        }
        fun cover(fill: Shader) = layer(Color.WHITE, fill) {
            addRect(0f, 0f, width, height, Path.Direction.CW)
        }
        val clamp = Shader.TileMode.CLAMP
        val dark = color(R.color.sky_night)
        val sun = color(R.color.sky_sun)
        val pink = color(R.color.sky_rose)
        cover(LinearGradient(0f, 0f, 0f, horizon, intArrayOf(dark, color(R.color.sky_dusk), pink, sun),
            floatArrayOf(0f, 0.45f, 0.79f, 1f), clamp))
        cover(RadialGradient(x, y, radius * 2.8f, ColorUtils.setAlphaComponent(sun, 162),
            Color.TRANSPARENT, clamp))
        layer(ColorUtils.setAlphaComponent(sun, 160)) {
            repeat(92) {
                val size = (0.008f + random.nextFloat() * 0.009f) * radius
                addCircle(random.nextFloat() * width, random.nextFloat() * horizon * 0.68f,
                    size, Path.Direction.CW)
            }
        }
        layer(sun) { addCircle(x, y, radius, Path.Direction.CW) }
        // Ridgelines descend into a glacial valley around the sun.
        fun ridge(id: Int, heights: List<Float>, roughness: Float) = layer(color(id)) {
            moveTo(0f, height)
            for (i in 0 until heights.lastIndex) {
                for (j in 0 until 18) {
                    val t = j / 18f
                    val elevation = heights[i] * (1 - t) + heights[i + 1] * t
                    lineTo((i + t) * width / heights.lastIndex,
                        horizon * (elevation + (random.nextFloat() - 0.5f) * roughness))
                }
            }
            lineTo(width, heights.last() * horizon)
            lineTo(width, height)
            close()
        }
        ridge(R.color.sky_mist, listOf(.6f,.46f,.54f,.68f,.57f,.69f,.5f,.64f,.76f,.55f,.49f), .045f)
        ridge(R.color.sky_ridge, listOf(.5f,.74f,.68f,.43f,.6f,.54f,.74f,.83f,.77f,.64f,.68f), .028f)
        ridge(R.color.sky_hill, listOf(.4f,.55f,.58f,.78f,.7f,.73f,.84f,.95f,.89f,.78f,.56f), .016f)
        layer(dark, LinearGradient(0f, horizon, 0f, height, color(R.color.sky_lake), dark, clamp)) {
            addRect(0f, horizon, width, height, Path.Direction.CW)
        }
        layer(ColorUtils.setAlphaComponent(pink, 128)) {
            repeat(88) {
                val t = random.nextFloat()
                val left = x + (random.nextFloat() - .56f) * radius * (1f + t)
                val top = horizon + t * (height - horizon)
                addRect(left, top, left + random.nextFloat() * radius * .42f, top + .018f * radius, Path.Direction.CW)
            }
        }
        val trees = color(R.color.sky_pine)
        layer(trees) {
            moveTo(0f, height)
            for (i in 0..180) {
                val dx = i * width / 180
                val side = if (dx < x) (x - dx) / x else (dx - x) / (width - x)
                lineTo(dx, horizon + radius * (1.3f - side * 2.2f))
            }
            lineTo(width, height)
            close()
            for (i in 0..180) {
                val dx = i * width / 180
                val side = if (dx < x) (x - dx) / x else (dx - x) / (width - x)
                val base = horizon + radius * (1.3f - side * 2.2f)
                val tree = radius * side * (0.3f + random.nextFloat() * 1.4f)
                for (j in 1..4) {
                    val half = tree * 0.043f * j
                    val tip = base - tree * (1.23f - j * .23f)
                    moveTo(dx, tip)
                    lineTo(dx + half, tip + tree * .38f)
                    lineTo(dx - half, tip + tree * .38f)
                    close()
                }
            }
        }
        val shade = color(R.color.midnight)
        val clear = ColorUtils.setAlphaComponent(shade, 0)
        if (wide) cover(LinearGradient(0f, 0f, x, 0f, intArrayOf(dark,
            ColorUtils.setAlphaComponent(shade, 194), clear), floatArrayOf(0f, .52f, 1f), clamp))
        cover(LinearGradient(0f, if (wide) height * .48f else horizon * .52f, 0f, height,
            intArrayOf(clear, ColorUtils.setAlphaComponent(shade, if (wide) 86 else 214), shade),
            floatArrayOf(0f, .52f, 1f), clamp))
        return layers
    }

    override fun onDraw(canvas: Canvas) {
        for ((path, paint) in layers) canvas.drawPath(path, paint)
    }
}
