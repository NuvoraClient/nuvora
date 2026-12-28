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
// Focus belongs to a setting, not its vertical position beside the category list.
internal class SettingsPosition {
    var page: String? = null
    var category: String? = null
    var inContent = false
    val lastAction = mutableMapOf<String, Int>()

    fun clear() {
        page = null
        category = null
        inContent = false
        lastAction.clear()
    }
}

private data class Category(val name:String,val hint:String,val icon:Int,val keys:List<Int>)

internal fun settingsPage(design:Design,home:Screen.Home,model:LibraryModel,action:(Int)->Unit):View=with(design){
    val member=home.member
    val offline=home.origin==null
    val page=home.settingsPage.orEmpty()
    val categories=buildList {
        fun section(name:String,hint:String,icon:Int,vararg keys:Int)=add(Category(name,hint,icon,keys.filter {it!=0}))
        section(context.getString(R.string.settings_appearance),context.getString(R.string.settings_themes_and_background),R.drawable.ic_settings,R.string.appearance,R.string.custom_style,R.string.custom_background)
        section(context.getString(R.string.settings_home_navigation),context.getString(R.string.settings_rows_tabs_and_startup),R.drawable.ic_home,R.string.custom_home,R.string.custom_nav,if(tv && model.tvChannels.supported) R.string.tv_channels else 0)
        section(context.getString(R.string.settings_playback),context.getString(R.string.settings_audio_subtitles_and_controls),R.drawable.ic_play,R.string.track_defaults,R.string.auto_sources)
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
    val split = (wide || context.resources.configuration.screenWidthDp >= 720) &&
        context.resources.configuration.screenWidthDp >= 600
    val position = model.settingsPosition
    if (position.page != page) {
        position.page = page
        position.category = page.ifBlank { home.focusTile }
        position.inContent = page.isNotBlank()
    }
    val root = column().apply {
        setBackgroundColor(design.background)
        val inset = dp(if (wide) 28 else 16)
        setPadding(inset, dp(14), inset, dp(14))
    }
    root.stack(row().apply {
        val back = if (page.isBlank()) R.string.settings_home else R.string.settings_settings
        addView(action(context.getString(back), R.drawable.ic_back) { model.settingsBack() })
        val title = if (split || page.isBlank()) context.getString(R.string.settings_settings) else page
        flex(text(title, 26, true), 1f, 14)
        if (wide) addView(text(member.profileName ?: member.name, 15, true).apply {
            maxWidth = dp(200)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            compoundDrawablePadding = dp(8)
            setCompoundDrawablesRelative(icon(R.drawable.ic_account, accent), null, null, null)
            gravity = Gravity.CENTER_VERTICAL
        })
    }, 0)
    val list=column()
    fun entry(key:Int):View {
        val editable=if(key==R.string.performance_profile && model.custom.locks(model.uiScope).has("performance")) false else when(key) {
            R.string.metadata_settings,R.string.media_servers,R.string.folders,R.string.debrid,R.string.addons->member.canImport
            R.string.playlists->member.canImport||member.canEdit
            R.string.title_provider->!model.sourcePreferences(recordingScope(home.origin,member)).metadataLocked
            R.string.tv_channels,R.string.app_updates,R.string.about_nuvora,SERVICES,MANAGED_METADATA,SWITCH_PROFILE,EDIT_PROFILE,DELETE_PROFILE,R.string.devices,R.string.sync_settings,R.string.logout,R.string.recordings,R.string.exit_local->true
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
            id = View.generateViewId()
            isEnabled = editable
            compoundDrawablePadding = dp(12)
            setCompoundDrawablesRelative(null, null,
                icon(if (editable) R.drawable.ic_chevron else android.R.drawable.ic_lock_lock, secondary, 17), null)
            if (!editable) setTextColor(secondary)
        }
    }

    val menu = column()
    val content = scroll(list).apply { isVerticalScrollBarEnabled = false }
    val navigation = scroll(menu).apply { isVerticalScrollBarEnabled = false }
    val panes = row().apply {
        gravity = Gravity.TOP
        if (split) flex(navigation, .34f)
        flex(content, .66f, if (split) 26 else 0)
    }
    val cards = mutableMapOf<Category, View>()
    var active: Category? = null
    fun displaySection(section: Category) {
        if (active == section) return
        val changing = active != null
        cards[active]?.isSelected = false
        active = section
        val card = cards[section]
        card?.isSelected = true
        list.removeAllViews()
        content.scrollTo(0, 0)
        if (split) list.stack(text(section.name, 22, true), 0)
        list.stack(text(section.hint).apply { setPadding(0, 0, 0, dp(10)) }, 0)
        val actions = section.keys.associateWith { key ->
            entry(key).also { button ->
                list.stack(button, 6)
                if (card != null) button.nextFocusLeftId = card.id
                button.setOnFocusChangeListener { _, focused ->
                    if (focused) {
                        position.category = section.name
                        position.inContent = true
                        position.lastAction[section.name] = key
                        card?.nextFocusRightId = button.id
                    }
                }
            }
        }
        val target = actions[position.lastAction[section.name]]?.takeIf { it.isEnabled }
            ?: actions.values.firstOrNull { it.isEnabled }
        // A fully managed category can have no interactive controls.
        if (card != null) card.nextFocusRightId = target?.id ?: card.id
        if (changing) reveal(list, motion = Motion.FOCUS)
    }

    if (page.isBlank() || split) {
        val search = input(R.string.search).apply {
            hint = context.getString(R.string.settings_find_a_setting)
            setCompoundDrawablesRelative(icon(R.drawable.ic_search, secondary), null, null, null)
            compoundDrawablePadding = dp(10)
        }
        search.editorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) { search.hideKeyboard() }
        root.stack(search)
        fun display(query: String, initial: Boolean = false) {
            active = null
            cards.clear()
            menu.removeAllViews()
            list.removeAllViews()
            content.scrollTo(0, 0)
            navigation.visibility = if (query.isEmpty()) View.VISIBLE else View.GONE
            if (query.isNotBlank()) {
                categories.forEach { category ->
                    val matches = category.keys.filter {
                        label(it).contains(query, true) || category.name.contains(query, true) || category.hint.contains(query, true)
                    }
                    if (matches.isNotEmpty()) list.stack(text(category.name, 15, true).apply { setTextColor(accent) })
                    matches.forEach { list.stack(entry(it), 5) }
                }
                if (list.isEmpty()) list.stack(text(context.getString(R.string.settings_no_matching_settings)))
                return
            }
            val requested = position.category?.takeIf { it.isNotBlank() } ?: page.ifBlank { home.focusTile }
            val selected = categories.firstOrNull { it.name == requested } ?: categories.first()
            val enter = split && (if (position.category.isNullOrBlank()) page.isNotBlank() else position.inContent)
            for (section in categories) {
                val card = column().apply {
                    id = View.generateViewId()
                    background = control(if (split) android.graphics.Color.TRANSPARENT else surface)
                    isFocusable = true
                    contentDescription = section.name
                    setOnClickListener {
                        if (split) {
                            position.category = section.name
                            displaySection(section)
                            if (!isInTouchMode) list.findViewById<View>(nextFocusRightId)?.requestFocus()
                        } else model.settings(section.name)
                    }
                    if (split) setOnFocusChangeListener { _, yes ->
                        if (yes) {
                            position.category = section.name
                            position.inContent = false
                            displaySection(section)
                        }
                    }
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    minimumHeight = targetSize
                    gravity = Gravity.CENTER_VERTICAL
                    stack(text(section.name, 16, true).apply {
                        setCompoundDrawablesRelative(icon(section.icon, accent, 21), null,
                            if (split) null else icon(R.drawable.ic_chevron, secondary, 17), null)
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        compoundDrawablePadding = dp(12)
                        setPadding(0, dp(2), 0, dp(2))
                    }, 0)
                    if (!split) stack(text(section.hint, 14).apply { setPadding(dp(33), dp(3), 0, 0) }, 0)
                }
                cards[section] = card
                (if (split) menu else list).stack(card, if (split) 2 else 6)
            }
            if (split) displaySection(selected)
            if (initial && (tv || requested != null)) {
                val card = cards.getValue(selected)
                val target = if (enter) list.findViewById<View>(card.nextFocusRightId) ?: card else card
                target.post {
                    if (target.isAttachedToWindow && !target.isInTouchMode) target.requestFocus()
                }
            }
        }
        search.doAfterTextChanged { display(it.toString().trim()) }
        display("", initial = true)
    } else {
        val category = categories.first { it.name == page }
        displaySection(category)
        val last = position.lastAction[page]
        val target = list.getChildAt(category.keys.indexOf(last) + 1)?.takeIf { it.isFocusable && it.isEnabled }
            ?: (0 until list.childCount).map(list::getChildAt).firstOrNull { it.isFocusable && it.isEnabled }
        target?.post { if (target.isAttachedToWindow && !target.isInTouchMode) target.requestFocus() }
    }
    root.flex(panes, 1f, 12)
    root
}
