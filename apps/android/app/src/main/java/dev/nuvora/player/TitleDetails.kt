package dev.nuvora.player

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.format.DateUtils
import android.view.Gravity
import android.widget.ProgressBar
import android.widget.ScrollView

internal fun titleDetails(
    design: Design, item: Title, model: LibraryModel, close: () -> Unit
): ScrollView = with(design) {
    val resume = item.canResume && item.seconds > 0
    val position = DateUtils.formatElapsedTime(item.seconds.toLong())
    val label = if (resume) context.getString(R.string.resume, position) else context.getString(R.string.play)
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
        stack(text(item.title, 24, true), 0)
        if (item.group.isNotBlank()) stack(text(item.group, 15), 0)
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
        stack(play,16)
        if (item.canRestart) stack(button(context.getString(R.string.restart)) {
            close()
            model.play(item, restart = true)
        })
        stack(button(context.getString(if (item.favorite) R.string.unfavorite else R.string.favorite)) {
            close()
            model.favorite(item)
        }.apply {
            setCompoundDrawablesRelative(icon(if (item.favorite) R.drawable.ic_heart_filled else R.drawable.ic_heart,
                accent),null,null,null)
            compoundDrawablePadding = dp(8)
        })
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
