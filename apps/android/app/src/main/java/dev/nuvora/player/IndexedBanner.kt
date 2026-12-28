package dev.nuvora.player

import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils.TruncateAt
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.view.isVisible
import kotlinx.coroutines.*

// Indexed titles can have only a local poster and no public identifier.
// Keep the title legible in that case and never issue a search by filename.
internal class IndexedBanner(private val design: Design, private val compact: Boolean = false) {
    private val context = design.context
    private val art = Panorama(context)
    private val poster = ImageView(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        scaleType = ImageView.ScaleType.FIT_CENTER
    }
    private val eyebrow = design.text("",12,true).apply {
        setTextColor(design.focusInk)
        letterSpacing = .12f
        maxLines = 1
        ellipsize = TruncateAt.END
    }
    private val name = design.text("",if (design.wide) 30 else 24,true).apply {
        maxLines = if (compact) 1 else 3
        ellipsize = TruncateAt.END
        setPadding(0,0,0,0)
    }
    private val facts = design.text("",14).apply {
        maxLines = if (compact) 1 else 3
        setTextColor(design.textColor)
        ellipsize = TruncateAt.END
    }
    private val identity = FrameLayout(context).apply {
        addView(name,FrameLayout.LayoutParams(MATCH,WRAP,Gravity.CENTER_VERTICAL))
        if (compact) minimumHeight = design.dp(52)
    }
    private val words = with(design) {
        column().apply {
            minimumHeight = dp(if (wide) 160 else 178)
            setPadding(dp(20),dp(18),dp(18),dp(15))
            gravity = Gravity.BOTTOM
            stack(eyebrow,0)
            stack(identity,0)
            stack(facts,0)
        }
    }
    val view: FrameLayout = with(design) {
        // Full-bleed image layers must not take part in wrap-content sizing.
        // Otherwise a MATCH_PARENT child can consume the results below it.
        object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                measureChildWithMargins(words,widthMeasureSpec,0,heightMeasureSpec,0)
                val height = resolveSize(words.measuredHeight,heightMeasureSpec)
                super.onMeasure(widthMeasureSpec,MeasureSpec.makeMeasureSpec(height,MeasureSpec.EXACTLY))
            }
        }.apply {
            background = panel(design.background)
            clipToOutline = true
            val stops = intArrayOf(250,208,116,12,0).map {
                ColorUtils.setAlphaComponent(design.background,it)
            }.toIntArray()
            art.addView(View(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,stops)
            },MATCH,MATCH)
            art.addView(poster,FrameLayout.LayoutParams(dp(if (wide) 158 else 94),MATCH,Gravity.END))
            addView(art,MATCH,MATCH)
            addView(words,MATCH,WRAP)
        }
    }

    fun bind(label: String, title: String, subtitle: String, picture: Bitmap? = null) {
        art.isVisible = true
        poster.setImageBitmap(picture)
        eyebrow.text = label.uppercase()
        eyebrow.isVisible = label.isNotBlank()
        name.text = title
        name.isVisible = true
        facts.text = subtitle
        facts.isVisible = compact || subtitle.isNotBlank()
        val margin = design.dp(if (design.wide) 158 else if (picture != null) 94 else 0)
        val layout = words.layoutParams as FrameLayout.LayoutParams
        if (layout.marginEnd != margin) words.layoutParams = layout.apply { marginEnd = margin }
    }

    // A single preview for all visible saved items. Look up only settled
    // selections, cancel on detach, and keep the list independent of results.
    fun follow(model: LibraryModel, member: Member, initial: Card): (Card) -> Unit {
        var selected = initial
        var load: ((Card) -> Unit)? = null
        fun label(item: Card, details: CachedDetails? = null) {
            val title = details?.title?.ifBlank { null } ?: item.title
            bind(context.previewKind(item.kind),title,listOfNotNull(
                item.year?.takeUnless { title.contains(it.toString()) },
                details?.fields?.optString("genres")?.ifBlank { null }
            ).joinToString("   ·   "),details?.artwork)
        }
        if (initial.catalogFilm() == null) label(initial)
        view.doOnAttach {
            val owner = model.screen.value
            val scope = model.recordingScope() ?: return@doOnAttach
            val jobs = MainScope()
            var request: Job? = null
            var picture: TitleArtwork? = null
            var logo: TitleIdentity? = null
            var preview: TitlePreview? = null
            val cinema = jobs.async(start=CoroutineStart.LAZY) { model.cinema(member) }
            fun active() = view.isAttachedToWindow && model.screen.value === owner && model.recordingScope() == scope
            fun select(item: Card) {
                request?.cancel()
                request = jobs.launch {
                    val seed = item.catalogFilm()
                    if (seed == null) {
                        preview?.cancel()
                        delay(75)
                        if (!active()) return@launch
                        val details = runCatching { model.titleData(scope) { details(item.id) } }.getOrNull()
                        ensureActive()
                        if (active()) {
                            picture?.view?.isVisible = false
                            logo?.view?.isVisible = false
                            label(item,details)
                        }
                        return@launch
                    }
                    val source = runCatching { cinema.await() }.getOrNull()
                    ensureActive()
                    if (!active()) return@launch
                    if (source == null) {
                        label(item)
                        return@launch
                    }
                    val controller = preview ?: TitlePreview(design,jobs,source) { frame ->
                        if (active()) {
                            val background = picture ?: TitleArtwork(design).also {
                                picture = it
                                view.addView(it.view,0,FrameLayout.LayoutParams(MATCH,MATCH))
                            }
                            val mark = logo ?: TitleIdentity(design,false,compact=true).also {
                                logo = it
                                identity.addView(it.view,MATCH,WRAP)
                            }
                            art.isVisible = false
                            name.isVisible = false
                            eyebrow.isVisible = false
                            background.view.isVisible = true
                            mark.view.isVisible = true
                            background.bind(frame.landscape)
                            mark.bind(frame)
                            val title = frame.film
                            facts.text = listOfNotNull(title.year?.toString(),
                                title.rating.takeIf { it.isNotBlank() && design.options.optBoolean("ratings",true) }?.let { "★ $it" },
                                title.genres.takeIf(String::isNotBlank)).joinToString("   ·   ")
                        }
                    }.also { preview = it }
                    controller.select(seed)
                }
            }
            load = ::select
            select(selected)
            view.doOnDetach {
                jobs.cancel()
                picture?.let { view.removeView(it.view) }
                logo?.let { identity.removeView(it.view) }
                load = null
            }
        }
        return { item ->
            if (item != selected) {
                selected = item
                load?.invoke(item)
            }
        }
    }
}
