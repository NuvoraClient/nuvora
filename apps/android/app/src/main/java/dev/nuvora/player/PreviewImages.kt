package dev.nuvora.player

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.LinearGradient
import android.graphics.Shader
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.res.ResourcesCompat
import android.media.tv.TvContract
import android.net.Uri
import android.util.AtomicFile
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class PreviewImages : FileProvider()

internal data class TvCoverArt(val uri: Uri, val portrait: Boolean, val provisional: Boolean = false)

// Only bounded, re-encoded app artwork can be read by the TV home app.
// Provider URLs, tokens, and the rest of the media cache stay private.
internal class TvArtwork(private val context: Context) {
    private val root = File(context.cacheDir, "tv-previews")
    private val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    private val readers by lazy {
        val pm = context.packageManager
        listOfNotNull(pm.resolveActivity(home,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName,
            pm.resolveContentProvider(TvContract.AUTHORITY,0)?.packageName).distinct()
    }
    private fun uri(file: File) = FileProvider.getUriForFile(context,context.packageName+".preview-art",file)
    fun allow(uri: Uri) {
        for (reader in readers) {
            runCatching { context.grantUriPermission(reader,uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }
    fun restoreGrants() {
        for (file in root.listFiles().orEmpty()) if (file.extension == "jpg") allow(uri(file))
    }
    fun retain(used: Set<Uri>) {
        for (file in root.listFiles().orEmpty()) {
            val address = uri(file)
            if (address !in used) {
                context.revokeUriPermission(address,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                file.delete()
            }
        }
    }

    private fun urls(item: TvListing): List<String> {
        val film = item.film
        val id = film?.id ?: (item.target as? TvTarget.Legacy)?.title?.movieId
        val poster = film?.poster.orEmpty().ifBlank {
            if (id?.imdb == true) "https://images.metahub.space/poster/small/$id/img" else ""
        }
        val background = film?.background.orEmpty()
        val choices = if (item.wide) listOf(item.image,background,poster) else listOf(poster,background)
        return choices.filter(String::isNotBlank).distinct()
    }

    private fun name(scope: String, item: TvListing, urls: List<String>) =
        syncHash("v3|$scope|${item.coverKey}|" + urls.joinToString("|").ifEmpty { "title|${item.title}" })

    fun cached(item: TvListing, scope: String): TvCoverArt? {
        val urls = urls(item)
        val name = name(scope,item,urls)
        for (portrait in if (item.wide) listOf(false) else listOf(false,true)) {
            val path = File(root,if (portrait) "$name-t.jpg" else "$name-w.jpg")
            if (path.isFile) return TvCoverArt(uri(path),portrait)
        }
        if (!item.wide) return null
        // Publish the episode badge immediately, even offline or if the batch
        // hits its deadline. A temporary rendition must not suppress retries.
        val retry = urls.isNotEmpty() || item.play?.episode != null
        val secondary = File(root,"$name-background.jpg")
        if (secondary.isFile) {
            val retryAfter = System.currentTimeMillis() - secondary.lastModified()
            return TvCoverArt(uri(secondary),false,provisional=retryAfter !in 0..1_800_000L)
        }
        val fallback = File(root,if (retry) "$name-fallback.jpg" else "$name-w.jpg")
        return runCatching {
            if (!fallback.isFile) writeWide(null,item,fallback)
            TvCoverArt(uri(fallback),portrait=false,provisional=retry)
        }.getOrNull()
    }

    suspend fun load(cinema: Cinema, item: TvListing, scope: String): TvCoverArt? {
        val urls = urls(item)
        val name = name(scope,item,urls)
        val play = item.play
        if (item.wide && play?.episode != null) {
            val art = cinema.episodeArtwork(play,640,ArtPriority.BACKGROUND) ?: return null
            currentCoroutineContext().ensureActive()
            val file = File(root,if (art.still) "$name-w.jpg" else "$name-background.jpg")
            writeWide(art.bitmap,item,file)
            return TvCoverArt(uri(file),false)
        }
        var poster: Bitmap? = null
        for (address in urls) {
            val bitmap = try { cinema.net.image(address,if (item.wide) 640 else 480,ArtPriority.BACKGROUND) }
                catch (_: Exception) { currentCoroutineContext().ensureActive(); null } ?: continue
            currentCoroutineContext().ensureActive()
            if (item.wide && bitmap.width <= bitmap.height) {
                if (poster == null) poster = bitmap
                continue
            }
            val portrait = !item.wide && bitmap.height > bitmap.width
            val file = File(root,if (portrait) "$name-t.jpg" else "$name-w.jpg")
            if (item.wide) writeWide(bitmap,item,file) else encode(bitmap,portrait,file)
            return TvCoverArt(uri(file),portrait)
        }
        val file = File(root,"$name-w.jpg")
        if (item.wide) {
            if (poster == null && urls.isNotEmpty()) return null
            writeWide(poster,item,file)
        } else {
            if (urls.isNotEmpty()) return null
            val card = titleCard(item.title.tvLabel())
            try { encode(card,false,file) } finally { card.recycle() }
        }
        return TvCoverArt(uri(file),false)
    }

    private fun writeWide(image: Bitmap?, item: TvListing, file: File) {
        val card = wideCard(image, item.play?.episode)
        try { save(card,file) } finally { card.recycle() }
    }

    // The launcher renders title, duration and playback position separately.
    // Only the episode badge belongs in the 16:9 JPEG.
    internal fun wideCard(image: Bitmap?, episode: Installment?): Bitmap = createBitmap(640,360).also { card ->
        val canvas = Canvas(card)
        val ink = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (image == null) {
            ink.shader = LinearGradient(0f,0f,640f,360f,context.getColor(R.color.midnight),
                context.getColor(R.color.sky_dusk), Shader.TileMode.CLAMP)
            canvas.drawPaint(ink)
            ink.shader = null
            context.getDrawable(R.mipmap.ic_launcher)?.apply {
                setBounds(232,92,408,268)
                draw(canvas)
            }
        } else {
            crop(canvas,image,640,360)
        }
        if (episode != null) {
            val text = "S${episode.season} E${episode.number}"
            ink.typeface = ResourcesCompat.getFont(context,R.font.manrope)
            ink.textSize = 30f
            ink.isFakeBoldText = true
            ink.color = 0xe009090f.toInt()
            val right = 56f + ink.measureText(text)
            canvas.drawRoundRect(22f,278f,right,332f,14f,14f,ink)
            ink.color = context.getColor(R.color.text)
            canvas.drawText(text,39f,305f-(ink.ascent()+ink.descent())/2f,ink)
        }
    }

    // Playlist and local library entries often have no provider artwork.
    private fun titleCard(title: String) = createBitmap(480,270).also { bitmap ->
        val canvas = Canvas(bitmap)
        val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f,0f,480f,270f,context.getColor(R.color.midnight),
                context.getColor(R.color.violet),Shader.TileMode.CLAMP)
        }
        canvas.drawPaint(ink)
        context.getDrawable(R.mipmap.ic_launcher)?.apply {
            setBounds(28,24,80,76)
            draw(canvas)
        }
        ink.shader = null
        ink.color = context.getColor(R.color.text)
        ink.textSize = 23f
        ink.typeface = ResourcesCompat.getFont(context,R.font.manrope)
        canvas.drawText(context.getString(R.string.app_name),92f,59f,ink)
        ink.textSize = 36f
        ink.isFakeBoldText = true
        val text = StaticLayout.Builder.obtain(title,0,title.length,ink,412)
            .setEllipsize(TextUtils.TruncateAt.END).setMaxLines(3).setIncludePad(false).build()
        canvas.translate(34f,240f-text.height)
        text.draw(canvas)
    }

    private fun encode(image: Bitmap, portrait: Boolean, target: File) {
        val width = if (portrait) 320 else 480
        val height = if (portrait) 480 else 270
        val cover = createBitmap(width,height)
        try {
            crop(Canvas(cover),image,width,height)
            save(cover,target)
        } finally { cover.recycle() }
    }

    private fun crop(canvas: Canvas, image: Bitmap, width: Int, height: Int) {
        val ratio = minOf(image.width.toFloat()/width,image.height.toFloat()/height)
        val x = (image.width - width*ratio).toInt()/2
        val y = (image.height - height*ratio).toInt()/2
        canvas.drawBitmap(image, Rect(x,y,image.width-x,image.height-y),
            Rect(0,0,width,height), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    private fun save(cover: Bitmap, target: File) {
        val save = AtomicFile(target)
        val out = save.startWrite()
        try {
            check(cover.compress(Bitmap.CompressFormat.JPEG,88,out))
            save.finishWrite(out)
        } catch (error: Exception) {
            save.failWrite(out)
            throw error
        }
    }
}
