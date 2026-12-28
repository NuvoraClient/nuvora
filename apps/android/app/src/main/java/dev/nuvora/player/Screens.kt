package dev.nuvora.player

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.descendants
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

private enum class Mode { PAIR, LOGIN }
private const val URL_TYPE = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
private const val SECRET = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
private val categories = listOf("", "live", "vod", "episode", "radio", "favorites", "continue", "liveHistory")
private val themes = listOf("dark", "light", "oled")

internal class Screens(
    private val context: Context,
    private val model: LibraryModel,
    private val schedule: (Reminder) -> Unit = { Reminders.save(context, it) },
    private val chooseSubtitle: ((Title) -> Unit)? = null,
    private val pick: (PlaylistTarget?) -> Unit
) {
    private val ui = Design(context)
    private fun string(id: Int) = context.getString(id)

    private var activeDialog: AlertDialog? = null
    val dialogOpen get() = activeDialog?.isShowing == true

    private var fileField: android.widget.EditText? = null
    val pickingFile get() = fileField != null && dialogOpen

    fun finishFile(open: (() -> java.io.InputStream?)?) {
        val field = fileField
        fileField = null
        if (open == null || field == null || !dialogOpen || !field.isAttachedToWindow) model.finishPick(open)
        else field.submitForm(model, activeDialog) { model.finishPick(open) }
    }

    fun dismissDialog() {
        fileField = null
        activeDialog?.dismiss()
        activeDialog = null
    }

    private fun AlertDialog.Builder.present(): AlertDialog {
        dismissDialog()
        return show().also { activeDialog = it }
    }

    fun welcome(message: Int?): View = with(ui) {
        val fields = column().apply {
            background = panel()
            val inset = dp(if (wide) 22 else 16)
            setPadding(inset,dp(10),inset,dp(18))
        }
        val address = input(R.string.server, URL_TYPE, 1024).apply { hint = string(R.string.connect_address) }
        var approved: String? = null
        val banner = column().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(brand())
            addView(text(string(R.string.tagline)))
            stack(button(string(R.string.open_local), click = model::openLocal).apply {
                setCompoundDrawablesRelative(icon(R.drawable.ic_devices, accent), null, null, null)
            }, if(wide) 24 else 8)
            stack(text(string(R.string.offline_help), 14), 2)
        }
        val user = input(R.string.username, limit = 48)
        fun render(mode: Mode) {
            fields.removeAllViews()
            fields.addView(text(string(R.string.connect), 25, true))
            val secret = input(if (mode == Mode.PAIR) R.string.code else R.string.password,
                SECRET, if (mode == Mode.PAIR) 12 else 256)
            fields.addView(text(string(if (mode == Mode.PAIR) R.string.code_help else R.string.login_help)))
            fields.stack(address)
            if (mode == Mode.LOGIN) fields.stack(user)
            fields.stack(secret)
            val remember = android.widget.CheckBox(context).apply {
                setText(R.string.stay_signed_in)
                setTextColor(textColor)
                minimumHeight = maxOf(dp(50),(48*resources.displayMetrics.density).toInt())
                background = control(android.graphics.Color.TRANSPARENT)
                isSaveEnabled = false
            }
            fields.stack(remember, 0)
            val action = when (mode) {
                Mode.PAIR -> R.string.pair
                Mode.LOGIN -> R.string.login
            }
            val submit = button(string(action), true) {
                val origin = try { serverOrigin(address.text.toString()) }
                catch (_: Exception) {
                    address.error = string(R.string.invalid_connect_address)
                    address.requestFocus()
                    return@button
                }
                val name = user.text.toString().trim()
                val value = secret.text.toString()
                if (mode == Mode.PAIR && !value.matches(Regex("[a-fA-F0-9]{12}"))) {
                    secret.error = string(R.string.code_error)
                    return@button
                }
                if (mode == Mode.LOGIN && name.isBlank()) {
                    user.error = string(R.string.username_required)
                    user.requestFocus()
                    return@button
                }
                if (mode == Mode.LOGIN && value.isEmpty()) {
                    secret.error = string(R.string.password_required)
                    secret.requestFocus()
                    return@button
                }
                val extended = remember.isChecked
                fun send() = secret.submitForm(model) {
                    if (mode == Mode.PAIR) model.previewPair(origin, value, extended)
                    else model.authenticate {
                        val id = installation(context.applicationContext, origin)
                        Connect.login(origin, name, value, id, extended)
                    }
                }
                if (origin.startsWith("http://") && approved != origin) {
                    AlertDialog.Builder(context).setTitle(R.string.http_warning)
                        .setMessage(context.getString(R.string.http_risk, origin))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.http_continue) { _, _ ->
                            approved = origin
                            send()
                        }.present()
                } else send()
            }
            editorSequence(if (mode == Mode.LOGIN) listOf(address, user, secret) else listOf(address, secret)) {
                submit.performClick()
            }
            fields.stack(submit)
            fields.stack(button(string(if (mode == Mode.PAIR) R.string.switch_login else R.string.switch_pair)) {
                address.hideKeyboard()
                render(if (mode == Mode.PAIR) Mode.LOGIN else Mode.PAIR)
            })
            if (tv) address.requestFocus()
        }
        render(Mode.PAIR)
        if (message != null) fields.stack(text(string(message)).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        val layout = if (wide) row() else column()
        layout.gravity = Gravity.CENTER_VERTICAL
        val inset = dp(if (wide) 40 else 6)
        layout.setPadding(inset, dp(12), inset, dp(12))
        if (wide) {
            layout.flex(banner)
            layout.flex(fields, gap = 24)
        } else {
            layout.stack(banner)
            layout.stack(fields, 12)
        }
        android.widget.FrameLayout(context).apply {
            addView(ProfileSky(ui,false),MATCH,MATCH)
            addView(scroll(layout),MATCH,MATCH)
        }
    }

    fun confirmPair(state: Screen.ConfirmPair) = with(ui) {
        val status = text("", 15, true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        val confirm = button(string(R.string.confirm_sign_in), true) {}.apply {
            setOnClickListener {
                isEnabled = false
                status.visibility = View.VISIBLE
                status.setText(R.string.working)
                val attempt = model.submitForm { model.confirmPair(state) }
                val scope = MainScope()
                doOnDetach { scope.cancel() }
                scope.launch {
                    val message = attempt.await()
                    if (message != null) {
                        status.text = message
                        isEnabled = true
                        requestFocus()
                    }
                }
            }
        }
        val content = column().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(brand())
            stack(text(string(R.string.review_pair), 24, true), 24)
            stack(text(state.username, 22, true).apply { setTextColor(accent) })
            stack(text(state.origin), 0)
            stack(text(string(R.string.confirm_trust)))
            stack(status)
            stack(confirm, 20)
            stack(button(string(R.string.back)) { model.dismissReview() })
        }
        if (tv) confirm.post {
            if (confirm.isInTouchMode) confirm.requestFocusFromTouch() else confirm.requestFocus()
        }
        if (wide) content.setPadding(dp(72), 0, dp(72), 0)
        scroll(content)
    }

    fun problem(message: Int) = with(ui) {
        scroll(column().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(brand())
            stack(text(string(message), 18))
            stack(button(string(R.string.retry), true) { model.reload() })
            if (model.inGuide) stack(button(string(R.string.back), click = model::closeGuide))
            if (model.standalone) stack(button(string(R.string.exit_local), click = model::exitLocal))
            else stack(button(string(R.string.logout)) { confirmLogout() })
        })
    }

    fun importStatus(result: ImportSummary?, committed: Int = 0, named: Boolean = false, guide: Boolean = false) = with(ui) {
        scroll(column().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(brand())
            if (result == null) {
                stack(text(string(if (guide) R.string.guide_loading else if (named) R.string.named_loading else R.string.uploading)))
                stack(android.widget.ProgressBar(context,null,android.R.attr.progressBarStyleHorizontal).apply {
                    isIndeterminate=true
                    indeterminateTintList=android.content.res.ColorStateList.valueOf(accent)
                })
                if (committed > 0) stack(text(context.getString(if (named) R.string.named_count else R.string.committed, committed)))
                stack(button(string(android.R.string.cancel)) { model.cancelImport() })
            } else {
                stack(text(context.getString(R.string.summary, result.processed, result.skipped)))
                stack(button(string(R.string.retry), true) { model.reload() })
            }
        })
    }

    private fun confirmLogout() {
        AlertDialog.Builder(context).setMessage(R.string.logout_prompt)
            .setPositiveButton(R.string.logout) { _, _ -> model.disconnect() }
            .setNegativeButton(android.R.string.cancel, null).present()
    }

    private fun connections(design:Design,member:Member,metadataOnly:Boolean=false) {
        val title = if(metadataOnly)"Server metadata" else "Server connections"
        val waiting=AlertDialog.Builder(context).setTitle(title).setMessage("Checking assignments…").setNegativeButton("Cancel",null).present()
        val editor = ManagedEditor(context,design,model,{ it.present() }) { connections(design,member,metadataOnly) }
        model.services(null,null,null){all->
            if(!waiting.isShowing)return@services
            if(all==null){waiting.setMessage("Could not load connections");return@services}
            val rows=if(!metadataOnly) all else all.filter { row ->
                managedProviders.any { it.metadata && it.kind == row.getString("kind") }
            }
            val options=rows.map { row->
                val route=when(row.getString("mode")){"full"->"Full proxy";"api"->"Server-managed";else->"Direct"}
                val provider=managedProviders.find { it.kind==row.getString("kind") }
                val detail=(if(provider?.metadata==true)"Server only" else route) + if(row.optBoolean("allProfiles"))" · All profiles" else ""
                row.getString("label")+" · "+(provider?.label ?: if(row.optString("kind")=="smb")"SMB share" else row.getString("kind"))+" · "+detail+if(!row.optBoolean("enabled"))" · Off" else if(!row.isNull("error"))" · Refresh failed" else ""
            } + if(member.canImport)listOf(if(metadataOnly)"Add metadata provider" else "Add profile connection") else emptyList()
            if(options.isEmpty()){waiting.setMessage("No assigned connections");return@services}
            AlertDialog.Builder(context).setTitle(title).setItems(options.toTypedArray()){_,index->
                if(index==rows.size){
                    editor.choose(metadataOnly)
                }else{
                    val row=rows[index]
                    val actions=buildList {
                        add("Test connection")
                        if(row.optBoolean("enabled") && row.optString("kind")=="addon") {
                            add("Browse catalogs")
                            if(member.canEdit)add("Choose what to import")
                        }
                        if(row.optBoolean("enabled") && row.optString("mode")=="direct" &&
                            row.getString("kind") in (directCatalogKinds+setOf("plex","jellyfin","emby"))) {
                            add("Browse directly")
                            if(member.canEdit && row.getString("kind") in setOf("xtream","m3u"))add("Manage groups")
                            if(row.getString("kind") in directCatalogKinds)add("Refresh on this device")
                        }
                        if(member.canImport && row.optString("mode")!="direct" && row.optBoolean("personal") && managedProviders.any { it.kind==row.optString("kind") && it.indexed })add("Refresh now")
                        if(member.canEdit)add(if(row.optBoolean("enabled"))"Disable" else "Enable")
                        if(member.canImport && row.optBoolean("personal")){add("Replace credentials");add("Remove connection")}
                    }
                    val path = when {
                        managedProviders.any { it.metadata && it.kind == row.getString("kind") } -> "Server only"
                        row.getString("mode") == "api" -> "Server-managed · Server catalog, direct video"
                        row.getString("mode") == "direct" -> "Direct · Device loads catalog and video"
                        else -> "Full proxy · Server handles catalog and video"
                    }
                    AlertDialog.Builder(context).setTitle(row.getString("label")+"\n"+path).setItems(actions.toTypedArray()){_,i->
                        if(actions[i]=="Browse catalogs") {
                            val busy=AlertDialog.Builder(context).setMessage("Checking catalogs…").setNegativeButton("Close",null).present()
                            model.addonOptions(row) { addon ->
                                if(!busy.isShowing)return@addonOptions
                                if(addon==null)busy.setMessage("Could not read the addon")
                                else if(addon.catalogs.isEmpty())busy.setMessage("No catalogs available for this profile")
                                else AlertDialog.Builder(context).setTitle(addon.name)
                                    .setItems(addon.catalogs.map { it.name+" · "+it.type }.toTypedArray()) { _,index ->
                                        val scope=model.recordingScope() ?: return@setItems
                                        model.openAddonShelf(AddonBrowser(member,scope,listOf(Installation(addon)),
                                            source=addon,catalog=addon.catalogs[index],service=addon.service))
                                    }.setNegativeButton("Close",null).present()
                            }
                        }
                        else if(actions[i]=="Choose what to import") {
                            val busy=AlertDialog.Builder(context).setMessage("Checking addon…").setNegativeButton("Close",null).present()
                            model.addonOptions(row){ addon ->
                                if(busy.isShowing)if(addon==null)busy.setMessage("Could not read the addon") else {
                                    busy.dismiss()
                                    context.addonOptions(addon,row.strings("addonDisabled")) { hidden,_ ->
                                        model.hideAddon(addon,hidden){ ok->android.widget.Toast.makeText(context,if(ok)"Saved" else "Could not save",android.widget.Toast.LENGTH_SHORT).show() }
                                    }
                                }
                            }
                        }
                        else if(actions[i]=="Browse directly")model.browseDirect(row)
                        else if(actions[i]=="Manage groups"){
                            val busy=AlertDialog.Builder(context).setMessage("Loading groups…").setNegativeButton("Close",null).present()
                            model.directGroups(row){result->
                                if(busy.isShowing)if(result==null)busy.setMessage("Could not load groups")else{
                                    busy.dismiss()
                                    groupEditor(design,result.first,model,result.second){present()}
                                }
                            }
                        }
                        else if(actions[i]=="Refresh on this device")model.browseDirect(row,true)
                        else if(actions[i]=="Remove connection") {
                            AlertDialog.Builder(context).setMessage("Remove this connection and its indexed titles?")
                                .setPositiveButton("Remove"){_,_->model.services(row.getInt("id"),"remove",row){connections(design,member,metadataOnly)}}
                                .setNegativeButton("Cancel",null).present()
                        } else if(actions[i]=="Replace credentials")editor.replace(row)
                        else{
                            val busy=AlertDialog.Builder(context).setMessage("Contacting server…").setNegativeButton("Close",null).present()
                            model.services(row.getInt("id"),if(i==0)"test" else if(actions[i]=="Refresh now")"refresh" else "enabled",org.json.JSONObject().put("enabled",!row.optBoolean("enabled"))){result->
                                if(busy.isShowing)if(result==null)busy.setMessage("Connection unavailable") else if(i==0)busy.setMessage("Endpoint reachable")else {busy.dismiss();connections(design,member,metadataOnly)}
                            }
                        }
                    }.present()
                }
            }.setNegativeButton("Close",null).present()
        }
    }

    private fun syncDialog() {
        val dialog=AlertDialog.Builder(context).setTitle("Synchronization").setMessage(model.syncStatus.value)
            .setPositiveButton("Sync now",null)
            .setNegativeButton("Close",null).present()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.setMessage("Syncing…")
            model.syncNow()
        }
        fun check() {
            if(dialog.isShowing) {
                dialog.setMessage(model.syncStatus.value)
                dialog.window?.decorView?.postDelayed({ check() },750)
            }
        }
        check()
    }

    private fun chooseTheme(member: Member, device: Boolean = false) {
        val dialog = AlertDialog.Builder(context).setTitle(R.string.appearance)
        if (member.managed) {
            dialog.setIcon(android.R.drawable.ic_lock_lock).setMessage(R.string.locked)
        } else {
            val labels = context.resources.getStringArray(R.array.themes)
            val base = member.groupTheme ?: member.defaultTheme
            val fallback = if (device) member.preferredTheme ?: base else base
            val inherited = labels.getOrNull(themes.indexOf(fallback))
            val description = when {
                device -> R.string.account_default
                member.groupTheme != null -> R.string.group_default
                else -> R.string.server_default
            }
            val options = if (inherited == null) labels
                else labels + context.getString(description, inherited)
            val preference = if (device) member.deviceTheme else member.preferredTheme
            val selected = when {
                inherited == null -> themes.indexOf(member.theme)
                preference == null -> themes.size
                else -> themes.indexOf(preference)
            }
            if (member.supportsDeviceTheme) {
                dialog.setTitle(if (device) R.string.this_device else R.string.my_account)
                dialog.setNeutralButton(if (device) R.string.my_account else R.string.this_device) { _, _ ->
                    chooseTheme(member, !device)
                }
            }
            dialog.setSingleChoiceItems(options, selected) { view, index ->
                view.dismiss()
                model.theme(themes.getOrNull(index), device)
            }
        }
        dialog.setNegativeButton(android.R.string.cancel, null).present()
    }

    private fun rename(device: Device) {
        val field = ui.input(R.string.device_name, limit = 48).apply {
            setText(device.name)
            selectAll()
        }
        AlertDialog.Builder(context)
            .setTitle(device.label(context))
            .setMessage(R.string.name_help)
            .setView(field)
            .setPositiveButton(R.string.save_name, null)
            .setNegativeButton(android.R.string.cancel, null)
            .present()
        val dialog = requireNotNull(activeDialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = field.text.toString().trim().ifEmpty { null }
            if (name != null && !name.matches(Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N} ._'()-]*"""))) {
                field.error = string(R.string.invalid_name)
            } else {
                field.submitForm(model, dialog) { model.renameDevice(device, name) }
            }
        }
        dialog.editFields(field)
    }

    fun devices(state: Screen.Devices, design: Design) =
        deviceList(design, state, model::devicesBack, model::devices, model::issueCode,
            { model.reviewOthers(state) }, { model.signOutOthers(state) }) { device ->
            val title = device.label(context)
            fun confirm(action: DeviceAction) {
                val stop = action == DeviceAction.STOP
                AlertDialog.Builder(context).setTitle(title)
                    .setMessage(context.getString(if (stop) R.string.stop_prompt else R.string.revoke_prompt, device.id))
                    .setPositiveButton(if (stop) R.string.stop_players else R.string.logout) { _, _ ->
                        model.changeDevice(device, action)
                    }
                    .setNegativeButton(android.R.string.cancel, null).present()
            }
            val dialog = AlertDialog.Builder(context).setTitle(title)
                .setView(design.button(string(R.string.rename_device)) { rename(device) })
                .setMessage(device.description + "\n" + context.getString(R.string.players, device.activePlaybacks))
                .setNegativeButton(android.R.string.cancel, null)
            if (device.activePlaybacks > 0) {
                dialog.setPositiveButton(R.string.stop_players) { _, _ -> confirm(DeviceAction.STOP) }
            }
            if (!device.current) {
                dialog.setNeutralButton(R.string.logout) { _, _ -> confirm(DeviceAction.REVOKE) }
            }
            dialog.present()
        }

    private fun importPlaylist(member: Member, origin: String?) {
        if (member.canImport) {
            AlertDialog.Builder(context)
                .setMessage(if (origin == null) string(R.string.local_notice) else context.getString(R.string.import_notice, origin))
                .setPositiveButton(R.string.choose) { _, _ -> pick(null) }
                .setNeutralButton(R.string.playlists) { _, _ -> model.playlists() }
                .setNegativeButton(android.R.string.cancel, null).present()
        } else {
            AlertDialog.Builder(context).setIcon(android.R.drawable.ic_lock_lock)
                .setMessage(R.string.denied).setPositiveButton(android.R.string.ok, null).present()
        }
    }

    fun playlists(state: Screen.Playlists, design: Design) =
        playlistView(design, state, model::reload, { remote -> playlistForm(state, null, remote) },
            { providerLogin() }, { portalLogin() }, { model.editPlaylistOrder() },
            { importPlaylist(state.member,state.origin) }) { row ->
            val options = buildList {
                if(row.connection!=null){
                    if(state.member.canEdit)add(R.string.manage_sections)
                    if(row.enabled)add(R.string.browse_titles)
                    add(R.string.server_connections)
                    return@buildList
                }
                if (row.linked) add(R.string.refresh)
                if (!row.quick) add(R.string.manage_sections)
                if (row.linked) add(R.string.edit_parts)
                if (!row.radioOnly && row.guideRefresh != null) add(R.string.refresh_guide)
                if (row.enabled) {
                    add(R.string.browse_titles)
                }
                if (row.xtream || row.portal) add(R.string.browse_provider)
                if (!row.radioOnly) add(R.string.import_guide)
                if (row.linked && (row.enabled || row.refresh.hours > 0)) add(R.string.auto_playlist)
                if (row.guideRefresh != null && (row.enabled && !row.radioOnly || row.guideRefresh.hours > 0)) add(R.string.auto_guide)
                if (state.visibleRows.size > 1) add(R.string.move_playlist)
                if(state.origin==null)add(R.string.replace_url)
                add(R.string.replace_file)
                add(R.string.playlist_rename)
                add(if (row.enabled) R.string.playlist_disable else R.string.playlist_enable)
                add(R.string.playlist_remove)
            }
            AlertDialog.Builder(context).setTitle(row.name)
                .setItems(options.map(::string).toTypedArray()) { _, position ->
                    when (options[position]) {
                        R.string.server_connections -> connections(design,state.member)
                        R.string.manage_sections -> groupEditor(design,row,model) { present() }
                        R.string.edit_parts -> {
                            val parts=ContentPicker(design,if(row.portal) 1 else row.parts)
                            AlertDialog.Builder(context).setTitle("Import complete playlist")
                                .setView(design.scroll(design.column().apply {
                                    setPadding(design.dp(20),0,design.dp(20),0)
                                    if (!row.portal) addView(parts.body)
                                    addView(design.text("Refresh this source with all groups in the selected sections. Unchecked sections will be removed.",14))
                                })).setPositiveButton(R.string.refresh) { _,_ ->
                                    if (parts.mask!=0) model.changeParts(row,parts.mask)
                                }.setNegativeButton(android.R.string.cancel,null).present()
                        }
                        R.string.browse_titles -> if (row.parts.includes("live") && !row.radioOnly)
                            model.openGuide(row) else model.openPlaylist(row)
                        R.string.browse_provider -> model.testProvider(saved = row)
                        R.string.move_playlist -> model.editPlaylistOrder(row)
                        R.string.playlist_rename -> playlistForm(state, row, null)
                        R.string.import_guide -> guideForm(state, row)
                        R.string.auto_playlist, R.string.auto_guide ->
                            refreshForm(state, row, options[position] == R.string.auto_guide)
                        R.string.refresh_guide -> AlertDialog.Builder(context)
                            .setTitle(R.string.refresh_guide).setMessage(destination(state))
                            .setPositiveButton(R.string.refresh) { _, _ ->
                                model.publishPlaylist(PlaylistTarget(row.name, row, guide = true))
                            }.setNegativeButton(android.R.string.cancel, null).present()
                        R.string.replace_url -> playlistForm(state, row, true)
                        R.string.replace_file -> playlistForm(state, row, false)
                        R.string.playlist_remove -> AlertDialog.Builder(context)
                            .setMessage(context.getString(R.string.remove_prompt, row.name))
                            .setPositiveButton(R.string.playlist_remove) { _, _ ->
                                model.changePlaylist(row, null, false)
                            }.setNegativeButton(android.R.string.cancel, null).present()
                        R.string.refresh -> AlertDialog.Builder(context)
                            .setMessage(context.getString(R.string.replace_prompt, row.name) + "\n\n" + destination(state))
                            .setPositiveButton(R.string.refresh) { _, _ ->
                                model.publishPlaylist(PlaylistTarget(row.name, row))
                            }.setNegativeButton(android.R.string.cancel, null).present()
                        else -> model.changePlaylist(row, row.name, !row.enabled)
                    }
                }.setNegativeButton(android.R.string.cancel, null).present()
        }

    private fun refreshForm(state: Screen.Playlists, row: Playlist, xml: Boolean) = with(ui) {
        val status = if (xml) requireNotNull(row.guideRefresh) else row.refresh
        val title = string(if (xml) R.string.auto_guide else R.string.auto_playlist)
        val heading = column().apply {
            if(!row.enabled)setPadding(dp(22), dp(14), dp(22), dp(4))
            addView(text(row.name + "  ·  " + (state.origin ?: string(R.string.local_device)), 14))
            val help = string(R.string.auto_info) + if (xml) "" else " " + string(R.string.auto_warning)
            addView(text(help, 14))
            if (status.hours > 0) addView(text(refreshDetail(status, row.enabled), 14).apply { setTextColor(accent) })
        }
        if (row.enabled) {
            val editor = ScheduleEditor(ui,title,status.hours,status.schedule)
            editor.edit(heading,{ it.present() }) {
                model.scheduleRefresh(row,xml,editor.interval,editor.schedule)
            }
        } else AlertDialog.Builder(context).setTitle(title).setView(scroll(heading))
            .setPositiveButton("Turn off") { _,_ -> model.scheduleRefresh(row,xml,0) }
            .setNegativeButton(android.R.string.cancel,null).present()
    }

    private fun guideForm(state: Screen.Playlists, row: Playlist) = with(ui) {
        val link = input(R.string.guide_url, SECRET, 8192)
        val keep = android.widget.CheckBox(context).apply {
            setText(R.string.keep_unmatched)
            setTextColor(textColor)
            background = control()
            minHeight = dp(48)
        }
        fun target() = PlaylistTarget(row.name, row, guide = true, keepUnmatched = keep.isChecked)
        val body = column().apply {
            setPadding(dp(20), dp(12), dp(20), dp(6))
            addView(text(context.getString(R.string.guide_help, row.name), 14))
            state.origin?.let { stack(text(context.getString(R.string.guide_destination, it), 14)) }
            if(state.origin==null)stack(link)
            stack(keep)
            stack(button(string(R.string.choose)) {
                fileField = link.takeIf { it.isAttachedToWindow }
                pick(target())
            })
        }
        AlertDialog.Builder(context).setTitle(R.string.import_guide).setView(scroll(body))
            .apply { if(state.origin==null)setPositiveButton(R.string.guide_link, null) }
            .setNegativeButton(android.R.string.cancel, null).present()
        if(state.origin!=null)return
        val dialog = requireNotNull(activeDialog)
        dialog.editFields(link, start = null)
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = try { playlistUrl(link.text.toString()) }
                catch (_: Exception) {
                    link.error = string(R.string.playlist_link_error)
                    return@setOnClickListener
                }
            val playlist=target()
            context.confirmHttp(value) {
                submitProvider(dialog,body) { model.importUrl(playlist,value) }
            }
        }
    }

    private fun submitProvider(dialog:AlertDialog,body:LinearLayout,connect:suspend ()->Unit) {
        body.hideKeyboard()
        val submit=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val fields=body.descendants.filter { it is android.widget.EditText || it is android.widget.Button }.toList()
        val message=body.findViewWithTag<TextView>("provider-status") ?: ui.text("",14,true).apply {
            tag="provider-status"
            accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
            body.addView(this)
        }
        message.setText(R.string.working)
        message.requestRectangleOnScreen(android.graphics.Rect(0,0,message.width,message.height))
        fields.forEach { it.isEnabled=false }
        submit.isEnabled=false
        val scope=MainScope()
        dialog.setOnDismissListener { scope.cancel() }
        scope.launch {
            try {
                connect()
                dialog.dismiss()
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) {
                fields.forEach { it.isEnabled=true }
                submit.isEnabled=true
                message.setText(when(e) {
                    is ProviderExpired -> R.string.provider_expired
                    is ProviderDenied -> R.string.provider_denied
                    is InvalidPlaylist -> R.string.invalid_playlist
                    is ServerError -> if(e.status==403) R.string.denied else R.string.source_failed
                    else -> R.string.provider_error
                })
                message.post { message.requestRectangleOnScreen(android.graphics.Rect(0,0,message.width,message.height)) }
                submit.requestFocus()
            }
        }
    }

    private fun portalLogin() = with(ui) {
        val endpoint = input(R.string.portal_endpoint, URL_TYPE, 1024)
        val mac = input(R.string.portal_device, SECRET, 17)
        val body = column().apply {
            setPadding(dp(20), dp(12), dp(20), dp(6))
            addView(text(string(R.string.portal_help), 14))
            stack(endpoint)
            stack(mac)
        }
        AlertDialog.Builder(context).setTitle(R.string.portal).setView(scroll(body))
            .setPositiveButton(R.string.test_provider, null)
            .setNegativeButton(android.R.string.cancel, null).present()
        val dialog = requireNotNull(activeDialog)
        dialog.editFields(endpoint, mac)
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val address = try { portalEndpoint(endpoint.text.toString()) }
                catch (_: Exception) {
                    endpoint.error = string(R.string.portal_address_error)
                    return@setOnClickListener
                }
            val account = try { Portal(address, mac.text.toString()) }
                catch (_: Exception) {
                    mac.error = string(R.string.portal_device_error)
                    return@setOnClickListener
                }
            context.confirmHttp(address) { submitProvider(dialog, body) { model.connectProvider(account) } }
        }
    }

    private fun providerLogin() = with(ui) {
        val server = input(R.string.xtream_server, URL_TYPE, 1024)
        val user = input(R.string.username, limit = 256)
        val password = input(R.string.password, SECRET, 256)
        val body = column().apply {
            setPadding(dp(20), dp(12), dp(20), dp(6))
            stack(text(string(R.string.provider_login_help), 14), 0)
            stack(server)
            stack(user)
            stack(password)
        }
        AlertDialog.Builder(context).setTitle(R.string.xtream).setView(scroll(body))
            .setPositiveButton(R.string.test_provider, null)
            .setNegativeButton(android.R.string.cancel, null).present()
        val dialog = requireNotNull(activeDialog)
        dialog.editFields(server, user, password)
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val origin = try { serverOrigin(server.text.toString()) }
                catch (_: Exception) {
                    server.error = string(R.string.invalid_server)
                    return@setOnClickListener
                }
            val account = try { Xtream(origin, user.text.toString().trim(), password.text.toString()) }
                catch (_: Exception) {
                    password.error = string(R.string.credentials_error)
                    return@setOnClickListener
                }
            context.confirmHttp(origin) { submitProvider(dialog, body) { model.connectProvider(account) } }
        }
    }

    fun connecting() = with(ui) {
        scroll(column().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(brand())
            stack(text(string(R.string.provider_loading)))
            stack(button(string(android.R.string.cancel), click = model::providerBack))
        })
    }

    fun provider(state: Screen.Provider, design: Design) =
        providerView(design, state, model) { choice ->
            val name = ui.input(R.string.playlist_name, limit = 48)
            val suffix = when (choice.kind) {
                Catalog.SEASON -> " " + choice.display(context)
                Catalog.RADIO -> " " + string(R.string.radio)
                else -> ""
            }
            val cleaned = choice.name.replace(Regex("""[^\p{L}\p{M}\p{N} ._'()-]"""), " ")
                .dropWhile { !it.isLetterOrDigit() }.ifBlank { string(R.string.xtream) }
            val suggested = cleaned.take(48 - suffix.length) + suffix
            name.setText(suggested)
            val warning = when {
                state.lists.origin == null -> string(R.string.provider_local)
                state.portal -> context.getString(R.string.portal_shared, state.lists.origin)
                else -> context.getString(R.string.provider_shared, state.lists.origin)
            }
            AlertDialog.Builder(context)
                .setTitle(if (choice.kind == Catalog.SEASON) R.string.import_season else R.string.import_category)
                .setView(ui.scroll(ui.column().apply {
                    setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8))
                    if (choice.kind == Catalog.RADIO) addView(ui.text(string(R.string.radio_import), 14))
                    addView(ui.text(warning, 14))
                    addView(name)
                }))
                .setPositiveButton(R.string.import_provider, null)
                .setNegativeButton(android.R.string.cancel, null).present()
            val dialog = requireNotNull(activeDialog)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = name.text.toString().trim()
                if (playlistName.matches(value)) {
                    name.submitForm(model, dialog) { model.addSelection(choice, value) }
                } else name.error = string(R.string.invalid_name)
            }
        }

    private fun destination(state: Screen.Playlists) = state.origin?.let {
        context.getString(R.string.server_destination, it)
    } ?: string(R.string.local_destination)

    private fun playlistForm(state: Screen.Playlists, row: Playlist?, remote: Boolean?) = with(ui) {
        val rename = remote == null
        val name = input(R.string.playlist_name, limit = 48).apply { setText(row?.name.orEmpty()) }
        val link = input(R.string.playlist_link, SECRET, 8192)
        val parts = ContentPicker(ui,row?.parts ?: 15)
        val body = column().apply {
            setPadding(dp(20), dp(12), dp(20), dp(6))
            if (rename || row == null) stack(name, 0)
            if (remote == true) {
                stack(link)
                stack(text(string(R.string.url_notice), 14))
            }
            if (!rename) {
                stack(parts.body)
                if (row != null) stack(text(context.getString(R.string.replace_prompt, row.name), 14))
                stack(text(destination(state), 14))
            }
        }
        val action = when (remote) {
            null -> R.string.save_name
            true -> R.string.import_m3u
            false -> R.string.choose
        }
        AlertDialog.Builder(context).setTitle(if (rename) R.string.playlist_rename else R.string.playlists)
            .setView(scroll(body)).setPositiveButton(action, null)
            .setNegativeButton(android.R.string.cancel, null).present()
        val dialog = requireNotNull(activeDialog)
        if (rename) name.setSelectAllOnFocus(true)
        when {
            remote == true && row == null -> dialog.editFields(name, link, submit = false)
            remote == true -> dialog.editFields(link, submit = false)
            rename || row == null -> dialog.editFields(name, submit = rename)
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val label = name.text.toString().trim()
            if (!playlistName.matches(label)) {
                name.error = string(R.string.invalid_name)
                return@setOnClickListener
            }
            val value = if (remote == true) try { playlistUrl(link.text.toString()) }
                catch (_: Exception) {
                    link.error = string(R.string.playlist_link_error)
                    return@setOnClickListener
                } else null
            val target = PlaylistTarget(label,row,parts=parts.mask)
            if(value!=null) {
                dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                context.confirmHttp(value) {
                    submitProvider(dialog,body) { model.importUrl(target,value) }
                }
                return@setOnClickListener
            }
            if (row != null && rename) name.submitForm(model, dialog) {
                model.changePlaylist(row, label, row.enabled)
            } else {
                fileField = name.takeIf { it.isAttachedToWindow }
                pick(target)
            }
        }
    }

    private fun titleActions(item: Title, design: Design) {
        val content = titleDetails(design, item, model, ::dismissDialog, chooseSubtitle = chooseSubtitle)
        AlertDialog.Builder(context).setView(content).present()
        activeDialog?.window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
    }

    private fun cancel(entry: Reminder) {
        Reminders.remove(context, entry.id)
        android.widget.Toast.makeText(context, R.string.reminder_cancelled, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun reminders(state: Screen.Timeline) {
        val rows = Reminders.list(context, model.scope(state.member))
        val dialog = AlertDialog.Builder(context).setTitle(R.string.reminders)
            .setNegativeButton(R.string.back, null)
        if (rows.isEmpty()) dialog.setMessage(R.string.reminder_empty)
        else {
            val labels = rows.map { "${it.show.title}  ·  ${it.station}\n${programmeRange(context, it.show)}" }
            dialog.setItems(labels.toTypedArray()) { _, index ->
                val row = rows[index]
                AlertDialog.Builder(context).setTitle(row.show.title)
                    .setMessage("${row.station}\n${programmeRange(context, row.show)}")
                    .setPositiveButton(R.string.reminder_open) { _, _ -> model.openReminder(row.id) }
                    .setNeutralButton(R.string.reminder_cancel) { _, _ -> cancel(row) }
                    .setNegativeButton(R.string.back, null).present()
            }
        }
        dialog.present()
    }

    private fun reminderAction(state: Screen.Timeline, item: Title, time: Long): Pair<Int, () -> Unit>? {
        val show = item.programmeAt(time) ?: return null
        val scope = model.scope(state.member)
        val saved = Reminders.list(context, scope).firstOrNull { it.matches(item, time) }
        if (saved != null) return R.string.reminder_cancel to { cancel(saved) }
        if (show.start <= System.currentTimeMillis() / 1000) return null
        return R.string.reminder_set to {
            schedule(Reminder(scope, state.position.playlist, item.id, item.title, show.copy(description = "")))
        }
    }

    fun channelGroups(state: Screen.ChannelGroups, design: Design) =
        channelGroupsView(design, state, model::leaveChannelGroups, { groupNameDialog(state, design, null) }) { group ->
            if (state.item != null) model.selectChannelGroup(group)
            else {
                val actions = listOf(R.string.show_group, R.string.playlist_rename, R.string.playlist_remove)
                AlertDialog.Builder(context).setTitle(group.name)
                    .setItems(actions.map(::string).toTypedArray()) { _, index ->
                        when (actions[index]) {
                            R.string.show_group -> model.selectChannelGroup(group)
                            R.string.playlist_rename -> groupNameDialog(state, design, group)
                            R.string.playlist_remove -> AlertDialog.Builder(context)
                                .setMessage(context.getString(R.string.delete_group, group.name))
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(R.string.playlist_remove) { _, _ ->
                                    model.saveChannelGroup(group, null)
                                }.present()
                        }
                    }.setNegativeButton(android.R.string.cancel, null).present()
            }
        }

    private fun groupNameDialog(state: Screen.ChannelGroups, design: Design, group: ChannelGroup?) {
        val field = design.input(R.string.group_name, limit = 48).apply {
            setText(group?.name)
            selectAll()
        }
        AlertDialog.Builder(context).setTitle(if (group == null) R.string.create_group else R.string.playlist_rename)
            .setView(field)
            .setPositiveButton(R.string.guide_save, null)
            .setNegativeButton(android.R.string.cancel, null).present()
        val dialog = requireNotNull(activeDialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = field.text.toString().trim()
            when {
                !playlistName.matches(name) -> field.error = string(R.string.invalid_name)
                state.rows.any { it.id != group?.id && it.name == name } -> field.error = string(R.string.group_exists)
                else -> {
                    if (name == group?.name) dialog.dismiss()
                    else field.submitForm(model, dialog) { model.saveChannelGroup(group, name) }
                }
            }
        }
        dialog.editFields(field)
    }

    fun timeline(state: Screen.Timeline, design: Design) =
        timelineView(design, state, model, { reminders(state) }, { days, select ->
            AlertDialog.Builder(context).setTitle(R.string.guide_day)
                .setSingleChoiceItems(days, days.size / 2) { dialog, index ->
                    dialog.dismiss()
                    select(index)
                }.present()
        }) { item, time ->
            val content = titleDetails(design, item, model, ::dismissDialog, time,
                editGuide = state.position.playlist != null && state.member.canImport,
                hide = {
                    val options = arrayOf(string(R.string.hide_channel),
                        context.getString(R.string.hide_group, groupName(context, item.group)))
                    AlertDialog.Builder(context).setTitle(R.string.hide_scope)
                        .setItems(options) { _, choice -> model.hideChannel(item, choice == 1) }
                        .setNegativeButton(android.R.string.cancel, null).present()
                },
                reminder = reminderAction(state, item, time),
                record = {
                    record(design, item, item.programmeAt(time), state.position.playlist)
                })
            AlertDialog.Builder(context).setView(content).present()
        }

    fun showRecordings(design:Design)=recordings(design).list()

    private fun recordings(design: Design) = RecordingDialogs(design, model) { it.present() }

    fun record(design: Design, item: Title, show: Programme? = null, playlist: Int? = null,
               playing: Screen.Playing? = null, manual: Boolean = false) {
        recordings(design).record(item, show, playlist, playing, manual)
    }

    fun folders(state: Screen.Folders, design: Design, choose: () -> Unit) =
        folderView(design, state, model, choose) { present() }

    fun debrid(state: Screen.Debrid, design: Design) = debridView(design, state, model) { present() }

    fun addons(state: Screen.Addons, design: Design) = addonView(design, state, model) { present() }

    fun servers(state: Screen.Servers, design: Design) = serverView(design, state, model) { present() }

    fun home(state: Screen.Home, design: Design):View {
        if (state.settingsPage == null) {
            val view = homeView(design, state, model, { titleActions(it, design) }, { recordings(design).list() }) { model.settings("") }
            model.previewDetails?.let { target ->
                view.post {
                    if (view.isAttachedToWindow && model.screen.value === state && model.previewDetails === target) {
                        model.previewDetails = null
                        when (target) {
                            is TvTarget.Legacy -> titleActions(target.title,design)
                            is TvTarget.Saved -> model.openCard(target.card)
                            is TvTarget.Catalog -> Unit
                        }
                    }
                }
            }
            return view
        }
        val member=state.member
        return settingsPage(design,state,model) { choice ->
                    val editor=CustomizationEditor(design,model,state){ it.present() }
                    when (choice) {
                        R.string.performance_profile -> {
                            val options=arrayOf("Automatic","Low memory","Balanced","High performance")
                            val locked=model.custom.locks(model.uiScope).has("performance")
                            val dialog=AlertDialog.Builder(context).setTitle(R.string.performance_profile)
                            if (locked) dialog.setMessage("Managed by your administrator")
                            else dialog.setSingleChoiceItems(options,options.indexOf(model.style.optString("performance","Automatic"))) { window,index ->
                                model.customize(org.json.JSONObject().put("performance",options[index]),listOf("performance"))
                                window.dismiss()
                            }
                            dialog.setNegativeButton(android.R.string.cancel,null).present()
                        }
                        R.string.app_updates -> (context as? MainActivity)?.showUpdates()
                        R.string.about_nuvora -> (context as? MainActivity)?.showAbout()
                        SERVICES -> connections(design,member)
                        R.string.title_provider -> {
                            val prefs=model.sourcePreferences(recordingScope(state.origin,member))
                            val waiting=AlertDialog.Builder(context).setMessage("Checking metadata providers…")
                                .setNegativeButton(android.R.string.cancel,null).present()
                            model.titleProviders { providers ->
                                if(waiting.isShowing) {
                                    val selected=providers.indexOfFirst { it.first==prefs.metadata }
                                    AlertDialog.Builder(context).setTitle(R.string.title_provider)
                                        .setSingleChoiceItems(providers.map { it.second }.toTypedArray(),selected) { dialog,index ->
                                            prefs.metadata=providers[index].first
                                            dialog.dismiss()
                                        }.setNegativeButton(android.R.string.cancel,null).present()
                                }
                            }
                        }
                        MANAGED_METADATA -> connections(design,member,true)
                        SWITCH_PROFILE -> model.switchProfiles()
                        EDIT_PROFILE -> profileForm(design,member.profileName)
                        DELETE_PROFILE -> {
                            val scope=model.uiScope
                            if(model.recordings.list(scope).isNotEmpty()) {
                                AlertDialog.Builder(context).setTitle("Recordings and schedules")
                                    .setMessage("Remove this profile’s recordings and schedules in Settings before deleting the profile.")
                                    .setPositiveButton("Close",null).present()
                            } else AlertDialog.Builder(context).setTitle("Delete ${member.profileName ?: member.name}?")
                                .setMessage("Permanently delete this offline profile, its saved connections, settings, history, lists and backups in app storage? Original media and backups in a chosen folder are kept.")
                                .setNegativeButton("Cancel",null)
                                .setPositiveButton("Delete profile"){_,_->model.deleteLocalProfile(scope)}.present()
                        }
                        R.string.custom_style -> editor.appearance()
                        R.string.custom_background -> editor.menu("Background · This device",listOf("Choose image","Remove image")) { index->
                            (context as? MainActivity)?.chooseBackground(index==1)
                        }
                        R.string.custom_home -> editor.homeRows()
                        R.string.custom_nav -> editor.navigation()
                        R.string.custom_live -> editor.guide()
                        R.string.custom_remote -> editor.remoteEditor()
                        R.string.sync_settings -> syncDialog()
                        R.string.playlists -> model.playlists()
                        R.string.devices -> model.devices()
                        R.string.appearance -> chooseTheme(member)
                        R.string.folders -> model.openFolders()
                        R.string.unified -> model.openUnified()
                        R.string.metadata_settings -> model.metadataMenu()
                        R.string.debrid -> model.openDebrid()
                        R.string.addons -> model.openAddons()
                        R.string.media_servers -> model.mediaServers()
                        R.string.recordings -> recordings(design).list()
                        R.string.tv_channels -> if (context is MainActivity)
                            design.tvSettings(state, model, context::offerChannel) { it.present() }
                        R.string.auto_sources -> design.sourceSettings(state, model) { it.present() }
                        R.string.track_defaults -> {
                            val scope = libraryScope(state.origin, member)
                            val preferences = model.trackPreferences
                            trackDefaultsDialog(design, preferences.read(scope), { it.present() },preferences.locks(scope).keys().asSequence().toSet()) {
                                model.saveTracks(scope, it)
                            }
                        }
                        R.string.local_backups -> backupDialogs(context,model) { it.present() }
                        R.string.clear_history -> confirmClearHistory()
                        R.string.exit_local -> model.exitLocal()
                        R.string.logout -> confirmLogout()
                    }
        }
    }

    private fun profileForm(design:Design,existing:String?=null)=with(design){
        val name=input(R.string.device_name,limit=48).apply { hint="Profile name";setText(existing.orEmpty()) }
        val pin=input(R.string.password,InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,6).apply { hint=if(existing==null)"Optional PIN" else "New PIN (blank keeps current)" }
        val form=column().apply { setPadding(dp(18),0,dp(18),0);stack(name);stack(pin) }
        val dialog=AlertDialog.Builder(context).setTitle(if(existing==null)"Add profile" else "Edit profile").setView(form)
            .setPositiveButton("Save",null).setNegativeButton("Cancel",null).apply {
                if(existing!=null)setNeutralButton("Remove PIN"){_,_->model.saveLocalProfile(existing,"",true)}
            }.present()
        dialog.editFields(name, pin)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value=pin.text.toString()
            if(name.text.isBlank())name.error="Enter a name"
            else if(value.isNotEmpty()&&!value.matches(Regex("[0-9]{4,6}")))pin.error="Use 4 to 6 digits"
            else name.submitForm(model,dialog) { model.saveLocalProfile(name.text.toString(),value.ifEmpty { null },existing!=null) }
        }
    }

    fun profiles(state: Screen.Profiles, design: Design): View {
        fun select(viewer: Viewer) {
            if (!viewer.protected) model.selectViewer(state, viewer, "")
            else with(design) {
                val pin = input(R.string.password, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6).apply {
                    hint = "PIN"
                    imeOptions = EditorInfo.IME_ACTION_DONE
                }
                val form = column().apply {
                    setPadding(dp(20),dp(10),dp(20),dp(6))
                    addView(pin, MATCH, WRAP)
                }
                val prompt = AlertDialog.Builder(context).setTitle(viewer.name).setView(form)
                    .setPositiveButton("Unlock", null)
                    .setNegativeButton("Cancel") { _, _ -> model.cancelPreview(state) }
                    .setOnCancelListener { model.cancelPreview(state) }.present()
                prompt.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                val unlock = prompt.getButton(AlertDialog.BUTTON_POSITIVE)
                unlock.setOnClickListener {
                    pin.submitForm(model, prompt) { model.selectViewer(state, viewer, pin.text.toString()) }
                }
                prompt.editFields(pin)
            }
        }
        val chooser = profileChooser(design,state,model::switchProfiles,model::leaveProfiles,{ profileForm(design) },::select)
        state.viewers.firstOrNull { it.id == state.requestedViewer && it.protected && state.error == null }?.let { target ->
            chooser.post {
                if (chooser.isAttachedToWindow && model.screen.value === state && !dialogOpen) select(target)
            }
        }
        return chooser
    }

    private fun confirmClearHistory() {
        AlertDialog.Builder(context).setMessage(R.string.clear_history_prompt)
            .setPositiveButton(R.string.clear_history) { _, _ -> model.clearHistory() }
            .setNegativeButton(android.R.string.cancel, null).present()
    }

    internal fun library(state: Screen.Library, design: Design): View = with(design) {
        val filter = state.filter
        val page = state.page
        val local = state.origin == null
        val base = context.resources.getStringArray(R.array.categories)
        val labels = if (local) base + string(R.string.history) else base
        val kinds = if (local) categories + "history" else categories
        val heading = text(state.playlistName ?: string(R.string.library), 18, true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val searchBox = input(R.string.search_hint, limit = 120).apply {
            setText(filter.query)
            setSelection(text.length)
            editorAction(EditorInfo.IME_ACTION_SEARCH) {
                submitForm(model) { model.search(filter.kind, text.toString()) }
            }
        }
        val controls = column().apply {
            stack(row().apply {
                if (state.playlistName != null) addView(button(string(R.string.back)) { model.libraryBack() })
                else addView(button(string(R.string.home)) { model.home() })
                flex(heading)
                if (local) addView(button(string(R.string.exit_local), click = model::exitLocal))
                else addView(button(string(R.string.logout)) { confirmLogout() })
            }, 0)
            val appearance = context.resources.getStringArray(R.array.themes)[themes.indexOf(state.member.theme).coerceAtLeast(0)]
            val account = button("${state.member.name}  ·  $appearance") { chooseTheme(state.member, state.member.deviceTheme != null) }.apply {
                if (state.member.managed) {
                    val lock = context.getDrawable(android.R.drawable.ic_lock_lock)?.mutate()
                    lock?.setTint(accent)
                    setCompoundDrawablesWithIntrinsicBounds(lock, null, null, null)
                    contentDescription = "$text · ${string(R.string.locked)}"
                }
            }
            stack(row().apply {
                flex(account)
                addView(if (local) button(string(R.string.history)) { model.search("history", "") }
                    else button(string(R.string.devices)) { model.devices() },
                    LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(6) })
            }, 4)
            fun showLimit(label: Int, limit: Int) {
                stack(text(context.getString(label, limit), 14).apply {
                    val lock = context.getDrawable(android.R.drawable.ic_lock_lock)?.mutate()
                    lock?.setTint(accent)
                    setCompoundDrawablesWithIntrinsicBounds(lock, null, null, null)
                }, 4)
            }
            state.member.deviceLimit?.let { showLimit(R.string.managed_limit, it) }
            state.member.playbackLimit?.let { showLimit(R.string.managed_playback_limit, it) }
            stack(row().apply {
                flex(searchBox)
                flex(button(string(R.string.search), true) {
                    model.search(filter.kind, searchBox.text.toString())
                }, 0.45f, 6)
            })
            val category = button(labels[kinds.indexOf(filter.kind)]) {
                AlertDialog.Builder(context).setTitle(R.string.library)
                    .setSingleChoiceItems(labels, kinds.indexOf(filter.kind)) { dialog, index ->
                        dialog.dismiss()
                        model.search(kinds[index], searchBox.text.toString())
                    }.present()
            }
            stack(row().apply {
                flex(category)
                if (filter.kind == "liveHistory") {
                    flex(button(string(R.string.clear_live_history)) {
                        AlertDialog.Builder(context)
                            .setMessage(if (local) R.string.clear_live_local else R.string.clear_live_account)
                            .setPositiveButton(R.string.clear_live_history) { _, _ -> model.clearLiveHistory(state) }
                            .setNegativeButton(android.R.string.cancel, null).present()
                    }, gap = 6)
                } else flex(button(string(R.string.import_m3u)) {
                    importPlaylist(state.member, state.origin)
                }, gap = 6)
            })
        }
        val empty = text("").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        fun emptyMessage() {
            val history = filter.kind == "liveHistory" && state.filter.query.isEmpty() && state.pageNumber == 1
            empty.setText(if (history) R.string.live_history_empty else R.string.empty)
        }
        emptyMessage()
        val list = ListView(context).apply {
            divider = Color.TRANSPARENT.toDrawable()
            dividerHeight = dp(6)
            selector = control(Color.TRANSPARENT)
            setDrawSelectorOnTop(true)
            cacheColorHint = Color.TRANSPARENT
            val titles = TitleAdapter(design, page.items, labels)
            adapter = titles
            doOnAttach {
                val scope=MainScope()
                doOnDetach { scope.cancel() }
                fun artwork(items:List<Title>) = scope.launch {
                    for ((id,url) in model.artwork(state,items,filter.playlist)) launch {
                        runCatching { downloadArtwork(url,160) }.getOrNull()?.let { image ->
                            titles.images[id]=image
                            titles.notifyDataSetChanged()
                        }
                    }
                }
                artwork(page.items)
                var filtering: kotlinx.coroutines.Job? = null
                searchBox.searchOnPause { query ->
                    filtering?.cancel()
                    if (query == state.filter.query) {
                        emptyMessage()
                        visibility = if (titles.items.isEmpty()) View.GONE else View.VISIBLE
                        empty.visibility = if (titles.items.isEmpty()) View.VISIBLE else View.GONE
                    } else filtering = scope.launch {
                        visibility = View.GONE
                        empty.visibility = View.VISIBLE
                        empty.setText(R.string.working)
                        try {
                            model.filterLibrary(state, query)
                            titles.items = state.page.items
                            titles.images.clear()
                            emptyMessage()
                            titles.notifyDataSetChanged()
                            setSelection(0)
                            artwork(titles.items)
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { empty.setText(R.string.search_unavailable) }
                    }
                }
                loadOnScroll({ state.page.next != null }) {
                    val current = state.filter
                    val cursor = requireNotNull(state.page.next)
                    val next = model.readMore(state) { it.library(current.copy(after=cursor)) }
                    if (state.filter !== current) return@loadOnScroll
                    state.pageStarts[titles.items.size] = cursor
                    titles.items = titles.items + next.items
                    state.page = next.copy(items=titles.items)
                    artwork(next.items)
                }
            }
            setOnItemLongClickListener { _, view, index, _ ->
                val item=titles.getItem(index)
                view.libraryTitleMenu(design,model,item) { titleActions(item,design) }
            }
            setOnItemClickListener { _, _, index, _ ->
                model.selection = index
                model.topRow = firstVisiblePosition
                model.topOffset = getChildAt(0)?.top ?: 0
                titleActions(titles.getItem(index), design)
            }
        }
        val results = column().apply {
            flex(empty)
            flex(list)
            list.emptyView = empty
        }
        if (page.items.isNotEmpty()) list.post {
            if (tv || !list.isInTouchMode) {
                if (tv && list.isInTouchMode) list.requestFocusFromTouch()
                else list.requestFocus()
                list.setSelection(model.selection.coerceAtMost(page.items.lastIndex))
            } else list.setSelectionFromTop(model.topRow.coerceAtMost(page.items.lastIndex), model.topOffset)
        }
        if (wide) row().apply {
            addView(scroll(controls), LinearLayout.LayoutParams(0, MATCH, 1f))
            addView(results, LinearLayout.LayoutParams(0, MATCH, 1.65f).apply { marginStart = dp(22) })
        } else column().apply {
            stack(controls, 0)
            flex(results, gap = 12)
        }
    }
}

// Update the visible rows at programme boundaries without rebuilding the controls,
// stealing D-pad focus or clearing a viewer’s unfinished search.
internal suspend fun followGuide(root: ViewGroup, model: LibraryModel, state: Screen.Library) {
    val list = root.descendants.filterIsInstance<ListView>().firstOrNull() ?: return
    val adapter = list.adapter as? TitleAdapter ?: return
    while (true) {
        val now = System.currentTimeMillis()
        val boundary = adapter.items.asSequence().flatMap { it.guide.asSequence() }
            .flatMap { sequenceOf(it.start * 1000, it.stop * 1000) }.filter { it > now }.minOrNull() ?: return
        delay((boundary - now + 250).coerceIn(1000L, 3_600_000L))
        if (System.currentTimeMillis() < boundary) continue
        // Each appended batch has its own cursor. Refresh only those crossing a boundary.
        val until = System.currentTimeMillis()
        val cursors = mutableSetOf<Int>()
        var cursor = state.filter.after
        adapter.items.forEachIndexed { index, item ->
            state.pageStarts[index]?.let { cursor = it }
            if (item.guide.any { it.start * 1000 in boundary..until || it.stop * 1000 in boundary..until })
                cursors.add(cursor)
        }
        val rows = model.updatedGuide(state, cursors.toList())?.associateBy { it.id }
        adapter.items = adapter.items.map { item ->
            rows?.get(item.id)?.let { item.copy(guide = it.guide) } ?: item
        }
        state.page = state.page.copy(items = adapter.items)
        adapter.notifyDataSetChanged()
    }
}

private class TitleAdapter(
    private val design: Design,
    var items: List<Title>,
    private val categoriesText: Array<String>
) : BaseAdapter() {
    val images=mutableMapOf<Int,android.graphics.Bitmap>()
    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = items[position].id.toLong()
    override fun hasStableIds() = true
    override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
        val row = recycled as? LinearLayout ?: design.titleRow().apply {
            repeat(2) {
                addView(design.text("", 14).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, design.dp(2), 0, design.dp(2))
                })
            }
        }
        val item = items[position]
        (row.getChildAt(0) as TextView).apply {
            text = if (item.favorite) "★  ${item.title}" else item.title
            compoundDrawablePadding = design.dp(8)
            val image=item.logo ?: images[item.id]
            val drawable=image?.toDrawable(context.resources)?.apply {
                val width=design.dp(if(item.canResume) 34 else 42)
                val height=(width.toFloat()*image.height/image.width).toInt().coerceIn(1,design.dp(56))
                setBounds(0,0,width,height)
            }
            setCompoundDrawablesRelative(drawable,null,null,null)
        }
        (row.getChildAt(1) as TextView).text = listOfNotNull(
            categoriesText.getOrNull(categories.indexOf(item.kind)),
            if (item.canResume && item.watched) design.context.getString(R.string.watched) else null,
            item.group.takeIf { it.isNotBlank() },
            if (item.canResume && item.seconds > 0) DateUtils.formatElapsedTime(item.seconds.toLong()) else null
        ).joinToString("  ·  ")
        val now = System.currentTimeMillis() / 1000
        val current = item.guide.lastOrNull { it.start <= now && now < it.stop }
        val next = item.guide.firstOrNull { it.start > now }
        for (i in 0..1) {
            val field = row.getChildAt(i + 2) as TextView
            val show = if (i == 0) current else next
            field.visibility = if (show != null || (item.kind == "live" && i == 0 && next == null))
                View.VISIBLE else View.GONE
            field.setTextColor(if (show != null && i == 0) design.accent else design.secondary)
            field.text = if (show == null) design.context.getString(R.string.guide_missing)
                else design.guideTime(show, now) + "   " + show.title
        }
        return row
    }
}
