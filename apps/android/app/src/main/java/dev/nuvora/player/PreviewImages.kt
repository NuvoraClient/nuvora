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

internal data class TvCoverArt(val uri: Uri, val portrait: Boolean)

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
        return listOf(item.image,film?.background.orEmpty(),poster).filter(String::isNotBlank).distinct()
    }

    private fun name(scope: String, item: TvListing, urls: List<String>) =
        syncHash("$scope|${item.key}|" + urls.joinToString("|").ifEmpty { "title|${item.title}" })

    fun cached(item: TvListing, scope: String): TvCoverArt? {
        val name = name(scope,item,urls(item))
        for (portrait in listOf(false,true)) {
            val path = File(root,if (portrait) "$name-t.jpg" else "$name-w.jpg")
            if (path.isFile) return TvCoverArt(uri(path),portrait)
        }
        return null
    }

    suspend fun load(cinema: Cinema, item: TvListing, scope: String): TvCoverArt? {
        val urls = urls(item)
        val name = name(scope,item,urls)
        for (address in urls) {
            val bitmap = try { cinema.net.image(address,480) }
                catch (_: Exception) { currentCoroutineContext().ensureActive(); null } ?: continue
            currentCoroutineContext().ensureActive()
            val portrait = bitmap.height > bitmap.width
            val file = File(root,if (portrait) "$name-t.jpg" else "$name-w.jpg")
            encode(bitmap,portrait,file)
            return TvCoverArt(uri(file),portrait)
        }
        if (urls.isNotEmpty()) return null
        val file = File(root,"$name-w.jpg")
        val card = titleCard(item.title.tvLabel())
        try { encode(card,false,file) } finally { card.recycle() }
        return TvCoverArt(uri(file),false)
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
        val ratio = minOf(image.width.toFloat()/width,image.height.toFloat()/height)
        val x = (image.width - width*ratio).toInt()/2
        val y = (image.height - height*ratio).toInt()/2
        Canvas(cover).drawBitmap(image, Rect(x,y,image.width-x,image.height-y),
            Rect(0,0,width,height), Paint(Paint.FILTER_BITMAP_FLAG))
        val save = AtomicFile(target)
        val out = save.startWrite()
        try {
            check(cover.compress(Bitmap.CompressFormat.JPEG,88,out))
            save.finishWrite(out)
        } catch (error: Exception) {
            save.failWrite(out)
            throw error
        } finally { cover.recycle() }
    }
}
