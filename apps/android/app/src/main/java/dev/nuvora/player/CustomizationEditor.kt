package dev.nuvora.player

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal val shortcuts=navTabs+linkedMapOf("list" to "My list","favorites" to "Favorites",
    "recordings" to "Recordings","group" to "Playlist or group","addon" to "Addon catalog")
private val sizes=listOf("Small","Normal","Large")
private val palette=listOf("#8B5CF6","#6366F1","#14B8A6","#22C55E","#F59E0B","#F43F5E","#FFFFFF","#101018","#000000")

internal class CustomizationEditor(
    val design:Design,val model:LibraryModel,val home:Screen.Home,
    val present:(AlertDialog.Builder)->AlertDialog
) {
    val context=design.context
    private val scope=model.uiScope
    private val locks=model.custom.locks(scope)
    private val draft=model.style
    private val changed=mutableSetOf<String>()
    private val positions=mutableMapOf<String,Int>()
    private val device=model.custom.independent(scope)
    private var advanced=false
    private val activity get()=context as? MainActivity
    private fun current()=model.uiScope==scope && model.screen.value is Screen.Home
    private fun set(key:String,value:Any?) {
        if(locks.has(key))return
        draft.put(key,value)
        changed.add(key)
    }
    fun alert()=AlertDialog.Builder(context)
    fun toast(message:String)=Toast.makeText(context,message,Toast.LENGTH_SHORT).show()
    fun menu(title:String,options:List<String>,back:(()->Unit)?=null,choose:(Int)->Unit) {
        if(!current())return
        val window=present(alert().setTitle(title).setItems(options.toTypedArray()) { _,i ->
            positions[title]=i
            if(current())choose(i)
        }.setNegativeButton(if(back==null)"Close" else "Back"){_,_->back?.invoke()}.setOnCancelListener { back?.invoke() })
        window.listView.setSelection((positions[title] ?: 0).coerceAtMost(options.lastIndex).coerceAtLeast(0))
    }
    private fun input(label:String,old:String,back:()->Unit,allowEmpty:Boolean=false,save:(String)->Unit) {
        val field=EditText(context).apply {
            isSingleLine=true
            isSaveEnabled=false
            hint=label
            setText(old)
            setSelectAllOnFocus(true)
            filters=arrayOf(android.text.InputFilter.LengthFilter(80))
        }
        val dialog=present(alert().setTitle(label).setView(field).setPositiveButton("Save",null)
            .setNegativeButton("Cancel"){_,_->back()}.setOnCancelListener { back() })
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val text=field.text.toString().trim()
            when {
                (!allowEmpty && text.isEmpty()) || text.contains("://") || text.contains('\u0000') -> field.error="Enter plain text"
                label=="Hex color" && !text.matches(Regex("#[0-9a-fA-F]{6}")) -> field.error="Use #RRGGBB"
                label=="Year" && text.isNotEmpty() && text.toIntOrNull() !in 1880..2100 -> field.error="Enter 1880–2100"
                else -> { dialog.dismiss();save(text) }
            }
        }
    }
    private inner class Panel(val title:String,val keys:List<String>,val again:()->Unit) {
        val options=mutableListOf<Pair<String,()->Unit>>()
        fun entry(label:String,key:String="",action:()->Unit) {
            options+=if(locks.has(key)) "🔒  $label · Managed by administrator" to { again() } else label to action
        }
        fun flag(key:String,label:String,default:Boolean=true) {
            val on=draft.optBoolean(key,default)
            entry("$label   ·   "+if(on)"On" else "Off",key) { set(key,!on);again() }
        }
        fun pick(key:String,label:String,values:List<Any>,fallback:Any) {
            val value=draft.opt(key) ?: fallback
            entry("$label   ·   $value",key) {
                menu(label,values.map { it.toString() },again) { set(key,values[it]);again() }
            }
        }
        fun color(key:String,label:String) {
            entry("$label   ·   "+draft.optString(key,"Default"),key) {
                val choices=listOf("Default")+palette+"Custom…"
                menu(label,choices,again) { i ->
                    if(i==choices.lastIndex)input("Hex color",draft.optString(key,"#"),again) { set(key,it);again() }
                    else { set(key,choices[i].takeIf { i>0 });again() }
                }
            }
        }
        fun finish() {
            if(keys==navigationKeys || keys==homeKeys) {
                if(scope!="local")entry(if(device)"Use account layout" else "Use an independent layout on this device") {
                    present(alert().setTitle("Switch Home and navigation layout?")
                        .setMessage("Both layouts remain saved. Apply pending changes before switching.")
                        .setPositiveButton("Switch"){_,_-> if(current()){model.custom.toggle(scope,!device,model.defaultRows(),model.defaultNavigation());model.redrawHome()} }
                        .setNegativeButton("Cancel"){_,_->again()})
                }
            }
            val subtitle=when {
                scope=="local" -> "Offline mode"
                device && (keys==homeKeys || keys==navigationKeys) -> "This device"
                else -> "My account"
            }
            val dialog=present(alert().setTitle("$title · $subtitle")
                .setItems(options.map { it.first }.toTypedArray()) { _,i ->
                    positions[title]=i
                    if(current())options[i].second()
                }.setPositiveButton("Apply"){_,_->if(current()) model.customize(draft,changed)}
                .setNeutralButton("Reset"){_,_->keys.forEach { set(it,null) };again()}
                .setNegativeButton("Cancel",null))
            dialog.listView.setSelection((positions[title] ?: 0).coerceAtMost(options.lastIndex))
        }
    }
    private fun preview(again:()->Unit) {
        val preview=Design(context,home.member.theme,draft)
        with(preview) {
            val body=column().apply {
                setPadding(dp(20),dp(16),dp(20),dp(16))
                setBackgroundColor(preview.background)
                stack(text("Nuvora",24,true))
                stack(text("Continue watching",18,true))
                stack(button("Play",true) {})
                stack(button("Playback options") {})
                stack(watchMeter(.56f),4)
            }
            present(alert().setView(scroll(body)).setPositiveButton("Back"){_,_->again()}.setOnCancelListener { again() })
        }
    }
    fun appearance() {
        with(Panel("Appearance",appearanceKeys,::appearance)){
            entry("Preview changes"){preview(again)}
            entry("Saved themes", "customThemes"){ themes() }
            color("accent","Accent")
            color("canvas","Background")
            color("panel","Surface")
            color("ink","Text")
            color("focusColor","Focus")
            pick("font","Font",listOf("Default","sans-serif-medium","sans-serif-condensed","serif","monospace"),"Default")
            pick("fontScale","Font size %",listOf(90,100,110,125),100)
            pick("uiScale","Interface scale %",listOf(90,100,110,120),100)
            pick("posterSize","Poster size",sizes,"Normal")
            pick("aspect","Artwork",listOf("Poster","Landscape","Square"),"Poster")
            entry(if(advanced)"Fewer options" else "Advanced options"){advanced=!advanced;again()}
            if(advanced){
                pick("radius","Corner radius",listOf(0,6,12,20),12)
                pick("spacing","Spacing",sizes,"Normal")
                pick("density","Grid density",sizes,"Normal")
                pick("opacity","Surface opacity %",listOf(60,75,90,100),100)
                pick("motion","Animation duration % · 0 disables",listOf(0,50,100,150),100)
                pick("dim","Background dimming %",listOf(0,25,50,75,90),50)
                if(android.os.Build.VERSION.SDK_INT>=31)pick("blur","Background blur",listOf(0,8,16,32),0)
                flag("logos","Clear logos",false)
                flag("ratings","Rating badges")
                flag("quality","Quality badges")
                flag("watched","Watched indicators")
                flag("progressBars","Progress bars")
            }
            finish()
        }
    }
    private fun themes() {
        val list=draft.itemsFor("customThemes").toMutableList()
        fun update(){set("customThemes",JSONArray(list));themes()}
        fun create(values:JSONObject) {
            if(list.size>=12){toast("Save up to 12 themes");themes();return}
            input("Theme name","",::themes) { list.add(JSONObject().put("name",it).put("values",values));update() }
        }
        fun snapshot()=draft.copyKeys(appearanceKeys-"customThemes")
        menu("Saved themes",list.map { it.getString("name") }+"Save current theme",::appearance) { i->
            if(i==list.size)create(snapshot()) else {
                val item=list[i]
                val data=item.getJSONObject("values")
                menu(item.getString("name"),listOf("Load and edit","Update from current settings","Rename","Duplicate","Delete"),::themes) { choice ->
                    when(choice){
                        0 -> { for(key in appearanceKeys-"customThemes")set(key,data.opt(key));appearance() }
                        1 -> { item.put("values",snapshot());update() }
                        2 -> input("Theme name",item.getString("name"),::themes) { item.put("name",it);update() }
                        3 -> create(data)
                        else -> { list.removeAt(i);update() }
                    }
                }
            }
        }
    }
    private fun group(back:()->Unit,save:(GuidePosition,String?)->Unit) {
        val anchor=activity?.window?.decorView ?: return back()
        design.livePicker(anchor,model,GuidePosition(),save,cancelled=back)
    }
    fun guide() {
        with(Panel("Live TV",guideKeys,::guide)){
            pick("guideLayout","Guide layout",listOf("Standard","Compact","Spacious"),"Standard")
            pick("rowHeight","Row height · 0 uses layout",listOf(0,42,50,60,72),0)
            pick("timeline","Visible minutes · 0 uses device",listOf(0,30,60,90,120,180),0)
            flag("channelLogos","Channel logos")
            pick("logoSize","Logo size",sizes,"Normal")
            flag("channelNumbers","Channel numbers",false)
            flag("channelNames","Channel names")
            pick("guideInfo","Programme information",listOf("Off","Brief","Full"),"Full")
            flag("previewArt","Programme artwork")
            pick("guideOpacity","Guide opacity %",listOf(60,75,90,100),100)
            color("programmeColor","Programme cells")
            color("selectedColor","Selected programme")
            color("nowColor","Current time")
            entry("Default playlist and group · "+(draft.optJSONObject("startGroup")?.optString("group","Selected playlist") ?: "All"),"startGroup"){
                group(again){ pos,_->set("startGroup",pos.encodeScope());again() }
            }
            pick("liveStart","Open Live TV",listOf("Guide","Last channel","Selected channel"),"Guide")
            entry("Choose startup channel","startChannel") {
                group(again){pos,_->
                    QuickChannels(design,(context as LifecycleOwner).lifecycleScope,R.string.start_channel,-1,null,
                        {after->model.channelsForEditor(pos,after)}) { station->
                        set("startChannel",pos.encodeScope(station));set("liveStart","Selected channel");again();true
                    }.apply { setOnCancelListener { again() } }.show()
                }
            }
            pick("lastAction","Last channel",listOf("Previous","History"),"Previous")
            flag("reverse","Reverse channel up and down",false)
            flag("wrap","Wrap at first and last channel",false)
            finish()
        }
    }
    fun homeRows() {
        with(Panel("Home screen",homeKeys,::homeRows)){
            flag("hero","Featured backdrop")
            val rows=rows(false)
            entry("Featured row · "+(rows.find { it.optString("id")==draft.optString("heroRow") }?.getString("title") ?: "Automatic"),"heroRow") {
                menu("Featured row",listOf("Automatic")+rows.map { it.getString("title") },again){i->set("heroRow",rows.getOrNull(i-1)?.getString("id"));again()}
            }
            flag("continueRow","Continue watching · Always first")
            layout(false,rows)
            finish()
        }
    }
    fun navigation() {
        with(Panel("Navigation",navigationKeys,::navigation)){
            val rows=rows(true)
            val pages=(rows.filterNot { it.optBoolean("hidden") }.map { it.getString("page") }+"search").distinct().filter { it!="group" && it!="addon" }
            entry("Startup page · "+(shortcuts[draft.optString("startup","home")] ?: "Search"),"startup") {
                menu("Startup page",pages.map { shortcuts[it] ?: "Search" },again){set("startup",pages[it]);again()}
            }
            if(design.wide)pick("side","Sidebar",listOf("Left","Right"),"Left")
            if(design.tv)flag("expand","Automatically expand sidebar")
            layout(true,rows)
            finish()
        }
    }
    private fun rows(nav:Boolean)=(draft.optJSONArray(if(nav)"navigation" else "shelves") ?:
        if(nav)model.defaultNavigation() else model.defaultRows()).objectsList().toMutableList()

    private fun Panel.layout(nav:Boolean,rows:MutableList<JSONObject>) {
        val key=if(nav)"navigation" else "shelves"
        val limit=if(nav)24 else 40
        fun save(){set(key,JSONArray(rows));again()}
        fun add(row:JSONObject){rows.add(row.put("id",UUID.randomUUID().toString()));save()}
        if(rows.size<limit)entry(if(nav)"Add shortcut" else "Add row",key) {
            val types=if(nav)shortcuts.filterKeys { it in listOf("addon","group") || rows.none { row->row.optString("page")==it } } else shelfSources
            menu("Choose source",types.values.toList(),again) { index->
                val type=types.keys.elementAt(index)
                val row=JSONObject().put(if(nav)"page" else "source",type).put("title",types.getValue(type))
                when {
                    type=="group" -> group(again){pos,name->add(row.put("scope",pos.encodeScope()).put("title",(pos.group ?: name ?: "Live TV").take(80)))}
                    type in selectableSources -> sources(type,nav,row,again){add(row)}
                    else -> add(row)
                }
            }
        }
        for((i,row) in rows.withIndex()){
            val title=row.getString("title")
            entry("${i+1}   $title"+if(row.optBoolean("hidden"))"   ·   Hidden" else "",key){
                fun edit() {
                    val type=row.getString(if(nav)"page" else "source")
                    val actions=linkedMapOf<String,()->Unit>()
                    actions["Move"]={menu("Move to",rows.mapIndexed { n,it->"${n+1} · "+it.getString("title") },::edit) { to->rows.add(to,rows.removeAt(i));save() }}
                    actions["Rename"]={input("Name",title,::edit){row.put("title",it);save()}}
                    if(type!="home")actions[if(row.optBoolean("hidden"))"Show" else "Hide"]={row.put("hidden",!row.optBoolean("hidden"));save()}
                    if(!nav) {
                        fun pick(label:String,field:String,choices:List<Any>){
                            actions["$label · "+row.optString(field,"Auto")]={menu(label,choices.map { it.toString() },::edit){row.put(field,choices[it].takeUnless { v->v=="Auto" });save()}}
                        }
                        pick("Artwork","style",listOf("Auto","Poster","Landscape","Compact"))
                        pick("Size","size",listOf("Auto")+sizes)
                        pick("Visible cards","count",listOf("Auto")+ (1..12).toList())
                        pick("Sort","sort",listOf("Provider","Title","Newest","Oldest"))
                        fun filter(label:String,field:String) {
                            actions["$label · "+row.optString(field,"All")]={input(label,row.optString(field),::edit,true) {
                                row.put(field,if(field=="year")it.toIntOrNull() else it.takeIf(String::isNotBlank));save()
                            }}
                        }
                        filter("Filter","filter")
                        if(type in listOf("movies","series","newMovies","newSeries")){
                            filter("Genre","genre");filter("Year","year")
                        }
                        if(type in selectableSources)actions["Sources"]={sources(type,false,row,::edit,::save)}
                        if(rows.size<limit)actions["Duplicate"]={add(JSONObject(row.toString()).put("title","$title copy".take(80)))}
                    }
                    if(type!="home")actions["Remove"]={rows.removeAt(i);save()}
                    menu(title,actions.keys.toList(),again) { actions.values.elementAt(it)() }
                }
                edit()
            }
        }
    }
    private fun sources(type:String,nav:Boolean,row:JSONObject,back:()->Unit,save:()->Unit) {
        val loading=present(alert().setTitle("Finding sources").setView(design.skeleton(lines=true))
            .setNegativeButton("Cancel"){_,_->back()}.setOnCancelListener { back() })
        val job=(context as LifecycleOwner).lifecycleScope.launch {
            val choices=runCatching { model.cinema(home).sourcesFor(type,model) }.getOrDefault(emptyList())
            if(!loading.isShowing || !current())return@launch
            if(choices.isEmpty()){toast("No sources available. Check access in Settings.");back();return@launch}
            val selected=row.references().toMutableSet()
            val missing=selected-choices.map { it.id }.toSet()
            fun configure(items:List<ShelfSource>){
                val fields=items.flatMap { source->source.fields.map { source to it } }
                val all=row.optJSONObject("filters")?.copyKeys(selected.intersect(missing).toList()) ?: JSONObject()
                fun field(i:Int) {
                    if(i>=fields.size){row.put("filters",all);save();return}
                    val (source,extra)=fields[i]
                    val values=all.optJSONObject(source.id) ?: JSONObject().also { all.put(source.id,it) }
                    val name=source.name+" · "+extra.name
                    fun apply(text:String){if(text.isNotBlank())values.put(extra.name,text);field(i+1)}
                    if(extra.options.isEmpty())input(name,"",back,!extra.required,::apply)
                    else {
                        val options=if(extra.required)extra.options else listOf("")+extra.options
                        menu(name,options.map { it.ifBlank { "Any" } },back){ apply(options[it]) }
                    }
                }
                field(0)
            }
            val ids=choices.map { it.id }+missing
            val names=(choices.map { it.name }+missing.mapIndexed { i,_ -> "Unavailable source ${i+1}" }).toTypedArray()
            if(nav)menu("Addon catalogs",names.toList(),back) { i->
                row.put("ref",choices[i].id).put("title",choices[i].name.take(80));save()
            } else {
                val dialog=present(alert().setTitle("Sources · Up to 12").setMultiChoiceItems(names,
                    BooleanArray(ids.size){ids[it] in selected}){_,i,on->
                        if(on)selected.add(ids[i]) else selected.remove(ids[i])
                    }.setPositiveButton("Use sources",null).setNegativeButton("Back"){_,_->back()}.setOnCancelListener { back() })
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    if(selected.size !in 1..12)toast("Choose 1–12 sources") else {
                        row.put("refs",JSONArray(selected.toList()))
                        val picked=choices.filter { it.id in selected }
                        if(picked.size==1 && !row.has("id"))row.put("title",picked.first().name.take(80))
                        if(type=="addon")configure(picked) else save()
                    }
                }
            }
        }
        loading.setOnDismissListener { job.cancel() }
    }
}
