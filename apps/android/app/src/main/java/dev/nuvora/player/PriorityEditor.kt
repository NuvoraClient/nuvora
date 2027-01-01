package dev.nuvora.player

import android.app.AlertDialog
import android.view.View
import org.json.JSONArray

internal val subtitleTypes = listOf("Normal", "SDH", "Forced")

internal fun priorityList(value:Any?, allowed:List<String>):List<String>? {
    val order=value as? JSONArray ?: return null
    if (order.length()!=allowed.size) return null
    return List(order.length()) { order.optString(it) }.takeIf { it.toSet()==allowed.toSet() }
}

// Keep hidden entries in their saved slot across edits and device overrides.
internal fun Design.priorityEditor(title:String, saved:List<String>, allowed:List<String>, host:View,
                                   hideRemux:Boolean=false, reset:String="Reset", apply:(List<String>?)->Unit) {
    val order=saved.toMutableList()
    val slots=order.indices.filter { !hideRemux || order[it]!="Remux" }
    val body=column().apply { setPadding(dp(14),0,dp(14),0) }
    fun draw(focus:String?=null, direction:Int=0) {
        body.removeAllViews()
        slots.forEachIndexed { rank, i ->
            val name=order[i]
            body.stack(row().apply {
                flex(text("${rank+1}. $name",16,true))
                for(delta in listOf(-1,1)) {
                    val next=slots.getOrNull(rank+delta)
                    addView(button(if(delta<0)"↑" else "↓") {
                        if(next!=null) {
                            order[i]=order[next]
                            order[next]=name
                            draw(name,delta)
                        }
                    }.apply {
                        contentDescription="Move $name " + if(delta<0)"up" else "down"
                        isEnabled=next!=null
                        if(name==focus && (if(rank+direction in slots.indices) direction else -direction)==delta)
                            post { if(isAttachedToWindow)requestFocus() }
                    })
                }
            },4)
        }
    }
    require(saved.toSet()==allowed.toSet())
    draw()
    AlertDialog.Builder(context).setTitle(title).setView(scroll(body))
        .setNeutralButton(reset) { _,_-> apply(null) }
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton("Save") { _,_-> apply(order.toList()) }.show().ownedBy(host)
}
