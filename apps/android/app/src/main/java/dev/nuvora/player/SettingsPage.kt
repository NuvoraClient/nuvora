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
        section(context.getString(R.string.settings_appearance),context.getString(R.string.settings_themes_and_background),R.drawable.ic_settings,R.string.appearance,R.string.custom_style,R.string.custom_background)
        section(context.getString(R.string.settings_home_navigation),context.getString(R.string.settings_rows_tabs_and_startup),R.drawable.ic_home,R.string.custom_home,R.string.custom_nav)
        section(context.getString(R.string.settings_playback),context.getString(R.string.settings_audio_subtitles_and_controls),R.drawable.ic_play,R.string.track_defaults)
        section(context.getString(R.string.settings_live_tv),context.getString(R.string.settings_guide_channels_and_playlists),R.drawable.ic_live,R.string.custom_live,if(member.canImport||member.canEdit)R.string.playlists else 0)
        section(context.getString(R.string.settings_sources),context.getString(R.string.settings_servers_addons_and_folders),R.drawable.ic_library,if(!offline)SERVICES else 0,if(offline)R.string.media_servers else 0,if(offline)R.string.addons else 0,if(offline)R.string.debrid else 0,R.string.folders)
        section(context.getString(R.string.settings_metadata),context.getString(R.string.settings_providers_and_title_matching),R.drawable.ic_discover,R.string.title_provider,if(!offline)MANAGED_METADATA else 0,if(offline)R.string.metadata_settings else 0,R.string.unified)
        section(context.getString(R.string.settings_remote),context.getString(R.string.settings_buttons_and_shortcuts),R.drawable.ic_order,R.string.custom_remote)
        section(context.getString(R.string.settings_recordings),context.getString(R.string.settings_schedules_and_saved_video),R.drawable.ic_history,R.string.recordings)
        section(context.getString(R.string.settings_profiles),member.profileName ?: member.name,R.drawable.ic_account,SWITCH_PROFILE,if(offline)EDIT_PROFILE else R.string.devices,if(offline)DELETE_PROFILE else 0)
        section(context.getString(R.string.settings_system),if(offline)context.getString(R.string.settings_backups_and_history) else context.getString(R.string.settings_synchronization_and_sign_out),R.drawable.ic_devices,
            R.string.performance_profile,R.string.app_updates,R.string.about_nuvora,if(offline)R.string.local_backups else R.string.sync_settings,if(offline)R.string.clear_history else 0,if(offline)R.string.exit_local else R.string.logout)
    }
    fun label(key:Int)=when(key){
        MANAGED_METADATA->context.getString(R.string.settings_server_metadata)
        R.string.metadata_settings,R.string.media_servers,R.string.debrid,R.string.addons ->
            context.getString(key)
        SERVICES->context.getString(R.string.settings_server_connections);SWITCH_PROFILE->context.getString(R.string.settings_switch_profile);EDIT_PROFILE->context.getString(R.string.settings_edit_name_or_pin);DELETE_PROFILE->context.getString(R.string.settings_delete_profile);else->context.getString(key) }
    val root=column().apply { setBackgroundColor(design.background); val p=dp(if(wide)26 else 15);setPadding(p,dp(12),p,dp(12)) }
    root.stack(row().apply {
        addView(button("‹  "+if(page.isBlank())context.getString(R.string.settings_home) else context.getString(R.string.settings_settings)){model.settingsBack()})
        flex(text(page.ifBlank { context.getString(R.string.settings_settings) },22,true),1f,14)
        if(wide)addView(text(member.profileName ?: member.name,14).apply { maxWidth=dp(160);maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END })
    },0)
    val list=column()
    fun entry(key:Int):View {
        val editable=if(key==R.string.performance_profile && model.custom.locks(model.uiScope).has("performance")) false else when(key) {
            R.string.metadata_settings,R.string.media_servers,R.string.folders,R.string.debrid,R.string.addons->member.canImport
            R.string.playlists->member.canImport||member.canEdit
            R.string.title_provider->!model.sourcePreferences(recordingScope(home.origin,member)).metadataLocked
            R.string.app_updates,R.string.about_nuvora,SERVICES,MANAGED_METADATA,SWITCH_PROFILE,EDIT_PROFILE,DELETE_PROFILE,R.string.devices,R.string.sync_settings,R.string.logout,R.string.recordings,R.string.exit_local->true
            else->member.canEdit
        }
        val suffix=when {
            !editable -> "   ·   Managed by administrator"
            key==R.string.performance_profile -> "   ·   "+model.style.optString("performance","Automatic")
            key==R.string.appearance -> "   ·   "+member.theme.replaceFirstChar{it.uppercase()}
            key==R.string.sync_settings -> "   ·   "+model.syncStatus.value.substringBefore("\n")
            else -> ""
        }
        return button(label(key)+suffix){ if(editable)action(key) }.apply {
            gravity=Gravity.START or Gravity.CENTER_VERTICAL
            isEnabled=editable
            if(!editable) setCompoundDrawablesRelative(icon(android.R.drawable.ic_lock_lock,secondary),null,null,null)
        }
    }
    val split = (wide || context.resources.configuration.screenWidthDp >= 720) &&
        context.resources.configuration.screenWidthDp >= 600
    val menu=column()
    val content=scroll(list)
    val navigation=scroll(menu)
    val panes=row().apply {
        gravity=Gravity.TOP
        if(split) flex(navigation,.39f)
        flex(content,.61f,if(split) 18 else 0)
    }
    fun displaySection(section:Category, focus:Boolean) {
        list.removeAllViews()
        content.scrollTo(0,0)
        if(split) list.stack(text(section.name,21,true).apply { setTextColor(accent) },0)
        list.stack(text(section.hint),0)
        val actions=section.keys.map { entry(it) }
        actions.forEach { list.stack(it,6) }
        if(tv && focus)actions.firstOrNull { it.isEnabled }?.let { button -> button.post { button.requestFocus() } }
        for(i in 0 until menu.childCount) {
            val item=menu.getChildAt(i)
            item.isSelected=item.contentDescription==section.name
            item.background=control(if(item.isSelected)raised else android.graphics.Color.TRANSPARENT)
        }
    }
    if(page.isBlank() || split){
        val search=input(R.string.search).apply { hint=context.getString(R.string.settings_find_a_setting) }
        search.editorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) { search.hideKeyboard() }
        root.stack(search)
        val selected=categories.firstOrNull { it.name==page || page.isBlank() && it.name==home.focusTile } ?: categories.first()
        fun display(query:String){
            menu.removeAllViews()
            list.removeAllViews()
            content.scrollTo(0,0)
            navigation.visibility=if(query.isEmpty())View.VISIBLE else View.GONE
            if(query.isNotBlank()){
                categories.forEach { category->
                    val matches=category.keys.filter { label(it).contains(query,true)||category.name.contains(query,true)||category.hint.contains(query,true) }
                    if(matches.isNotEmpty())list.stack(text(category.name,15,true).apply { setTextColor(accent) })
                    matches.forEach { list.stack(entry(it),5) }
                }
                if(list.isEmpty())list.stack(text(context.getString(R.string.settings_no_matching_settings)))
                return
            }
            for(section in categories){
                val card=column().apply {
                    background=control()
                    isFocusable=true
                    contentDescription=section.name
                    setOnClickListener { model.settings(section.name) }
                    if(split) setOnFocusChangeListener { _,yes -> if(yes) displaySection(section,false) }
                    setPadding(dp(14),dp(9),dp(14),dp(9))
                    stack(text(section.name,16,true).apply {
                        setCompoundDrawablesRelative(icon(section.icon,accent,21),null,null,null)
                        gravity=Gravity.START or Gravity.CENTER_VERTICAL
                        compoundDrawablePadding=dp(10)
                    },0)
                    if(!split)stack(text(section.hint,14),0)
                    if(page.isBlank() && section==selected && (tv || home.focusTile!=null))post { requestFocus() }
                }
                (if(split)menu else list).stack(card,5)
            }
            if(split)displaySection(selected,page.isNotBlank())
        }
        search.doAfterTextChanged { display(it.toString().trim()) }
        display("")
    }else{
        displaySection(categories.first { it.name==page },true)
    }
    root.flex(panes,1f,8)
    root
}
