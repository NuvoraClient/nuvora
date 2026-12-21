package dev.nuvora.player

import android.content.Context
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class Replay(val playlist: Int?, val show: Programme)

internal fun Programme.canReplay(now: Long) = archiveDays in 1..365 &&
    stop - start in 1..604800 && stop <= now && start >= now - archiveDays * 86400L

internal fun Programme.guideLabel(context: Context, now: Long = System.currentTimeMillis() / 1000) =
    if (canReplay(now)) context.getString(R.string.replay_label, title) else title

private val zones by lazy { TimeZone.getAvailableIDs().toSet() }
internal fun archiveZone(zone: String) = zone.takeIf { it in zones }

private val livePath = Regex("""/live/([^/]+/[^/]+)/([0-9]+\.(?:ts|m3u8))""")

internal fun archivePath(uri: URI) = if (uri.rawQuery == null && uri.rawFragment == null)
    livePath.matchEntire(uri.rawPath) else null

// Reuse only the original scheme, authority and encoded path segments. No provider URL templates.
internal fun Replay.timeshift(address: String, zone: String, playbackId: Int? = null): Stream {
    val uri = URI(playbackUrl(address))
    val path = archivePath(uri) ?: throw ServerError(404)
    if (archiveZone(zone) == null) throw ServerError(404)
    val clock = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getTimeZone(zone) }
    val start = clock.format(Date(show.start * 1000))
    val minutes = (show.stop - show.start / 60 * 60 + 59) / 60
    val (credentials, channel) = path.destructured
    val url = "${uri.scheme}://${uri.rawAuthority}/timeshift/$credentials/$minutes/$start/$channel"
    return Stream(playbackUrl(url), Position(0.0, 0), playbackId)
}
