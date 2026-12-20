package com.droiddeck.launcher.addons

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderSpecial
import com.droiddeck.launcher.files.FolderCopy
import com.droiddeck.launcher.ui.FolderLocation
import com.droiddeck.launcher.ui.FolderRules
import com.droiddeck.launcher.ui.appStorageRoots
import com.droiddeck.launcher.ui.containerHome
import com.droiddeck.launcher.ui.folderLocations
import java.io.File

/**
 * The launcher's own storage, which `app.folders.pick({ scope: "launcher" })` offers to add-ons with native programs:
 * its private folder and its folder on each storage volume, never the add-ons' own folder or one that holds it.
 */
internal object LauncherFolders {
    private fun forbidden(context: Context) = File(context.filesDir, "addons")

    fun browsable(context: Context, dir: File): Boolean =
        appStorageRoots(context).any { FolderCopy.inside(dir, it) } && !FolderCopy.inside(dir, forbidden(context))

    fun allows(context: Context, dir: File): Boolean = browsable(context, dir) && !FolderCopy.inside(forbidden(context), dir)

    /** Opens in [start], else the container home, else [place], which the picker lists among its places. */
    fun rules(context: Context, start: File?, place: File? = null): FolderRules {
        val extra = place?.also { it.mkdirs() }?.let { FolderLocation(it, it.name, Icons.Outlined.FolderSpecial) }
        return FolderRules(
            start = { c -> start?.also { it.mkdirs() } ?: containerHome(c).takeIf { it.isDirectory } ?: place },
            locations = { c -> folderLocations(c, listOfNotNull(extra)) },
            browsable = { browsable(context, it) },
            allows = { allows(context, it) },
        )
    }
}
