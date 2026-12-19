package com.droiddeck.launcher.emulators

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import com.droiddeck.plugins.emulators.emulatorsEnabled
import java.io.File
import java.io.FileNotFoundException

/** content:// URIs for emulators that take a file-provider URI, as Eden and its forks do; nothing opens while Emulators is off. */
class RomFileProvider : FileProvider() {
    private fun allowed() = context?.let(::emulatorsEnabled) == true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (!allowed()) throw FileNotFoundException(uri.toString())
        return super.openFile(uri, mode)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
        if (allowed()) super.query(uri, projection, selection, selectionArgs, sortOrder) else MatrixCursor(projection ?: arrayOf())

    companion object {
        fun authority(context: Context) = "${context.packageName}.roms"

        fun uri(context: Context, file: File): Uri? = runCatching { getUriForFile(context, authority(context), file) }.getOrNull()
    }
}
