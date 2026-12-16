package dev.nuvora.player

import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.text.NumberFormat
import androidx.core.graphics.drawable.toDrawable

// The reviewed list stays unchanged until Save. Keep the draft across activity recreation.
class OrderDraft(private val original: List<Playlist>, index: Int, lifted: Boolean) {
    private val items = original.toMutableList()
    val rows: List<Playlist> get() = items
    var position = index
        private set
    var moving = lifted
        private set
    val selectedId get() = items[position].id
    val changed get() = items != original

    fun select(index: Int) {
        if (index !in items.indices) return
        if (moving) moveTo(index) else position = index
        moving = !moving
    }

    fun moveTo(index: Int) {
        if (!moving || index !in items.indices || position == index) return
        items.add(index, items.removeAt(position))
        position = index
    }
}

internal fun playlistOrderView(
    design: Design, draft: OrderDraft, save: () -> Unit, cancel: () -> Unit
): View = with(design) {
    val submit = button(context.getString(R.string.order_save), true, save)
    val discard = button(context.getString(android.R.string.cancel), click = cancel)
    val help = text("", 15).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    val list = ListView(context).apply {
        divider = Color.TRANSPARENT.toDrawable()
        dividerHeight = dp(7)
        selector = control(Color.TRANSPARENT)
        setDrawSelectorOnTop(true)
    }
    val number = NumberFormat.getIntegerInstance()
    val adapter = object : BaseAdapter() {
        override fun getCount() = draft.rows.size
        override fun getItem(position: Int) = draft.rows[position]
        override fun getItemId(position: Int) = getItem(position).id.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val item = getItem(position)
            val moving = draft.moving && position == draft.position
            val row = recycled as? LinearLayout ?: row().apply {
                setPadding(dp(6), dp(6), dp(14), dp(6))
                addView(text("", 16, true).apply { gravity = Gravity.CENTER }, dp(if (draft.rows.size >= 1000) 72 else 54), WRAP)
                flex(titleRow().apply { background = null; setPadding(0, 0, dp(8), 0) })
                addView(text(""))
            }
            val ink = if (moving) context.getColor(R.color.text) else accent
            row.background = control(if (moving) context.getColor(R.color.violet) else surface)
            (row.getChildAt(0) as TextView).apply {
                text = number.format(position + 1)
                setTextColor(ink)
            }
            val body = row.getChildAt(1) as LinearLayout
            (body.getChildAt(0) as TextView).apply {
                text = item.name
                setTextColor(if (moving) ink else textColor)
            }
            (body.getChildAt(1) as TextView).apply {
                setText(if (item.enabled) R.string.active_list else R.string.inactive_list)
                setTextColor(if (moving) ink else secondary)
            }
            (row.getChildAt(2) as TextView).setCompoundDrawablesRelative(
                icon(R.drawable.ic_order, if (moving) ink else secondary), null, null, null)
            return row
        }
    }
    fun update() {
        val canSave = !draft.moving && draft.changed
        submit.isEnabled = canSave
        submit.alpha = if (canSave) 1f else .45f
        help.text = if (draft.moving) {
            val rank = context.getString(R.string.order_position, draft.position + 1, draft.rows.size)
            val hint = context.getString(if (tv) R.string.order_move_tv else R.string.order_move_touch)
            context.getString(R.string.order_moving, rank) + "   ·   " + hint
        } else context.getString(R.string.order_pick)
        help.setTextColor(if (draft.moving) accent else secondary)
        // Preserve the visible destinations while picking up a row. At an edge,
        // scroll only far enough to reveal the new position.
        val target = list.getChildAt(draft.position - list.firstVisiblePosition)
        val bottom = (list.height - (list.getChildAt(0)?.height ?: 0)).coerceAtLeast(0)
        val top = target?.top ?: if (draft.position < list.firstVisiblePosition) 0 else bottom
        adapter.notifyDataSetChanged()
        if (!list.isInTouchMode && list.height > 0) list.setSelectionFromTop(draft.position, top.coerceIn(0, bottom))
    }
    list.adapter = adapter
    list.setOnItemClickListener { _, _, index, _ ->
        draft.select(index)
        update()
        if (tv && submit.isEnabled) submit.requestFocus()
    }
    list.setOnKeyListener { _, key, event ->
        if (!draft.moving || (key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN))
            return@setOnKeyListener false
        if (event.action == KeyEvent.ACTION_DOWN) {
            draft.moveTo(draft.position + if (key == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
            update()
        }
        true
    }
    column().apply {
        val title = text(context.getString(R.string.reorder_playlists), 22, true)
        if (!wide) addView(title)
        stack(row().apply {
            if (wide) {
                flex(title)
                addView(discard)
                addView(submit, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(12) })
            } else {
                flex(discard)
                flex(submit, gap = 10)
            }
        }, 0)
        stack(help, 6)
        flex(list, gap = 8)
        update()
        post {
            if (tv) {
                if (list.isInTouchMode) list.requestFocusFromTouch() else list.requestFocus()
            }
            list.setSelection(draft.position)
        }
    }
}
