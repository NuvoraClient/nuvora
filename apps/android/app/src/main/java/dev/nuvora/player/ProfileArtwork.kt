package dev.nuvora.player

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import androidx.core.graphics.ColorUtils.blendARGB
import androidx.core.graphics.ColorUtils.setAlphaComponent
import androidx.core.graphics.withSave
import kotlin.random.Random

// Keep the sky fixed when the profile list scrolls. No library artwork is
// requested before a viewer has unlocked a profile.
@SuppressLint("ViewConstructor") // Built in code with the active design, never inflated.
internal class ProfileSky(private val design: Design, private val dense: Boolean) : View(design.context) {
    private val sky = Paint(Paint.ANTI_ALIAS_FLAG)
    private var stars = FloatArray(0)
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0 || h == 0) return
        val base = design.background
        val color = context.getColor(R.color.orbit_violet)
        val height = h * if (dense) .94f else .84f
        val radius = maxOf(w * 1.24f, h * 1.1f)
        val center = height + radius
        val spread = h * .42f / radius
        sky.shader = RadialGradient(w / 2f, center, radius * (1f + spread),
            intArrayOf(base, blendARGB(base,color,.09f), blendARGB(base,color,.47f),
                blendARGB(base,color,.19f), base),
            floatArrayOf(0f, .997f, 1f, 1f + spread * .16f, 1f + spread).map { it / (1f + spread) }.toFloatArray(),
            Shader.TileMode.CLAMP)
        val random = Random(87)
        stars = FloatArray(if (w > h) 240 else 132) { i ->
            if (i % 2 == 0) random.nextFloat() * w else random.nextFloat() * height
        }
    }
    private val dust = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = setAlphaComponent(design.textColor, 62)
        strokeWidth = resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
    }
    override fun onDraw(canvas: Canvas) {
        canvas.drawPaint(sky)
        canvas.drawPoints(stars, dust)
    }
}

