package com.droiddeck.launcher.addons

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.droiddeck.launcher.R
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves the folders add-ons share ([AddonShares]) as documents, and lists them as roots of Android's file picker. A
 * document ID is the file's absolute path, so an app that takes a folder's URI can find a disc image's other tracks by
 * appending their names to the folder's ID, as it does with Android's own storage provider. The provider requires
 * MANAGE_DOCUMENTS: other apps reach only the URIs DroidDeck grants them or the user picks for them.
 */
class AddonDocumentsProvider : DocumentsProvider() {
    internal var shares: () -> AddonShares = { AddonShares.live }

    override fun onCreate(): Boolean = true

    private fun fileOf(documentId: String): File {
        val file = File(documentId)
        if (!file.isAbsolute || shares().owner(file) == null) throw FileNotFoundException(documentId)
        return File(FolderGrants.canonical(file))
    }

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: ROOT_COLUMNS)
        val ctx = context ?: return result
        for (share in shares().all().filter { it.file.isDirectory }) {
            result.newRow()
                .add(Root.COLUMN_ROOT_ID, share.path)
                .add(Root.COLUMN_DOCUMENT_ID, share.path)
                .add(Root.COLUMN_TITLE, share.label.ifEmpty { share.file.name })
                .add(Root.COLUMN_SUMMARY, ctx.getString(R.string.addons_shared_folder_summary))
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY)
                .add(Root.COLUMN_AVAILABLE_BYTES, share.file.usableSpace)
                .add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
        }
        return result
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: DOCUMENT_COLUMNS).also { addRow(it, fileOf(documentId)) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val result = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        fileOf(parentDocumentId).listFiles()?.sortedBy { it.name.lowercase() }?.forEach { addRow(result, it) }
        return result
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = fileOf(documentId)
        if (!file.isFile) throw FileNotFoundException(documentId)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        documentId.startsWith(parentDocumentId.trimEnd('/', File.separatorChar) + File.separator) && runCatching { fileOf(documentId) }.isSuccess

    override fun getDocumentType(documentId: String): String = mimeOf(fileOf(documentId))

    private fun addRow(cursor: MatrixCursor, file: File) {
        cursor.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, file.absolutePath)
            .add(Document.COLUMN_DISPLAY_NAME, file.name)
            .add(Document.COLUMN_MIME_TYPE, mimeOf(file))
            .add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            .add(Document.COLUMN_SIZE, if (file.isFile) file.length() else null)
            .add(Document.COLUMN_FLAGS, if (file.isFile && file.canWrite()) Document.FLAG_SUPPORTS_WRITE else 0)
    }

    companion object {
        private val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_TITLE, Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_AVAILABLE_BYTES, Root.COLUMN_ICON, Root.COLUMN_SUMMARY,
        )
        private val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE, Document.COLUMN_FLAGS,
        )

        internal fun mimeOf(file: File): String = if (file.isDirectory) Document.MIME_TYPE_DIR
            else MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream"
    }
}
