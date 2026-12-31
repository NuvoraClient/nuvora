package dev.nuvora.player

// This key only travels with the active catalog playback. Never reuse a stream URL,
// playback grant, or provider credentials to open a different episode.
internal data class EpisodeSource(val origin: Origin, val provider: String, val edition: String) {
    // A scheduling hint only. Continuation still compares the full edition digest.
    var series: String? = null
}

internal fun WatchTab.addonSource(episode: Installment?, name: String, link: AddonLink? = null): EpisodeSource? {
    if (episode == null || addon.isBlank() || link?.unsupported != null) return null
    val group = (link?.hints?.opt("bingeGroup") as? String)?.trim().orEmpty()
    val file = (link?.hints?.opt("filename") as? String)?.substringAfterLast('/')?.substringAfterLast('\\')
    // A structured release filename is more reliable than an addon's decorated
    // summary. Keep the label too, since it can identify a mirror or debrid service.
    if (name.length + file.orEmpty().length + link?.detail.orEmpty().length > 12_288) return null
    val filename = file?.let {
        EpisodeRelease.describe(it, episode.season, episode.number, episode.title) ?: return null
    }
    val release = if (filename != null && EpisodeRelease.distinctRelease(filename)) {
        val label = EpisodeRelease.describe(name, episode.season, episode.number, episode.title, name) ?: return null
        "$label|$filename"
    } else {
        val text = listOfNotNull(name, link?.detail).joinToString("\n")
        EpisodeRelease.describe(text, episode.season, episode.number, episode.title, name) ?: return null
    }
    if (group.isBlank() && !EpisodeRelease.distinctRelease(release)) return null
    return EpisodeSource(origin, addon, positionDigest(group, release))
}

internal fun WatchTab.serverSource(owner: String, library: String, series: String, height: Int,
                                   tracks: TrackLines): EpisodeSource? {
    if (owner.isBlank() || library.isBlank() || series.isBlank()) return null
    return EpisodeSource(origin, owner, positionDigest(library, series, height.toString(), tracks.video, tracks.audio))
}

internal fun WatchTab.versionSource(episode: Installment?, row: Version): EpisodeSource? {
    if (episode == null || origin == Origin.ADDON) return null
    val info = row.extra
    val series = info.optString("series")
    if (row.source == Origin.SERVER) {
        return serverSource(row.owner, info.optString("library"), series, info.optInt("height"),
            TrackLines(info.optString("videoLine"), info.optString("audioLine")))
    }
    val owner = if (row.source == Origin.PLAYLIST) addon else row.owner
    if (owner.isBlank()) return null
    val release = EpisodeRelease.describe(row.title, episode.season, episode.number, episode.title) ?: return null
    // Indexed playlists already filter by catalog title and episode. Some M3U
    // and managed server imports have no series ID. Still require a named source.
    if (series.isBlank() && !EpisodeRelease.distinctRelease(release) &&
        (row.source != Origin.PLAYLIST || release.isBlank())) return null
    return EpisodeSource(origin, owner, positionDigest(series, info.optString("category"), release)).also { it.series=series.takeIf(String::isNotBlank) }
}
