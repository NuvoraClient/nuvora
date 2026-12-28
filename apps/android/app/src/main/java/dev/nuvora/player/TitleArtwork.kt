package dev.nuvora.player

import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// Only resize an unambiguous TMDB image path. Signed or provider-specific
// addresses pass through untouched and still go through the catalog allowlist.
private val tmdbBackdrop = Regex("https://image[.]tmdb[.]org/t/p/(?:w[0-9]+|original)/([a-zA-Z0-9_-]+[.]jpg)")

internal fun Film.backdropChoices(side: Int): List<String> = buildList {
    val file = tmdbBackdrop.matchEntire(background)?.groupValues?.get(1)
    if (file != null) {
        if (side > 1280) add("https://image.tmdb.org/t/p/original/$file")
        add("https://image.tmdb.org/t/p/w1280/$file")
    }
    if (background.isNotBlank()) add(background)
    if (poster.isNotBlank()) add(poster)
    else if (id.imdb) add("https://images.metahub.space/poster/medium/$id/img")
}.distinct()

// A held remote crosses several posters a second. Memory hits can display
// immediately. Wait for one settled selection before starting any disk/network work.
private suspend fun ShelfRail<*>?.settle() {
    if (this == null) return
    delay(75)
    awaitIdle()
}

// Keep one outgoing image only during the transition, including when focus
// reverses mid-fade. A canceled request can never clear a newer selection.
internal class TitleArtwork(private val design: Design, private val scope: CoroutineScope,
                            private val net: CinemaNetwork) {
    private val side = CinemaNetwork.backdropSize(design.context.resources.displayMetrics.widthPixels)
    private val fade = design.duration(Motion.BACKDROP)
    private var selection: List<String>? = null
    private var request: Job? = null
    private var displayedUrl: String? = null
    private val panorama = Panorama(design.context)
    private fun layer() = ImageView(design.context).apply {
        if (!design.wide) addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> framePhone() }
    }
    private val previous = layer()
    private val current = layer()
    val view = with(design) {
        val ink = background
        FrameLayout(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(panorama, MATCH, MATCH)
            addView(previous, MATCH, MATCH)
            addView(current, MATCH, MATCH)
            fun shade(direction: GradientDrawable.Orientation, vararg alpha: Int) {
                val stops = IntArray(alpha.size) { ColorUtils.setAlphaComponent(ink, alpha[it]) }
                addView(View(context).apply { background = GradientDrawable(direction, stops) }, MATCH, MATCH)
            }
            if (wide) {
                shade(GradientDrawable.Orientation.LEFT_RIGHT, 255, 228, 164, 45, 0, 0)
                if (options.optString("side") == "Right")
                    shade(GradientDrawable.Orientation.RIGHT_LEFT, 204, 0, 0, 0, 0, 0)
                shade(GradientDrawable.Orientation.BOTTOM_TOP, 255, 150, 36, 0, 0, 0)
            } else {
                shade(GradientDrawable.Orientation.TOP_BOTTOM, 177, 30, 0, 0, 0, 0)
                shade(GradientDrawable.Orientation.BOTTOM_TOP, 255, 245, 193, 50, 0, 0)
            }
        }
    }

    fun bind(film: Film, rail: ShelfRail<*>?) {
        val choices = film.backdropChoices(side)
        if (choices == selection) return
        selection = choices
        request?.cancel()
        request = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            for (url in choices) {
                if (url == displayedUrl) return@launch
                val poster = url != film.background && (url == film.poster || url.startsWith("https://images.metahub.space/poster/"))
                val result = runCatching {
                    net.image(url, if (poster) minOf(side, 960) else side) { rail.settle() }
                }.getOrNull()
                currentCoroutineContext().ensureActive()
                if (result != null) {
                    displayedUrl = url
                    display(result, poster)
                    return@launch
                }
            }
            displayedUrl = null
            display(null, false)
        }
    }

    private fun display(image: Bitmap?, poster: Boolean) {
        current.animate().cancel()
        val animate = fade > 0 && current.isLaidOut && current.drawable != null && image != null
        if (animate) {
            previous.fit(current.scaleType == ImageView.ScaleType.FIT_CENTER)
            previous.setImageDrawable(current.drawable)
            if (!design.wide) previous.framePhone()
        } else previous.setImageDrawable(null)
        val inset = poster && design.wide && image != null && image.height > image.width
        if (inset || image == null || image.hasAlpha()) panorama.visibility = View.VISIBLE
        current.fit(inset)
        current.setImageBitmap(image)
        if (!design.wide) current.framePhone()
        current.alpha = if (animate) 0f else 1f
        fun complete() {
            previous.setImageDrawable(null)
            if (image != null && !inset && !image.hasAlpha()) panorama.visibility = View.INVISIBLE
        }
        if (animate) current.animate().alpha(1f).setDuration(fade).withEndAction(::complete).start()
        else complete()
    }

    // Phone layouts use a portrait window into a wide backdrop. Keep more of
    // the right-hand subject visible, and retain the middle on portrait art.
    private fun ImageView.framePhone() {
        val art = drawable ?: return
        if (width == 0 || height == 0 || art.intrinsicWidth <= 0 || art.intrinsicHeight <= 0) return
        val scale = maxOf(width.toFloat() / art.intrinsicWidth, height.toFloat() / art.intrinsicHeight)
        val bias = if (art.intrinsicWidth > art.intrinsicHeight) .70f else .5f
        scaleType = ImageView.ScaleType.MATRIX
        imageMatrix = android.graphics.Matrix().apply {
            setScale(scale, scale)
            postTranslate((width - art.intrinsicWidth * scale) * bias, (height - art.intrinsicHeight * scale) * .5f)
        }
    }

    private fun ImageView.fit(inset: Boolean) {
        if (!design.wide) return
        val mode = if (inset) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        if (scaleType == mode && inset == (layoutParams.width != MATCH)) return
        scaleType = mode
        if (inset) layoutParams = FrameLayout.LayoutParams(
            design.dp(240), MATCH, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                marginEnd = design.dp(if (design.options.optString("side") == "Right") 96 else 50)
            }
        else if (layoutParams.width != MATCH) layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
    }
}

