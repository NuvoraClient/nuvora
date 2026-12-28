package dev.nuvora.player

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.tv.TvContract
import android.media.tv.TvContract.Channels
import android.media.tv.TvContract.PreviewPrograms as Programs
import android.net.Uri
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap

internal data class PublishedChannel(val id: Long, val visible: Boolean)
internal data class TvEntry(val item: TvListing, val token: String, val cover: TvCoverArt?)

@RequiresApi(26)
internal class TvPreviewStore(private val context: Context) {
    private val resolver = context.contentResolver
    private val prefix = "nuvora-preview-"
    private val fallback = Uri.Builder().scheme("android.resource").authority(context.packageName)
        .appendPath("mipmap").appendPath("nuvora_banner").build()

    // Never modify live TV inputs, another app's rows or the system Watch Next feed.
    fun channels(): Map<TvRow, PublishedChannel> {
        val columns = arrayOf(Channels._ID,Channels.COLUMN_PACKAGE_NAME,Channels.COLUMN_TYPE,
            Channels.COLUMN_INTERNAL_PROVIDER_ID,Channels.COLUMN_BROWSABLE)
        return buildMap {
            requireNotNull(resolver.query(Channels.CONTENT_URI,columns,null,null,null)).use { rows ->
                while (rows.moveToNext()) {
                    if (rows.getString(1) != context.packageName || rows.getString(2) != Channels.TYPE_PREVIEW) continue
                    val row = TvRow.entries.firstOrNull { rows.getString(3) == prefix + it.name } ?: continue
                    put(row,PublishedChannel(rows.getLong(0), rows.getInt(4) == 1))
                }
            }
        }
    }

