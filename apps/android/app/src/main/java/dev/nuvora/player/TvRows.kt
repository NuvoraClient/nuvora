package dev.nuvora.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.edit
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class TvRow(val label: String, val hint: String) {
    CONTINUE("Continue watching", "Movies and episodes in progress"),
    NEXT("Next up", "The next unwatched episode of each series"),
    COMBINED("Combined", "Continue watching first, then Next up without repeats"),
    WATCHLIST("Watchlist", "Your saved titles from My list")
}

internal const val TV_ROW_LIMIT = 16
private val linkInLabel = Regex("""(?i)\b(?:[a-z][a-z0-9+.-]*://|magnet:)\S+""")

internal fun String.tvLabel() = take(240).replace(linkInLabel,"…").replace('\n',' ').trim().ifBlank { "Nuvora" }

// A listing can only route to one of the app's existing detail screens.
internal sealed interface TvTarget {
    data class Catalog(val play: CatalogPlay) : TvTarget
    data class Legacy(val title: Title) : TvTarget
    data class Saved(val card: Card) : TvTarget
}

internal data class TvListing(
    val work: String, val title: String, val target: TvTarget, val seconds: Long = 0,
    val duration: Long = 0, val note: String = "", val wide: Boolean = true
) {
    val play get() = (target as? TvTarget.Catalog)?.play
    val key get() = play?.episode?.id?.let { "$work|$it" } ?: work
    val film get() = play?.film
    // The same movie may be a wide checkpoint and a Watchlist poster.
    // Keep its launch token and dismissal independent of the image rendition.
    val coverKey get() = if (wide) "wide|$key" else "saved|$key"
    val dismissal by lazy { syncHash(key) }
    val image get() = play?.episode?.image?.takeIf(String::isNotBlank)
        ?: film?.background?.takeIf(String::isNotBlank) ?: film?.poster.orEmpty()

    companion object {
        fun catalog(play: CatalogPlay) = TvListing("title:" + play.film.id, play.label, TvTarget.Catalog(play))
        fun saved(card: Card) = card.catalogFilm()?.let { catalog(CatalogPlay(it,null)).copy(wide=false) }
            ?: TvListing("saved:" + card.id,card.title,TvTarget.Saved(card),wide=false)
        fun legacy(item: Title) = TvListing(item.movieId?.let { "title:$it" } ?: "library:" + item.id,
            item.title,TvTarget.Legacy(item),item.seconds.toLong(),item.duration?.toLong() ?: 0)
    }
}

internal fun tvRows(selected: Set<TvRow>, activity: ActivityRows, next: List<CatalogPlay>,
    watchlist: List<Card>): Map<TvRow,List<TvListing>> {
    val partial = activity.visible.map {
        TvListing.catalog(it.play).copy(seconds=it.seconds,duration=it.duration,note=it.remaining)
    } + activity.unmatched.map(TvListing::legacy)
    val upcoming = next.map(TvListing::catalog)
    return selected.associateWith { row ->
        val items = when (row) {
            TvRow.CONTINUE -> partial
            TvRow.NEXT -> upcoming
            TvRow.COMBINED -> partial + upcoming
            TvRow.WATCHLIST -> watchlist.map(TvListing::saved)
        }
        items.distinctBy { it.work }.take(TV_ROW_LIMIT)
    }
}

internal suspend fun Cinema.tvRows(selected: Set<TvRow>, home: Screen.Home): Map<TvRow,List<TvListing>> =
    withContext(Dispatchers.IO) {
        val activity = if (TvRow.CONTINUE in selected || TvRow.COMBINED in selected)
            index.activityRows(home.shelves.ongoing) else ActivityRows()
        val saved = if (TvRow.WATCHLIST in selected) index.discover.picks(WATCHLIST,0) else emptyList()
        val next = if (TvRow.NEXT in selected || TvRow.COMBINED in selected) nextUp() else emptyList()
        tvRows(selected,activity,next,saved)
    }

// The launcher only sees a random-installation, per-profile digest. There is no
// externally supplied profile, URL, media identifier or playback instruction.
internal data class TvRequest(val scope: String, val row: TvRow, val token: String) {
    val viewer get() = if (scope.offlineScope()) scope else scope.substringAfterLast('-')
}

internal fun Context.previewIntent(token: String) = Intent(this,MainActivity::class.java)
    .setAction(Intent.ACTION_VIEW).setPackage(packageName)
    .setData(Uri.Builder().scheme("nuvora").authority(packageName).appendPath("preview").appendPath(token).build())
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

internal class TvChoices(private val context: Context) {
    private val data = context.getSharedPreferences("tv-previews",Context.MODE_PRIVATE)
    val owner get() = data.getString("owner",null)
    val cleanupPending get() = data.getBoolean("cleanup", false)
    fun cleaned() = data.edit { remove("cleanup") }

    fun selected(scope: String): Set<TvRow> {
        val ids = data.getStringSet("$scope.rows",null).orEmpty()
        return TvRow.entries.filterTo(linkedSetOf()) { it.name in ids }
    }

    fun choose(scope: String, row: TvRow, enabled: Boolean) {
        val rows = if (enabled) selected(scope) + row else selected(scope) - row
        data.edit {
            putStringSet("$scope.rows",rows.map { it.name }.toSet())
            if (!enabled && owner == scope) remove("tokens.${row.name}")
        }
    }

    fun activate(scope: String?) {
        if (owner == scope) return
        data.edit {
            if (scope == null) putBoolean("cleanup", true)
            putString("owner",scope)
            putString("salt",scope?.let { UUID.randomUUID().toString() })
            for (row in TvRow.entries) remove("tokens.${row.name}")
        }
    }

    fun token(row: TvRow, item: TvListing): String =
        syncHash(requireNotNull(data.getString("salt",null)) + "|" + row.name + "|" + item.key)

    private fun keys(row: TvRow) = data.getStringSet("tokens.${row.name}",null).orEmpty()
    private fun hidden(scope: String, row: TvRow) = data.getStringSet("$scope.hidden.${row.name}",null).orEmpty()

    fun visible(scope: String, row: TvRow, items: List<TvListing>): List<TvListing> {
        val hidden = hidden(scope,row)
        return if (hidden.isEmpty()) items else items.filterNot { it.dismissal in hidden }
    }

    // The public token rotates on profile changes. Keep the private dismissal
    // across restarts, separately for each row, episode and profile on this TV.
    fun published(scope: String, row: TvRow, entries: List<TvEntry>) {
        if (scope != owner || row !in selected(scope)) return
        val tickets = entries.map { it.token + ":" + it.item.dismissal }.toSet()
        if (keys(row) != tickets) data.edit { putStringSet("tokens.${row.name}",tickets) }
    }

    fun dismiss(row: TvRow, token: String): Boolean {
        val scope = owner ?: return false
        val tickets = keys(row)
        val match = tickets.singleOrNull { it.substringBefore(':') == token } ?: return false
        data.edit {
            putStringSet("$scope.hidden.${row.name}",hidden(scope,row) + match.substringAfter(':'))
            putStringSet("tokens.${row.name}", tickets - match)
        }
        return true
    }

    fun request(intent: Intent): TvRequest? {
        if (intent.action != Intent.ACTION_VIEW) return null
        val uri = intent.data ?: return null
        val token = uri.lastPathSegment ?: return null
        if (!token.matches(Regex("[a-f0-9]{64}")) || uri != context.previewIntent(token).data) return null
        val scope = owner ?: return null
        return selected(scope).firstOrNull { row -> keys(row).any { it.substringBefore(':') == token } }
            ?.let { TvRequest(scope,it,token) }
    }
}