// Six original portraits share the Dashboard avatar colors and a 120-unit canvas.
@SuppressLint("ViewConstructor") // The portrait needs a profile and palette at construction.
internal class ProfileArtwork(design: Design, private val avatar: String?, private val locked: Boolean) :
    View(design.context) {
    private val hue = context.getColor(when (avatar) {
        "mint" -> R.color.orbit_mint
        "amber" -> R.color.orbit_amber
        "sky" -> R.color.orbit_sky
        "blue" -> R.color.orbit_blue
        "rose" -> R.color.orbit_rose
        else -> R.color.orbit_violet
    })
    private val ink = context.getColor(R.color.orbit_ink)
    private val ice = context.getColor(R.color.orbit_ice)
    private val shell = blendARGB(hue, Color.WHITE, .82f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val frame = Path().apply {
        addRoundRect(0f,0f,120f,120f,23f,23f,Path.Direction.CW)
    }
    private val gradient = LinearGradient(16f,0f,90f,126f, blendARGB(hue,Color.WHITE,.23f),
        blendARGB(hue,ink,.5f),Shader.TileMode.CLAMP)
    private val ear = Path().apply {
        moveTo(18f,65f)
        quadTo(12f,12f,22f,19f)
        lineTo(53f,42f)
        close()
    }
    private val star = Path().apply {
        moveTo(0f,-9f)
        quadTo(0f,0f,9f,0f)
        quadTo(0f,0f,0f,9f)
        quadTo(0f,0f,-9f,0f)
        quadTo(0f,0f,0f,-9f)
    }
    private val ring = design.contrast(design.textColor,design.background)
    private val idle = design.secondary
    private fun fill(tint:Int) = paint.apply {
        shader = null
        color = tint
        style = Paint.Style.FILL
    }
    private fun stroke(tint:Int, weight:Float) = fill(tint).apply {
        style = Paint.Style.STROKE
        strokeWidth = weight
    }
    private fun Canvas.spark(x: Float, y: Float, size: Float) {
        withSave {
            translate(x,y)
            scale(size,size)
            drawPath(star,fill(Color.WHITE))
        }
    }
    override fun onDraw(canvas: Canvas) = with(canvas) {
        save()
        // The outer inset accommodates the ring and focus zoom inside the tile.
        scale(this@ProfileArtwork.width / 144f,this@ProfileArtwork.height / 144f)
        translate(12f,12f)
        if (isSelected)
            drawRoundRect(-6f,-6f,126f,126f,29f,29f,stroke(ring,3f))
        save()
        clipPath(frame)
        if (avatar == null) {
            drawPath(frame,fill(setAlphaComponent(idle,28)))
            drawPath(frame,stroke(setAlphaComponent(idle,120),3f))
            drawLine(44f,60f,76f,60f,stroke(ring,4f))
            drawLine(60f,44f,60f,76f,stroke(ring,4f))
        } else {
            drawPath(frame,fill(hue).apply { shader = gradient })
            spark(16f,22f,.62f)
            spark(104f,48f,.44f)
            drawCircle(85f,14f,1.3f,fill(shell))
            drawCircle(9f,45f,1.3f,fill(shell))
            portrait()
        }
        restore()
        if (locked) {
            translate(-3f,3f)
            drawCircle(106f,14f,14f,fill(ink))
            drawRoundRect(100f,13f,112f,22f,2f,2f,fill(Color.WHITE))
            drawRoundRect(102.5f,7f,109.5f,17f,4f,4f,stroke(Color.WHITE,2.2f))
            drawCircle(106f,17f,1.4f,fill(ink))
        }
        restore()
    }
    private fun Canvas.portrait() {
        val cat = avatar == "amber"
        val headphones = avatar == "rose" || avatar == "blue"
        val antenna = avatar != "sky" && !headphones && !cat
        val trim = blendARGB(hue,ink,.36f)
        rotate(when (avatar) {
            "mint","rose" -> 7f
            "sky","blue" -> 0f
            else -> -6f
        },60f,77f)
        drawCircle(60f,136f,36f,fill(trim))
        drawCircle(60f,140f,35f,fill(shell))
        if (antenna) {
            drawLine(60f,42f,60f,22f,stroke(ink,4f))
            if (avatar == "mint") {
                drawOval(40f,12f,61f,26f,fill(shell))
                drawOval(59f,7f,77f,24f,fill(ink))
            } else {
                drawCircle(60f,20f,8f,fill(ink))
                drawCircle(60f,20f,5f,fill(ice))
            }
        }
        if (headphones) drawArc(15f,23f,105f,112f,180f,180f,false,stroke(ink,7f))
        for (side in 0..1) {
            withSave {
                if (side == 1) scale(-1f,1f,60f,0f)
                if (cat) drawPath(ear,fill(shell))
                if (avatar == "sky") {
                    drawCircle(28f,40f,16f,fill(shell))
                    drawCircle(28f,40f,9f,fill(trim))
                }
                if (headphones || antenna) {
                    drawRoundRect(7f,59f,29f,88f,9f,9f,fill(ink))
                    drawRoundRect(9f,64f,14f,81f,3f,3f,fill(hue))
                }
            }
        }
        drawRoundRect(16f,33f,104f,108f,35f,35f,fill(trim))
        drawRoundRect(16f,31f,104f,103f,35f,35f,fill(shell))
        drawRoundRect(24f,45f,96f,95f,24f,24f,fill(ink))
        for (side in 0..1) {
            val x = if (side == 0) 45f else 75f
            if (avatar == "rose" || avatar == "mint" && x == 75f)
                drawArc(x-6f,63f,x+6f,76f,200f,140f,false,stroke(ice,4f))
            else drawRoundRect(x-4f,60f,x+4f,75f,4f,4f,fill(ice))
            if (avatar != "blue") drawOval(x-8f,77f,x+4f,81f,fill(hue))
        }
        if (avatar == "blue") {
            drawLine(34f,60f,49f,60f,stroke(ink,6f))
            drawLine(70f,60f,85f,60f,stroke(ink,6f))
        } else drawArc(55f,73f,65f,83f,15f,150f,false,stroke(ice,2.6f))
        spark(36f,43f,.58f)
    }
}
