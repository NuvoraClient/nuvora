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
    val backups=OfflineBackups(activity,model.uiScope)
    fun message(text:String) {
        present(AlertDialog.Builder(activity).setTitle("Offline backups").setMessage(text).setPositiveButton("Close",null))
    }
    fun <T> task(title:String,work:suspend ()->T,done:(T)->Unit) {
        val busy=present(AlertDialog.Builder(activity).setTitle(title).setMessage("Working…").setCancelable(false))
        activity.lifecycleScope.launch {
            try {
                val value=withContext(Dispatchers.IO) { check(model.standalone);work() }
                if(busy.isShowing && model.standalone)done(value)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){
                if(busy.isShowing)message("Unable to complete this operation. Check the file, passphrase, provider access and free space.")
            }
        }
    }
    fun form(name:String?=null,automatic:Boolean=false) {
        val body=LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL;setPadding(40,12,40,12) }
        fun info(value:String)=body.addView(TextView(activity).apply { text=value })
        fun input(label:String,default:String="")=EditText(activity).apply {
            hint=label; isSaveEnabled=false;isSingleLine=true
            inputType=if(default.isEmpty())InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_NUMBER
            setText(default);body.addView(this)
        }
        fun option(title:String,selected:Boolean)=CheckBox(activity).apply { text=title;isChecked=selected;body.addView(this) }
        info(if(name==null)"Save your passphrase separately. You need it to restore this file." else name)
        val secret=input("Passphrase · at least 12 characters")
        val days=if(automatic){info("Every 1–30 days");input("Days",backups.days.toString())}else null
        val keep=if(automatic){info("Keep 1–90 automatic copies");input("Copies",backups.keep.toString())}else null
        val sections=if(name==null)backupParts.associateWith { option(it,true) } else emptyMap()
        val credentials=if(name==null)option("Include private playlist links and eligible provider credentials",false) else null
        val dialog=present(AlertDialog.Builder(activity).setTitle(if(name!=null)"Restore" else if(automatic)"Automatic backups" else "Create backup")
            .setView(ScrollView(activity).apply { addView(body) }).setNegativeButton("Cancel",null)
            .setPositiveButton(if(name==null)"Save" else "Preview",null))
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val password=secret.text.toString()
            if(password.length !in 12..256){secret.error="Enter 12–256 characters";return@setOnClickListener}
            if(name==null) {
                val selected=sections.filterValues { it.isChecked }.keys
                val interval=days?.text?.toString()?.toIntOrNull() ?: if(automatic)0 else 1
                val copies=keep?.text?.toString()?.toIntOrNull() ?: if(automatic)0 else 7
                val privateLinks=credentials?.isChecked==true
                if(selected.isEmpty()||interval !in 1..30||copies !in 1..90){secret.error="Check sections and schedule";return@setOnClickListener}
                task("Creating backup",{backups.create(password,selected,privateLinks,automatic,interval,copies)}) {
                    message("Backup saved · "+backups.location)
                }
            }else task("Checking file",{backups.preview(name,password)}) { data ->
                val array=data.getJSONArray("parts")
                val parts=List(array.length()){ array.getString(it) }
                val selected=parts.toMutableSet()
                val count=data.optJSONObject("tables")?.optJSONArray("media")?.length() ?: 0
                val privateLinks=data.getBoolean("secrets")
                present(AlertDialog.Builder(activity).setTitle("Restore · $count titles")
                    .setMultiChoiceItems(parts.toTypedArray(),BooleanArray(parts.size){true}) { _,i,on ->
                        if(on)selected.add(parts[i])else selected.remove(parts[i])
                    }.setNegativeButton("Cancel",null).setPositiveButton("Review") { _,_ ->
                        if(selected.isEmpty())return@setPositiveButton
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
                    })
            }
        }
    }
    val scheduled=if(backups.automatic)"Every ${backups.days} days · keep ${backups.keep}" else "Automatic backups off"
    val last=if(backups.last>0)"\nLast automatic copy · "+DateFormat.getDateTimeInstance().format(Date(backups.last)) else ""
    val items=listOf("Choose backup folder","Create backup","Restore from folder","Automatic backups")+
        if(backups.automatic)listOf("Turn off automatic backups")else emptyList()
    present(AlertDialog.Builder(activity).setTitle("Backups · "+backups.location+"\n"+scheduled+last)
        .setItems(items.toTypedArray()) { _,i->when(i) {
            0 -> activity.chooseBackupFolder()
            1 -> form()
            2 -> task("Reading backups",{backups.names()}) { names ->
                if(names.isEmpty())message("No .nuvora files in this folder.")
                else present(AlertDialog.Builder(activity).setTitle("Choose backup").setItems(names.toTypedArray()) { _,p->form(names[p]) })
            }
            3 -> if(backups.location.startsWith("App storage"))message("Choose a backup folder first.")else form(automatic=true)
            else -> {backups.stop();message("Automatic backups stopped. Existing files are unchanged.")}
        } }.setNegativeButton("Close",null))
}
