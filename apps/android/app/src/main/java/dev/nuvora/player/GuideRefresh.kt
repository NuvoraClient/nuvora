package dev.nuvora.player

// Read a bounded window without mutating the on-screen grid or its playback return position.
internal fun LibrarySource.guidePage(position: GuidePosition, member: Member): Screen.Timeline {
    val channel = position.channel
    var target = position
    var page = timeline(target.request)
    // An order slot may now belong to a different station. A missing anchor can return its neighbour.
    if (channel != null && target.anchor == null && page.items.none { it.id == channel } &&
        (target.after > 0 || page.next != null)) {
        val anchored = target.page(0).copy(anchor = channel, channel = channel)
        val moved = timeline(anchored.request)
        if (moved.items.firstOrNull()?.id == channel) {
            target = anchored
            page = moved
        }
    }
    if (target.anchor != null) {
        val slot = page.items.firstOrNull()?.channelPosition
        target = target.copy(after = slot?.minus(1) ?: page.previous ?: 0, anchor = null)
        if (slot == null && page.previous != null) page = timeline(target.request)
    }
    // A refresh can empty the last page, including the last favorite in a group.
    if (page.items.isEmpty() && target.after > 0) {
        target = target.page(page.previous ?: 0)
        page = timeline(target.request)
    }
    if (target.start < target.time && page.items.any { it.truncatedAt(target.time) }) {
        target = target.copy(start = target.time)
        page = timeline(target.request)
    }
    val lost = channel != null && page.items.none { it.id == channel }
    if (lost) target = target.copy(channel = null, before = null)
    return Screen.Timeline(member, page, target, if (lost) R.string.guide_selection_lost else null)
}

// Each read can decode fresh bitmaps. Equal pixels should leave focus and scroll untouched.
internal fun Page.sameGuide(other: Page): Boolean =
    total==other.total && preceding==other.preceding && next == other.next && previous == other.previous && items.size == other.items.size &&
        items.indices.all { i ->
            val a = items[i]
            val b = other.items[i]
            a.copy(logo = b.logo) == b && (a.logo === b.logo ||
                a.logo != null && b.logo != null && a.logo.sameAs(b.logo))
        }
