package dev.nuvora.player

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import org.json.JSONObject

internal class ManagedEditor(
    private val context: Context,
    private val design: Design,
    private val model: LibraryModel,
    private val present: (AlertDialog.Builder) -> AlertDialog,
    private val done: () -> Unit
) {
    private fun choose(title: String, choices: List<String>, pick: (Int) -> Unit) {
        present(AlertDialog.Builder(context).setTitle(title).setItems(choices.toTypedArray()) { _, i -> pick(i) }
            .setNegativeButton("Cancel", null))
    }

    fun choose(metadataOnly: Boolean) {
        if (metadataOnly) {
            val providers = managedProviders.filter { it.metadata }
            choose("Add metadata provider", providers.map { it.label }) { setup(providers[it]) }
            return
        }
        val categories = managedProviders.map { it.category }.distinct()
        choose("Add profile connection", categories) { i ->
            val rows = managedProviders.filter { it.category == categories[i] }
            if (rows.size == 1) setup(rows.first())
            else choose(categories[i], rows.map { it.label }) { setup(rows[it]) }
        }
    }

    fun replace(row: JSONObject) {
        val provider = managedProviders.find { it.kind == row.getString("kind") }
        if (provider == null) {
            present(AlertDialog.Builder(context).setMessage("Update Nuvora to edit this provider.").setPositiveButton("Close",null))
        } else setup(provider, row)
    }

    private fun setup(provider: ManagedProvider, previous: JSONObject? = null) {
        fun start(method: ManagedSetup) {
            if (method.linkPlex) link { name, selection -> form(provider, method, previous, name, selection) }
            else form(provider, method, previous)
        }
        if (provider.setups.size == 1) start(provider.setups.first())
        else choose(provider.label, provider.setups.map { it.label }) { start(provider.setups[it]) }
    }

    private fun link(selected: (String, String) -> Unit) {
        val panel = present(AlertDialog.Builder(context).setTitle("Sign in with Plex")
            .setMessage("Requesting a link code…").setPositiveButton("Check for servers",null)
            .setNegativeButton("Cancel",null))
        panel.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val check = panel.getButton(AlertDialog.BUTTON_POSITIVE)
        check.isEnabled = false
        model.linkManagedPlex(null) { code ->
            if (!panel.isShowing) return@linkManagedPlex
            if (code == null) {
                panel.setMessage("Could not start Plex sign-in. Check the server and try again.")
                return@linkManagedPlex
            }
            val prompt = "Go to plex.tv/link and enter " + code.getString("code") + ". Approve Nuvora, then check for servers."
            panel.setMessage(prompt)
            check.isEnabled = true
            check.setOnClickListener {
                check.isEnabled = false
                panel.setMessage("Checking Plex…")
                model.linkManagedPlex(code.getString("ticket")) response@{ result ->
                    if (!panel.isShowing) return@response
                    check.isEnabled = true
                    val servers = result?.optJSONArray("servers")
                    when {
                        result == null -> panel.setMessage("Sign-in unavailable. Restart Plex sign-in for a new code.")
                        result.optBoolean("pending") -> panel.setMessage("Waiting for approval. $prompt")
                        servers == null || servers.length() == 0 -> panel.setMessage("No secure servers found. Check your Plex access.")
                        else -> {
                            val options = List(servers.length()) { servers.getJSONObject(it) }.filterNot { it.optBoolean("local") }
                            if (options.isEmpty()) panel.setMessage("Only local servers found. Ask the administrator to add the server in Connections.")
                            else choose("Plex server", options.map { it.getString("name") + " · " + it.getString("host") }) { i ->
                                selected(options[i].getString("name"), options[i].getString("selection"))
                            }
                        }
                    }
                }
            }
        }
    }

    fun timing(row:JSONObject,editable:Boolean) = with(design) {
        val header=column().apply {setPadding(dp(18),dp(8),dp(18),dp(8))}
        val times=listOf("Finished" to "finishedAt","Next library refresh" to "libraryDue",
            "Next guide refresh" to "guideDue").mapNotNull { (name,key)->
                if(row.isNull(key))null else name to row.getLong(key)
            }
        if(times.isNotEmpty())header.stack(jobDetails(times))
        fun schedule(name:String,key:String,plan:String)=ScheduleEditor(design,name,row.optInt(key),row.clockSchedule(plan),cronEnabled=model.cronRefresh,onDevice=false)
        val library=schedule("Library","hours","schedule")
        val guide=if(managedProviders.any { it.kind==row.optString("kind") && it.live })
            schedule("Programme guide","guideHours","guideSchedule") else null
        for(editor in listOfNotNull(library,guide)) {
            if(editable)header.stack(editor.button)
            else header.stack(text(editor.button.text.toString(),15))
        }
        val status=text(if(editable)"" else "An administrator manages this schedule.",14)
        header.stack(status)
        val builder=AlertDialog.Builder(context).setTitle("Refresh schedule").setView(scroll(header))
            .setNegativeButton(if(editable)"Cancel" else "Close",null)
        if(editable)builder.setPositiveButton("Save",null)
        val panel=present(builder)
        if(editable)panel.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { button ->
            val data=JSONObject().put("revision",row.getInt("revision")).put("scheduleOnly",true)
                .put("hours",library.interval).put("schedule",library.schedule?.json())
                .put("guideHours",guide?.interval ?: 0).put("guideSchedule",guide?.schedule?.json())
            button.isEnabled=false
            status.setText(R.string.managed_saving)
            model.services(row.getInt("id"),"save",data) { result ->
                if(panel.isShowing) {
                    if(result!=null)done()
                    else {
                        button.isEnabled=true
                        status.setText(R.string.schedule_failed)
                    }
                }
            }
        }
    }

    private fun form(provider: ManagedProvider, setup: ManagedSetup, previous: JSONObject?,
                     server: String? = null, selection: String? = null) = with(design) {
        val body = column().apply { setPadding(dp(18), 0, dp(18), dp(10)) }
        if (provider.note.isNotBlank()) body.stack(text(provider.note,14),0)
        val cells = mutableListOf<android.view.View>()
        fun field(title: String, secret: Boolean = false, number: Boolean = false): KeyboardInput {
            val type = when {
                number -> InputType.TYPE_CLASS_NUMBER
                secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            val control = input(R.string.server, type, if (number) 3 else 8192).apply {
                id = android.view.View.generateViewId()
                hint = if (title.endsWith("URL") && !secret) "https://" else ""
            }
            cells.add(column().apply {
                stack(text(title,14).apply { labelFor = control.id }, 0)
                stack(control,0)
            })
            return control
        }
        val name = field("Connection name").apply {
            setText(previous?.optString("label") ?: server ?: setup.label.takeIf { provider.kind == "debrid" } ?: provider.label)
        }
        val inputs = setup.fields.associateWith { field(it.label, it.secret) }
        fun schedule(label:String,key:String,clock:String) =
            ScheduleEditor(design,label,previous?.optInt(key,24) ?: 24,previous?.clockSchedule(clock),advanced=model.flexibleRefresh,cronEnabled=model.cronRefresh,onDevice=false)
        val interval = if(provider.indexed) schedule("Refresh schedule","hours","schedule") else null
        val guide = if(provider.live) schedule("Guide refresh with XMLTV","guideHours","guideSchedule") else null
        val capacity = if (!provider.metadata && provider.kind != "stalker") field("Stream limit (optional)", number = true).apply {
            if (previous != null && !previous.isNull("capacity")) setText(context.getString(R.string.managed_number, previous.getInt("capacity")))
        } else null
        for (pair in cells.chunked(if (wide) 2 else 1)) {
            if (pair.size == 1) body.stack(pair[0],4)
            else body.stack(row().apply {
                flex(pair[0])
                flex(pair[1],1f,14)
            },4)
        }
        interval?.let { body.stack(it.button) }
        guide?.let { body.stack(it.button) }
        val parts=if(provider.kind in listOf("xtream","m3u")) listOf("Channels","Movies","Series","Radio").mapIndexed { i,name ->
            android.widget.CheckBox(context).apply { text=name;isChecked=((previous?.optInt("parts",15)?:15) and (1 shl i))!=0; body.stack(this,2) }
        } else emptyList()
        val progress=if(provider.kind in listOf("plex","jellyfin","emby")) android.widget.CheckBox(context).apply {
            setText(R.string.send_profile_progress);isChecked=previous?.optBoolean("providerProgress")==true;body.stack(this,4)
        } else null
        body.stack(text("Saved for this profile on Nuvora Server. The administrator can reveal saved credentials. Private servers require administrator setup.",14),4)
        val status = text("",14)
        body.stack(status)
        val mode = if (provider.metadata) "Server only" else "Full proxy"
        if (!provider.metadata) body.stack(text("Nuvora Server loads the catalog and relays video. Provider credentials stay on the server.", 14), 4)
        val panel = present(AlertDialog.Builder(context).setTitle(provider.label + " · " + mode)
            .setView(scroll(body)).setPositiveButton("Save",null).setNegativeButton("Cancel",null))
        panel.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val editors = listOf(name) + inputs.values + listOfNotNull(capacity)
        editorSequence(editors, if (previous == null) inputs.values.firstOrNull() else null)
        panel.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener save@{ button ->
            body.hideKeyboard()
            fun invalid(field: EditText, message: String) {
                field.error = message
                field.requestFocus()
            }
            val label = name.text.toString().trim()
            if (label.length !in 1..64 || label.any { it == ':' || it == '/' }) return@save invalid(name,"Use 1–64 characters without : or /")
            for ((f, input) in inputs) if (!f.optional && input.text.isBlank()) return@save invalid(input,"Required")
            val data = JSONObject().put("label", label).put("kind", provider.kind).put("revision",previous?.getInt("revision"))
            if(parts.isNotEmpty()){
                val mask=parts.foldIndexed(0){i,v,part->if(part.isChecked) v or (1 shl i) else v}
                if(mask==0){status.setText(R.string.select_content_type);return@save}
                data.put("parts",mask)
            }
            if(progress!=null)data.put("providerProgress",progress.isChecked)
            if (selection != null) data.put("plexSelection",selection)
            else {
                val endpoint = runCatching { setup.endpoint(inputs.entries.associate { it.key.name to it.value.text.toString() }) }
                    .getOrElse { return@save invalid(inputs.values.firstOrNull() ?: name,"Check the HTTP or HTTPS address and credentials") }
                data.put("endpoint", endpoint)
            }
            interval?.let { data.put("hours",it.interval).put("schedule",it.schedule?.json()) }
            guide?.let { data.put("guideHours",it.interval).put("guideSchedule",it.schedule?.json()) }
            if(capacity!=null && capacity.text.isNotBlank()) {
                val value=capacity.text.toString().toIntOrNull()
                if(value==null || value !in 1..999)return@save invalid(capacity,"Enter a value in 1..999")
                data.put("capacity",value)
            }
            val endpoint = data.optJSONObject("endpoint")
            context.confirmHttp(endpoint?.optString("url"), endpoint?.optString("guide")) {
                button.isEnabled = false
                status.setText(R.string.managed_saving)
                model.services(previous?.getInt("id"),"save",data) { result ->
                    if (panel.isShowing) {
                        button.isEnabled = true
                        if (result == null) {
                            status.setText(R.string.managed_save_failed)
                            invalid(name,status.text.toString())
                        } else done()
                    }
                }
            }
        }
    }
}
