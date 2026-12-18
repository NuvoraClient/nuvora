package dev.nuvora.player

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.io.File
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceFolderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val tree = DocumentsContract.buildTreeDocumentUri("test.drive", "drive:Media")
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private class Drive(val clip: File) : ContentProvider() {
        var mounted = true
        override fun onCreate() = true
        override fun getType(uri: Uri) = null
        override fun insert(uri: Uri, values: ContentValues?) = error("read only")
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = error("read only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = error("read only")
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check(mode == "r" && mounted && DocumentsContract.getDocumentId(uri) == "drive:Media/film.mp4")
            return ParcelFileDescriptor.open(clip, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           args: Array<out String>?, sort: String?) = if (!mounted) null else
            MatrixCursor(projection).apply {
                if (uri.lastPathSegment == "children")
                    addRow(arrayOf<Any>("drive:Media/film.mp4", "film.mp4", "video/mp4", clip.length()))
                else addRow(arrayOf("Media", Document.MIME_TYPE_DIR))
            }
    }

    private inline fun <reified T : Screen> await(model: LibraryModel): T {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = model.screen.value
            if (state is T && (state !is Screen.Folders || !state.loading)) return state
            Thread.sleep(10)
        }
        error("Unexpected screen ${model.screen.value.javaClass.simpleName}")
    }

    @Test fun pickerRestoresReadGrantAndOneCheckpointAfterDriveRemoval() {
        val clip = File(app.cacheDir, "clip.mp4").also { it.writeBytes(byteArrayOf(3, 5, 7, 9)) }
        val drive = Drive(clip)
        drive.attachInfo(app, android.content.pm.ProviderInfo().apply { authority = "test.drive"; exported = true })
        ShadowContentResolver.registerProviderInternal("test.drive", drive)
        val models = ViewModelStore()
        val factory = viewModelFactory { initializer { LibraryModel(app, localKey = { key }, folderKey = { key }) } }
        val model = ViewModelProvider(models, factory)[LibraryModel::class.java]
        await<Screen.Welcome>(model)
        model.openLocal()
        await<Screen.Home>(model)
        model.openFolders()
        fun view() = await<Screen.Folders>(model).browser
        val actions = model.folders
        fun pick() {
            assertTrue(actions.startPick())
            actions.finishPick(tree)
            assertNull(view().notice)
            assertEquals(1, view().roots.single().count)
        }
        assertTrue(view().roots.isEmpty())
        assertTrue(actions.startPick())
        actions.finishPick(null)
        assertTrue(view().roots.isEmpty())
        pick()
        val resolver = app.contentResolver
        assertTrue(resolver.persistedUriPermissions.single().isReadPermission)
        assertFalse(resolver.persistedUriPermissions.single().isWritePermission)
        actions.browse()
        val item = view().page!!.items.single()
        actions.select(item)
        assertEquals(0L, view().progress)
        model.playFile()
        val source = await<Screen.Playing>(model).stream.folder!!
        source.reader().use { reader -> reader.open(item, 2).use { assertEquals(7, it.read()) } }
        model.checkpoint(12345)
        resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        model.verifySession()
        assertEquals(R.string.folder_denied, view().notice)
        assertEquals(12345L, view().progress)
        repeat(3) { model.folderBack() }
        pick()
        drive.mounted = false
        actions.rescan()
        assertEquals(R.string.folder_failed, view().notice)
        drive.mounted = true
        resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        actions.rescan()
        assertEquals(R.string.folder_denied, view().notice)
        assertTrue(runCatching { source.reader().open(item, 0) }.exceptionOrNull() is SecurityException)
        model.folderBack()
        pick()
        actions.browse()
        actions.select(view().page!!.items.single())
        assertEquals(12345L, view().progress)
        repeat(2) { model.folderBack() }
        actions.remove()
        assertTrue(view().roots.isEmpty())
        assertTrue(resolver.persistedUriPermissions.isEmpty())
        models.clear()
    }
}
