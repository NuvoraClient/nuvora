package dev.nuvora.player

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import java.io.File

// A read-only tree containing only the synthetic movie in the disposable APK's private cache.
class TvDrive : ContentProvider() {
    companion object {
        @Volatile var mounted = true
        @Volatile var hold = false
        @Volatile var reading = false
    }
    private val clip get() = File(requireNotNull(context).cacheDir, "clip.mp4")
    override fun onCreate() = true
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = error("read only")
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = error("read only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = error("read only")
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        check(mode == "r" && mounted)
        return ParcelFileDescriptor.open(clip, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       args: Array<out String>?, sort: String?) = if (!mounted) null else
        MatrixCursor(projection).apply {
            if (uri.lastPathSegment == "children") {
                if (hold) {
                    reading = true
                    try { while (hold) Thread.sleep(25) } finally { reading = false }
                    addRow(arrayOf<Any>("late", "late.mp4", "video/mp4", clip.length()))
                }
                addRow(arrayOf<Any>("film", "clip.mp4", "video/mp4", clip.length()))
            } else addRow(arrayOf("Test drive", Document.MIME_TYPE_DIR))
        }
}
