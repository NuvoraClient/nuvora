package dev.nuvora.player

import android.app.AlertDialog

internal fun Design.providerOrder(prefs: SourcePreferences, sources: List<WatchTab>,
    present: (AlertDialog.Builder) -> AlertDialog, onDone: () -> Unit) {
    val draft = sources.toMutableList()
    fun applyOrder(reset: Boolean) {
        if (reset) prefs.reset() else prefs.save(draft)
        onDone()
    }
    val editor=column().apply { setPadding(dp(16),dp(4),dp(16),dp(4)) }
    val panel=AlertDialog.Builder(context).setTitle(R.string.source_order)
        .setView(scroll(editor)).setNegativeButton(android.R.string.cancel,null)
        .setNeutralButton("Reset") { _,_->applyOrder(true) }
        .setPositiveButton("Save") { _,_->applyOrder(false) }.setOnCancelListener { onDone() }
    fun render(focus:Int=-1,direction:Int=0):Unit {
        editor.removeAllViews()
        for((i,tab) in draft.withIndex())editor.stack(row().apply {
            flex(text(tab.name,15,true))
            for(delta in listOf(-1,1)) {
                val destination=i+delta
                val up=delta<0
                val move=button(if(up)"↑" else "↓") {
                    draft.add(destination,draft.removeAt(i))
                    render(destination,if(destination+delta in draft.indices)delta else -delta)
                }
                move.contentDescription=(if(up)"Move up " else "Move down ")+tab.name
                move.isEnabled=destination in draft.indices
                move.alpha=if(move.isEnabled)1f else .3f
                addView(move)
                if(i==focus && direction==delta)move.post { move.requestFocus() }
            }
        },4)
    }
    render()
    present(panel)
}
