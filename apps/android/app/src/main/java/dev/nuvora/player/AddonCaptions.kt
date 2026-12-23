package dev.nuvora.player

import android.util.Base64
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal suspend fun AddonLink.readCaption():ExternalSubtitle {
    val bytes=if(source.proxy==null) AddonTransport().bytes(url)
        else Base64.decode(source.proxy.addonResource(requireNotNull(source.service),"caption",
            ticket=requireNotNull(selection)).getString("bytes"),Base64.DEFAULT)
    return ExternalSubtitle.read(bytes.inputStream())
}

internal fun AddonDirectory.captions(type: String, id: String, link: AddonLink?) = flow {
    val inline = link?.captions.orEmpty()
    if (inline.isNotEmpty()) emit(inline)
    val extra = buildMap {
        for (key in listOf("videoHash", "videoSize", "filename")) {
            val value = link?.hints?.optString(key).orEmpty()
            if (value.length in 1..256 && !value.contains("://") && '/' !in value && '\\' !in value) put(key, value)
        }
    }
    val lists = sortedMapOf<Int, List<AddonLink>>()
    var failed = false
    channelFlow {
        forEachEnabled { index, addon ->
            if (id.isBlank() || !addon.supports("subtitles", type, id)) return@forEachEnabled
            val rows = try { AddonTransport().links(addon, type, id, "subtitles", extra) }
            catch (_: Exception) { currentCoroutineContext().ensureActive(); null }
            send(index to rows)
        }
    }.collect { (index, rows) ->
        if (rows == null) failed = true
        else if (rows.isNotEmpty()) {
            lists[index] = rows
            emit((inline + lists.values.flatten()).distinctBy { it.url })
        }
    }
    if (failed && lists.isEmpty() && inline.isEmpty()) throw AddonFailure(R.string.caption_failed)
}.flowOn(Dispatchers.IO)

internal class LoadedCaption(val link: AddonLink, val file: ExternalSubtitle)

// Keep the video source and the reservation intact while switching subtitles.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AddonCaptions(
    private val view: PlayerView, private val player: Player, private val defaults: TrackDefaults,
    private val timing: VideoTiming, private val scope: CoroutineScope, private val state: Screen.Playing,
    private val read: suspend (AddonLink) -> ExternalSubtitle = { withContext(Dispatchers.IO) { it.readCaption() } },
    private val discover: () -> Flow<List<AddonLink>>
) {
    private var discovery: Job? = null
    private var rendering: Job? = null
    private var overlay: SubtitleView? = null
    private var request: Job? = null
    private var manual = state.subtitle != null || state.addonSubtitle != null
    private val tried = mutableSetOf<String>()
    private var available = emptyList<AddonLink>()
    val selected get() = state.addonSubtitle?.link
    val options get() = (available + listOfNotNull(selected)).distinctBy { it.url }
    var changed: (() -> Unit)? = null
    var loading = true
        private set

    var failed = false
        private set

    fun start() {
        state.addonSubtitle?.let(::display)
        reload()
    }

    fun reload() {
        discovery?.cancel()
        failed = false
        loading = true
        changed?.invoke()
        discovery = scope.launch {
            discover().catch { currentCoroutineContext().ensureActive(); failed = true }.collect {
                available = it
                tracksChanged(player.currentTracks)
                changed?.invoke()
            }
            loading = false
            changed?.invoke()
        }
    }

    fun tracksChanged(tracks: androidx.media3.common.Tracks) {
        if (manual || selected != null) return
        val language = preferredCaptions(defaults.subtitles, player.trackSelectionParameters, tracks)
        if (language == null) {
            request?.cancel()
            return
        }
        if (request?.isActive == true || available.isEmpty()) return
        request = scope.launch {
            // Bound failed downloads even when an addon returns hundreds of mirrors.
            while (tried.size < 3) {
                val link = available.firstOrNull { it.url !in tried && captionLanguage(it.lang) == language } ?: break
                val file = try { read(link) } catch (_: Exception) {
                    ensureActive()
                    tried.add(link.url)
                    continue
                }
                ensureActive()
                display(LoadedCaption(link, file))
                break
            }
        }
    }

    fun choose(link: AddonLink) {
        manual = true
        request?.cancel()
        if (link.url == selected?.url) return
        request = scope.launch {
            val file = try { read(link) } catch (_: Exception) {
                ensureActive()
                Toast.makeText(view.context, R.string.caption_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            ensureActive()
            display(LoadedCaption(link, file))
        }
    }

    fun clear() {
        manual = true
        request?.cancel()
        state.addonSubtitle = null
        removeOverlay()
    }

    fun release() {
        changed = null
        discovery?.cancel()
        request?.cancel()
        removeOverlay()
    }

    private fun removeOverlay() {
        rendering?.cancel()
        overlay?.let { view.removeView(it) }
        overlay = null
    }

    private fun display(caption: LoadedCaption) {
        removeOverlay()
        state.addonSubtitle = caption
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        val text = SubtitleView(view.context)
        defaults.appearance.applyTo(text)
        overlay = text
        view.addView(text, MATCH, MATCH)
        changed?.invoke()
        rendering = scope.launch {
            var last = emptyList<androidx.media3.common.text.Cue>()
            while (isActive) {
                val now = player.currentPosition * 1000 + timing.offsetUs(C.TRACK_TYPE_TEXT)
                val cues = buildList {
                    for (cue in caption.file.cues) {
                        if (now >= cue.startTimeUs && now - cue.startTimeUs < cue.durationUs) addAll(cue.cues)
                    }
                }
                if (last != cues) { text.setCues(cues); last = cues }
                delay(100)
            }
        }
    }
}