// A fixed title slot prevents the rows below the header from shifting as the
// clear logo arrives. Always expose the original title to accessibility tools.
internal class TitleIdentity(private val design: Design, private val scope: CoroutineScope,
                             private val net: CinemaNetwork, detail: Boolean, compact: Boolean = false) {
    private val title = design.text("", if (compact) 32 else if (design.wide) 39 else 31, true).apply {
        setTextColor(design.textColor)
        maxLines = if (compact || design.tv && !detail) 1 else 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(0, 0, 0, 0)
    }
    private val logo = ImageView(design.context).apply {
        scaleType = ImageView.ScaleType.FIT_START
        isVisible = false
    }
    val slotHeight = maxOf(design.dp(if (compact) 52 else if (design.wide) 66 else 64), title.lineHeight)
    val view = FrameLayout(design.context).apply {
        minimumHeight = slotHeight
        addView(title, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER_VERTICAL))
        addView(logo, FrameLayout.LayoutParams(design.dp(if (compact) 246 else if (design.wide) 322 else 260), slotHeight))
    }
    private var last: String? = null
    private var job: Job? = null

    fun bind(film: Film, rail: ShelfRail<*>?) {
        title.text = film.title
        logo.contentDescription = film.title
        val url = film.logo.takeIf { design.options.optBoolean("logos", true) && it.isNotBlank() }
        if (url == last) return
        last = url
        job?.cancel()
        logo.animate().cancel()
        logo.isVisible = false
        title.isVisible = true
        logo.setImageDrawable(null)
        if (url != null) job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val art = runCatching { net.image(url, 800) { rail.settle() } }.getOrNull()
            currentCoroutineContext().ensureActive()
            if (art != null) {
                logo.setImageBitmap(art)
                logo.isVisible = true
                title.isVisible = false
                design.reveal(logo, motion = Motion.FOCUS)
            }
        }
    }
}
