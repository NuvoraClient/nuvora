package dev.nuvora.player

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.InputStream

internal class DeviceFolder(private val resolver: ContentResolver, private val tree: Uri) : FolderReader {
    private val root = DocumentsContract.getTreeDocumentId(tree)
    private fun document(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    internal fun checkGrant() {
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission }) throw SecurityException()
    }

    fun label(): String {
        checkGrant()
        return requireNotNull(resolver.query(document(root), arrayOf(Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE), null, null, null)).use {
            check(it.moveToFirst() && it.getString(1) == Document.MIME_TYPE_DIR)
            it.getString(0)
        }
    }

    override fun list(parent: String, emit: (FolderItem) -> Unit) {
        checkGrant()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent.ifEmpty { root })
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        requireNotNull(resolver.query(children, columns, null, null, null)).use {
            check(!it.extras.getBoolean(DocumentsContract.EXTRA_LOADING) &&
                !it.extras.containsKey(DocumentsContract.EXTRA_ERROR))
            while (it.moveToNext()) {
                val id = it.getString(0)
                if (id != root) emit(FolderItem(id, it.getString(1), it.getString(2) == Document.MIME_TYPE_DIR,
                    if (it.isNull(3)) -1 else it.getLong(3)))
            }
        }
        checkGrant()
    }

    override fun open(file: FolderItem, offset: Long): InputStream {
        checkGrant()
        val descriptor = requireNotNull(resolver.openAssetFileDescriptor(document(file.path), "r"))
        try {
            check(file.size < 0 || descriptor.length < 0 || file.size == descriptor.length)
            val input = descriptor.createInputStream()
            if (offset > 0) check(input.skip(offset) == offset)
            return input
        } catch (e: Exception) {
            descriptor.close()
            throw e
        }
    }
}

internal fun FolderAccess.reader(resolver: ContentResolver): FolderReader = when (kind) {
    FolderKind.DEVICE -> DeviceFolder(resolver, address.toUri())
    FolderKind.SMB -> SmbFolder(this)
    FolderKind.DAV -> DavFolder(this)
}

// The player sees only a synthetic URI. Each open, including a seek, is pinned to one selected file.
internal class FolderPlayback(val network: Boolean, val file: FolderItem, val origin: String? = null, val reader: () -> FolderReader) {
    val uri = "nuvora://folder/media." + file.name.substringAfterLast('.').lowercase()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class FolderDataSource(private val source: FolderPlayback) : BaseDataSource(source.network) {
    private var reader: FolderReader? = null
    private var input: InputStream? = null
    private var remaining = -1L
    override fun getUri(): Uri? = if (input == null) null else source.uri.toUri()

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        try {
            require(dataSpec.uri.toString() == source.uri && !source.file.directory)
            val size = source.file.size
            if (size >= 0) require(dataSpec.position <= size)
            remaining = if (size < 0) dataSpec.length else size - dataSpec.position
            if (dataSpec.length >= 0) remaining = minOf(dataSpec.length, remaining)
            reader = source.reader()
            input = requireNotNull(reader).open(source.file, dataSpec.position)
            transferStarted(dataSpec)
            return remaining
        } catch (_: Exception) {
            close()
            throw MediaUnavailable()
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val count = if (remaining < 0) length else minOf(length.toLong(), remaining).toInt()
        val n = try { requireNotNull(input).read(buffer, offset, count) }
            catch (_: Exception) { throw MediaUnavailable() }
        if (n < 0 && remaining > 0) throw EOFException()
        if (n > 0) {
            if (remaining > 0) remaining -= n
            bytesTransferred(n)
        }
        return n
    }

    override fun close() {
        if (input != null) {
            runCatching { input?.close() }
            input = null
            transferEnded()
        }
        runCatching { reader?.close() }
        reader = null
    }
}
