package dev.nuvora.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun artworkLink(value: String?) = logoLink(value)?.takeIf { it.length <= 2048 }

// Keep a recognizable station marker even when an upstream logo is broken.
internal fun Design.stationBadge(title:String): Bitmap {
    val letters = title.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        .takeLast(2).joinToString("") { it.take(1) }.uppercase().ifEmpty { "TV" }
    val image = createBitmap(144,96)
    val canvas = Canvas(image)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color=surface
        textAlign=Paint.Align.CENTER
        textSize=48f
        isFakeBoldText=true
    }
    canvas.drawRoundRect(4f,4f,140f,92f,16f,16f,paint)
    paint.color=accent
    canvas.drawText(letters,72f,48f-(paint.ascent()+paint.descent())/2,paint)
    return image
}

// Keep slow hosts off the library queue and bound work left behind by rapid dialog changes.
private val artworkIO = Dispatchers.IO.limitedParallelism(2)

internal suspend fun downloadArtwork(url: String): Bitmap = downloadArtwork(url,768)
internal suspend fun downloadArtwork(url: String,side:Int): Bitmap = withContext(artworkIO) {
    val deadline = SystemClock.elapsedRealtime() + 12000
    readResource(if (lanGrant(url, artwork = true) != null) url else playlistUrl(url), {
        connectTimeout = 5000
        readTimeout = 5000
        setRequestProperty("Accept", "image/jpeg, image/png, image/webp")
    }, 512L * MIB) { stream ->
        readImage(stream, side) {
            ensureActive()
            check(SystemClock.elapsedRealtime() < deadline)
        }
    }
}

@android.annotation.SuppressLint("ViewConstructor")
internal class ProgrammeArtwork(private val design: Design, private val load: suspend () -> Bitmap?) :
    FrameLayout(design.context) {
    private var request: Job? = null
    private val picture = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val spinner = ProgressBar(context)

    init {
        background = GradientDrawable().apply {
            cornerRadius = design.dp(12).toFloat()
            setColor(design.surface)
        }
        clipToOutline = true
        addView(picture, MATCH, MATCH)
        addView(spinner, LayoutParams(design.dp(28), design.dp(28), Gravity.CENTER))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        spinner.visibility = VISIBLE
        request = CoroutineScope(Dispatchers.Main.immediate).launch {
            val image = load()
            spinner.visibility = GONE
            if (image == null) visibility = GONE else picture.setImageBitmap(image)
        }
    }

    override fun onDetachedFromWindow() {
        request?.cancel()
        request = null
        picture.setImageDrawable(null)
        super.onDetachedFromWindow()
    }
}
