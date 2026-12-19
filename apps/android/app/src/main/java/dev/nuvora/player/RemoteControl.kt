package dev.nuvora.player

import android.view.KeyEvent
import android.view.View
import org.json.JSONObject

internal val remoteActions=linkedMapOf(
    "Home" to listOf("Search","Settings","Live TV","Movies","Series","My list","Favorites","Recordings"),
    "TV guide" to listOf("Now","Next day","Previous day","Groups","Favorites","Programme details"),
    "Live player" to listOf("Channel up","Channel down","Last channel","Mini guide","Multiview","Playback options","Stream type","Tracks","Play or pause"),
    "Movie or episode" to listOf("Play or pause","Rewind","Fast forward","Tracks","Subtitles","Playback speed","Episodes","Next episode","Previous episode","Playback options")
)
internal fun mappable(screen:String,code:Int):Boolean {
    if(code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER)
        return screen=="Live player" || screen=="Movie or episode"
    return code in listOf(KeyEvent.KEYCODE_GUIDE,KeyEvent.KEYCODE_INFO,KeyEvent.KEYCODE_CHANNEL_UP,
        KeyEvent.KEYCODE_CHANNEL_DOWN,KeyEvent.KEYCODE_LAST_CHANNEL,KeyEvent.KEYCODE_CAPTIONS,
        KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK,KeyEvent.KEYCODE_MENU,KeyEvent.KEYCODE_BOOKMARK,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,KeyEvent.KEYCODE_MEDIA_PLAY,KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_STOP,KeyEvent.KEYCODE_MEDIA_PREVIOUS,KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_MEDIA_REWIND,KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) ||
        code in KeyEvent.KEYCODE_PROG_RED..KeyEvent.KEYCODE_PROG_BLUE || code in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12
}
private fun keyName(code:Int)=KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").replace('_',' ')
internal fun CustomizationEditor.remoteEditor() {
    val scope=model.uiScope
    val keys=model.custom.device(scope).optJSONObject("remote") ?: JSONObject()
    val pages=remoteActions.keys.toList()
    fun save(){
        if(scope==model.uiScope)model.custom.saveDevice(scope,model.custom.device(scope).put("remote",keys))
    }
    fun screen(name:String){
        val bindings=keys.optJSONObject(name) ?: JSONObject()
        fun again(){ screen(name) }
        fun capture(test:Boolean){
            val dialog=present(alert().setTitle(if(test)"Test a button" else "Press a button")
                .setMessage("Back cancels. Navigation keys can only be assigned in fullscreen playback.")
                .setNegativeButton("Cancel"){_,_->again()}.setOnCancelListener { again() })
            dialog.setOnKeyListener { _,code,event->
                if(code==KeyEvent.KEYCODE_BACK)return@setOnKeyListener false
                if(!mappable(name,code)){
                    if(event.action==KeyEvent.ACTION_DOWN)dialog.setMessage("Reserved or unsupported button. Try a media, color or function key.")
                    return@setOnKeyListener false
                }
                if(event.action!=KeyEvent.ACTION_UP)return@setOnKeyListener true
                val short=code.toString()
                val long="$code+"
                if(test){
                    val label=if(event.eventTime-event.downTime>=550)long else short
                    dialog.setMessage(keyName(code)+" · "+bindings.optString(label,bindings.optString(short,"Default")))
                }else {
                    menu(keyName(code),listOf("Press","Hold"),::again){index->
                        val id=if(index==0)short else long
                        val old=bindings.optString(id,"Default")
                        val actions=listOf("Default")+remoteActions.getValue(name)
                        menu("Replace · $old",actions,::again){i->
                            bindings.put(id,actions[i].takeIf { i!=0 })
                            keys.put(name,bindings.takeIf { it.length()>0 })
                            save();again()
                        }
                    }
                }
                true
            }
        }
        val existing=bindings.keys().asSequence().toList()
        val rows=existing.map { (if(it.endsWith("+"))"Hold " else "Press ")+keyName(it.removeSuffix("+").toInt())+" · "+bindings.getString(it) }
        menu(name,listOf("Map a button","Test buttons","Reset this screen")+rows,{remoteEditor()}){ i->
            when(i){
                0,1 -> capture(i==1)
                2 -> {keys.remove(name);save();again()}
                else -> menu("Remove "+rows[i-3]+"?",listOf("Remove assignment"),::again){
                    bindings.remove(existing[i-3]);save();again()
                }
            }
        }
    }
    menu("Remote · Hold Back for 5 seconds to reset",pages+"Reset all mappings"){i->
        if(i<pages.size)screen(pages[i]) else {
            val device=model.custom.device(scope)
            device.remove("remote")
            model.custom.saveDevice(scope,device)
            toast("Default controls restored")
        }
    }
}

internal class RemoteControl(private val root:View,private val model:LibraryModel) {
    private var code=-1
    private var fired=false
    private var held:Runnable?=null
    private var release:(()->Unit)?=null
    fun cancel(){
        held?.let { root.removeCallbacks(it) }
        held=null;release=null;code=-1
    }
    fun handle(event:KeyEvent,screen:String?,action:(String)->Unit,fallback:()->Unit):Boolean {
        if(event.keyCode==code) {
            if(event.action==KeyEvent.ACTION_UP){
                val task=release.takeUnless { fired || event.isCanceled }
                cancel()
                task?.invoke()
            }
            return true
        }
        if(event.action!=KeyEvent.ACTION_DOWN || event.repeatCount!=0)return false
        cancel()
        val scope=model.uiScope
        val maps=model.custom.device(scope).optJSONObject("remote") ?: return false
        val current=model.screen.value
        val key=event.keyCode
        if(key==KeyEvent.KEYCODE_BACK) {
            if(maps.length()==0)return false
            release=fallback
            held=Runnable {
                if(model.uiScope!=scope)return@Runnable
                fired=true
                val prefs=model.custom.device(scope)
                prefs.remove("remote")
                model.custom.saveDevice(scope,prefs)
                android.widget.Toast.makeText(root.context,"Default controls restored",android.widget.Toast.LENGTH_SHORT).show()
            }
        } else {
            if(screen==null || !mappable(screen,key))return false
            val bindings=maps.optJSONObject(screen) ?: return false
            val short=bindings.optString(key.toString())
            val long=bindings.optString("$key+")
            if(short.isBlank() && long.isBlank())return false
            release={
                if(model.screen.value===current && model.uiScope==scope){
                    if(short.isBlank())fallback() else action(short)
                }
            }
            if(long.isNotBlank())held=Runnable {
                fired=true
                if(model.screen.value===current && model.uiScope==scope)action(long)
            }
        }
        code=key
        fired=false
        held?.let {root.postDelayed(it,if(key==KeyEvent.KEYCODE_BACK)5000L else 550L)}
        return true
    }
}
