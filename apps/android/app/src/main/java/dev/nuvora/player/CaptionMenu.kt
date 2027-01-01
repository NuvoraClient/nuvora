package dev.nuvora.player

import android.app.AlertDialog
import android.graphics.Color
import android.view.Gravity
import androidx.core.graphics.drawable.toDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView

internal class CaptionRow(val label: String, val selected: Boolean, val key: Any = label, val choose: () -> Unit)
internal class CaptionGroup(val language: String, val label: String, val rows: List<CaptionRow>) {
    val selected = rows.any { it.selected }
}

internal fun Design.captionGroups(
    native: List<TrackOption>, addons: List<AddonLink>, selected: AddonLink?,
    chooseNative: (TrackOption) -> Unit, chooseAddon: (AddonLink) -> Unit, origins: Boolean = false
): List<CaptionGroup> {
    val languages = linkedMapOf<String, MutableList<CaptionRow>>()
    fun group(lang: String?) = languages.getOrPut(captionLanguage(lang)) { mutableListOf() }
    for (track in native) {
        if (track.selection == null) continue
        group(track.language).add(CaptionRow(track.label, selected == null && track.selected, track.selection) { chooseNative(track) })
    }
    for (link in addons) {
        val name = link.name.takeUnless { it.equals(link.lang, true) && it.length <= 3 }
        val label = listOfNotNull(link.source.name, name, link.subtitle.details(name.orEmpty()).ifEmpty { null }, link.origin.takeIf { origins })
            .distinct().joinToString("\n")
        group(link.lang).add(CaptionRow(label, link.url == selected?.url, link) { chooseAddon(link) })
    }
    return languages.map { (code, rows) ->
        val counts = rows.groupingBy { it.label }.eachCount()
        val seen = mutableMapOf<String, Int>()
        val choices = rows.map { row ->
            val number = (seen[row.label] ?: 0) + 1
            seen[row.label] = number
            if (counts[row.label] == 1) row else
                CaptionRow(context.getString(R.string.track_number, row.label, number), row.selected, row.key, row.choose)
        }
        CaptionGroup(code, context.getString(R.string.caption_group, captionTitle(code), rows.size), choices)
    }.sortedWith(compareByDescending<CaptionGroup> { it.selected }.thenBy { it.label })
}

// AlertDialog's default single-line rows clip release names. Recycle full-width,
// wrapping rows, including when a provider returns hundreds of variants.
private fun Design.captionAdapter(rows: List<CaptionRow>) = object : BaseAdapter() {
    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = getItem(position)
        val label = convertView as? TextView ?: text("", 15).apply {
            background = control()
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minHeight = dp(52)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            compoundDrawablePadding = dp(8)
            setSingleLine(false)
            ellipsize = null
        }
        label.text = row.label
        label.setTextColor(if (row.selected) contrast(accent, surface) else contrast(textColor, surface))
        label.setCompoundDrawablesRelative(null, null, if (row.selected) icon(R.drawable.ic_check, textColor) else null, null)
        label.contentDescription = if (row.selected) context.getString(R.string.track_selected, row.label) else row.label
        return label
    }
}

internal fun Design.captionDialog(title: String, rows: List<CaptionRow>,
    present: AlertDialog.Builder.() -> AlertDialog = { show() }): AlertDialog {
    val heading = text(title, 19, true).apply { setPadding(dp(18), dp(14), dp(18), dp(10)) }
    return AlertDialog.Builder(context).setCustomTitle(heading)
        .setAdapter(captionAdapter(rows)) { _, index -> rows[index].choose() }
        .setNegativeButton(R.string.back, null)
        .present().also { dialog ->
            dialog.window?.apply {
                setBackgroundDrawable(control(this@captionDialog.background))
                setLayout(minOf(dp(680), context.resources.displayMetrics.widthPixels - dp(28)), WRAP)
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).apply {
                setTextColor(contrast(textColor, surface))
                background = control()
                isAllCaps = false
            }
            dialog.listView.apply {
                setPadding(dp(14), dp(4), dp(14), dp(4))
                divider = Color.TRANSPARENT.toDrawable()
                dividerHeight = dp(5)
                selector = Color.TRANSPARENT.toDrawable()
                post {
                    if (tv) {
                        if (isInTouchMode) requestFocusFromTouch() else requestFocus()
                    }
                    setSelection(rows.indexOfFirst { it.selected }.coerceAtLeast(0))
                }
            }
        }
}

// Keep the focused release in place when another provider finishes while
// the language list is open.
internal class CaptionPicker(private val design: Design) {
    private var dialog: AlertDialog? = null
    private var language: String? = null
    private val rows = mutableListOf<CaptionRow>()

    fun open(group: CaptionGroup) {
        language = group.language
        rows.clear()
        rows.addAll(group.rows)
        dialog = design.captionDialog(captionTitle(group.language), rows).also { window ->
            window.setOnDismissListener { if (dialog == window) dialog = null }
        }
    }

    fun update(groups: List<CaptionGroup>) {
        val list = dialog?.listView ?: return
        val group = groups.find { it.language == language } ?: return dismiss()
        val focus = rows.getOrNull(list.selectedItemPosition)?.key
        rows.clear()
        rows.addAll(group.rows)
        (list.adapter as BaseAdapter).notifyDataSetChanged()
        val index = rows.indexOfFirst { it.key == focus }
        if (index >= 0) list.setSelection(index)
    }

    fun dismiss() { dialog?.dismiss() }
}
