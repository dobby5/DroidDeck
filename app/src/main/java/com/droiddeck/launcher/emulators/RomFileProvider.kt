package com.droiddeck.launcher.emulators

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/** content:// URIs for emulators that take a file-provider URI, as Eden and its forks do. */
class RomFileProvider : FileProvider() {
    companion object {
        fun authority(context: Context) = "${context.packageName}.roms"

        fun uri(context: Context, file: File): Uri? = runCatching { getUriForFile(context, authority(context), file) }.getOrNull()
    }
}
