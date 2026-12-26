package dev.nuvora.player

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

internal fun backupDialogs(context:Context,model:LibraryModel,present:(AlertDialog.Builder)->AlertDialog) {
    val activity=context as? MainActivity ?: return
    if(!model.standalone)return
    val scope=model.uiScope
    val backups=OfflineBackups(activity,scope)
    fun message(text:String) {
        present(AlertDialog.Builder(activity).setTitle("Offline backups").setMessage(text).setPositiveButton("Close",null))
    }
    fun <T> task(title:String,work:suspend ()->T,form:AlertDialog?=null,field:EditText?=null,done:(T)->Unit) {
        val busy=form ?: present(AlertDialog.Builder(activity).setTitle(title).setMessage("Working…").setCancelable(false))
        val submit=form?.getButton(AlertDialog.BUTTON_POSITIVE)
        val label=submit?.text
        submit?.text=title
        submit?.isEnabled=false
        field?.isEnabled=false
        activity.lifecycleScope.launch {
            try {
                check(model.standalone && model.uiScope==scope)
                val value=withContext(Dispatchers.IO) { work() }
                if(busy.isShowing && model.standalone && model.uiScope==scope)done(value)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){
                val error="Check the file, passphrase, provider access and free space."
                if(busy.isShowing && field!=null) {
                    field.isEnabled=true
                    field.requestFocus()
                    field.error=error
                } else if (busy.isShowing) message(error)
            } finally {
                if(form==null)busy.dismiss()
                submit?.text=label
                submit?.isEnabled=true
            }
        }
    }
    fun form(name:String?=null,automatic:Boolean=false) {
        val body=LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL;setPadding(40,12,40,12) }
        fun info(value:String)=body.addView(TextView(activity).apply { text=value })
        fun input(label:String,default:String="")=KeyboardInput(activity).apply {
            hint=label; isSaveEnabled=false;isSingleLine=true
            inputType=if(default.isEmpty())InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_NUMBER
            setText(default);body.addView(this)
        }
        fun option(title:String,selected:Boolean)=CheckBox(activity).apply { text=title;isChecked=selected;body.addView(this) }
        info(if(name==null)"Save your passphrase separately. You need it to restore this file." else name)
        val secret=input("Passphrase · at least 12 characters")
        val timing=if(automatic)ScheduleEditor(Design(activity),"Backup schedule",backups.days,backups.clock,true)
            .also { body.addView(it.button) } else null
        val keep=if(automatic){info("Keep 1–90 automatic copies");input("Copies",backups.keep.toString())}else null
        val sections=if(name==null)backupParts.associateWith { option(it,true) } else emptyMap()
        val credentials=if(name==null)option("Include private playlist links and eligible provider credentials",false) else null
        val dialog=present(AlertDialog.Builder(activity).setTitle(if(name!=null)"Restore" else if(automatic)"Automatic backups" else "Create backup")
            .setView(ScrollView(activity).apply { addView(body) }).setNegativeButton("Cancel",null)
            .setPositiveButton(if(name==null)"Save" else "Preview",null))
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        editorSequence(listOfNotNull(secret, keep), secret)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            secret.hideKeyboard()
            val password=secret.text.toString()
            if(password.length !in 12..256){secret.error="Enter 12–256 characters";return@setOnClickListener}
            if(name==null) {
                val selected=sections.filterValues { it.isChecked }.keys
                val interval=timing?.interval ?: 1
                val copies=keep?.text?.toString()?.toIntOrNull() ?: if(automatic)0 else 7
                val privateLinks=credentials?.isChecked==true
                if(selected.isEmpty()||interval !in 1..30||copies !in 1..90){secret.error="Check sections and schedule";return@setOnClickListener}
                task("Creating backup",{backups.create(password,selected,privateLinks,automatic,interval,copies,timing?.schedule)},dialog,secret) {
                    message("Backup saved · "+backups.location)
                }
            }else task("Checking file",{backups.preview(name,password)},dialog,secret) { data ->
                val array=data.getJSONArray("parts")
                val parts=List(array.length()){ array.getString(it) }
                val selected=parts.toMutableSet()
                val count=data.optJSONObject("tables")?.optJSONArray("media")?.length() ?: 0
                val privateLinks=data.getBoolean("secrets")
                val partsDialog=present(AlertDialog.Builder(activity).setTitle("Restore · $count titles")
                    .setMultiChoiceItems(parts.toTypedArray(),BooleanArray(parts.size){true}) { _,i,on ->
                        if(on)selected.add(parts[i])else selected.remove(parts[i])
                    }.setNegativeButton("Cancel",null).setPositiveButton("Review",null))
                partsDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener review@{
                        if(selected.isEmpty()) {
                            partsDialog.setTitle("Select at least one section")
                            return@review
                        }
                        fun apply(replace:Boolean)=task("Restoring",{backups.restore(data,password,selected,replace)}) {
                            message("Restored. A recovery copy was saved.")
                            model.reload()
                        }
                        val canReplace=privateLinks && "Library" in selected
                        val warning=if(canReplace && "Activity" !in selected)"Include Activity to replace a library with playback history or favorites. Merge keeps your playlists."
                            else if(canReplace)"Replace rebuilds playlists and removes existing entries. Merge updates matching activity only."
                            else "Sources without private links must be relinked. Existing playlists stay in place."
                        present(AlertDialog.Builder(activity).setTitle("Confirm restore")
                            .setMessage(selected.joinToString()+"\n\n"+warning+" Settings take the saved values. A recovery copy will be created before import."+
                                if(privateLinks && "Providers" in selected)" Saved providers and shares will be contacted." else "")
                            .setNegativeButton("Cancel",null).setNeutralButton("Merge") { _,_->apply(false) }
                            .apply { if(canReplace || "Lists" in selected || "Activity" in selected)setPositiveButton("Replace") { _,_->apply(true) } })
                    }
            }
        }
    }
    val scheduled=if(backups.automatic)(backups.clock?.label() ?: "Every ${backups.days} days")+" · keep ${backups.keep}" else "Automatic backups off"
    val last=if(backups.last>0)"\nLast automatic copy · "+DateFormat.getDateTimeInstance().format(Date(backups.last)) else ""
    fun chooseBackup(delete:Boolean) {
        task("Reading backups",{backups.names()}) { names ->
            if(names.isEmpty())message("No .nuvora files in this folder.")
            else present(AlertDialog.Builder(activity).setTitle(if(delete)"Delete a backup" else "Choose backup")
                .setItems(names.toTypedArray()) { _,p->
                    val name=names[p]
                    if(!delete)form(name)
                    else present(AlertDialog.Builder(activity).setTitle("Permanently delete this file?")
                        .setMessage(name+"\n\nThis removes the file from "+backups.location+".")
                        .setNegativeButton("Cancel",null).setPositiveButton("Delete") { _,_->
                            task("Deleting backup",{backups.delete(name)}) { message("Backup deleted.") }
                        })
                })
        }
    }
    val actions=linkedMapOf<String,()->Unit>(
        "Choose backup folder" to { activity.chooseBackupFolder() },
        "Create backup" to { form() },
        "Restore from folder" to { chooseBackup(false) },
        "Automatic backups" to { if(!backups.usesFolder)message("Choose a backup folder first.")else form(automatic=true) },
        "Delete a backup" to { chooseBackup(true) }
    )
    if(backups.usesFolder)actions["Use app storage"]={
        present(AlertDialog.Builder(activity).setTitle("Use app storage?")
            .setMessage("Automatic backups will stop. Files in the selected folder will be kept.")
            .setNegativeButton("Cancel",null).setPositiveButton("Use app storage"){_,_->
                task("Changing folder",{backups.detach()}) { message("Using app storage.") }
            })
    }
    if(backups.automatic)actions["Turn off automatic backups"]={
        backups.stop()
        message("Automatic backups stopped. Existing files are unchanged.")
    }
    present(AlertDialog.Builder(activity).setTitle("Backups · "+backups.location+"\n"+scheduled+last)
        .setItems(actions.keys.toTypedArray()) { _,i->actions.values.elementAt(i)() }.setNegativeButton("Close",null))
}
