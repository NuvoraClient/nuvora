package dev.nuvora.player

import android.view.Gravity
import android.view.View
import androidx.core.view.isEmpty
import androidx.core.widget.doAfterTextChanged

internal const val SERVICES=-3
internal const val MANAGED_METADATA=-4
internal const val SWITCH_PROFILE=-1
internal const val EDIT_PROFILE=-2
internal const val DELETE_PROFILE=-5
private data class Category(val name:String,val hint:String,val icon:Int,val keys:List<Int>)

internal fun settingsPage(design:Design,home:Screen.Home,model:LibraryModel,action:(Int)->Unit):View=with(design){
    val member=home.member
    val offline=home.origin==null
    val page=home.settingsPage.orEmpty()
    val categories=buildList {
        fun section(name:String,hint:String,icon:Int,vararg keys:Int)=add(Category(name,hint,icon,keys.filter {it!=0}))
        section("Appearance","Themes and background",R.drawable.ic_settings,R.string.appearance,R.string.custom_style,R.string.custom_background)
        section("Home & navigation","Rows, tabs and startup",R.drawable.ic_home,R.string.custom_home,R.string.custom_nav)
        section("Playback","Audio, subtitles and controls",R.drawable.ic_play,R.string.track_defaults)
        section("Live TV","Guide, channels and playlists",R.drawable.ic_live,R.string.custom_live,if(member.canImport||member.canEdit)R.string.playlists else 0)
        section("Sources","Servers, addons and folders",R.drawable.ic_library,if(!offline)SERVICES else 0,if(offline)R.string.media_servers else 0,if(offline)R.string.addons else 0,if(offline)R.string.debrid else 0,R.string.folders)
        section("Metadata","Providers and title matching",R.drawable.ic_discover,if(!offline)MANAGED_METADATA else 0,if(offline)R.string.metadata_settings else 0,R.string.unified)
        section("Remote","Buttons and shortcuts",R.drawable.ic_order,R.string.custom_remote)
        section("Recordings","Schedules and saved video",R.drawable.ic_history,R.string.recordings)
        section("Profiles",member.profileName ?: member.name,R.drawable.ic_account,SWITCH_PROFILE,if(offline)EDIT_PROFILE else R.string.devices,if(offline)DELETE_PROFILE else 0)
        section("System",if(offline)"Backups and history" else "Synchronization and sign out",R.drawable.ic_devices,
            if(offline)R.string.local_backups else R.string.sync_settings,if(offline)R.string.clear_history else 0,if(offline)R.string.exit_local else R.string.logout)
    }
    fun label(key:Int)=when(key){
        MANAGED_METADATA->"Server metadata"
        R.string.metadata_settings,R.string.media_servers,R.string.debrid,R.string.addons ->
            context.getString(key)
        SERVICES->"Server connections";SWITCH_PROFILE->"Switch profile";EDIT_PROFILE->"Edit name or PIN";DELETE_PROFILE->"Delete profile";else->context.getString(key) }
    val root=column().apply { setBackgroundColor(design.background); val p=dp(if(wide)26 else 15);setPadding(p,dp(12),p,dp(12)) }
    root.stack(row().apply {
        addView(button("‹  "+if(page.isBlank())"Home" else "Settings"){model.settingsBack()})
        flex(text(page.ifBlank { "Settings" },22,true),1f,14)
        if(wide)addView(text(member.profileName ?: member.name,14))
    },0)
    val list=column()
    fun entry(key:Int):View {
        val editable=when(key) {
            R.string.metadata_settings,R.string.media_servers,R.string.folders,R.string.debrid,R.string.addons->member.canImport
            R.string.playlists->member.canImport||member.canEdit
            SERVICES,MANAGED_METADATA,SWITCH_PROFILE,EDIT_PROFILE,DELETE_PROFILE,R.string.devices,R.string.sync_settings,R.string.logout,R.string.recordings,R.string.exit_local->true
            else->member.canEdit
        }
        val suffix=when {
            !editable -> "   ·   Managed by administrator"
            key==R.string.appearance -> "   ·   "+member.theme.replaceFirstChar{it.uppercase()}
            key==R.string.sync_settings -> "   ·   "+model.syncStatus.value.substringBefore("\n")
            else -> ""
        }
        return button(label(key)+suffix){ if(editable)action(key) }.apply {
            gravity=Gravity.START or Gravity.CENTER_VERTICAL
            if(!editable) setCompoundDrawablesRelative(icon(android.R.drawable.ic_lock_lock,secondary),null,null,null)
        }
    }
    if(page.isBlank()){
        val search=input(R.string.search).apply { hint="Find a setting" }
        root.stack(search)
        fun display(query:String){
            list.removeAllViews()
            if(query.isNotBlank()){
                categories.forEach { category->
                    val matches=category.keys.filter { label(it).contains(query,true)||category.name.contains(query,true)||category.hint.contains(query,true) }
                    if(matches.isNotEmpty())list.stack(text(category.name,15,true))
                    matches.forEach { list.stack(entry(it),5) }
                }
                if(list.isEmpty())list.stack(text("No matching settings"))
                return
            }
            val columns=when {tv->4;wide->3;context.resources.configuration.screenWidthDp>=340->2;else->1}
            for(group in categories.chunked(columns))list.stack(row().apply {
                for((i,section) in group.withIndex()){
                    val card=column().apply {
                        background=control()
                        isFocusable=true
                        contentDescription=section.name
                        setOnClickListener { model.settings(section.name) }
                        setPadding(dp(14),dp(10),dp(12),dp(10))
                        val title=text(section.name,15,true).apply {
                            setCompoundDrawablesRelative(null,icon(section.icon,accent,23),null,null)
                            gravity=Gravity.CENTER
                            compoundDrawablePadding=dp(8)
                        }
                        stack(title,0)
                        stack(text(section.hint,12).apply {gravity=Gravity.CENTER;minLines=2},0)
                        if(home.focusTile==section.name || home.focusTile==null && tv && section==categories.first())post { requestFocus() }
                    }
                    flex(card,1f,if(i==0)0 else 10)
                }
                repeat(columns-group.size){flex(View(context),1f,10)}
            })
        }
        search.doAfterTextChanged { display(it.toString().trim()) }
        display("")
    }else{
        val section=categories.first { it.name==page }
        list.stack(text(section.hint))
        section.keys.forEachIndexed { index,key -> list.stack(entry(key).apply {if(index==0&&tv)post { requestFocus() }}) }
    }
    root.flex(scroll(list),1f,8)
    root
}
