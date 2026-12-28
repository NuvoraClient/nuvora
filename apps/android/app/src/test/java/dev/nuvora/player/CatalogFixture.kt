package dev.nuvora.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import org.json.JSONObject

// Some checkpoints intentionally omit artwork. Seed the two generated
// fallback URLs as well so these synthetic IDs cannot fetch real posters.
internal fun UnifiedStore.Index.samplePosterFallback(id: String) {
    val poster = Bitmap.createBitmap(128,192,Bitmap.Config.ARGB_8888)
    poster.eraseColor(0xff443675.toInt())
    val data = ByteArrayOutputStream()
    poster.compress(Bitmap.CompressFormat.PNG,100,data)
    poster.recycle()
    val bytes = data.toByteArray()
    for (size in listOf("small","medium")) {
        cacheFeed(positionDigest("https://images.metahub.space/poster/$size/$id/img"),bytes)
    }
}

// Render repeatable provider artwork for screenshot checks without a network
// request or copyrighted poster assets. Exercise the real image pipeline.
internal fun UnifiedStore.Index.sampleCatalog(context: Context, series: String): List<JSONObject> {
    fun image(key: String, w: Int, h: Int, draw: Canvas.() -> Unit): String {
        val address = "https://image.tmdb.org/t/p/original/sample-$key.png"
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).draw()
        val data = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, data)
        cacheFeed(positionDigest(address), data.toByteArray())
        bitmap.recycle()
        return address
    }
    val sky = image("mountains", 1600, 740) {
        Panorama(context).apply { layout(0, 0, 1600, 740); draw(this@image) }
    }
    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
        typeface = Typeface.create("serif", Typeface.NORMAL)
    }
    val logo = image("logo", 760, 150) {
        ink.textSize = 100f
        ink.letterSpacing = .08f
        drawText("WESTWARD", 380f, 113f, ink)
        ink.strokeWidth = 2.5f
        drawLine(48f, 133f, 712f, 133f, ink)
    }
    val names = listOf("Westward", "Afterglow", "Tidal", "Orbit", "Kinship", "Solstice", "The Divide")
    val palette = listOf("#9d79f4", "#ff8258", "#28c4c2", "#4774b4", "#db6483", "#ffbc6a", "#597b7d")
    return names.mapIndexed { i, title ->
        val poster = image("poster-$i", 320, 480) {
            val hue = Color.parseColor(palette[i])
            val brush = Paint(Paint.ANTI_ALIAS_FLAG)
            brush.shader = LinearGradient(0f, 0f, 70f, 400f, 0xff101325.toInt(), hue, Shader.TileMode.CLAMP)
            drawPaint(brush)
            brush.shader = null
            brush.color = 0xffffe3ba.toInt()
            val x = (i * 76 % 208 + 60).toFloat()
            drawCircle(x, 178f, 46f + i * 4, brush)
            if (i % 2 != 0) {
                brush.color = 0xff22213b.toInt()
                drawCircle(x + 16, 163f, 45f + i * 4, brush)
            }
            for (ridge in 0..3) {
                brush.color = androidx.core.graphics.ColorUtils.blendARGB(hue, 0xff0c0e1a.toInt(), .35f + ridge * .21f)
                val path = android.graphics.Path()
                path.moveTo(0f, 480f)
                for (j in 0..40) {
                    val y = kotlin.math.sin(i + j * (.1 + i * .01) + ridge * 8) * 39
                    path.lineTo(j * 8f, 221f + ridge * 40f + y.toFloat() + (j * i * 3 % 7))
                }
                path.lineTo(320f, 480f)
                drawPath(path, brush)
            }
            ink.typeface = Typeface.create(if (i % 2 == 0) "serif" else "sans-serif-condensed", Typeface.BOLD)
            ink.textSize = if (title.length >= 8) 40f else 48f
            ink.letterSpacing = .04f
            drawText(title.uppercase(), 160f, 415f, ink)
        }
        JSONObject(series).put("id", "tt${1234567 + i}").put("name", title)
            .put("background", sky).put("poster", poster).apply { if (i == 0) put("logo", logo) }
    }
}
