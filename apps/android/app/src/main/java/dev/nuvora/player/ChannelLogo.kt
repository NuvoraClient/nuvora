package dev.nuvora.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.Base64
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.min

internal fun logoLink(value: String?): String? = value?.takeIf { it.length <= 8192 }?.let {
    try { playlistUrl(it).takeIf { url -> url.startsWith("https://", true) } } catch (_: Exception) { null }
}

internal fun logoTag(link: String?) = link?.let { " tvg-logo=\"$it\"" }.orEmpty()

// Never include a provider URL in generated screen descriptions or diagnostics.
class ChannelLogo(val revision: Int, val image: Bitmap?, val provider: String?)

private const val WIDTH = 96
private const val HEIGHT = 64
private const val MAX_BYTES = 2 * 1024 * 1024

internal fun readImage(input: InputStream, maxSide: Int, checkActive: () -> Unit = {}): Bitmap {
    val buffer = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        checkActive()
        val n = input.read(chunk)
        if (n < 0) break
        require(n > 0 && buffer.size() + n <= MAX_BYTES)
        buffer.write(chunk, 0, n)
    }
    return readImage(buffer.toByteArray(), maxSide, checkActive)
}

internal fun readImage(data: ByteArray, maxSide: Int, checkActive: () -> Unit = {}): Bitmap {
    require(data.size in 1..MAX_BYTES)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
    require(bounds.outMimeType in setOf("image/png", "image/jpeg", "image/webp"))
    require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
    bounds.inJustDecodeBounds = false
    bounds.inSampleSize = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) > maxSide * bounds.inSampleSize) {
        bounds.inSampleSize *= 2
    }
    checkActive()
    return requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, bounds))
}

internal fun readLogo(input: InputStream): Bitmap {
    val source = readImage(input, 384)
    val image = createBitmap(WIDTH, HEIGHT)
    val scale = min(WIDTH.toFloat() / source.width, HEIGHT.toFloat() / source.height)
    val x = (WIDTH - source.width * scale) / 2
    val y = (HEIGHT - source.height * scale) / 2
    Canvas(image).drawBitmap(source, null, RectF(x, y, WIDTH - x, HEIGHT - y), Paint(Paint.FILTER_BITMAP_FLAG))
    return image
}

// Fixed-size, big-endian ARGB. Never store file metadata or pass compressed documents to another device.
internal fun Bitmap.logoPixels(): ByteArray {
    require(width == WIDTH && height == HEIGHT)
    val pixels = IntArray(WIDTH * HEIGHT)
    getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
    val bytes = ByteArray(pixels.size * 4)
    ByteBuffer.wrap(bytes).asIntBuffer().put(pixels)
    return bytes
}

internal fun logoBitmap(bytes: ByteArray): Bitmap {
    require(bytes.size == WIDTH * HEIGHT * 4)
    val pixels = IntArray(WIDTH * HEIGHT)
    ByteBuffer.wrap(bytes).asIntBuffer().get(pixels)
    return Bitmap.createBitmap(pixels, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
}

internal fun decodeLogo(text: String): Bitmap {
    require(text.length == 32768)
    return logoBitmap(Base64.decode(text, Base64.NO_WRAP))
}

internal fun Design.logoDrawable(image: Bitmap, height: Int) =
    image.toDrawable(context.resources).apply { setBounds(0, 0, dp(height * 3 / 2), dp(height)) }
