package dev.nuvora.player

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

internal data class ServerLibrary(val id: String, val name: String, val shows: Boolean = false)
internal data class ServerCut(val id: String, val size: Long, val height: Int, val formats: String,
                              val tracks: TrackLines = TrackLines(), val other: String = "")
internal data class ServerVideo(val id: String, val name: String, val episode: Boolean, val ms: Long,
                                val duration: Long, val watched: Boolean, val match: String? = null,
                                val cuts: List<ServerCut> = emptyList(), val selectedCut: String? = null,
                                val show: String? = null, val series: String? = null, val season: Int? = null,
                                val number: Int? = null, val year: Int? = null) {
    // External ids are never used as local library keys.
    fun title() = Title(0, name, "", if (episode) "episode" else "vod", ms / 1000.0, false,
        (duration / 1000).toInt().takeIf { it > 0 }, watched = watched)
}
internal data class ServerPage(val videos: List<ServerVideo>, val more: Boolean)
internal const val SERVER_PAGE = 40
private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

internal class MediaServer(val account: ServerAccount) {
    private val plex = account.system == MediaSystem.PLEX
    private val emby = account.system == MediaSystem.EMBY
    private val prefix = if (emby) "/emby" else ""
    private val user = account.user
    private val items = if (emby) "/emby/Users/$user/Items" else "/Items"
    val transport = ServerTransport(account.origin, if (plex)
        plexHeaders(account.device) + ("X-Plex-Token" to account.token)
        else browserHeaders(account.system, account.device, account.token))

    private fun container(path: String) = transport.json(path).getJSONObject("MediaContainer")

    fun libraries(): List<ServerLibrary> {
        val rows = if (plex) container("/library/sections").optJSONArray("Directory") ?: JSONArray()
            else transport.json(if (emby) "/emby/Users/$user/Views" else "/UserViews?userId=$user")
                .getJSONArray("Items")
        return rows.objects().mapNotNull { item ->
            if (plex) {
                val type = item.optString("type")
                if (type !in listOf("movie", "show")) return@mapNotNull null
                ServerLibrary(mediaId(item.getString("key")), item.getString("title").take(200), type == "show")
            } else {
                if (item.optString("CollectionType").lowercase() in
                    listOf("music", "photos", "livetv", "books", "playlists")) return@mapNotNull null
                ServerLibrary(mediaId(item.getString("Id")), item.getString("Name").take(200))
            }
        }
    }

    private fun video(item: JSONObject): ServerVideo? {
        val type = item.optString(if (plex) "type" else "Type").lowercase()
        if (type !in listOf("movie", "episode")) return null
        val id = mediaId(item.getString(if (plex) "ratingKey" else "Id"))
        val series = item.optString(if (plex) "grandparentTitle" else "SeriesName", "")
        val title = item.getString(if (plex) "title" else "Name")
        val name = if (series.isBlank()) title else "$series · $title"
        val data = item.optJSONObject("UserData")
        val privatePoint=account.positions?.get(id)
        val offset = if(account.service!=null)((privatePoint?.seconds?:0.0)*1000).toLong() else if (plex) item.optLong("viewOffset") else (data?.optLong("PlaybackPositionTicks") ?: 0) / 10000
        val duration = if (plex) item.optLong("duration") else item.optLong("RunTimeTicks") / 10000
        val watched = if(account.service!=null)privatePoint?.watched==true else if (plex) item.optInt("viewCount") > 0 else data?.optBoolean("Played") == true
        return ServerVideo(id, name.take(300), type == "episode", offset.coerceIn(0, 31536000000L),
            duration.coerceIn(0, 31536000000L), watched, match(item, series.ifBlank { name }, type == "episode"), cuts(item),
            show = series.take(300).ifBlank { null },
            series = (item.opt(if (plex) "grandparentRatingKey" else "SeriesId") as? String) ?: series.ifBlank { null },
            season = item.optInt(if (plex) "parentIndex" else "ParentIndexNumber", -1).takeIf { it >= 0 },
            number = item.optInt(if (plex) "index" else "IndexNumber", -1).takeIf { it >= 0 },
            year = item.optInt(if (plex) "year" else "ProductionYear").takeIf { it in 1880..2099 })
    }

