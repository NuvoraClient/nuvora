package dev.nuvora.player

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.LinearLayout
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal fun JSONObject.strings(key:String):Set<String> {
    val list=optJSONArray(key) ?: return emptySet()
    return (0 until list.length()).mapNotNull { list.opt(it) as? String }.toSet()
}

internal fun addonHeaders(hints:JSONObject):Map<String,String> {
    val request=hints.optJSONObject("request") ?: JSONObject()
    val allowed=listOf("User-Agent","Referer","Origin","Accept-Language")
    val response=hints.optJSONObject("response") ?: JSONObject()
    for(key in response.keys()) {
        require(key.equals("Access-Control-Allow-Origin",true) || key.equals("Content-Type",true) &&
            response.getString(key).matches(Regex("(?i)(video/[a-z0-9.+-]+|application/(vnd.apple.mpegurl|x-mpegurl|dash\\+xml))")))
    }
    return request.keys().asSequence().associate { key ->
        val value=request.get(key) as String
        require(value.length in 1..2048 && value.all { it in ' '..'~' })
        allowed.single { it.equals(key,true) } to value
    }
}

internal suspend fun Connect.assignedAddon(row:JSONObject, known:Addon?=null):Addon {
    val id=row.getInt("id")
    val ref=id to row.getInt("revision")
    val direct=row.optString("mode")=="direct"
    // Recheck Direct credentials and per-profile restrictions for every lookup.
    val config=if(direct)directService(id) else null
    val address=if(config!=null) addonAddress(config.getString("url")) else "https://assigned-$id.invalid/manifest.json"
    val hidden=row.strings("addonDisabled")+row.strings("addonHidden")
    val raw=known?.takeIf { it.service==ref && it.address==address && it.hidden==hidden }?.raw
        ?: if(direct) AddonTransport().manifest(address).raw else addonResource(ref,"manifest")
    return Addon(address,raw,hidden,ref,if(direct)null else this,config?.optString("playlist")?.ifBlank { null })
}

internal class AddonDirectory(private val store:AddonStore,private val scope:String,private val api:Connect?) {
    private val lock=Mutex()
    @Volatile private var cached:List<Addon>?=null
    @Volatile private var expires=0L
    fun known(id:Int):Addon? = if(android.os.SystemClock.elapsedRealtime()<expires)
        cached?.firstOrNull { it.service?.first==id } else null
    private val workers=Dispatchers.IO.limitedParallelism(4)
    // Give each provider its saved index before fetching manifests. A slow
    // assignment must not delay subtitle requests to unrelated providers.
    suspend fun forEachEnabled(visit: suspend (Int, Addon) -> Unit) = withContext(workers) {
        val personal = store.read(scope).filter { it.enabled }
        personal.forEachIndexed { index, install -> launch { visit(index, install.addon) } }
        val rows = runCatching { api?.services().orEmpty() }.getOrElse { ensureActive(); emptyList() }
        rows.filter { it.optBoolean("enabled") && it.optString("kind") == "addon" }
            .forEachIndexed { index, row ->
                launch {
                    val addon = runCatching { requireNotNull(api).assignedAddon(row) }
                        .getOrElse { ensureActive(); return@launch }
                    visit(personal.size + index, addon)
                }
            }
    }

    suspend fun all(): List<Addon> = lock.withLock {
        cached?.takeIf { android.os.SystemClock.elapsedRealtime() < expires }?.let { return@withLock it }
        val sources = java.util.concurrent.ConcurrentSkipListMap<Int, Addon>()
        forEachEnabled { index, addon -> sources[index] = addon }
        sources.values.toList().also { cached = it; expires = android.os.SystemClock.elapsedRealtime() + 60000 }
    }
}

internal fun Addon.options():Map<String,String> = buildMap {
    if(resources.any { it.name=="stream" && "movie" in it.types })put("movie","Movie streams")
    if(resources.any { it.name=="stream" && "series" in it.types })put("series","Series streams")
    if(resources.any { it.name=="meta" })put("meta","Metadata")
    if(resources.any { it.name=="subtitles" })put("subtitles","Subtitles")
    if(declared.any { it.type=="tv" } || hasPlaylist)put("live","Live TV")
    if(raw.optJSONObject("behaviorHints")?.optBoolean("epgProvider")==true && declared.any { it.type=="tv" && it.extra.any { field -> field.name=="date" } })put("guide","Programme guide")
    if(declared.any { it.searchable })put("search","Include in Search")
    if(declared.any { it.defaultRow })put("home","Show default Home rows")
    if(hasPlaylist)put("playlist","M3U channels")
    for(c in declared)put(c.key,c.name+" · "+c.type)
}

internal fun Context.addonOptions(addon:Addon,locked:Set<String> = emptySet(),save:(Set<String>,String?)->Unit) {
    val options=addon.options().filterKeys { it !in locked }
    val disabled=addon.hidden.toMutableSet()
    val editor=if(addon.service==null)KeyboardInput(this).apply {
        inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        hint="Optional M3U playlist URL"
        setText(addon.playlist)
    } else null
    val dialog=AlertDialog.Builder(this).apply {
        if(editor==null)setTitle("Import from "+addon.name)
        else setCustomTitle(LinearLayout(this@addonOptions).apply {
            orientation=LinearLayout.VERTICAL
            val pad=(20*resources.displayMetrics.density).toInt()
            setPadding(pad,pad,pad,0)
            addView(android.widget.TextView(context).apply { text="Import from "+addon.name; textSize=20f })
            addView(editor)
        })
    }
        .setMultiChoiceItems(options.values.toTypedArray(),options.keys.map { it !in disabled }.toBooleanArray()){_,i,on->
            val key=options.keys.elementAt(i)
            if(on)disabled.remove(key)else disabled.add(key)
        }.setNegativeButton(android.R.string.cancel,null).setPositiveButton("Save",null).create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val link=editor?.text?.toString()?.trim()?.ifBlank { null }
            if(link!=null && runCatching { addonOrigin(link) }.isFailure){ editor.error="Enter an HTTP or HTTPS URL";return@setOnClickListener }
            dialog.dismiss()
            save(disabled-locked,link)
        }
    }
    dialog.show()
    // The optional playlist field is in the custom title, outside the dialog body.
    if (editor != null) dialog.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
}
