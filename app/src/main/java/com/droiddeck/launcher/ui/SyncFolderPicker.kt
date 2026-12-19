package com.droiddeck.launcher.ui

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderSpecial
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.droiddeck.launcher.R
import com.droiddeck.launcher.sync.Syncthing
import java.io.File

private fun syncFolder(context: Context) =
    FolderLocation(Syncthing.folderRoot(context), context.getString(R.string.sync_location_sync), Icons.Outlined.FolderSpecial)

// Syncthing may share only folders under DroidDeck's storage roots and never its own configuration.
internal fun syncFolderRules(context: Context): FolderRules {
    val guard = Syncthing.guard(context)
    return FolderRules(
        start = { c -> containerHome(c).takeIf { it.isDirectory } ?: Syncthing.folderRoot(c).also { it.mkdirs() } },
        locations = { c -> folderLocations(c, listOf(syncFolder(c))) },
        browsable = guard::browsable,
        allows = { guard.allows(it.path) },
    )
}

@Composable
internal fun SyncFolderPicker(title: String, suggestedName: String?, onDismiss: () -> Unit, onPick: (File) -> Unit) {
    val ctx = LocalContext.current
    val rules = remember { syncFolderRules(ctx) }
    FolderPicker(title, suggestedName, rules, onDismiss, tag = "syncFolderPicker", viewKey = "sync-folders", onPick = onPick)
}
