package dev.nuvora.player

import android.app.Dialog
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import androidx.core.view.doOnDetach
import kotlinx.coroutines.*

internal fun Design.livePicker(anchor:View,model:LibraryModel,state:Screen.Timeline) {
    val scope=MainScope()
    val panel=Dialog(context).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
    val body=column().apply { setPadding(dp(16),dp(12),dp(16),dp(18)); setBackgroundColor(this@livePicker.background) }
    val position=state.position
    fun tune(playlist:Int?,group:String?=null,favorites:Boolean=false) {
        panel.dismiss()
        model.moveGuide(GuidePosition(playlist=playlist,group=group,favorites=favorites))
    }
    fun entry(name:String,active:Boolean=false,action:()->Unit) {
        body.stack(button(name,active,action).apply { gravity=Gravity.START or Gravity.CENTER_VERTICAL },4)
    }
    var task:Job?=null
    fun show(id:Int?,name:String?) {
        task?.cancel()
        body.removeAllViews()
        body.stack(text(name ?: "Live TV",21,true),0)
        if(id!=null) entry("‹  Playlists") { show(null,null) }
        entry("All channels",id==position.playlist && position.group==null && !position.favorites) { tune(id) }
        entry("Favorites",id==position.playlist && position.favorites) { tune(id,favorites=true) }
        if(id==null) {
            entry("Recently watched") { panel.dismiss(); model.recentChannels() }
            entry("My groups") { panel.dismiss(); model.chooseGuideGroup() }
        }
        task=scope.launch {
            try {
                if(id==null) {
                    val lists=model.liveLists()
                    if(lists.isNotEmpty()) body.stack(text("Playlists",15,true))
                    for(row in lists) entry(row.name,row.id==position.playlist) { show(row.id,row.name) }
                }
                suspend fun append(after:String?) {
                    val groups=model.liveGroups(id,after)
                    if(after==null && groups.items.isNotEmpty()) body.stack(text("Groups",15,true))
                    for(group in groups.items) entry(groupName(context,group),position.group==group && position.playlist==id) { tune(id,group) }
                    if(groups.more && groups.items.isNotEmpty()) loadMore(body) { append(groups.items.last()) }
                }
                append(null)
            } catch (_:Exception) {
                ensureActive()
                entry("Couldn’t load · Retry") { show(id,name) }
            }
        }
        body.getChildAt(1).requestFocus()
    }
    panel.setContentView(scroll(body))
    panel.setOnDismissListener { scope.cancel() }
    panel.setOnKeyListener { _,key,event ->
        if(key==KeyEvent.KEYCODE_DPAD_RIGHT) {
            if(event.action==KeyEvent.ACTION_UP) panel.dismiss()
            true
        } else false
    }
    anchor.doOnDetach { panel.dismiss() }
    panel.show()
    panel.window?.apply {
        setGravity(Gravity.START)
        setLayout(minOf(dp(308),context.resources.displayMetrics.widthPixels),MATCH)
        setDimAmount(.3f)
    }
    show(null,null)
}
