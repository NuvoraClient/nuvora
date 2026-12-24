package dev.nuvora.player

import android.app.Dialog
import android.graphics.Rect
import android.view.MotionEvent
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import androidx.core.view.doOnDetach
import androidx.core.view.doOnLayout
import kotlinx.coroutines.*

internal fun Design.livePicker(anchor:View,model:LibraryModel,state:Screen.Timeline) =
    livePicker(anchor,model,state.position,{ next,_ -> model.moveGuide(next) },true)

internal fun Design.livePicker(anchor:View,model:LibraryModel,position:GuidePosition,
    picked:(GuidePosition,String?)->Unit, extras:Boolean=false, cancelled:(()->Unit)?=null) {
    val scope=MainScope()
    var restoring = true
    val panel = object : Dialog(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) restoring = false
            return super.dispatchTouchEvent(event)
        }
    }.apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
    val body=column().apply { setPadding(dp(16),dp(12),dp(16),dp(18)); setBackgroundColor(this@livePicker.background) }
    val viewport = scroll(body)
    fun reveal(item: View) {
        body.doOnLayout {
            if (!restoring || !item.isAttachedToWindow || !item.isShown) return@doOnLayout
            if (tv) item.requestFocusFromTouch()
            val bounds = Rect()
            item.getDrawingRect(bounds)
            viewport.offsetDescendantRectToMyCoords(item, bounds)
            viewport.scrollTo(0, bounds.centerY() - viewport.height / 2)
        }
    }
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
        viewport.scrollTo(0, 0)
        restoring = true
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
                    val target = position.group?.takeIf { restoring && query.isEmpty() && id == position.playlist && after == null }
                    val groups=model.liveGroups(id,after,query,target)
                    currentCoroutineContext().ensureActive()
                    if(after==null) {
                        rows.removeView(waiting)
                        rows.stack(text(if(groups.items.isEmpty()) "No matching groups" else "Groups",15,true))
                    }
                    // Reserve space for earlier pages without inflating thousands of buttons
                    // just to reveal one group. Fill those pages when scrolling back up.
                    val selectedIndex = groups.items.indexOf(target)
                    groups.items.chunked(GUIDE_RESULTS).forEachIndexed { index, names ->
                        val block = column()
                        rows.stack(block, 0)
                        fun populate() {
                            block.minimumHeight = 0
                            for (group in names) {
                                val active = position.group == group && position.playlist == id
                                val item = button(groupName(context, group), active) { tune(id, group) }.apply {
                                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                    tag = group
                                    maxLines = 1
                                    ellipsize = android.text.TextUtils.TruncateAt.END
                                }
                                block.stack(item, 4)
                                if (group == target) reveal(item)
                            }
                        }
                        if ((index + 2) * GUIDE_RESULTS <= selectedIndex) {
                            block.minimumHeight = names.size * (dp(48) + dp(4))
                            block.whenVisible(::populate)
                        } else populate()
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
        field.editorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) { field.hideKeyboard() }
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
                for(row in lists) {
                    val item = button(row.name,row.id==position.playlist) { show(row.id,row.name) }.apply {
                        gravity=Gravity.START or Gravity.CENTER_VERTICAL
                    }
                    listsBox.stack(item,4)
                    if (row.id == position.playlist) reveal(item)
                }
                if(extras && model.screen.value is Screen.Timeline) {
                    if(model.inDirectGuide)listsBox.stack(button(if(model.standalone)"Local playlists" else "Server playlists"){panel.dismiss();model.connectedGuide()},4)
                    model.currentLiveAddon?.let { active ->
                        fun page(label:String,value:LivePage) {
                            listsBox.stack(button(label+" · "+value.catalog.name) {
                                panel.dismiss()
                                model.browseAddonLive(active.sourceAddon,value)
                            },4)
                        }
                        for(current in active.pages)if(current.offset>0)
                            page("Previous channels",current.copy(offsets=current.offsets.dropLast(1)))
                        for(next in active.next)page("More channels",next)
                    }
                    val addons=model.addonDirectory().all().filter { it.liveEnabled }
                    if(addons.isNotEmpty())listsBox.stack(text("Addon playlists",15,true))
                    for(addon in addons) {
                        listsBox.stack(button(addon.name){panel.dismiss();model.browseAddonLive(addon)},4)
                    }
                    for(service in model.directOptions()){
                        listsBox.stack(button(service.getString("label")+" · Direct"){panel.dismiss();model.browseDirect(service,guide=true)},4)
                    }
                }
                // The playlist section is inserted above the all-playlists groups.
                if (position.playlist == null && position.group != null)
                    groupsBox.findViewWithTag<View>(position.group)?.let(::reveal)
            } catch (_:Exception) {
                ensureActive()
                entry("Couldn’t load · Retry") { show(id,name) }
            }
        }
        val initial=if(id==position.playlist && position.group==null)
            (if(id==null) 1 else 2)+(if(position.favorites) 1 else 0) else 1
        body.getChildAt(initial).requestFocus()
    }
    panel.setContentView(viewport)
    panel.setOnCancelListener { cancelled?.invoke() }
    panel.setOnDismissListener { scope.cancel() }
    panel.setOnKeyListener { _,key,event ->
        if (event.action == KeyEvent.ACTION_DOWN) restoring = false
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

internal class PlayerScope(private val model: LibraryModel, initial: GuideRequest? = null) {
    var selection: GuideRequest? = initial
        private set

    private var caption = "Playlists and groups"

    fun control(design:Design, reload:()->Unit) = with(design) {
        val button=button(caption) {}
        button.setOnClickListener {
            val current=selection ?: model.liveScope()
            val pos=GuidePosition(playlist=current.playlist,group=current.group,favorites=current.favorites)
            livePicker(button,model,pos,{ next,name ->
                selection=next.request
                val group=if(next.favorites) "Favorites" else next.filterLabel(context) ?: "All channels"
                caption = listOfNotNull(name,group).joinToString(" · ")
                button.text = caption
                reload()
            })
        }
        button
    }
}