    private fun cuts(item: JSONObject): List<ServerCut> {
        val sources = item.optJSONArray(if (plex) "Media" else "MediaSources") ?: return emptyList()
        return sources.objects().mapNotNull { source ->
            val id = source.optString(if (plex) "id" else "Id", "")
            if (!id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) return@mapNotNull null
            val part = source.optJSONArray("Part")?.optJSONObject(0)
            val streams = (if (plex) part?.optJSONArray("Stream") else source.optJSONArray("MediaStreams"))
                ?.objects().orEmpty().ifEmpty {
                    if (!plex && sources.length() == 1) item.optJSONArray("MediaStreams")?.objects().orEmpty() else emptyList()
                }
            fun track(type: String, code: Int) = streams.firstOrNull {
                if (plex) it.optInt("streamType") == code else it.optString("Type") == type
            }
            val video = track("Video", 1)
            val audio = track("Audio", 2)
            val height = if (plex) source.optInt("height") else video?.optInt("Height") ?: 0
            val size = if (plex) part?.optLong("size") ?: 0 else source.optLong("Size")
            val tags = if (plex) listOf(source.optString("videoCodec"), source.optString("audioCodec"),
                audio?.optString("languageCode")) else listOf(video?.optString("Codec"), video?.optString("VideoRangeType"),
                audio?.optString("Codec"), audio?.optString("Language"))
            val bitrate = if (plex) source.optLong("bitrate") else source.optLong("Bitrate") / 1000
            val subtitles = streams.filter {
                if (plex) it.optInt("streamType") == 3 else it.optString("Type") == "Subtitle"
            }.map { it.optString(if (plex) "languageCode" else "Language") }
                .filter { it.matches(Regex("[a-zA-Z-]{2,12}")) }.distinct().take(6)
            val formats = tags.filterNotNull().filter { it.matches(Regex("[a-zA-Z0-9._-]{1,24}")) }
                .joinToString(" · ") { it.uppercase() }
            val info = listOfNotNull(formats.takeIf { it.isNotEmpty() },
                bitrate.takeIf { it > 0 }?.let { "$it kb/s" },
                subtitles.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "CC ")).joinToString(" · ")
            val languages = streams.filter {
                if (plex) it.optInt("streamType") == 2 else it.optString("Type") == "Audio"
            }.map(::audioLine).audioSummary()
            val tracks = TrackLines(videoLine(video ?: source, source),
                languages.ifEmpty { audioLine(source) })
            ServerCut(id, size, height.takeIf { it in 1..16384 } ?: 0, info, tracks,
                info.removePrefix(formats).removePrefix(" · "))
        }.distinctBy { it.id }
    }

    private fun match(item: JSONObject, name: String, episode: Boolean): String? {
        val providers = item.optJSONObject("ProviderIds")
        val ids = if (plex) item.optJSONArray("Guid")?.objects().orEmpty().map {
            it.optString("id").replace("://", ":")
        } else listOf(providers?.optString("Imdb").orEmpty(), "tmdb:"+providers?.optString("Tmdb"),
            "tvdb:"+providers?.optString("Tvdb"))
        val key = ids.firstNotNullOfOrNull { MediaMatch.external(it, episode) }.orEmpty()
        val year = if (episode) "" else item.optString(if (plex) "year" else "ProductionYear", "")
        return MediaMatch.identify("$name $year", episode, key,
            item.optInt(if (plex) "parentIndex" else "ParentIndexNumber", -1).takeIf { it >= 0 },
            item.optInt(if (plex) "index" else "IndexNumber", -1).takeIf { it >= 0 })
    }

    fun page(library: ServerLibrary, page: Int, versions: Boolean = false): ServerPage {
        require(page in 0..1000000)
        val start = page * SERVER_PAGE
        val key = mediaId(library.id)
        val fields = if (versions) "ProviderIds,MediaSources,MediaStreams" else "ProviderIds"
        val response = if (plex) container("/library/sections/$key/all?type=${if (library.shows) 4 else 1}" +
            "&X-Plex-Container-Start=$start&X-Plex-Container-Size=$SERVER_PAGE")
        else transport.json("$items?UserId=$user&ParentId=$key&Recursive=true&IncludeItemTypes=Movie,Episode" +
            "&Fields=$fields&EnableUserData=true&EnableImages=false&SortBy=SortName&SortOrder=Ascending&StartIndex=$start&Limit=$SERVER_PAGE")
        val rows = if (plex) response.optJSONArray("Metadata") ?: JSONArray() else response.getJSONArray("Items")
        require(rows.length() <= SERVER_PAGE)
        val count = response.optInt(if (plex) "totalSize" else "TotalRecordCount", -1)
        return ServerPage(rows.objects().mapNotNull(::video),
            if (count < 0) rows.length() == SERVER_PAGE else rows.length() > 0 && start + rows.length() < count)
    }

    // Recheck the provider's current user view, even when the player has buffered the entire clip.
    fun checkAccess(library: ServerLibrary, id: String): JSONObject {
        if (libraries().none { it.id == library.id }) throw MediaDenied()
        val key = mediaId(id)
        val item = if (plex) container("/library/metadata/$key").getJSONArray("Metadata").getJSONObject(0)
            else transport.json("$items/$key?UserId=$user")
        if (plex && item.has("librarySectionID") && item.optString("librarySectionID") != library.id)
            throw MediaDenied()
        if (video(item)?.id != id || item.optString("PlayAccess") in listOf("None", "Restricted"))
            throw MediaDenied()
        return item
    }

    fun current(library: ServerLibrary, id: String) = requireNotNull(video(checkAccess(library, id)))

    fun tracks(library: ServerLibrary, id: String, cut: String?): TrackLines {
        val item=checkAccess(library,id)
        val versions=cuts(item)
        versions.firstOrNull { cut.isNullOrEmpty() || it.id==cut }?.let { return it.tracks }
        if(plex || versions.isNotEmpty() || !cut.isNullOrEmpty() && cut!=id) return TrackLines()
        val streams=item.optJSONArray("MediaStreams")?.objects().orEmpty()
        val video=streams.firstOrNull { it.optString("Type")=="Video" && !it.optBoolean("IsImage") && !it.optBoolean("IsExternal") }
        val audio=streams.filter { it.optString("Type")=="Audio" }
        return TrackLines(video?.let { videoLine(it) }.orEmpty(),audio.map(::audioLine).audioSummary())
    }

    fun resolve(library: ServerLibrary, id: String, transcode: Boolean, cut: String? = null): ServerPlayback {
        val item = checkAccess(library, id)
        val current = requireNotNull(video(item)).copy(selectedCut = cut)
        if (plex) {
            val index = if (cut == null) 0 else item.getJSONArray("Media").objects()
                .indexOfFirst { it.optString("id") == cut }.also { if (it < 0) throw MediaUnavailable() }
            val session = deviceId()
            val path = if (transcode) {
                val query = "?path=%2Flibrary%2Fmetadata%2F$id" +
                    "&mediaIndex=$index&partIndex=0&directPlay=0&directStream=0&protocol=hls&location=lan" +
                    "&videoQuality=100&maxVideoBitrate=8000&videoResolution=1920x1080&session=$session"
                val decision = container("/video/:/transcode/universal/decision$query")
                if (decision.optInt("generalDecisionCode") >= 2000) throw MediaDenied()
                "/video/:/transcode/universal/start.m3u8$query"
            } else {
                val parts = item.getJSONArray("Media").getJSONObject(index).getJSONArray("Part")
                if (parts.length() != 1) throw MediaUnavailable()
                parts.getJSONObject(0).getString("key").also { require(it.startsWith("/library/parts/")) }
            }
            return ServerPlayback(this, library, current, safePath(path), transcode, session, "")
        }

        val profile = JSONObject("""{
            "Name":"Nuvora Android","MaxStreamingBitrate":8000000,
            "DirectPlayProfiles":[{"Type":"Video","Container":"mp4,mkv,webm,mov,ts,m4v,avi"}],
            "TranscodingProfiles":[{"Type":"Video","Context":"Streaming","Protocol":"hls",
              "Container":"ts","VideoCodec":"h264","AudioCodec":"aac","MaxAudioChannels":"2",
              "MinSegments":1,"BreakOnNonKeyFrames":true}]
        }""")
        val request = JSONObject().put("UserId", user).put("DeviceProfile", profile)
            .put("EnableDirectPlay", !transcode).put("EnableDirectStream", !transcode)
            .put("EnableTranscoding", transcode).put("AllowVideoStreamCopy", !transcode)
            .put("AllowAudioStreamCopy", !transcode)
        if (cut != null) request.put("MediaSourceId",mediaId(cut))
        val info = transport.json("$prefix/Items/$id/PlaybackInfo?UserId=$user", request)
        val session = mediaId(info.getString("PlaySessionId"))
        val source = info.getJSONArray("MediaSources").objects().firstOrNull {
            if (cut != null && it.optString("Id") != cut) false
            else if (transcode) it.optBoolean("SupportsTranscoding") && !it.isNull("TranscodingUrl")
            else it.optBoolean("SupportsDirectPlay") || it.optBoolean("SupportsDirectStream")
        } ?: throw MediaUnavailable()
        val sourceId = mediaId(source.getString("Id"))
        val path = if (transcode) {
            val relative = source.getString("TranscodingUrl")
            if (emby && relative.startsWith("/Videos/", true)) prefix + relative else relative
        } else "$prefix/Videos/$id/stream?Static=true&MediaSourceId=$sourceId&PlaySessionId=$session"
        return ServerPlayback(this, library, current, safePath(path), transcode, session, sourceId)
    }

    private fun safePath(path: String): String {
        require(path.startsWith("/") && !path.startsWith("//") && path.length <= 8192)
        val uri = URI(path)
        require(uri.rawAuthority == null && uri.rawFragment == null && uri.normalize() == uri)
        // Authentication is supplied on every read, including segments.
        val query = uri.rawQuery?.split("&")?.filterNot { it.substringBefore('=').equals("api_key", true) }
        return account.origin + uri.rawPath + if (query.isNullOrEmpty()) "" else "?" + query.joinToString("&")
    }
}

