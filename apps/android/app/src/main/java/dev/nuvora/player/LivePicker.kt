package dev.nuvora.player

import android.app.Dialog
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import androidx.core.view.doOnDetach
import kotlinx.coroutines.*

internal fun Design.livePicker(anchor:View,model:LibraryModel,state:Screen.Timeline) =
    livePicker(anchor,model,state.position,{ next,_ -> model.moveGuide(next) },true)

private fun Design.livePicker(anchor:View,model:LibraryModel,position:GuidePosition,
    picked:(GuidePosition,String?)->Unit, extras:Boolean=false) {
    val scope=MainScope()
    val panel=Dialog(context).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
    val body=column().apply { setPadding(dp(16),dp(12),dp(16),dp(18)); setBackgroundColor(this@livePicker.background) }
    var playlistName:String?=null
    fun tune(playlist:Int?,group:String?=null,favorites:Boolean=false) {
        panel.dismiss()
        picked(GuidePosition(playlist=playlist,group=group,favorites=favorites),playlistName)
    }
    fun entry(name:String,active:Boolean=false,action:()->Unit) {
        body.stack(button(name,active,action).apply { gravity=Gravity.START or Gravity.CENTER_VERTICAL },4)
    }
    var task:Job?=null
    var filterTask:Job?=null
    fun show(id:Int?,name:String?) {
        task?.cancel()
        filterTask?.cancel()
        body.removeAllViews()
        playlistName=name
        val header=text(name ?: "Live TV",21,true)
        body.stack(header,0)
        if(id!=null) entry("‹  Playlists") { show(null,null) }
        entry("All channels",id==position.playlist && position.group==null && !position.favorites) { tune(id) }
        entry("Favorites",id==position.playlist && position.favorites) { tune(id,favorites=true) }
        if(id==null && extras) {
            entry("Recently watched") { panel.dismiss(); model.recentChannels() }
            entry("My groups") { panel.dismiss(); model.chooseGuideGroup() }
        }
        val listsBox=column()
        val field=input(R.string.search_hint,limit=120).apply { hint="Filter groups" }
        val groupsBox=column()
        body.stack(field)
        body.stack(listsBox,0)
        body.stack(groupsBox,0)
        fun filter(query:String) {
            filterTask?.cancel()
            groupsBox.removeAllViews()
            listsBox.visibility=if(query.isEmpty()) View.VISIBLE else View.GONE
            val rows=column()
            groupsBox.stack(rows,0)
            filterTask=scope.launch {
                val waiting=skeleton(lines=true)
                rows.stack(waiting)
                suspend fun append(after:String?) {
                    val groups=model.liveGroups(id,after,query)
                    currentCoroutineContext().ensureActive()
                    if(after==null) {
                        rows.removeView(waiting)
                        rows.stack(text(if(groups.items.isEmpty()) "No matching groups" else "Groups",15,true))
                    }
                    for(group in groups.items) {
                        val active=position.group==group && position.playlist==id
                        val item=button(groupName(context,group),active) { tune(id,group) }.apply {
                            gravity=Gravity.START or Gravity.CENTER_VERTICAL
                        }
                        rows.stack(item,4)
                        if(tv && active && query.isEmpty()) item.post {
                            if(item.isAttachedToWindow && body.getChildAt(1).hasFocus()) item.requestFocus()
                        }
                    }
                    if(groups.more && groups.items.isNotEmpty()) loadMore(rows) { append(groups.items.last()) }
                }
                try { append(null) } catch (_:Exception) {
                    ensureActive()
                    rows.removeView(waiting)
                    rows.stack(button("Couldn’t load · Retry") { filter(query) })
                }
            }
        }
        field.searchOnPause(::filter)
        filter("")
        if(id==null || name==null) task=scope.launch {
            try {
                val lists=model.liveLists()
                if(id!=null) {
                    playlistName=lists.firstOrNull { it.id==id }?.name
                    header.text=playlistName ?: context.getString(R.string.live_tv)
                    return@launch
                }
                if(lists.isNotEmpty()) listsBox.stack(text("Playlists",15,true))
                for(row in lists) listsBox.stack(button(row.name,row.id==position.playlist) {
                    show(row.id,row.name)
                }.apply { gravity=Gravity.START or Gravity.CENTER_VERTICAL },4)
            } catch (_:Exception) {
                ensureActive()
                entry("Couldn’t load · Retry") { show(id,name) }
            }
        }
        val initial=if(id==position.playlist && position.group==null)
            (if(id==null) 1 else 2)+(if(position.favorites) 1 else 0) else 1
        body.getChildAt(initial).requestFocus()
    }
    panel.setContentView(scroll(body))
    panel.setOnDismissListener { scope.cancel() }
    panel.setOnKeyListener { _,key,event ->
        if(key==KeyEvent.KEYCODE_DPAD_RIGHT && panel.currentFocus !is android.widget.EditText) {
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
    show(position.playlist,null)
}

internal class PlayerScope(private val model:LibraryModel) {
    var selection:GuideRequest?=null
        private set

    fun control(design:Design, reload:()->Unit) = with(design) {
        val button=button("Playlists and groups") {}
        button.setOnClickListener {
            val current=selection ?: model.liveScope()
            val pos=GuidePosition(playlist=current.playlist,group=current.group,favorites=current.favorites)
            livePicker(button,model,pos,{ next,name ->
                selection=next.request
                val group=if(next.favorites) "Favorites" else next.filterLabel(context) ?: "All channels"
                button.text=listOfNotNull(name,group).joinToString(" · ")
                reload()
            })
        }
        button
    }
}
