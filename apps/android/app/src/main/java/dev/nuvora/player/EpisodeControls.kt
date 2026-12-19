package dev.nuvora.player

import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import androidx.activity.ComponentDialog
import androidx.core.graphics.drawable.toDrawable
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

internal data class Skip(val label: Int, val start: Long, val end: Long)

// Only explicit chapter names. A final intro with no endpoint must not skip the episode.
internal fun skips(points: List<ChapterPoint>, duration: Long): List<Skip> = points.mapIndexedNotNull { index, point ->
    val label = when (point.title.lowercase()) {
        "intro", "opening credits", "opening titles" -> R.string.skip_intro
        "credits", "end credits", "closing credits" -> R.string.skip_credits
        else -> return@mapIndexedNotNull null
    }
    val next = points.getOrNull(index + 1)?.position
    val end = point.end ?: next ?: duration.takeIf { label == R.string.skip_credits } ?: return@mapIndexedNotNull null
    if (end <= point.position || next != null && end > next || duration > 0 && end > duration ||
        label == R.string.skip_intro && end == duration) return@mapIndexedNotNull null
    Skip(label, point.position, end)
}

internal class ChapterSkip(design: Design, private val player: Player, private val video: VideoView) : Player.Listener {
    private var ranges = emptyList<Skip>()
    private var active: Skip? = null
    private val button = design.button("") { skip() }.apply { visibility = View.GONE }
    private val tick = Runnable { update() }

    init {
        with(design) {
            video.addView(button, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = dp(16)
                bottomMargin = dp(12)
            })
        }
        player.addListener(this)
    }

    fun aboveControls(inset:Int) {
        button.translationY = -inset.toFloat()
    }

    private fun skip() {
        val target = active ?: return
        if (player.canJump() && player.currentPosition in target.start until target.end &&
            target in skips(player.chapters(), player.duration)) player.seekTo(target.end)
        update()
    }

    private fun update() {
        button.removeCallbacks(tick)
        val position = player.currentPosition
        val match = if (player.canJump() && player.playbackState == Player.STATE_READY)
            ranges.firstOrNull { position in it.start until it.end } else null
        if (active != match) {
            active = match
            if (match != null) {
                button.setText(match.label)
                button.visibility = View.VISIBLE
            } else {
                if (button.hasFocus()) video.requestFocus()
                button.visibility = View.GONE
            }
        }
        if (player.isPlaying) {
            val boundary = match?.end ?: ranges.firstOrNull { it.start > position }?.start ?: return
            val delay = ((boundary - position) / player.playbackParameters.speed).toLong()
            button.postDelayed(tick, delay.coerceIn(50L, 5000L))
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_TRACKS_CHANGED, Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_AVAILABLE_COMMANDS_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
            ranges = skips(player.chapters(), player.duration)
        }
        update()
    }

    fun release() {
        player.removeListener(this)
        button.removeCallbacks(tick)
    }
}
