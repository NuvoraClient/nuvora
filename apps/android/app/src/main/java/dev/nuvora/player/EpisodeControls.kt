package dev.nuvora.player

import android.graphics.Color
import android.widget.ImageView
import kotlinx.coroutines.*
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import androidx.activity.ComponentDialog
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import androidx.media3.common.Player

internal class EpisodeCountdown(
    private val design: Design, episode: Episode, private val seconds: Int, private val play: () -> Unit
) : ComponentDialog(design.context) {
    private val heading = design.text("", 16, true)
    private val cancel = design.button(context.getString(android.R.string.cancel)) { dismiss() }
    private var deadline = 0L
    private val ticker = object : Runnable {
        override fun run() {
            if (!isShowing) return
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) {
                if (heading.hasWindowFocus()) advance() else dismiss()
                return
            }
            heading.text = context.getString(R.string.episode_countdown, (remaining + 999) / 1000)
            heading.postDelayed(this, minOf(remaining, 1000))
        }
    }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        setCanceledOnTouchOutside(true)
        with(design) {
            val body = column().apply {
                background = control(design.background)
                val inset = dp(20)
                setPadding(inset, inset, inset, inset)
                stack(heading.apply { setTextColor(accent) }, 0)
                stack(text(context.getString(R.string.episode_number, episode.season, episode.episode), 14), 0)
                stack(text(episode.title, 20, true).apply {
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, 0)
                stack(cancel)
                stack(button(context.getString(R.string.play_now), true) { advance() }, 6)
            }
            setContentView(scroll(body).apply { isFillViewport = false })
        }
    }

    private fun advance() {
        if (!isShowing) return
        dismiss()
        play()
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(minOf(design.dp(420), context.resources.displayMetrics.widthPixels - design.dp(32)), WRAP)
        val timeout = if (Build.VERSION.SDK_INT >= 29) {
            context.getSystemService(AccessibilityManager::class.java).getRecommendedTimeoutMillis(
                seconds * 1000, AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_TEXT)
        } else seconds * 1000
        deadline = SystemClock.elapsedRealtime() + timeout
        heading.text = context.getString(R.string.episode_countdown, (timeout + 999L) / 1000)
        heading.postDelayed(ticker, 1000)
        if (design.tv) cancel.post {
            if (cancel.isInTouchMode) cancel.requestFocusFromTouch() else cancel.requestFocus()
        }
    }

    override fun onStop() {
        heading.removeCallbacks(ticker)
        super.onStop()
    }
}

internal val Segment.label get()=when(this) {
    Segment.RECAP -> R.string.skip_recap
    Segment.INTRO -> R.string.skip_intro
    Segment.CREDITS -> R.string.skip_credits
    Segment.PREVIEW -> R.string.skip_preview
}

internal fun completionAt(duration:Long,episode:Boolean,ranges:List<Skip>):Long {
    if(duration<=0)return Long.MAX_VALUE
    val fallback=duration-minOf(duration/20,if(episode)120000L else 300000L)
    val credits=ranges.filter { it.label==R.string.skip_credits }
    val terminal=credits.lastOrNull { it.end==duration && it.start>=duration/2 }
    return terminal?.start ?: maxOf(fallback,credits.maxOfOrNull { it.end } ?: 0L)
}

internal data class Skip(val label: Int, val start: Long, val end: Long)

