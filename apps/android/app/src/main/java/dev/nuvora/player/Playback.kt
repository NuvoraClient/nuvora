package dev.nuvora.player

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.HandlerThread
import android.os.Process
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// SHIELD's Android 11 MediaCodec leaves display listeners registered after
// release. Each retains its playback looper and the thread-local Choreographer
// with its native display handles. Keep one audio-priority thread per video
// pane for this process. ShieldDecoders also limits listener creation while switching.
internal fun needsShieldPlaybackThread(sdk: Int, manufacturer: String, model: String) =
    sdk == 30 && manufacturer.equals("NVIDIA", ignoreCase = true) &&
        model.startsWith("SHIELD", ignoreCase = true)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object ShieldPlayback {
    private fun thread(name: String) = lazy {
        ShieldDecoders(HandlerThread(name, Process.THREAD_PRIORITY_AUDIO).apply { start() }.looper)
    }
    private val primary = thread("Nuvora:Playback")
    private val secondary = thread("Nuvora:Multiview")

    fun decoders(second: Boolean) = if (needsShieldPlaybackThread(Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL))
        (if (second) secondary else primary).value else null

    fun clearIdle() {
        if (primary.isInitialized()) primary.value.clearIdle()
        if (secondary.isInitialized()) secondary.value.clearIdle()
    }
}