internal enum class ServerEvent { START, PROGRESS, PAUSE, STOP }

internal class ServerPlayback(
    val server: MediaServer, val library: ServerLibrary, val video: ServerVideo, val url: String,
    val transcode: Boolean, private val session: String, private val source: String
) {
    private val plex = server.account.system == MediaSystem.PLEX
    private val prefix = if (server.account.system == MediaSystem.EMBY) "/emby" else ""
    private val transport = server.transport
    @Volatile var position = video.ms
    @Volatile var started = false
    @Volatile var finished = false
    private var stopped = false

    // All reports for one player use the serialized worker, including teardown.
    fun report(event: ServerEvent, ms: Long, duration: Long) {
        if (stopped || (server.account.service!=null && !server.account.providerProgress)) return
        if (event == ServerEvent.STOP) stopped = true
        if (plex) {
            val state = when (event) {
                ServerEvent.PAUSE -> "paused"
                ServerEvent.STOP -> "stopped"
                else -> "playing"
            }
            transport.request("/:/timeline?ratingKey=${video.id}&key=%2Flibrary%2Fmetadata%2F${video.id}" +
                "&state=$state&time=$ms&duration=$duration&identifier=com.plexapp.plugins.library&hasMDE=1")
        } else {
            val suffix = when (event) {
                ServerEvent.START -> ""
                ServerEvent.STOP -> "/Stopped"
                else -> "/Progress"
            }
            transport.request("$prefix/Sessions/Playing$suffix", JSONObject().put("ItemId", video.id)
                .put("MediaSourceId", source).put("PlaySessionId", session).put("PositionTicks", ms * 10000)
                .put("IsPaused", event == ServerEvent.PAUSE).put("CanSeek", true)
                .put("PlayMethod", if (transcode) "Transcode" else "DirectPlay"))
        }
    }

    fun close() {
        try {
            if (started) report(ServerEvent.STOP, position, video.duration)
        } finally {
            if (transcode) {
                if (plex) transport.request("/video/:/transcode/universal/stop?session=$session")
                else transport.request("$prefix/Videos/ActiveEncodings?DeviceId=${server.account.device}&PlaySessionId=$session",
                    method = "DELETE")
            }
        }
    }
}
