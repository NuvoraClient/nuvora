package dev.nuvora.player

import android.app.AlertDialog
import android.view.View
import android.widget.CheckBox
import kotlinx.coroutines.*

internal class ContentPicker(design: Design, initial: Int) {
    var mask = initial
        private set
    val body = with(design) {
        column().apply {
            stack(text("Content to import",16,true))
            contentParts.values.forEachIndexed { index,name ->
                val bit = 1 shl index
                stack(CheckBox(context).apply {
                    text = name
                    textSize = if (tv) 16f else 14f
                    isChecked = mask and bit != 0
                    setTextColor(textColor)
                    background = control()
                    minHeight = dp(48)
                    setOnCheckedChangeListener { _,yes ->
                        mask = if (yes) mask or bit else mask and bit.inv()
                        if (mask==0) isChecked=true
                    }
                },4)
            }
        }
    }
}

internal fun groupEditor(design: Design, playlist: Playlist, model: LibraryModel,direct:DirectLibrary?=null,
                         presentEditor: AlertDialog.Builder.() -> AlertDialog) = with(design) {
    val scope=CoroutineScope(Dispatchers.Main.immediate+SupervisorJob())
    val body=column().apply { setPadding(dp(18),0,dp(18),dp(12)) }
    val kinds=contentParts.keys.filter(playlist.parts::includes)
    var kind=kinds.first()
    var revision=playlist.revision
    val name=button("") {}
    val query=input(R.string.search_hint,limit=120)
    val rows=column()
    var job: Job?=null
    var changed=false
    fun load(change: Pair<String?,Boolean>?=null, focus: String?=null, offset:Int=0,move:Pair<String,String>?=null) {
        if (job?.isActive==true) return
        val term=query.text.toString().trim()
        name.text=context.getString(R.string.import_content,contentParts.getValue(kind))
        job=scope.launch {
            name.isEnabled=false
            rows.removeAllViews()
            rows.stack(text("Updating…"))
            try {
                val page=model.sourceGroups(playlist,kind,term,0,change,revision,move,direct)
                revision=page.revision
                if (change!=null || move!=null) changed=true
                rows.removeAllViews()
                val all=button((if (page.all) "☑" else if (page.items.any { it.enabled }) "◩" else "☐")+"  All groups") {
                    load(null to !page.all)
                }
                rows.stack(all)
                if(playlist.connection!=null)rows.stack(button("Restore provider order"){load(move="" to "reset")},4)
                if (!page.all) rows.stack(button("Deselect all") { load(null to false) },4)
                var target: View=all
                fun append(groups:List<SourceGroup>, start:Int) {
                    for (group in groups) {
                        val mark=if (group.enabled) "☑" else "☐"
                        val item=button("$mark  ${group.name.ifBlank { "Ungrouped" }}   ·   ${group.entries}") {
                            load(group.code to !group.enabled,group.code,start)
                        }.apply { gravity=android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL }
                        if (group.code==focus) target=item
                        if(playlist.connection==null || term.isNotBlank())rows.stack(item,4) else rows.stack(row().apply {
                            flex(item)
                            addView(button("↑"){load(focus=group.code,offset=start,move=group.name to "earlier")}.apply {contentDescription="Move earlier"})
                            addView(button("↓"){load(focus=group.code,offset=start+50,move=group.name to "later")}.apply {contentDescription="Move later"})
                        },4)
                    }
                    if (groups.size==50 && start>=offset) loadMore(rows) {
                        val next=model.sourceGroups(playlist,kind,term,start+50,direct=direct)
                        require(next.revision==revision)
                        append(next.items,start+50)
                    }
                }
                append(page.items,0)
                for(start in 50..offset step 50) append(model.sourceGroups(playlist,kind,term,start,direct=direct).items,start)
                if (page.items.isEmpty()) rows.stack(text("No matching groups"))
                if (tv && !query.hasFocus()) target.requestFocus()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                rows.removeAllViews()
                val reason=when {
                    e is ServerError && e.status==409 -> "Playlist updated. Reload groups"
                    e is ServerError && e.status==403 -> "Import access required"
                    e is android.database.sqlite.SQLiteFullException -> "Device storage full. Retry"
                    else -> "Couldn’t update groups. Retry"
                }
                val retry=button(reason) { load() }
                rows.stack(retry)
                if(tv) retry.requestFocus()
            } finally { name.isEnabled=true }
        }
    }
    name.setOnClickListener {
        kind=kinds[(kinds.indexOf(kind)+1)%kinds.size]
        query.setText("")
        load()
    }
    query.hint="Filter groups"
    query.editorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) { query.hideKeyboard() }
    query.searchOnPause {
        scope.launch {
            job?.join()
            if(query.text.toString().trim()==it) load()
        }
    }
    body.stack(name)
    body.stack(query)
    body.stack(rows)
    AlertDialog.Builder(context).setTitle(playlist.name).setView(scroll(body))
        .setPositiveButton("Done",null).presentEditor().setOnDismissListener {
            scope.cancel()
            if (changed && model.screen.value is Screen.Playlists) model.playlists()
        }
    load()
}
