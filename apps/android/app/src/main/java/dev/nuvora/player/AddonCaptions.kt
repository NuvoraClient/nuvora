package dev.nuvora.player

import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal suspend fun AddonLink.readCaption():ExternalSubtitle {
    val file = source.proxy?.addonCaption(requireNotNull(source.service), requireNotNull(selection))
        ?: AddonTransport(20000).subtitle(url)
    subtitle = subtitle.copy(format = file.format.label?.removeSuffix(" file"))
    return file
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
    private val nowMs: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val discover: () -> Flow<List<AddonLink>>
) {
    private var discovery: Job? = null
    private var rendering: Job? = null
    private var overlay: SubtitleView? = null
    private var request: Job? = null
    private var manual = state.subtitle != null || state.addonSubtitle != null
    private val tried = mutableSetOf<String>()
    private var available = emptyList<AddonLink>()
    private var language: String? = null
    private var started: Long? = null
    private var rank = Int.MAX_VALUE
    private var upgraded = false
    private var pending: AddonLink? = null
    private var current = Tracks.EMPTY
    val bitmapFile get() = state.subtitle?.takeIf { it.bitmap }
    val bitmapSelected get() = bitmapFile != null && !state.bitmapDisabled && selected == null
    val selected get() = state.addonSubtitle?.link
    val options get() = (available + listOfNotNull(selected)).distinctBy { it.url }
    var changed: (() -> Unit)? = null
    var loading = true
        private set

    var failed = false
        private set

    fun start() {
        if (bitmapSelected) render(requireNotNull(bitmapFile)) else state.addonSubtitle?.let(::display)
        tracksChanged(player.currentTracks)
        reload()
    }

    fun reload() {
        discovery?.cancel()
        tried.clear()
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
            tracksChanged(player.currentTracks)
            changed?.invoke()
        }
    }

    // Even ranks are embedded. Odd ranks are addons of the same type.
    private fun canSelect(candidate: Int) = candidate < rank &&
        (rank == Int.MAX_VALUE || (!upgraded && nowMs() - requireNotNull(started) < 5000L))

    private fun accept(candidate: Int) {
        upgraded = rank != Int.MAX_VALUE
        rank = candidate
    }

    fun tracksChanged(tracks: Tracks) {
        if (manual || tracks.isEmpty) return
        current = tracks
        if (started == null) started = nowMs()
        val code = language ?: preferredCaptions(defaults.subtitles, player.trackSelectionParameters, tracks) ?: return
        language = code
        fun priority(info: SubtitleInfo) = 2 * defaults.subtitleOrder.indexOf(info.type)
        var best = Int.MAX_VALUE
        var native: TrackSelectionOverride? = null
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (index in 0 until group.length) {
                val format = group.getTrackFormat(index)
                if (!group.isTrackSupported(index) || captionLanguage(format.language) != code) continue
                val value = priority(format.subtitleInfo())
                if (value < best) {
                    best = value
                    native = TrackSelectionOverride(group.mediaTrackGroup, index)
                }
            }
        }
        if (native != null && canSelect(best)) {
            accept(best)
            state.addonSubtitle = null
            removeOverlay()
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setOverrideForType(native).build()
            changed?.invoke()
        }

        val link = available.filter { it.url !in tried && captionLanguage(it.lang) == code }
            .minByOrNull { priority(it.subtitle) }
            ?.takeIf { tried.size < 3 && canSelect(priority(it.subtitle) + 1) }
        if (pending?.url == link?.url) return
        request?.cancel()
        pending = link
        if (link == null) return
        request = scope.launch {
            val file = try { read(link) } catch (_: Exception) {
                ensureActive()
                tried.add(link.url)
                pending = null
                tracksChanged(current)
                return@launch
            }
            ensureActive()
            pending = null
            val candidate = priority(link.subtitle) + 1
            if (!manual && canSelect(candidate)) {
                accept(candidate)
                display(LoadedCaption(link, file))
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
        state.bitmapDisabled = true
        removeOverlay()
    }

    fun chooseFile() {
        clear()
        state.bitmapDisabled = false
        render(requireNotNull(bitmapFile))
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
        state.addonSubtitle = caption
        render(caption.file)
    }

    private fun render(file: ExternalSubtitle) {
        removeOverlay()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        val text = SubtitleView(view.context)
        defaults.appearance.applyTo(text)
        overlay = text
        view.addView(text, MATCH, MATCH)
        changed?.invoke()
        rendering = scope.launch {
            val cursor = file.Cursor()
            var last = emptyList<androidx.media3.common.text.Cue>()
            while (isActive) {
                val now = player.currentPosition * 1000 + timing.offsetUs(C.TRACK_TYPE_TEXT)
                val cues = if (file.bitmap) withContext(Dispatchers.Default) { cursor.at(now) } else cursor.at(now)
                if (last != cues) { text.setCues(cues); last = cues }
                delay(100)
            }
        }
    }
}