// Use the same increments for PlayerView buttons and remote media keys.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun playbackEngine(context: Context, title: Title?, defaults: TrackDefaults,
                            timing: VideoTiming = VideoTiming(defaults.video),
                            liveChannel: Boolean = title?.kind == "live", secondary: Boolean = false): ExoPlayer {
    val decoders = ShieldPlayback.decoders(secondary)
    return ExoPlayer.Builder(context, timing.factory(context, defaults.output, decoders)).apply {
        if (decoders != null) setPlaybackLooper(decoders.looper)
        setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(mediaData(context)))
        setVideoChangeFrameRateStrategy(if (defaults.output.match == DisplayMatch.OFF)
            C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
        setBandwidthMeter(androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(context).build())
        if (title?.kind == "live" || title?.kind == "radio") {
            defaults.buffer.loadControl(liveChannel)?.let { setLoadControl(it) }
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
        }
        if (title?.canResume == true) {
            // Reduce the initial wait without shrinking steady-state or stall recovery buffers.
            setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMsForStreaming(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                500, DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            ).build())
            setSeekBackIncrementMs(defaults.rewindSeconds * 1000L)
            setSeekForwardIncrementMs(defaults.forwardSeconds * 1000L)
        }
    }.build()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class Playback(
    private val design: Design,
    val state: Screen.Playing,
    private val model: LibraryModel,
    private val status: (Int?) -> Unit,
) : Player.Listener {
    private val defaults = model.trackDefaults()
    private val gate=if(state.stream.playbackId!=null && model.bufferedPause &&
        !state.timeshift && state.recording==null && state.replay==null &&
        state.title?.kind in setOf("live","tv","episode","vod")) BufferedPause() else null
    private val pauseScope=kotlinx.coroutines.MainScope()
    private var draining:Job?=null
    private var parked=false
    private var resuming=false
    private var transfer:Job?=null
    private val timing = VideoTiming(defaults.video).apply { decodeForSpeed=state.speed!=1f }
    private val broadcast = state.title?.kind in setOf("live", "tv") && !state.timeshift && state.replay == null
    val engine = playbackEngine(design.context, state.title, defaults, timing, liveChannel = broadcast)
    private val info = PlaybackInfo(state.title?.kind in setOf("live","tv") && !state.timeshift, timing.frameFormat)
    private val matching = (design.context as? Activity)?.let { DisplayMatching(it, engine, defaults.output.match, info.frameFormat) }
    val view: View = if (state.title?.kind == "radio") {
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        RadioView(design, state.title, engine) { model.reopen(state) }
    } else VideoView(design.context, !design.tv && state.title?.canResume == true).also { it.player = engine }
    val party = state.party?.let {
        PartyPlayer(design, state.stream.playbackId, { model.screen.value === state }, it, engine,
            view, ::save, ::pauseBuffer, { manual -> model.partySources(it, manual) }, model::reload,
            authorized = { !resuming && !parked }, finishPlayback = ::finishPartyPlayback)
    }
    val controls: Player get() = party?.controls ?: engine
    private val play=state.catalogPlay ?: state.stream.linkedPlay
    private val following=play?.next(java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.US).format(java.util.Date()))
    private val nextEpisode=if(play?.episode!=null && play.film.episodes.isNotEmpty())
        following?.let { Episode(0,0,it.title,it.season,it.number) } else state.stream.episodes?.next
    private val skip = if (party == null && view is VideoView && state.title?.canResume == true)
        ChapterSkip(design,engine,view,play ?: state.title.movieId?.takeIf { state.title.kind=="vod" }?.let {
            CatalogPlay(Film(it,state.title.title,false),null)
        },play?.episode!=null || state.title.kind=="episode",defaults.skips,nextEpisode,{
            val address=following?.image?.takeIf { it.isNotBlank() } ?: play?.film?.background.orEmpty()
            if(address.isBlank())null else model.episodeImages(state)?.image(address,320)
        }) { switchEpisode(true) } else null
    private var sinceSeek=0L
    private var sought=false
    private var completed=false
    private var countdown: EpisodeCountdown? = null
    fun cancelCountdown() {
        countdown?.dismiss()
        countdown = null
    }

    private fun switchEpisode(next: Boolean) {
        if (model.screen.value !== state) return
        // Queue the old position and release before opening under a one-player limit.
        save()
        if(next && following!=null && state.catalogPlay!=null)model.advanceCatalog(state,following)
        else model.switchEpisode(state, next)
    }

    var liveActions: () -> Map<Int, () -> Unit> = { emptyMap() }
    private val options = lazy {
        PlaybackOptions(design, engine, info, view as? VideoView, timing,
            state.stream.episodes.takeIf { party == null }, ::switchEpisode, { liveActions() },
            formats.takeIf { broadcast && it.choices.isNotEmpty() }, { activeFormat }, ::changeFormat,
            commands = controls, sources = state.catalogPlay?.takeIf { party == null }?.let { play ->
                { save(); model.recoverCatalog(state,play,manual=true) }
            }) { model.saveVideoSettings(state, it) }
    }
    fun showFormats() = options.value.showFormats()
    fun showOptions() = showMenu(options.value, R.string.player_options)

    private fun showMenu(dialog: android.app.Dialog, label: Int) {
        if (dialog.isShowing) return
        // The VOD controller can time out while a menu owns the remote.
        val controls = (view as? VideoView)?.takeIf { design.tv }
        val anchor = controls?.findFocus()?.takeIf {
            it.contentDescription == design.context.getString(label)
        }
        dialog.setOnDismissListener {
            if (controls != null && anchor?.isAttachedToWindow == true &&
                controls.player === this@Playback.controls && model.screen.value === state) {
                controls.showController()
                anchor.requestFocus()
            }
        }
        dialog.show()
    }
    fun summary()=info.summary(design.context, engine, matching?.measuredFps)
    val speed = if (party != null) null else PlaybackSpeed.forTitle(design, engine, state)?.apply {
        change = ::changeSpeed
    }

    private fun normalSpeedOnly() {
        android.widget.Toast.makeText(design.context, R.string.speed_passthrough, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun changeSpeed(rate: Float) {
        val decode = rate != 1f
        val rebuild = timing.decodeForSpeed != decode && (info.passthrough || timing.decodeForSpeed)
        if (decode && info.passthrough) {
            val mime = engine.audioFormat?.sampleMimeType
            val supported = mime != null && runCatching {
                androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT
                    .getDecoderInfos(mime, false, false).isNotEmpty()
            }.getOrDefault(false)
            if (!supported) return normalSpeedOnly()
        }
        // Passthrough bypasses Media3's time stretcher. Rebuild only for a
        // change of audio path, keeping the media item, position and play intent.
        if (rebuild) engine.stop()
        timing.decodeForSpeed = decode
        engine.setPlaybackSpeed(rate)
        if (rebuild) engine.prepare()
    }

    private fun restoreAudio() {
        timing.decodeForSpeed = false
        engine.stop()
        engine.setPlaybackSpeed(1f)
        engine.prepare()
        normalSpeedOnly()
    }

    private val captionId = state.stream.addonLink?.videoId ?: play?.videoId
        ?: state.title?.movieId?.takeIf { state.title.kind == "vod" && it.imdb }
    private val captions = if (view is PlayerView && state.title?.canResume == true) {
        AddonCaptions(view, engine, defaults, timing, pauseScope, state) {
            val type = state.stream.addonLink?.videoType
                ?: if (play?.episode != null || state.title.kind == "episode") "series" else "movie"
            if (captionId != null && model.recordingScope() != null)
                model.addonDirectory().captions(type, captionId, state.stream.addonLink)
            else kotlinx.coroutines.flow.emptyFlow()
        }
    } else null
    private val tracks = lazy { TrackDialog(design, engine, captions) }
    fun showTracks() = showMenu(tracks.value, R.string.track_menu)
    fun controlsInset(pixels:Int) { skip?.aboveControls(pixels) }

    private var pendingRestart = party == null && (state.restart ||
        state.title?.canResume == true && (state.stream.catalogPosition ?: state.stream.position).watched)
    private val formats = state.stream.formats
    private var activeFormat = formats.selected
    private var alternate = broadcast && activeFormat != formats.primary

    private fun changeFormat(choice: Delivery?) {
        if (model.screen.value !== state || !broadcast || choice != null && choice !in formats.choices) return
        model.rememberFormat(state, choice)
        formats.preferred = choice
        if (reservation?.closed == true || engine.playerError != null && !reconnecting) {
            model.reopen(state)
            return
        }
        if (activeFormat == formats.selected && !reconnecting) return
        view.removeCallbacks(reconnect)
        view.removeCallbacks(stalled)
        reconnecting = false
        retries = LiveRetries()
        activeFormat = formats.selected
        alternate = activeFormat != formats.primary
        prepare(formats.item(activeFormat), C.TIME_UNSET)
        engine.prepare()
    }
    private var ready = false
    private var recorded = false
    private var ended = false
    private var retries = LiveRetries()
    var reconnecting = false
        private set

    fun windowChanged(multiWindow: Boolean) {
        if (multiWindow) matching?.restore() else matching?.schedule()
    }

    private var videoTracks: TrackSelectionParameters? = null

    // Background listening never needs a video decoder. Do not overwrite
    // the viewer's selected video or caption tracks with this temporary mode.
    fun audioOnly(enabled: Boolean) {
        if (view !is PlayerView) return
        if (enabled) {
            matching?.restore()
            videoTracks = engine.trackSelectionParameters
            view.player = null
            engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        } else {
            videoTracks?.let { engine.trackSelectionParameters = it }
            videoTracks = null
            view.player = engine
        }
    }
    private val stalled = Runnable {
        if (model.screen.value === state && engine.playbackState == Player.STATE_BUFFERING &&
            engine.playWhenReady && reservation?.closed != true) {
            val delay = retries.retry(PlaybackException.ERROR_CODE_TIMEOUT, android.os.SystemClock.elapsedRealtime())
            engine.stop()
            if (delay == null) {
                status(R.string.failed)
                reservation?.close()
                model.liveFailed(state)
            } else scheduleReconnect(delay)
        }
    }

    private fun watchBuffer() {
        view.removeCallbacks(stalled)
        if (broadcast && engine.playWhenReady && engine.playbackState == Player.STATE_BUFFERING)
            view.postDelayed(stalled, if (recorded) 12000 else 20000)
    }

    private fun scheduleReconnect(wait: Long) {
        // A retry always uses the canonical provider URL. Never loop between formats.
        if (alternate && formats.preferred != null)
            android.widget.Toast.makeText(design.context, R.string.format_fallback, android.widget.Toast.LENGTH_LONG).show()
        alternate = false
        activeFormat = formats.primary
        reconnecting = true
        status(R.string.reconnecting)
        view.removeCallbacks(reconnect)
        view.postDelayed(reconnect, wait)
    }

    private val reconnect = Runnable {
        reconnecting = false
        if (model.screen.value === state && engine.playWhenReady) {
            if (broadcast) prepare(formats.item(activeFormat), C.TIME_UNSET)
            else engine.seekToDefaultPosition()
            engine.prepare()
        }
    }
    private var shiftDirectory: File? = null
    private var capture: Job? = null
    private val reservation = if (state.stream.playbackId == null && state.stream.external == null) null else
        ReservationListener(
            keepPaused = gate!=null || state.timeshift || state.recording != null || state.stream.playbackId == null,
            pause = engine::pause,
            retrying = { reconnecting },
            release = { model.releasePlayback(state.stream) },
            reopen = {
                if (state.replay != null) state.replayPosition = engine.currentPosition
                model.reopen(state)
            }
        )

    private val ticker = object : Runnable {
        override fun run() {
            if (engine.isPlaying) {
                save()
                view.postDelayed(this, 5000)
            }
        }
    }

    // Managed HTTPS links may be extensionless too. Share manifest
    // detection with directly installed addons.
    private val addonOrigin = state.stream.addon?.origin ?: state.stream.url
        .takeIf { state.stream.managed != null && it.startsWith("https://",true) }
        ?.let { runCatching { providerOrigin(it) }.getOrNull() }
    private val addonHeaders=state.stream.addon?.headers ?: addonHeaders(state.stream.addonHints)
    private val mimeHint=state.stream.addonHints.optString("contentType").ifBlank {
        state.stream.addon?.hints?.optJSONObject("proxyHeaders")?.optJSONObject("response")?.let { map->
            map.keys().asSequence().firstOrNull { it.equals("Content-Type",true) }?.let(map::getString)
        }
    }
    private val addonMedia = addonOrigin?.let { AddonMedia(it,addonHeaders,mimeHint) }
    private val managedMedia = if (state.stream.managed != null && addonMedia != null)
        ManagedAddonMedia(state.stream.url, addonMedia, addonHeaders) else null
    private var triedManifest = activeFormat == Delivery.HLS || activeFormat == Delivery.DASH

    private fun prepare(item: MediaItem, start: Long) {
        val subtitle = state.subtitle?.takeUnless { it.bitmap }
        val remote = state.stream.external
        val transport = remote?.server?.transport ?: addonOrigin?.let { ServerTransport(it, emptyMap()) }
            ?: state.stream.cloud?.let { ServerTransport(providerOrigin(state.stream.url), emptyMap()) }
        val folder = state.stream.folder
        if (folder != null) {
            val data=androidx.media3.datasource.DataSource.Factory { FolderDataSource(folder) }
            val factory=androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(gate?.wrap(data) ?: data)
            engine.setMediaSource(factory.createMediaSource(item), start)
        } else if (transport != null) {
            val data = managedMedia?.factory ?: androidx.media3.datasource.DataSource.Factory { ServerDataSource(transport, addonMedia) }
            val factory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(gate?.wrap(data) ?: data)
            val video = if (remote?.transcode == true) item.buildUpon().setMimeType(
                androidx.media3.common.MimeTypes.APPLICATION_M3U8).build() else item
            engine.setMediaSource(subtitle?.merge(view.context, video, factory) ?: factory.createMediaSource(video), start)
        } else if (!broadcast && (gate!=null || state.stream.url.startsWith("http://", true))) {
            val data=mediaData(view.context,item)
            val factory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(gate?.wrap(data) ?: data)
            engine.setMediaSource(subtitle?.merge(view.context, item, factory) ?: factory.createMediaSource(item), start)
        } else if (subtitle != null) engine.setMediaSource(subtitle.merge(view.context, item), start)
        else if (broadcast) engine.setLiveChannel(view.context, item, defaults.buffer, info, gate)
        else if (start > 0) engine.setMediaItem(item, start) else engine.setMediaItem(item)
    }

    init {
        if (view is VideoView && party != null) view.player = controls
        engine.addAnalyticsListener(info)
        matching?.let(engine::addAnalyticsListener)
        if (view is VideoView) {
            view.applyPicture(defaults.video)
            val initial = defaults.applyTo(engine.trackSelectionParameters)
            engine.trackSelectionParameters = state.tracks ?: state.subtitle?.takeUnless { it.bitmap }?.preferFile(initial) ?: initial
            styleSubtitles(view, defaults.appearance)
        }
        engine.addListener(this)
        engine.addListener(BetaDiagnostics)
        reservation?.let(engine::addListener)
        val start = when {
            state.replay != null -> state.replayPosition
            state.restart -> 0L
            state.title == null -> model.localPosition
            state.title.canResume -> ((state.stream.catalogPosition ?: state.stream.position).seconds * 1000).toLong()
            else -> 0L
        }
        if (state.timeshift) startTimeshift() else {
            prepare(formats.item(activeFormat), state.party?.initialPosition(start) ?: start)
            engine.prepare()
            if (party == null) engine.play() else party.start()
            captions?.start()
        }
    }

    private fun startTimeshift() {
        val scope = requireNotNull(model.recordingScope())
        val limit = model.recordings.buffer(scope) * MIB
        val owner = design.context as LifecycleOwner
        val dir = File(design.context.noBackupFilesDir, "timeshift/${java.util.UUID.randomUUID()}")
        shiftDirectory = dir
        capture = owner.lifecycleScope.launch(Dispatchers.IO) {
            val files = CaptureFiles(dir, limit, true)
            files.quality = model.recordings.quality(scope)
            try {
                if (availableBytes(design.context.noBackupFilesDir) <= RESERVE) failCapture(RecordingStatus.FULL)
                LiveCapture(files).run(state.stream.url, { ensureActive() }) {
                    val uri = android.net.Uri.fromFile(files.index)
                    launch(Dispatchers.Main) play@{
                        if (model.screen.value !== state) return@play
                        prepare(MediaItem.fromUri(uri), 0)
                        engine.prepare()
                        engine.play()
                        android.widget.Toast.makeText(design.context, R.string.rec_hint,
                            android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                files.finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (model.screen.value === state) {
                        engine.stop()
                        model.timeshiftFailed(state, recordingError(e))
                    }
                }
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun styleSubtitles(player: PlayerView, appearance: SubtitleAppearance) {
        player.subtitleView?.let(appearance::applyTo)
    }

    override fun onTracksChanged(tracks: Tracks) {
        captions?.tracksChanged(tracks)
        timing.hasAudio = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
        if (view is VideoView && videoTracks == null && tracks.containsType(C.TRACK_TYPE_VIDEO) &&
            !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, true)) {
            // An audio-only start of a movie must not erase a resume point,
            // count as a visit or mark the title watched.
            ready = false
            engine.pause()
            engine.stop()
            status(R.string.video_unsupported)
            model.liveFailed(state)
        } else if (engine.playbackState == Player.STATE_READY) showTrackStatus(tracks)
    }

    private fun showTrackStatus(tracks: Tracks) {
        if (timing.decodeForSpeed && tracks.containsType(C.TRACK_TYPE_AUDIO) &&
            !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO, true)) return restoreAudio()
        status(when {
            tracks.containsType(C.TRACK_TYPE_AUDIO) &&
                !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO, true) -> R.string.audio_unsupported
            else -> null
        })
    }

    override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
        // Keep choices only for this title, including a new reservation after pause.
        // Multiview temporarily detaches the inactive audio renderer. Never
        // carry that mute into a later reservation or a restored player.
        if (videoTracks == null) state.tracks =
            if (broadcast && C.TRACK_TYPE_AUDIO in parameters.disabledTrackTypes)
                parameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false).build()
            else parameters
    }

    fun save() {
        if (party != null && !recorded) return
        if (!ready || pendingRestart || ended || reservation?.closed == true || model.screen.value !== state) return
        if(state.title?.canResume==true && recorded && !completed &&
            engine.currentPosition-sinceSeek>=1000 && engine.currentPosition >=
            (skip?.threshold ?: completionAt(engine.duration,state.title.kind=="episode",emptyList()))) {
            completed=true
            state.finished=true
            if(state.stream.external==null)model.checkpoint(0,watched=true,duration=engine.duration)
        }
        if(completed && state.stream.external==null)return
        if (state.stream.external != null) {
            val event = if (engine.playWhenReady) ServerEvent.PROGRESS else ServerEvent.PAUSE
            model.serverReport(state, event, engine.currentPosition, engine.duration)
        } else if (state.replay != null) state.replayPosition = engine.currentPosition
        else if (state.title == null) model.localPosition = engine.currentPosition
        else if (state.title.canResume) model.checkpoint(engine.currentPosition, duration = engine.duration)
    }

    private fun finishPartyPlayback() {
        draining?.cancel()
        engine.stop()
        reservation?.close()
    }

    private fun pauseBuffer(paused:Boolean) {
        val buffer=gate ?: return
        if(ended || reservation?.closed==true || resuming)return
        draining?.cancel()
        if(paused) {
            if(parked)return
            buffer.pause()
            draining=pauseScope.launch {
                // Very short pauses should not interrupt an existing transfer.
                delay(750)
                while(!withContext(Dispatchers.IO) { buffer.drain() })delay(500)
                if(engine.playWhenReady || model.screen.value!==state)return@launch
                parked=true
                transfer=pauseScope.launch {
                    try { model.pauseStream(state,true) }
                    catch(e:Exception) {
                        ensureActive()
                        // The response may have been lost. Always reauthorize before reading.
                    }
                }
            }
        } else if(!parked) buffer.resume()
        else {
            resuming=true
            engine.pause()
            pauseScope.launch {
                transfer?.join()
                try {
                    model.pauseStream(state,false)
                    if(model.screen.value!==state)return@launch
                    parked=false
                    buffer.resume()
                    status(null)
                    if (party == null) engine.play()
                } catch(e:Exception) {
                    ensureActive()
                    party?.resumeFailed(e is ServerError && e.status == 409)
                    status(if(e is ServerError && e.status==409) R.string.playback_limit else R.string.failed)
                    if(e is ServerError && e.status in listOf(401,403,404)) reservation?.close()
                } finally { resuming=false }
            }
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        pauseBuffer(!playWhenReady)
        watchBuffer()
        if (!playWhenReady) {
            reconnecting = false
            view.removeCallbacks(reconnect)
            save()
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
    ) {
        if(reason==Player.DISCONTINUITY_REASON_SEEK) {
            sinceSeek=newPosition.positionMs
            sought=true
        }
        // Older servers release on pause. Queue the viewer's explicit seek before
        // reauthorization reads the checkpoint, without resuming the old player.
        if (reason == Player.DISCONTINUITY_REASON_SEEK && state.title?.canResume == true &&
            ready && !pendingRestart && !engine.playWhenReady && engine.playerError == null &&
            reservation?.closed == true && model.screen.value === state) {
            val remote = state.stream.external
            if (remote != null) remote.position = newPosition.positionMs
            else model.checkpoint(newPosition.positionMs, duration = engine.duration)
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        view.removeCallbacks(ticker)
        if (isPlaying && engine.isPlaying && !parked && reservation?.closed != true) {
            retries.playing(android.os.SystemClock.elapsedRealtime())
            if (!recorded) {
                sinceSeek=engine.currentPosition
                recorded = true
                if (state.stream.external != null)
                    model.serverReport(state, ServerEvent.START, engine.currentPosition, engine.duration)
                else model.markPlayed(state)
            }
            if (pendingRestart) {
                // A failed prepare must leave the saved resume point intact.
                pendingRestart = false
                model.checkpoint(0)
            }
            if(ended) { completed=false; sought=false; sinceSeek=engine.currentPosition }
            ended = false
            state.finished = completed
            cancelCountdown()
            view.postDelayed(ticker, 5000)
        } else if (engine.playbackState != Player.STATE_ENDED) save()
    }

    override fun onPlayerError(error: PlaybackException) {
        view.removeCallbacks(stalled)
        if (alternate && engine.playWhenReady) {
            scheduleReconnect(0)
            return
        }
        // For an extensionless addon link the final response can identify the
        // manifest only after Media3 selected its extractor. Retry once.
        if (!triedManifest && addonMedia?.manifest != null && !recorded) {
            triedManifest = true
            activeFormat = addonMedia.manifest
            reconnecting = true
            view.post(openPlaylist)
            return
        }
        if (timing.decodeForSpeed && error.errorCode in setOf(
                PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED)) {
            reconnecting = true
            view.post(restore)
            return
        }
        if (broadcast && !ready && engine.playWhenReady && reservation?.closed != true &&
            model.tryNextLiveLink(state)) return
        val expired = state.timeshift && (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        if ((!state.timeshift || expired) && state.title?.kind == "live" && engine.playWhenReady && reservation?.closed != true) {
            val wait = retries.retry(if (expired) PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW else error.errorCode,
                android.os.SystemClock.elapsedRealtime())
            if (wait != null) {
                scheduleReconnect(wait)
                return
            }
        }
        status(when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> R.string.decoder_failed
            else -> addonMedia?.problem ?: when {
                state.stream.folder != null -> R.string.folder_failed
                addonMedia != null -> R.string.addon_media_failed
                else -> R.string.failed
            }
        })
        capture?.cancel()
        model.liveFailed(state)
    }

    private val openPlaylist = Runnable {
        reconnecting = false
        if (model.screen.value === state && reservation?.closed != true) {
            prepare(formats.item(activeFormat), engine.currentPosition)
            engine.prepare()
        }
    }

    private val restore = Runnable {
        reconnecting = false
        if (model.screen.value === state && reservation?.closed != true) restoreAudio()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        watchBuffer()
        when (playbackState) {
            Player.STATE_IDLE -> Unit
            Player.STATE_BUFFERING -> status(if (recorded) R.string.rebuffering else R.string.loading)
            Player.STATE_READY -> { ready = true; showTrackStatus(engine.currentTracks) }
            Player.STATE_ENDED -> {
                if (ended || model.screen.value !== state) return
                if (alternate && engine.playWhenReady) {
                    scheduleReconnect(0)
                    return
                }
                ended = true
                if (!recorded) model.liveFailed(state)
                if (!recorded || pendingRestart) return
                if (state.title == null) model.localPosition = 0
                else if (state.title.canResume) {
                    if(sought && !completed && engine.currentPosition<=sinceSeek && skip?.skippedEnd!=true)return
                    state.finished = true
                    if (state.stream.external != null)
                        model.serverReport(state, ServerEvent.STOP, engine.currentPosition, engine.duration)
                    else if(!completed)model.checkpoint(0, watched = true,duration=engine.duration)
                    completed=true
                    val target = nextEpisode
                    if (party == null && target != null && skip?.dismissed!=true && defaults.autoplay > 0 && view.hasWindowFocus()) {
                        countdown = EpisodeCountdown(design, target, defaults.autoplay) {
                            if (ended && engine.playbackState == Player.STATE_ENDED) switchEpisode(true)
                        }.also { it.show() }
                    }
                }
            }
        }
    }

    fun release() {
        party?.release()
        captions?.release()
        pauseScope.cancel()
        gate?.release()
        cancelCountdown()
        view.removeCallbacks(reconnect)
        view.removeCallbacks(openPlaylist)
        view.removeCallbacks(restore)
        view.removeCallbacks(stalled)
        skip?.release()
        if (options.isInitialized()) options.value.dismiss()
        matching?.let {
            engine.removeAnalyticsListener(it)
            it.release()
        }
        engine.removeAnalyticsListener(info)
        speed?.release()
        if (tracks.isInitialized()) tracks.value.dismiss()
        save()
        view.removeCallbacks(ticker)
        engine.removeListener(this)
        reservation?.let {
            engine.removeListener(it)
            it.close()
        }
        if (view is RadioView) engine.removeListener(view)
        if (view is PlayerView) view.player = null
        engine.release()
        capture?.let { job ->
            job.cancel()
            job.invokeOnCompletion {
                Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) { shiftDirectory?.deleteRecursively() }
            }
        }
    }
}

// Media3 can start playing after a seek without a change in playWhenReady.
// Once released, this player can only hand off to a newly authorized player.
internal class ReservationListener(
    private val pause: () -> Unit,
    private val release: () -> Unit,
    private val reopen: () -> Unit,
    private val retrying: () -> Boolean = { false },
    private val keepPaused: Boolean = false
) : Player.Listener {
    var closed = false
        private set
    private var reopening = false

    fun close() {
        if (closed) return
        closed = true
        release()
    }

    private fun finish() {
        close()
        pause()
    }

    private fun checkStart() {
        if (!closed || reopening) return
        reopening = true
        pause()
        reopen()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady) checkStart() else if (!keepPaused) close()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) checkStart()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED && !retrying()) finish()
    }

    override fun onPlayerError(error: PlaybackException) {
        if (!retrying()) finish()
    }
}
