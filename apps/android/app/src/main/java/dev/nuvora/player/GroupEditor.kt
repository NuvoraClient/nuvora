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
                    textSize = if (tv) 19f else 16f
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

internal fun groupEditor(design: Design, playlist: Playlist, model: LibraryModel,
                         presentEditor: AlertDialog.Builder.() -> AlertDialog) = with(design) {
    val scope=CoroutineScope(Dispatchers.Main.immediate+SupervisorJob())
    val body=column().apply { setPadding(dp(18),0,dp(18),dp(12)) }
    val kinds=contentParts.keys.filter(playlist.parts::includes)
    var kind=kinds.first()
    var offset=0
    var revision=playlist.revision
    val name=button("") {}
    val query=input(R.string.search_hint,limit=120)
    val rows=column()
    var job: Job?=null
    var changed=false
    fun load(change: Pair<String?,Boolean>?=null, focus: String?=null) {
        if (job?.isActive==true) return
        val term=query.text.toString().trim()
        name.text=context.getString(R.string.import_content,contentParts.getValue(kind))
        job=scope.launch {
            name.isEnabled=false
            rows.removeAllViews()
            rows.stack(text("Updating…"))
            try {
                val page=model.sourceGroups(playlist,kind,term,offset,change,revision)
                revision=page.revision
                if (change!=null) changed=true
                rows.removeAllViews()
                val all=button((if (page.all) "☑" else if (page.items.any { it.enabled }) "◩" else "☐")+"  All groups") {
                    load(null to !page.all)
                }
                rows.stack(all)
                if (!page.all) rows.stack(button("Deselect all") { load(null to false) },4)
                var target: View=all
                for (group in page.items) {
                    val mark=if (group.enabled) "☑" else "☐"
                    val item=button("$mark  ${group.name.ifBlank { "Ungrouped" }}   ·   ${group.entries}") {
                        load(group.code to !group.enabled,group.code)
                    }.apply { gravity=android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL }
                    if (group.code==focus) target=item
                    rows.stack(item,4)
                }
                if (page.items.isEmpty()) rows.stack(text("No matching groups"))
                if (offset>0) rows.stack(button("Previous") { offset-=50; load() })
                if (page.items.size==50) rows.stack(button("Next") { offset+=50; load() })
                if (tv) target.requestFocus()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                rows.removeAllViews()
                rows.stack(button("Groups changed or unavailable. Reload") { load() })
            } finally { name.isEnabled=true }
        }
    }
    name.setOnClickListener {
        kind=kinds[(kinds.indexOf(kind)+1)%kinds.size]
        offset=0
        query.setText("")
        load()
    }
    body.stack(name)
    body.stack(row().apply {
        flex(query)
        addView(button("Search") { offset=0; load() })
    })
    body.stack(rows)
    AlertDialog.Builder(context).setTitle(playlist.name).setView(scroll(body))
        .setPositiveButton("Done",null).presentEditor().setOnDismissListener {
            scope.cancel()
            if (changed && model.screen.value is Screen.Playlists) model.playlists()
        }
    load()
}
