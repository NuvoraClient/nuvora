package dev.nuvora.player

internal enum class ChannelAction(val step: Int) { DOWN(-1), UP(1), LAST(0) }

// Only a Media3 start advances history. A buffering or failed target can still go back.
internal class LiveChannels {
    private var current: Int? = null
    private var previous: Int? = null

    fun started(id: Int) {
        if (id == current) return
        previous = current
        current = id
    }

    fun lastFrom(id: Int) = if (id == current) previous else current
}

// Resolve IDs against the current filtered order, including for Last. Never substitute
// a neighbouring station when a refresh or a visibility change removed the anchor.
internal fun GuideRequest.channelTarget(
    id: Int, steps: Int, read: (GuideRequest) -> Page
): Title? {
    val page = read(copy(after = 0, anchor = id))
    val station = page.items.firstOrNull()?.takeIf { it.id == id } ?: return null
    if (steps == 0) return station
    if (steps > 0) return page.items[steps.coerceAtMost(page.items.lastIndex)].takeIf { it.id != id }
    val before = page.previous ?: return null
    val earlier = read(copy(after = before, anchor = null)).items
        .takeWhile { it.channelPosition < station.channelPosition }
    return earlier.getOrNull((earlier.size + steps).coerceAtLeast(0))
}
