package dev.nuvora.player

import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import kotlinx.coroutines.*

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
}.distinct()

internal data class PreviewFrame(val film: Film, val landscape: Bitmap?, val logo: Bitmap?)

// There is exactly one visual commit per selection. Late results may warm
// the cache, but cannot replace a fallback or update another card's header.
internal class TitlePreview(
    private val design: Design, private val scope: CoroutineScope, private val cinema: Cinema,
    private val scroll: ContentScroll? = null, private val present: (PreviewFrame) -> Unit
) {
    private val side = CinemaNetwork.backdropSize(design.context.resources.displayMetrics.widthPixels)
    private val logos = design.options.optBoolean("logos",true)
    private val net = cinema.net
    private var request: Job? = null
    private var selection: String? = null
    private var selectedAt = 0L

    fun cancel() {
        selection = null
        request?.cancel()
    }

    fun select(seed: Film, rail: ShelfRail<*>? = null, deadline: Long = 500L,
               resolved: Deferred<Result<Film>>? = null) {
        val key = seed.type + "|" + seed.id
        if (key == selection) return
        val moving = selection != null
        val now = android.os.SystemClock.uptimeMillis()
        val rapid = moving && now - selectedAt < 145L
        selectedAt = now
        selection = key
        request?.cancel()
        val cached = net.preview(seed)
        val base = cached?.fillFrom(seed) ?: seed
        val eligible = seed.id.imdb || seed.id.startsWith("addon:")
        val enrich = resolved != null || (eligible && cached == null &&
            (base.background.isBlank() || base.description.isBlank() || logos && base.logo.isBlank()))
        fun logoUrl(film: Film) = film.logo.takeIf { logos && it.isNotBlank() }
        val choices = base.backdropChoices(side)
        var background = choices.firstNotNullOfOrNull { net.cachedImage(it,side)?.takeIf { b -> b.width > b.height } }
        var logo = logoUrl(base)?.let { net.cachedImage(it,800) }
        val complete = !enrich && (choices.isEmpty() || background != null) && (logoUrl(base) == null || logo != null)
        if (complete && (!moving || scroll?.moving != true)) {
            present(PreviewFrame(base,background,logo))
            return
        }

        request = scope.launch(start=CoroutineStart.UNDISPATCHED) {
            var title = base
            suspend fun read(url: String, size: Int): Bitmap? = try {
                net.image(url,size,ArtPriority.FOCUS)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
            val pending = launch {
                if (moving && !complete) {
                    // A normal step should complete in time for the next one.
                    // Skip intermediate requests when a D-pad key is held.
                    delay(if (rapid) 145L else 65L)
                    rail?.awaitIdle()
                }
                fun landscape(film: Film) = launch {
                    for (url in film.backdropChoices(side)) {
                        val image = read(url,side) ?: continue
                        if (image.width > image.height) {
                            background = image
                            break
                        }
                    }
                }
                fun mark(film: Film) = logoUrl(film)?.let { url ->
                    launch { read(url,800)?.let { logo = it } }
                }
                val initialArt = if (background == null) landscape(base) else null
                val initialMark = if (logo == null) mark(base) else null
                if (enrich) {
                    val full = if (resolved != null) resolved.await().getOrNull()
                        else runCatching { cinema.details(seed) }.getOrNull()
                    ensureActive()
                    if (full != null) {
                        // Do not merge a long episode list on the UI thread for a header.
                        title = full.copy(episodes=emptyList()).fillFrom(base)
                        net.rememberPreview(title)
                        // A newly discovered logo must not restart a landscape
                        // download. Retain usable art if the better source fails.
                        if (title.background != base.background) {
                            initialArt?.cancel()
                            landscape(title)
                        }
                        if (logoUrl(title) != logoUrl(base)) {
                            initialMark?.cancel()
                            mark(title)
                        }
                    }
                }
            }
            withTimeoutOrNull(deadline.coerceAtLeast(1L)) {
                pending.join()
                // Decode during the move. Keep large header uploads and text
                // layout out of the vertical focus animation whenever possible.
                if (moving) scroll?.awaitIdle()
            }
            ensureActive()
            if (selection == key) present(PreviewFrame(title,background,logo))
        }
    }
}

// Keep one outgoing image only during the transition, including when focus
// reverses mid-fade. A canceled request can never clear a newer selection.
internal class TitleArtwork(private val design: Design, val words: TitleCaption) {
    private var animation: android.animation.ValueAnimator? = null
    private val fade = design.duration(Motion.BACKDROP)
    private var displayed: Bitmap? = null
    private var initialized = false
    private val panorama = Panorama(design.context)
    private fun layer() = ArtworkView(design.context).apply {
        if (design.wide) scaleType = ImageView.ScaleType.CENTER_CROP
        else addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> framePhone() }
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

    // One timeline drives both view hierarchies. In particular, an incoming
    // logo never waits a fraction of the fade after its landscape has started.
    fun bind(frame: PreviewFrame) {
        animation?.takeIf { it.isStarted }?.end()
        val image = frame.landscape
        val animate = initialized && fade > 0 && current.isLaidOut && words.view.isLaidOut
        val old = displayed
        val change = old !== image
        initialized = true
        displayed = image
        words.bind(frame,animate)
        if (change) {
            if (animate) {
                previous.setImageBitmap(old)
                if (!design.wide) previous.framePhone()
            }
            if (image == null || image.hasAlpha()) panorama.visibility = View.VISIBLE
            current.setImageBitmap(image)
            if (!design.wide) current.framePhone()
        }
        fun progress(fraction: Float) {
            words.progress(fraction)
            // With two opaque bitmaps the incoming alpha already fades out
            // the old picture. Only fade that layer separately for a blank.
            if (change) {
                previous.alpha = if (image == null) 1f - fraction else 1f
                current.alpha = if (image != null) fraction else 1f
            }
            if (fraction == 1f) {
                previous.setImageDrawable(null)
                panorama.isVisible = image == null || image.hasAlpha()
            }
        }
        if (!animate) return progress(1f)
        progress(0f)
        animation = android.animation.ValueAnimator.ofFloat(0f,1f).apply {
            duration = fade
            addUpdateListener { progress(it.animatedFraction) }
            start()
        }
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
}

// A fixed title slot prevents the rows below the header from shifting as the
// clear logo arrives. Always expose the original title to accessibility tools.
internal class TitleIdentity(design: Design, detail: Boolean, compact: Boolean = false) {
    private val title = design.text("", if (compact) 32 else if (design.wide) 39 else 31, true).apply {
        setTextColor(design.textColor)
        maxLines = if (compact || design.tv && !detail) 1 else 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(0, 0, 0, 0)
    }
    private val logo = ArtworkView(design.context).apply {
        scaleType = ImageView.ScaleType.FIT_START
        isVisible = false
    }
    val slotHeight = maxOf(design.dp(if (compact) 52 else if (design.wide) 66 else 64), title.lineHeight)
    val view = FrameLayout(design.context).apply {
        minimumHeight = slotHeight
        addView(title, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER_VERTICAL))
        addView(logo, FrameLayout.LayoutParams(design.dp(if (compact) 246 else if (design.wide) 322 else 260), slotHeight))
    }

    fun release() = logo.setImageDrawable(null)

    fun bind(frame: PreviewFrame) {
        val mark = frame.logo
        logo.contentDescription = frame.film.title
        logo.setImageBitmap(mark)
        logo.isVisible = mark != null
        title.isVisible = mark == null
        title.text = if (mark == null) frame.film.title else ""
    }
}

// Swap title, metadata and synopsis together. Two reusable layers let a rapid
// reversal cancel the fade without rebuilding the heading or moving the rows.
internal class TitleCaption(private val design: Design, private val detail: Boolean, private val compact: Boolean) {
    private inner class Layer {
        private val identity = TitleIdentity(design,detail,compact)
        private val specs = design.text("",14,true).apply {
            maxLines = if (compact || design.tv && !detail) 1 else 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0,design.dp(2),0,design.dp(3))
        }
        private val plot = design.text("",if (design.wide) 16 else 15).apply {
            setTextColor(design.textColor)
            maxLines = if (compact) 2 else if (detail) 5 else if (design.wide) 3 else 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(0f,1.1f)
            setPadding(0,0,0,0)
        }
        val compactHeight = design.dp(33) + identity.slotHeight + specs.lineHeight + plot.lineHeight * 2
        val view = with(design) {
            column().apply {
                stack(identity.view,2)
                stack(specs,1)
                stack(plot,5)
            }
        }
        fun bind(frame: PreviewFrame) = with(design) {
            val film = frame.film
            identity.bind(frame)
            val facts = listOfNotNull(film.year?.toString(),
                film.rating.takeIf { it.isNotBlank() && options.optBoolean("ratings",true) }?.let { "★ $it" },
                film.runtime,film.genres).filter(String::isNotBlank).joinToString("   ·   ")
            if (facts != specs.text) specs.text = facts
            specs.isVisible = facts.isNotBlank()
            if (plot.text != film.description) plot.text = film.description
            plot.isVisible = film.description.isNotBlank() &&
                (detail || !tv || context.resources.configuration.fontScale * fontScale <= 1.25f)
        }
        fun hide() {
            view.visibility = View.INVISIBLE
            identity.release()
        }
    }

    val view = FrameLayout(design.context)
    private fun layer() = Layer().also {
        view.addView(it.view,FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM))
    }
    private var current = layer()
    private var outgoing: Layer? = null
    val compactHeight = current.compactHeight
    fun bind(frame: PreviewFrame, animate: Boolean) {
        if (!animate) return current.bind(frame)
        val previous = current
        current = outgoing ?: layer()
        outgoing = previous
        previous.view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        current.view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        current.bind(frame)
        current.view.alpha = 0f
        current.view.visibility = View.VISIBLE
    }

    fun progress(fraction: Float) {
        current.view.alpha = fraction
        outgoing?.let {
            it.view.alpha = 1f - fraction
            if (fraction == 1f) it.hide()
        }
    }
}
