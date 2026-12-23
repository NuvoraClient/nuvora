package dev.nuvora.player

import android.app.AlertDialog
import android.util.Base64
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.*

internal suspend fun AddonLink.readCaption():ExternalSubtitle {
    val bytes=if(source.proxy==null) AddonTransport().bytes(url)
        else Base64.decode(source.proxy.addonResource(requireNotNull(source.service),"caption",
            ticket=requireNotNull(selection)).getString("bytes"),Base64.DEFAULT)
    return ExternalSubtitle.read(bytes.inputStream())
}

internal suspend fun AddonDirectory.captions(type:String,id:String,link:AddonLink?)=coroutineScope {
    val extra=buildMap {
        for(key in listOf("videoHash","videoSize","filename")) {
            val value=link?.hints?.optString(key).orEmpty()
            if(value.length in 1..256 && !value.contains("://") && '/' !in value && '\\' !in value)put(key,value)
        }
    }
    val workers=Dispatchers.IO.limitedParallelism(4)
    val fetched=all().filter { id.isNotBlank() && it.supports("subtitles",type,id) }.map { addon ->
        async(workers) {
            try { AddonTransport().links(addon,type,id,"subtitles",extra) }
            catch(_:Exception){ ensureActive();emptyList() }
        }
    }.awaitAll().flatten()
    (link?.captions.orEmpty()+fetched).distinctBy { it.selection ?: it.url }
}

// Keep the video source and the reservation intact while switching subtitles.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AddonCaptions(private val view:PlayerView,private val player:Player,
    private val appearance:SubtitleAppearance,private val scope:CoroutineScope,
    private val directory:AddonDirectory,private val type:String,private val id:String,private val link:AddonLink?) {
    private var dialog:AlertDialog?=null
    private var rendering:Job?=null
    private var overlay:SubtitleView?=null
    private var request:Job?=null
    var label="Addon subtitles"
        private set

    fun clear() {
        rendering?.cancel()
        overlay?.let { view.removeView(it) }
        overlay=null
        label="Addon subtitles"
    }

    fun release() {
        dialog?.dismiss()
        request?.cancel()
        clear()
    }

    private fun load(block:suspend ()->Unit) {
        request?.cancel()
        val progress=AlertDialog.Builder(view.context).setMessage("Loading subtitles…").create()
        progress.setOnCancelListener { request?.cancel() }
        dialog=progress
        progress.show()
        request=scope.launch {
            try { block() }
            catch(_:Exception) {
                ensureActive()
                Toast.makeText(view.context,"Couldn’t load subtitles",Toast.LENGTH_SHORT).show()
            } finally { progress.dismiss() }
        }
    }

    fun show()=load {
        val options=directory.captions(type,id,link)
        val labels=options.map { listOfNotNull(it.lang,it.name,it.source.name).distinct().joinToString(" · ") }
        dialog=AlertDialog.Builder(view.context)
            .setTitle(if(options.isEmpty())"No addon subtitles found" else "Addon subtitles")
            .setItems((listOf("Off")+labels).toTypedArray()) { _,i ->
                if(i==0) {
                    clear()
                    disableText()
                } else load {
                    val file=withContext(Dispatchers.IO) { options[i-1].readCaption() }
                    clear()
                    disableText()
                    label="Addon subtitles · "+labels[i-1]
                    val text=SubtitleView(view.context)
                    appearance.applyTo(text)
                    overlay=text
                    view.addView(text,MATCH,MATCH)
                    rendering=scope.launch {
                        var last=emptyList<androidx.media3.common.text.Cue>()
                        while(isActive) {
                            val now=player.currentPosition*1000
                            val cues=file.cues.flatMap {
                                if(now>=it.startTimeUs && now-it.startTimeUs<it.durationUs) it.cues else emptyList()
                            }
                            if(last!=cues) { text.setCues(cues); last=cues }
                            delay(100)
                        }
                    }
                }
            }.show()
    }

    private fun disableText() {
        player.trackSelectionParameters=player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,true).build()
    }
}
