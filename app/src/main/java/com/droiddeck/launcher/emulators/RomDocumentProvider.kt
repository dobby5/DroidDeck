package com.droiddeck.launcher.emulators

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.droiddeck.launcher.R
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves the ROM folders as documents, so emulators that take a storage-access URI get one without the player
 * granting them the folder first. A document ID is the file's absolute path, which lets an emulator find a disc
 * image's other tracks by appending their names to the folder's ID, as it does with Android's own storage provider.
 * Only URIs DroidDeck grants an app can be opened: the provider requires MANAGE_DOCUMENTS.
 */
class RomDocumentProvider : DocumentsProvider() {
    companion object {
        fun authority(context: Context) = "${context.packageName}.romdocuments"

        /** The file as a document of the tree of the ROM folder that holds it, or null outside the ROM folders. */
        fun documentUri(context: Context, file: File): Uri? {
            val folder = RomFolders.owner(RomFolders.list(context), file.absoluteFile) ?: return null
            return DocumentsContract.buildDocumentUriUsingTree(treeUri(context, folder.path), file.absolutePath)
        }

        fun treeUri(context: Context, folder: String): Uri = DocumentsContract.buildTreeDocumentUri(authority(context), folder)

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

    override fun onCreate(): Boolean = true

    private fun ctx(): Context = context ?: throw IllegalStateException("no context")

    private fun fileOf(documentId: String): File {
        if (!com.droiddeck.plugins.emulators.emulatorsEnabled(ctx())) throw FileNotFoundException(documentId)
        val file = File(documentId)
        if (!file.isAbsolute || !RomFolders.inside(ctx(), file)) throw FileNotFoundException(documentId)
        return file
    }

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: ROOT_COLUMNS)
        if (!com.droiddeck.plugins.emulators.emulatorsEnabled(ctx())) return result
        for (folder in RomFolders.list(ctx()).filter { it.reachable }) {
            result.newRow()
                .add(Root.COLUMN_ROOT_ID, folder.path)
                .add(Root.COLUMN_DOCUMENT_ID, folder.path)
                .add(Root.COLUMN_TITLE, ctx().getString(R.string.roms_provider_title))
                .add(Root.COLUMN_SUMMARY, folder.name)
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY)
                .add(Root.COLUMN_AVAILABLE_BYTES, folder.file.usableSpace)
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
        documentId.startsWith(parentDocumentId.trimEnd('/') + "/") && runCatching { fileOf(documentId) }.isSuccess

    override fun getDocumentType(documentId: String): String = mimeOf(fileOf(documentId))

    private fun addRow(cursor: MatrixCursor, file: File) {
        val writable = file.canWrite()
        cursor.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, file.absolutePath)
            .add(Document.COLUMN_DISPLAY_NAME, file.name)
            .add(Document.COLUMN_MIME_TYPE, mimeOf(file))
            .add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            .add(Document.COLUMN_SIZE, if (file.isFile) file.length() else null)
            .add(Document.COLUMN_FLAGS, if (writable && file.isFile) Document.FLAG_SUPPORTS_WRITE else 0)
    }
}
