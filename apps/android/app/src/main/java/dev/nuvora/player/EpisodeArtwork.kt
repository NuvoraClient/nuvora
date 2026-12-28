package dev.nuvora.player

import android.graphics.Bitmap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal data class EpisodeArtwork(val bitmap: Bitmap, val still: Boolean)

// A synced checkpoint includes coordinates but no provider URLs. A series
// backdrop on a local checkpoint also says nothing about the episode still.
internal fun CatalogPlay.stillUrl(): String {
    val ep = episode ?: return ""
    return ep.image.takeUnless { it == film.poster || it == film.background }.orEmpty()
}

internal suspend fun Cinema.episodeArtwork(play: CatalogPlay, side: Int, priority: ArtPriority): EpisodeArtwork? {
    val episode = requireNotNull(play.episode)
    val film = play.film
    val tried = mutableSetOf<String>()
    suspend fun landscape(url: String): Bitmap? {
        if (url.isBlank() || !tried.add(url)) return null
        val bitmap = try { net.image(url,side,priority) } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
        return bitmap?.takeIf { it.width > it.height }
    }
    fun Film.match() = episodes.firstOrNull { it.season == episode.season && it.number == episode.number }

    landscape(play.stillUrl())?.let { return EpisodeArtwork(it,true) }
    val known = film.match()
    val resolved = if (known == null && (film.id.imdb || film.id.startsWith("addon:"))) {
        withTimeoutOrNull(1500) {
            try { details(film) } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
        }
    } else null
    val detail = resolved ?: film
    val matching = known ?: detail.match()
    if (matching != null) {
        landscape(CatalogPlay(detail,matching).stillUrl())?.let { return EpisodeArtwork(it,true) }
    }
    // Never place a vertical season cover inside a wide episode tile.
    for (url in listOf(detail.background,film.background,net.preview(film)?.background.orEmpty())) {
        landscape(url)?.let { return EpisodeArtwork(it,false) }
    }
    return null
}
