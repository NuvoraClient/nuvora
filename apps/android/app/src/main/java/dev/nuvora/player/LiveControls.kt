package dev.nuvora.player

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.isNotEmpty

internal fun Title.liveSource(context: android.content.Context) =
    listOfNotNull(playlistName, group).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        .ifBlank { context.getString(R.string.live_tv) }

internal fun playerHeader(
    design: Design, title: Title?, hasLast: Boolean, back: () -> Unit, switch: (ChannelAction) -> Unit,
    guide: () -> Unit, keypad: () -> Unit, tracks: () -> Unit, speed: PlaybackSpeed? = null,
    options: () -> Unit, episodes:(()->Unit)?=null, party: (() -> Unit)? = null
) = with(design) {
    val live = title?.kind == "live"
    fun controls() = row().apply {
        fun action(label: Int, description: Int, primary: Boolean = false, click: () -> Unit) {
            val control = button(context.getString(label), primary, click).apply {
                contentDescription = context.getString(description)
                if (!wide) setPadding(dp(4), dp(6), dp(4), dp(6))
                if (label == R.string.channel_last && !hasLast) {
                    isEnabled = false
                    alpha = 0.5f
                }
            }
            val gap = if (isNotEmpty()) 6 else 0
            if (tv && wide) addView(control, LinearLayout.LayoutParams(WRAP, WRAP).apply {
                marginStart = dp(gap)
            }) else flex(control, gap = gap)
        }
        action(R.string.mini_guide_short, R.string.mini_guide, true, guide)
        action(R.string.tune_keypad, R.string.tune_open, click = keypad)

        action(R.string.channel_last, R.string.previous_channel) { switch(ChannelAction.LAST) }
    }
    column().apply {
        val heading = text(title?.title ?: context.getString(R.string.player),if(wide) 19 else 16,true).apply {
            maxLines=1
            ellipsize=TextUtils.TruncateAt.END
            setPadding(0,0,0,0)
        }
        val stats=text("",13).apply {
            tag="stream-details"
            maxLines=2
            ellipsize=TextUtils.TruncateAt.END
            setPadding(0,dp(2),0,0)
            setTextColor(accent)
        }
        val details=column().apply {
            if(live) addView(text(requireNotNull(title).liveSource(context),13,true).apply {
                tag="live-source"
                setTextColor(accent)
                setPadding(0,0,0,dp(2))
                maxLines=1
                ellipsize=TextUtils.TruncateAt.END
            })
            if (live && wide && design.options.optBoolean("channelLogos",true) && title?.logo != null) {
                addView(row().apply {
                    addView(android.widget.ImageView(context).apply {
                        scaleType=android.widget.ImageView.ScaleType.FIT_CENTER
                        setImageBitmap(title.logo)
                    },dp(38),dp(26))
                    flex(heading,gap=8)
                })
            } else addView(heading)
            addView(stats)
        }
        val compact=!tv || !wide || context.resources.configuration.screenWidthDp < 780*context.resources.configuration.fontScale
        val buttons=row().apply {
            tag="player-actions"
            fun tool(label:String,desc:String,glyph:Int,click:()->Unit) {
                val compactIcon=label.isEmpty() || (!tv && (episodes!=null || party!=null))
                val control=button(if(compactIcon) "" else label,click=click).apply {
                    contentDescription=desc
                    setPadding(dp(6),0,dp(6),0)
                    minWidth=dp(48)
                    maxLines=1
                    if(compactIcon) {
                        setPadding(dp(13),0,dp(13),0)
                        setCompoundDrawablesRelative(icon(glyph,textColor,22),null,null,null)
                    } else if(wide) {
                        setCompoundDrawablesRelative(icon(glyph,accent,18),null,null,null)
                        compoundDrawablePadding=dp(6)
                    }
                }
                addView(control,LinearLayout.LayoutParams(WRAP,WRAP).apply { marginStart=dp(4) })
            }
            if(!live) tool(context.getString(R.string.back),context.getString(R.string.back),R.drawable.ic_back,back)
            if(!compact) flex(details,gap=10)
            if (party != null) tool(context.getString(R.string.party_title), context.getString(R.string.party_title), R.drawable.ic_party, party)
            if(episodes!=null) tool("","Seasons and episodes",R.drawable.ic_episode,episodes)
            tool("",context.getString(R.string.player_options),R.drawable.ic_settings,options)
            if(speed!=null) {
                if(tv && wide) {
                    speed.button.setCompoundDrawablesRelative(icon(R.drawable.ic_speed,accent,18),null,null,null)
                    speed.button.compoundDrawablePadding=dp(6)
                }
                addView(speed.button,LinearLayout.LayoutParams(WRAP,WRAP).apply { marginStart=dp(4) })
            }
            tool(context.getString(R.string.tracks),context.getString(R.string.track_menu),R.drawable.ic_tracks,tracks)
            if(live && !compact) addView(controls(),LinearLayout.LayoutParams(WRAP,WRAP).apply { marginStart=dp(5) })
        }
        if(live && compact) stack(details,0)
        stack(buttons,0)
        if(!live && compact) stack(details,4)
        if(live && compact) stack(controls(),4)
        if(live) addView(watchMeter(null).apply { id=R.id.live_progress },
            LinearLayout.LayoutParams(MATCH,dp(3)).apply { topMargin=dp(6) })
    }
}


internal fun tuningView(design: Design, state: Screen.Tuning, model: LibraryModel, back: () -> Unit) =
    with(design) {
        val error = requireNotNull(state.error)
        val exit = button(context.getString(R.string.back), click = back)
        val retry = button(context.getString(R.string.retry_channel)) { model.play(state.title) }
        val previous = button(context.getString(R.string.previous_channel), true) {
            model.switchChannel(ChannelAction.LAST)
        }
        val offerLast = model.hasLast(state.title)
        val focus = if (offerLast) previous else retry
        if (tv) focus.post {
            if (focus.isInTouchMode) focus.requestFocusFromTouch() else focus.requestFocus()
        }
        scroll(column().apply {
            gravity = Gravity.CENTER_VERTICAL
            stack(text(state.title.title, 20, true))
            stack(text(context.getString(error)))
            if (offerLast) stack(previous)
            stack(retry)
            stack(exit)
        })
    }

// This surface sits behind the controls so gestures never intercept a button or the guide.
@android.annotation.SuppressLint("ViewConstructor")
internal class LiveSurface(context: android.content.Context, private val distance:Int,
    private val switch:(ChannelAction)->Unit):View(context) {
    private var startX=0f
    private var startY=0f
    private var single=false
    override fun performClick()=super.performClick()
    override fun onTouchEvent(event:android.view.MotionEvent):Boolean {
        when(event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                startX=event.x
                startY=event.y
                single=true
            }
            android.view.MotionEvent.ACTION_CANCEL, android.view.MotionEvent.ACTION_POINTER_DOWN -> single=false
            android.view.MotionEvent.ACTION_UP -> if(single) {
                single=false
                val dx=kotlin.math.abs(event.x-startX)
                val dy=event.y-startY
                val vertical=kotlin.math.abs(dy)
                if(vertical>=distance && vertical>dx*1.5f)
                    switch(if(dy<0) ChannelAction.UP else ChannelAction.DOWN)
                else if(maxOf(dx,vertical)<android.view.ViewConfiguration.get(context).scaledTouchSlop) performClick()
            }
        }
        return true
    }
}
