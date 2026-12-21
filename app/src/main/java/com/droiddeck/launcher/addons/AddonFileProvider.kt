package com.droiddeck.launcher.addons

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves single files of the folders add-ons share ([AddonShares]) as `content://<package>.addonfiles/<absolute path>`,
 * for apps that take a plain content URI rather than a document. It is not exported: an app reaches only the URIs
 * DroidDeck grants it.
 */
class AddonFileProvider : ContentProvider() {
    internal var shares: () -> AddonShares = { AddonShares.live }

    override fun onCreate(): Boolean = true

    private fun fileOf(uri: Uri): File {
        val path = uri.path ?: throw FileNotFoundException(uri.toString())
        val file = File(path)
        if (!(file.isAbsolute || path.startsWith("/")) || shares().owner(file) == null) throw FileNotFoundException(uri.toString())
        return File(FolderGrants.canonical(file)).takeIf { it.isFile } ?: throw FileNotFoundException(uri.toString())
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sortOrder: String?): Cursor {
        val file = fileOf(uri)
        val columns = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply { addRow(columns.map { if (it == OpenableColumns.SIZE) file.length() else file.name }) }
    }

    override fun getType(uri: Uri): String = AddonDocumentsProvider.mimeOf(fileOf(uri))

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(fileOf(uri), ParcelFileDescriptor.parseMode(mode))

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = 0
}