// Only explicit chapter names. A final intro with no endpoint must not skip the episode.
internal fun skips(points: List<ChapterPoint>, duration: Long): List<Skip> = points.mapIndexedNotNull { index, point ->
    val label = when (point.title.lowercase()) {
        "intro", "opening credits", "opening titles" -> R.string.skip_intro
        "recap", "previously on" -> R.string.skip_recap
        "preview", "next time" -> R.string.skip_preview
        "credits", "end credits", "closing credits" -> R.string.skip_credits
        else -> return@mapIndexedNotNull null
    }
    val next = points.getOrNull(index + 1)?.position
    val end = point.end ?: next ?: duration.takeIf { label == R.string.skip_credits || label==R.string.skip_preview } ?: return@mapIndexedNotNull null
    if (end <= point.position || next != null && end > next || duration > 0 && end > duration ||
        label in listOf(R.string.skip_intro,R.string.skip_recap) && end == duration) return@mapIndexedNotNull null
    Skip(label, point.position, end)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ChapterSkip(
    private val design:Design, private val player:Player, private val video:VideoView,
    private val play:CatalogPlay?, private val episode:Boolean, private val modes:Map<Segment,SkipMode>,
    private val next:Episode?, private val image:suspend ()->android.graphics.Bitmap?,
    private val advance:()->Unit
):Player.Listener {
    private val scope=MainScope()
    private var requested=0L
    private var remote=emptyList<Skip>()
    private var ranges=emptyList<Skip>()
    private var active:Skip?=null
    private val automatic=mutableSetOf<Skip>()
    private val button=design.button("") { skip() }.apply { visibility=View.GONE }
    var dismissed=false
        private set
    private var artLoaded=false
    private val art=ImageView(video.context).apply { scaleType=ImageView.ScaleType.CENTER_CROP; visibility=View.GONE }
    private val nextButton=next?.let {
        design.button("Play next · S${it.season}E${it.episode}\n${it.title}",true,advance).apply {
            maxWidth=design.dp(if(design.wide)300 else 184)
            maxLines=3
        }
    }
    private val close=design.button("×") {
        dismissed=true
        update()
    }.apply { contentDescription="Dismiss next episode";minimumWidth=design.dp(48) }
    private val prompt=with(design) {
        row().apply {
            visibility=View.GONE
            background=control()
            setPadding(dp(6),dp(6),dp(6),dp(6))
            addView(art,dp(92),dp(52))
            if(nextButton!=null) {
                addView(nextButton)
                addView(close)
            }
        }
    }
    private val actions=design.column().apply {
        gravity=Gravity.END
        addView(button,WRAP,WRAP)
        addView(prompt,WRAP,WRAP)
    }
    private val tick=Runnable { update() }
    val threshold get()=completionAt(player.duration,episode,ranges)
    var skippedEnd=false
        private set

    init {
        video.addView(actions,FrameLayout.LayoutParams(WRAP,WRAP,Gravity.BOTTOM or Gravity.END).apply {
            marginEnd=design.dp(16)
            bottomMargin=design.dp(12)
        })
        video.promptKey=::handleKey
        player.addListener(this)
    }

    private val primary: View? get() = when {
        button.isVisible -> button
        prompt.isVisible -> nextButton
        else -> null
    }

    private fun focusPrompt() {
        if (design.tv && !video.isControllerFullyVisible && !actions.hasFocus()) primary?.requestFocus()
    }

    fun aboveControls(inset:Int) {
        actions.translationY=-inset.toFloat()
        if (inset == 0) focusPrompt()
    }

    private var heldKey = KeyEvent.KEYCODE_UNKNOWN
    private var pressed: View? = null
    private var pressedRange: Skip? = null

    private fun handleKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == heldKey && heldKey != KeyEvent.KEYCODE_UNKNOWN &&
            (event.action == KeyEvent.ACTION_UP || event.repeatCount > 0)) {
            if (event.action == KeyEvent.ACTION_UP) {
                val target = pressed
                heldKey = KeyEvent.KEYCODE_UNKNOWN
                pressed = null
                target?.isPressed = false
                // A held Select must never activate the next prompt as a segment ends.
                if (!event.isCanceled && target != null && target.isShown && pressedRange == active &&
                    (target === primary || target === close && close.hasFocus())) target.performClick()
            }
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return false
        if (heldKey != KeyEvent.KEYCODE_UNKNOWN) {
            pressed?.isPressed = false
            pressed = null
            heldKey = KeyEvent.KEYCODE_UNKNOWN
        }
        val main = primary ?: return false
        if (!main.isShown || video.isControllerFullyVisible && !actions.hasFocus()) return false
        when (code) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                pressed = if (close.hasFocus()) close else main
                pressedRange = active
                pressed?.isPressed = true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (main !== nextButton || video.isControllerFullyVisible) return false
                val towardClose = (code == KeyEvent.KEYCODE_DPAD_RIGHT) != (prompt.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                if (towardClose == close.hasFocus()) return false
                (if (towardClose) close else main).requestFocus()
            }
            else -> return false
        }
        heldKey = code
        return true
    }

    private fun skip() {
        val target=active ?: return
        if(player.canJump() && player.currentPosition in target.start until target.end && target in ranges &&
            target.end<=player.duration) {
            skippedEnd=target.end==player.duration
            player.seekTo(target.end)
        }
        update()
    }

    private fun refresh() {
        val duration=player.duration
        if(duration!=requested) { remote=emptyList(); requested=0L }
        val embedded=skips(player.chapters(),duration)
        ranges=(embedded+remote.filter { marker ->
            embedded.none { it.start<marker.end && marker.start<it.end }
        }).sortedBy { it.start }
        if(play==null || duration<=0 || requested==duration || !player.canJump() ||
            Segment.entries.all { modes[it]==SkipMode.OFF })return
        requested=duration
        remote=emptyList()
        scope.launch {
            val found=withContext(Dispatchers.IO) {
                runCatching { IntroDb.load(play.film,play.episode,duration) }.getOrDefault(emptyList())
            }
            if(duration!=player.duration)return@launch
            remote=found.map { Skip(it.segment.label,it.start,it.end) }
            refresh()
            update()
        }
    }

    private fun update() {
        button.removeCallbacks(tick)
        val position=player.currentPosition
        val ready=player.playbackState==Player.STATE_READY
        val range=if(ready && player.canJump())ranges.firstOrNull { position in it.start until it.end } else null
        val mode=range?.let { marker -> modes[Segment.entries.first { it.label==marker.label }] } ?: SkipMode.BUTTON
        active=range?.takeUnless { mode==SkipMode.OFF }
        if(active!=null && mode==SkipMode.AUTO && player.isPlaying && automatic.add(requireNotNull(active))) {
            skip()
            return
        }
        // Final credits lead directly to the next episode. A bounded credits segment
        // may have a scene after it, so keep its skip action instead.
        val finalCredits = range?.label == R.string.skip_credits && range.end == player.duration
        if (finalCredits && next != null) active = null
        val visible = next != null && !dismissed && active == null &&
            (player.playbackState == Player.STATE_ENDED || ready && (position >= threshold || finalCredits))
        if(active!=null) {
            button.setText(requireNotNull(active).label)
            button.visibility=View.VISIBLE
        } else {
            if(button.hasFocus())video.requestFocus()
            button.visibility=View.GONE
        }
        if(!visible && prompt.hasFocus())video.requestFocus()
        prompt.visibility=if(visible)View.VISIBLE else View.GONE
        focusPrompt()
        if(visible && !artLoaded && design.wide) {
            artLoaded=true
            scope.launch {
                val bitmap=runCatching { image() }.getOrNull() ?: return@launch
                ensureActive()
                art.setImageBitmap(bitmap)
                art.visibility=View.VISIBLE
            }
        }
        if(player.isPlaying) {
            val boundary=minOf(range?.end ?: ranges.firstOrNull { it.start>position }?.start ?: Long.MAX_VALUE,
                threshold.takeIf { next!=null && it>position } ?: Long.MAX_VALUE)
            if(boundary!=Long.MAX_VALUE)button.postDelayed(tick,
                ((boundary-position)/player.playbackParameters.speed).toLong().coerceIn(50L,5000L))
        }
    }

    override fun onEvents(player:Player,events:Player.Events) {
        if(events.containsAny(Player.EVENT_TRACKS_CHANGED,Player.EVENT_TIMELINE_CHANGED,
            Player.EVENT_AVAILABLE_COMMANDS_CHANGED,Player.EVENT_MEDIA_ITEM_TRANSITION))refresh()
        update()
    }
    fun release() {
        scope.cancel()
        video.promptKey=null
        player.removeListener(this)
        button.removeCallbacks(tick)
    }
}
