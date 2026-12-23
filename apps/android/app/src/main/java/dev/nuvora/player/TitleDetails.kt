package dev.nuvora.player

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.format.DateUtils
import android.view.Gravity
import android.widget.ProgressBar
import android.widget.ScrollView

internal fun Design.guideTime(show: Programme, now: Long, includeEnd: Boolean = false): String {
    val live = show.start <= now
    val label = context.getString(if (live) R.string.guide_now else R.string.guide_next)
    val flags = DateUtils.FORMAT_SHOW_TIME or
        if (DateUtils.isToday(show.start * 1000)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    val time = DateUtils.formatDateRange(context, show.start * 1000,
        (if (includeEnd) show.stop else show.start) * 1000, flags)
    return "$label  ·  $time"
}

internal fun titleDetails(
    design: Design, item: Title, model: LibraryModel, close: () -> Unit, selectedTime: Long? = null,
    editGuide: Boolean = false, hide: (() -> Unit)? = null, reminder: Pair<Int, () -> Unit>? = null,
    chooseSubtitle: ((Title) -> Unit)? = null, record: (() -> Unit)? = null,
    loadArtwork: suspend (Title, Programme) -> android.graphics.Bitmap? = model::programmeArtwork
): ScrollView = with(design) {
    val resume = item.canResume && item.seconds > 0
    val position = DateUtils.formatElapsedTime(item.seconds.toLong())
    val label = when {
        selectedTime != null -> context.getString(R.string.watch_live)
        item.kind == "radio" -> context.getString(R.string.listen)
        resume -> context.getString(R.string.resume, position)
        else -> context.getString(R.string.play)
    }
    val play = button(label, true) { close(); model.play(item) }.apply {
        setCompoundDrawablesRelative(icon(R.drawable.ic_play, context.getColor(R.color.text)),null,null,null)
        compoundDrawablePadding = dp(8)
    }
    val body = column().apply {
        val padding = dp(if (tv) 26 else 20)
        setPadding(padding, padding, padding, padding)
        stack(text(category(item).uppercase(),12,true).apply {
            setTextColor(accent)
            letterSpacing = .12f
        }, 0)
        stack(text(item.title, 24, true).apply {
            item.logo?.let {
                compoundDrawablePadding = dp(12)
                setCompoundDrawablesRelative(logoDrawable(it, 36), null, null, null)
            }
        }, 0)
        if (item.group.isNotBlank()) stack(text(item.group, 15), 0)
        if (item.kind == "live") {
            val now = System.currentTimeMillis() / 1000
            val guide = if (selectedTime != null) listOfNotNull(item.programmeAt(selectedTime))
                else listOfNotNull(item.programmeAt(now),
                    item.guide.firstOrNull { it.start > now })
            if (guide.isEmpty()) stack(text(context.getString(R.string.guide_missing), 14))
            for (show in guide) {
                val range = if (selectedTime == null) guideTime(show, now, true) else programmeRange(context, show)
                val heading = column().apply {
                    stack(text(range, 13, true).apply { setTextColor(accent) }, 0)
                    stack(text(show.title, 17, true), 0)
                }
                if (selectedTime != null && options.optBoolean("previewArt",true)) {
                    val art = ProgrammeArtwork(design) {
                        loadArtwork(item, show) ?: if(options.optBoolean("channelLogos",true))
                            model.guideLogo(item) ?: stationBadge(item.title) else null
                    }
                    if (wide) stack(row().apply {
                        addView(art, android.widget.LinearLayout.LayoutParams(dp(160), dp(90)).apply {
                            marginEnd = dp(16)
                        })
                        flex(heading)
                    }) else {
                        addView(art, android.widget.LinearLayout.LayoutParams(MATCH, dp(144)).apply {
                            topMargin = dp(12)
                        })
                        stack(heading)
                    }
                } else stack(heading)
                if (show.description.isNotBlank()) stack(text(show.description, 14), 0)
            }
        }
        if (item.canResume && item.duration != null) {
            val runtime = DateUtils.formatElapsedTime(item.duration.toLong())
            if (resume) stack(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = item.duration
                progress = item.seconds.toInt().coerceAtMost(max)
                progressTintList = ColorStateList.valueOf(accent)
                progressBackgroundTintList = ColorStateList.valueOf(secondary)
            })
            val detail = if (resume) context.getString(R.string.elapsed, position, runtime)
                else context.getString(R.string.runtime, runtime)
            stack(text(detail,14),0)
        }
        stack(ActionRow(design.context).apply {
            flex(play)
            addView(action(context.getString(if(item.favorite) R.string.unfavorite else R.string.favorite),
                if(item.favorite) R.drawable.ic_heart_filled else R.drawable.ic_heart) {
                close()
                model.favorite(item)
            }, android.widget.LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart=dp(8) })
            if(item.canResume && item.revision!=null) addView(IconAction(design).apply {
                watched(item.watched)
                setOnClickListener { close(); model.toggleWatched(item) }
            }, android.widget.LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart=dp(8) })
        },16)
        val past = selectedTime?.let(item::programmeAt)
        if (past != null && past.canReplay(System.currentTimeMillis() / 1000)) {
            stack(button(context.getString(R.string.replay)) {
                close()
                model.replay(item, past)
            })
        }
        if (item.canRestart) stack(button(context.getString(R.string.restart)) {
            close()
            model.play(item, restart = true)
        })
        if (item.canResume && chooseSubtitle != null) {
            val action = if (resume) R.string.resume_with_subtitles else R.string.play_with_subtitles
            stack(button(context.getString(action)) {
                close()
                chooseSubtitle(item)
            })
        }
        if (editGuide) stack(button(context.getString(R.string.edit_channel_guide)) {
            close()
            model.editChannelGuide(item)
        })
        reminder?.let { (label, action) ->
            stack(button(context.getString(label)) {
                close()
                action()
            }.apply {
                setCompoundDrawablesRelative(icon(R.drawable.ic_reminder, accent), null, null, null)
                compoundDrawablePadding = dp(8)
            })
        }
        if (selectedTime != null && item.kind == "live") {
            stack(button(context.getString(R.string.my_groups)) {
                close()
                model.openChannelGroups(item)
            })
            stack(button(context.getString(R.string.edit_channel)) {
                close()
                model.editChannel(item)
            })
            if (hide != null) stack(button(context.getString(R.string.hide_menu)) {
                close()
                hide()
            })
            stack(button(context.getString(R.string.move_channel)) {
                close()
                model.startChannelMove(item)
            })
            if (record != null) {
                val label = if (past != null && past.stop > epochSeconds()) R.string.rec_guide else R.string.rec_manual
                stack(button(context.getString(label)) {
                    close()
                    record()
                })
            }
            stack(button(context.getString(R.string.channel_logo)) {
                close()
                model.editLogo(item)
            })
        }
        stack(button(context.getString(R.string.back), click = close).apply {
            gravity = Gravity.CENTER
            setTextColor(secondary)
        })
    }
    if (tv) play.post {
        if (play.isInTouchMode) play.requestFocusFromTouch() else play.requestFocus()
    }
    scroll(body).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(design.background)
            setStroke(dp(1), design.surface)
        }
    }
}