    private fun create(row: TvRow): PublishedChannel {
        val launch = Intent(context,MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val fields = ContentValues().apply {
            put(Channels.COLUMN_TYPE,Channels.TYPE_PREVIEW)
            put(Channels.COLUMN_DISPLAY_NAME,row.label)
            put(Channels.COLUMN_DESCRIPTION,row.hint)
            put(Channels.COLUMN_INTERNAL_PROVIDER_ID,prefix + row.name)
            put(Channels.COLUMN_APP_LINK_INTENT_URI,launch.toUri(Intent.URI_INTENT_SCHEME))
        }
        val created = requireNotNull(resolver.insert(Channels.CONTENT_URI,fields))
        try {
            val logo = createBitmap(256,256)
            requireNotNull(context.getDrawable(R.mipmap.ic_launcher)).apply {
                setBounds(0,0,256,256)
                draw(Canvas(logo))
            }
            requireNotNull(resolver.openOutputStream(TvContract.buildChannelLogoUri(created))).use {
                check(logo.compress(Bitmap.CompressFormat.PNG,100,it))
            }
            return PublishedChannel(ContentUris.parseId(created),false)
        } catch (error: Exception) {
            resolver.delete(created,null,null)
            throw error
        }
    }

    fun reconcile(selected: Set<TvRow>): Map<TvRow,PublishedChannel> {
        val before = channels()
        for ((row, channel) in before) {
            if (row !in selected) resolver.delete(TvContract.buildChannelUri(channel.id),null,null)
        }
        return selected.associateWith { before[it] ?: create(it) }
    }

    // Treat even a forged broadcast as a hint. The OS must have disabled this
    // program on one of our own preview channels and its token must still exist.
    fun removeDisabled(id: Long, choices: TvChoices) {
        val uri = TvContract.buildPreviewProgramUri(id)
        val columns = arrayOf(Programs.COLUMN_CHANNEL_ID, Programs.COLUMN_INTERNAL_PROVIDER_ID, Programs.COLUMN_BROWSABLE)
        val (channel,token) = resolver.query(uri,columns,null,null,null)?.use {
            if (!it.moveToFirst() || it.isNull(2) || it.getInt(2) != 0) return
            it.getLong(0) to (it.getString(1) ?: return)
        } ?: return
        val row = channels().entries.singleOrNull { it.value.id == channel }?.key ?: return
        if (choices.dismiss(row,token)) resolver.delete(uri,null,null)
    }

    private fun fields(channel: Long, entry: TvEntry, weight: Int): ContentValues = ContentValues().apply {
        val item = entry.item
        val episode = item.play?.episode
        val kind = (item.target as? TvTarget.Saved)?.card?.kind
        val legacy = (item.target as? TvTarget.Legacy)?.title
        val type = when {
            episode != null || legacy?.kind == "episode" || kind == VideoKind.EPISODE -> Programs.TYPE_TV_EPISODE
            kind == VideoKind.SEASON -> Programs.TYPE_TV_SEASON
            item.film?.series == true || kind == VideoKind.SHOW -> Programs.TYPE_TV_SERIES
            else -> Programs.TYPE_MOVIE
        }
        put(Programs.COLUMN_CHANNEL_ID,channel)
        put(Programs.COLUMN_TYPE,type)
        put(Programs.COLUMN_INTERNAL_PROVIDER_ID,entry.token)
        put(Programs.COLUMN_TITLE,item.title.tvLabel())
        put(Programs.COLUMN_WEIGHT,weight)
        put(Programs.COLUMN_SHORT_DESCRIPTION,item.note.ifEmpty { context.getString(R.string.app_name) })
        if (episode != null) {
            put(Programs.COLUMN_EPISODE_TITLE,episode.title.tvLabel().take(200))
            put(Programs.COLUMN_SEASON_DISPLAY_NUMBER,episode.season.toString())
            put(Programs.COLUMN_EPISODE_DISPLAY_NUMBER,episode.number.toString())
        }
        fun milliseconds(value: Long) = (value.coerceIn(0,Int.MAX_VALUE/1000L)*1000).toInt()
        put(Programs.COLUMN_DURATION_MILLIS,milliseconds(item.duration))
        put(Programs.COLUMN_LAST_PLAYBACK_POSITION_MILLIS,milliseconds(item.seconds))
        put(Programs.COLUMN_INTENT_URI,context.previewIntent(entry.token).toUri(Intent.URI_INTENT_SCHEME))
        val image = (entry.cover?.uri ?: fallback).toString()
        put(Programs.COLUMN_POSTER_ART_URI,image)
        if (item.wide) {
            // Launchers may switch from poster to thumbnail on focus.
            put(Programs.COLUMN_THUMBNAIL_URI,image)
            put(Programs.COLUMN_THUMBNAIL_ASPECT_RATIO,Programs.ASPECT_RATIO_16_9)
        }
        put(Programs.COLUMN_POSTER_ART_ASPECT_RATIO,if (!item.wide && entry.cover?.portrait == true)
            Programs.ASPECT_RATIO_2_3 else Programs.ASPECT_RATIO_16_9)
    }

    fun publish(channel: PublishedChannel, entries: List<TvEntry>) {
        val prior = mutableMapOf<String,Pair<Uri,ByteArray?>>()
        val columns = arrayOf(Programs._ID,Programs.COLUMN_INTERNAL_PROVIDER_ID,Programs.COLUMN_INTERNAL_PROVIDER_DATA)
        requireNotNull(resolver.query(TvContract.buildPreviewProgramsUriForChannel(channel.id),columns,null,null,null)).use {
            while (it.moveToNext()) {
                prior[it.getString(1)] = TvContract.buildPreviewProgramUri(it.getLong(0)) to it.getBlob(2)
            }
        }
        val edits = ArrayList<ContentProviderOperation>()
        for ((i,entry) in entries.withIndex()) {
            val values = fields(channel.id,entry,entries.size-i)
            val fingerprint = syncHash(values.toString()).toByteArray()
            val present = prior.remove(entry.token)
            if (present?.second.contentEquals(fingerprint)) continue
            values.put(Programs.COLUMN_INTERNAL_PROVIDER_DATA,fingerprint)
            val operation = if (present == null) ContentProviderOperation.newInsert(Programs.CONTENT_URI)
                else ContentProviderOperation.newUpdate(present.first)
            edits += operation.withValues(values).build()
        }
        for ((uri, _) in prior.values) edits += ContentProviderOperation.newDelete(uri).build()
        if (edits.isNotEmpty()) resolver.applyBatch(TvContract.AUTHORITY,edits)
    }
}
