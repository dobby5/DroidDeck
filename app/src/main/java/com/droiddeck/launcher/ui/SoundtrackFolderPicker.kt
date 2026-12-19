package com.droiddeck.launcher.ui

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderSpecial
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.droiddeck.launcher.R
import java.io.File

// The folder Syncthing fills, shown when it exists so music synced there can be added with Syncthing turned off.
private fun syncedFolder(context: Context) = File(context.getExternalFilesDir(null) ?: context.filesDir, "Sync")

internal fun soundtrackFolderRules(context: Context): FolderRules {
    val roots = appStorageRoots(context)
    return FolderRules(
        start = { c -> containerHome(c).takeIf { it.isDirectory } ?: syncedFolder(c).takeIf { it.isDirectory } },
        locations = { c ->
            val synced = syncedFolder(c).takeIf { it.isDirectory }
                ?.let { FolderLocation(it, c.getString(R.string.sync_location_sync), Icons.Outlined.FolderSpecial) }
            folderLocations(c, listOfNotNull(synced))
        },
        browsable = { within(it, roots) },
        allows = { within(it, roots) },
    )
}

@Composable
internal fun SoundtrackFolderPicker(title: String, onDismiss: () -> Unit, onPick: (File) -> Unit) {
    val ctx = LocalContext.current
    val rules = remember { soundtrackFolderRules(ctx) }
    FolderPicker(title, null, rules, onDismiss, tag = "soundtrackFolderPicker", viewKey = "soundtrack-folders", onPick = onPick)
}
