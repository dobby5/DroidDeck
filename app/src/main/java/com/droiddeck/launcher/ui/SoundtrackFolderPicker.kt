package com.droiddeck.launcher.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.io.File

internal fun soundtrackFolderRules(context: Context): FolderRules {
    val roots = appStorageRoots(context)
    return FolderRules(
        start = { c -> containerHome(c).takeIf { it.isDirectory } },
        locations = { c -> folderLocations(c) },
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
