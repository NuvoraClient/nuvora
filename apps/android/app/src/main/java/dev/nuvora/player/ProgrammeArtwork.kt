package dev.nuvora.player

import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun artworkLink(value: String?) = logoLink(value)?.takeIf { it.length <= 2048 }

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
