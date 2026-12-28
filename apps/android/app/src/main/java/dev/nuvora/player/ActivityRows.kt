package dev.nuvora.player

// Suppress one exact checkpoint. Neither the label nor provider identifiers
// appear in the sync record. Another episode or a new position brings it back.
internal class ResumeKey private constructor(val name: String, val point: String) {
    companion object {
        fun of(item: ContinueItem): ResumeKey {
            val play = item.play
            return ResumeKey("dismissed:" + syncHash("film:" + play.film.id),
                syncHash("${play.episode?.id ?: play.film.id}:${item.seconds}"))
        }
        fun of(item: Title) = ResumeKey("dismissed:" + syncHash("media:" + item.id),
            syncHash("${item.revision}:${item.seconds}"))
    }
}

internal fun UnifiedStore.Index.dismissed(key: ResumeKey) = journal.get(key.name) == key.point

internal fun UnifiedStore.Index.dismiss(key: ResumeKey, hide: Boolean = true) {
    journal.dismiss(key.name, key.point.takeIf { hide })
}

internal data class ActivityRows(
    val all: List<ContinueItem> = emptyList(),
    val visible: List<ContinueItem> = emptyList(),
    val unmatched: List<Title> = emptyList(),
)

// Catalog points take precedence even if hidden. Otherwise the same title
// could resurface as an old library entry on the next refresh.
internal fun UnifiedStore.Index.activityRows(ongoing: List<Title>): ActivityRows {
    val all = continuing()
    val filtered = journal.hasDismissals()
    val visible = if (!filtered) all else all.filterNot { dismissed(ResumeKey.of(it)) }
    val shows = all.mapNotNull { item ->
        val film = item.play.film
        if (film.series && film.year != null) MediaMatch.identify("${film.title} (${film.year})", false) else null
    }.toMutableSet()
    val unmatched = ongoing.filter { item ->
        if (!item.canResume || linked(item.id) != null || (filtered && dismissed(ResumeKey.of(item))) ||
            all.any { it.media == item.id ||
                (item.kind == "vod" && it.play.episode == null && item.movieId == it.play.film.id) }) return@filter false
        if (item.kind == "vod") {
            val key = MediaMatch.identify(item.title, false)
            if (key != null && all.any { !it.play.film.series && key in it.play.film.matches(null) }) return@filter false
            return@filter shows.add("movie:" + (item.movieId ?: key ?: item.id))
        }
        val key = MediaMatch.identify(item.title, true)
        key == null || !key.startsWith("name:") || shows.add(key.substringBeforeLast(':').substringBeforeLast(':'))
    }
    return ActivityRows(all, visible, unmatched)
}
