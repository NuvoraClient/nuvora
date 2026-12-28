package dev.nuvora.player

import android.app.Application
import android.graphics.*
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LauncherArtworkTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    private fun Drawable.paint(canvas: Canvas, x: Int, y: Int, side: Int) {
        setBounds(x,y,x+side,y+side)
        draw(canvas)
    }

    private fun ribbon(canvas: Canvas, x: Int, y: Int, side: Int) =
        requireNotNull(app.getDrawable(R.drawable.nuvora)).paint(canvas,x,y,side)

    // Nuvora's folded ribbon sits on a dark card for launchers without masks.
    private fun legacy(size: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(size / 320f, size / 320f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f,0f,300f,320f,intArrayOf(0xff312559.toInt(),0xff17142f.toInt(),0xff090913.toInt()),null,Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(8f,8f,312f,312f,71f,71f,paint)
        ribbon(canvas,50,50,220)
        return bitmap
    }

    private fun banner(width: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width,width*9/16,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(width / 640f,width / 640f)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        ink.shader = LinearGradient(0f,0f,625f,360f,
            intArrayOf(0xff302360.toInt(),0xff110f28.toInt(),0xff0a0913.toInt(),0xff211942.toInt()),
            floatArrayOf(0f,.33f,.64f,1f),Shader.TileMode.CLAMP)
        canvas.drawRect(0f,0f,640f,360f,ink)
        // Cropped folds echo the diagonal in the mark. Keep the name in the centre.
        fun fold(x: Float, y: Float, angle: Float, near: Int, far: Int) {
            canvas.save()
            canvas.translate(x,y)
            canvas.rotate(angle)
            ink.shader = LinearGradient(0f,0f,0f,145f,near,far,Shader.TileMode.CLAMP)
            canvas.drawRect(-560f,0f,560f,145f,ink)
            canvas.restore()
        }
        fold(35f,188f,50f,0x4e8064ff,0x001c195a)
        fold(-18f,219f,50f,0x416899ff,0x00141546)
        fold(599f,174f,-130f,0x4d8f76ff,0x000b194b)
        fold(656f,152f,-130f,0x4a7c82ff,0x00181657)
        ink.shader = null
        ink.typeface = app.resources.getFont(R.font.manrope)
        ink.fontVariationSettings = "'wght' 800"
        ink.letterSpacing = -.028f
        ink.textSize = 100f
        ink.color = 0xfff5f5fa.toInt()
        val name = app.getString(R.string.app_name)
        val bounds = Rect()
        ink.getTextBounds(name,0,name.length,bounds)
        val left = (640 - 142 - bounds.width()) / 2
        ribbon(canvas,left-9,115,130)
        canvas.drawText(name, left + 142f - bounds.left,180f - bounds.exactCenterY(),ink)
        return bitmap
    }

    private fun Bitmap.save(path: String) {
        val dir = System.getenv("NUVORA_SCREENSHOTS") ?: return
        val file = File(dir,path)
        file.parentFile!!.mkdirs()
        file.outputStream().use { assertTrue(compress(Bitmap.CompressFormat.PNG,100,it)) }
    }

    @Test fun generateLauncherResources() {
        for ((bucket, width) in mapOf("mdpi" to 160,"hdpi" to 240,"xhdpi" to 320,
            "xxhdpi" to 480,"xxxhdpi" to 640)) {
            val card = banner(width)
            assertEquals(16*card.height,9*card.width)
            assertTrue(Color.alpha(card.getPixel(0,0))==255)
            card.save("mipmap-$bucket/nuvora_banner.png")
            val icon = legacy(width/2)
            assertEquals(0,Color.alpha(icon.getPixel(0,0)))
            assertEquals(255,Color.alpha(icon.getPixel(width/4,width/4)))
            icon.save("mipmap-$bucket/ic_launcher.png")
        }
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television-xhdpi")
    fun launcherUsesSeparateWideBannerAndSquareAppIcon() {
        val info = app.packageManager.getActivityInfo(android.content.ComponentName(app,MainActivity::class.java),0)
        assertEquals(R.mipmap.ic_launcher,app.applicationInfo.icon)
        assertEquals(R.mipmap.nuvora_banner,info.banner)
        val banner = requireNotNull(info.loadBanner(app.packageManager))
        assertEquals(320, banner.intrinsicWidth)
        assertEquals(180, banner.intrinsicHeight)
        val icon = info.loadIcon(app.packageManager)
        assertEquals(icon.intrinsicWidth,icon.intrinsicHeight)
        assertTrue(icon is AdaptiveIconDrawable)
    }

    @Test fun adaptiveMarkFitsRoundMaskAndIncludesAThemeLayer() {
        val launcher = app.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
        val color = Bitmap.createBitmap(324,324,Bitmap.Config.ARGB_8888)
        launcher.foreground.paint(Canvas(color),0,0,color.width)
        val monochrome = Bitmap.createBitmap(324,324,Bitmap.Config.ARGB_8888)
        requireNotNull(launcher.monochrome).paint(Canvas(monochrome),0,0,monochrome.width)
        for (bitmap in listOf(color,monochrome)) {
            assertTrue(Color.alpha(bitmap.getPixel(162,162))>240)
            for (x in 0 until 324) for (y in 0 until 324) {
                if (Color.alpha(bitmap.getPixel(x,y))>127) {
                    val dx = x-162
                    val dy = y-162
                    assertTrue("Mark outside 66dp safe circle at $x, $y", dx*dx + dy*dy <= 100*100)
                }
            }
        }
        val icon = Bitmap.createBitmap(216,216,Bitmap.Config.ARGB_8888)
        launcher.paint(Canvas(icon),0,0,216)
        icon.save("adaptive.png")
        monochrome.save("monochrome.png")
    }
}
