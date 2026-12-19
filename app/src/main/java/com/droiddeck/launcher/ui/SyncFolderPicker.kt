package com.droiddeck.launcher.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderSpecial
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.SdCard
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.runtime.LinuxRuntime
import com.droiddeck.launcher.sync.Syncthing
import java.io.File

internal class SyncLocation(val root: File, val label: String, val icon: ImageVector)

internal fun containerHome(context: Context) = File(LinuxRuntime.rootDir(context), "root")

internal fun syncLocations(context: Context): List<SyncLocation> {
    val volumes = pickVolumes(context)
    val roots = Syncthing.storageRoots(context)
    val shared = roots.drop(1).mapIndexed { i, root ->
        val volume = volumes.firstOrNull { root.path.startsWith(it.root.path + "/") }
        if (i == 0) SyncLocation(root, context.getString(R.string.sync_location_shared), Icons.Outlined.Smartphone)
        else SyncLocation(root, context.getString(R.string.sync_location_card, volume?.label ?: root.path), Icons.Outlined.SdCard)
    }
    val home = containerHome(context).takeIf { it.isDirectory }?.let { SyncLocation(it, context.getString(R.string.sync_location_home), Icons.Outlined.Home) }
    return listOfNotNull(home, SyncLocation(Syncthing.folderRoot(context), context.getString(R.string.sync_location_sync), Icons.Outlined.FolderSpecial)) +
        shared + SyncLocation(roots.first(), context.getString(R.string.sync_location_app), Icons.Outlined.Folder)
}

@Composable
internal fun SyncFolderPicker(title: String, suggestedName: String?, onDismiss: () -> Unit, onPick: (File) -> Unit) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val shown = rememberShown(onDismiss)
    val close = { shown.targetState = false }
    val guard = remember { Syncthing.guard(ctx) }
    val start = remember { containerHome(ctx).takeIf { it.isDirectory } ?: Syncthing.folderRoot(ctx).also { it.mkdirs() } }
    val state = rememberExplorerState(
        start,
        storage = { c -> syncLocations(c).onEach { it.root.mkdirs() }.map { ExplorerPlace(it.root, it.label, it.icon) } },
        quick = { c -> explorerQuick(c).filter { guard.browsable(it.dir) } },
    )
    val dir = state.dir
    var refresh by remember { mutableIntStateOf(0) }
    var naming by remember { mutableStateOf(false) }
    val back = { if (!state.back()) close() }
    val first = remember(dir) { FocusRequester() }
    LaunchedEffect(dir) { focusWithinFrames({ false }) { first } }
    var locked by remember { mutableStateOf<Dp?>(null) }
    if (naming) {
        TextEntryDialog(stringResource(R.string.sync_new_folder), suggestedName.orEmpty(), onDismiss = { naming = false }) { name ->
            val parent = state.dir
            if (parent != null && validName(name)) {
                val created = File(parent, name)
                if (created.isDirectory || created.mkdirs()) { state.dir = created; refresh++ }
            }
        }
    }
    AppDialog(
        shown, close, "syncFolderPicker", wide = false, maxWidth = 640.dp, width = locked, fitContent = locked == null, back = back,
        modifier = Modifier.onSizeChanged { if (locked == null && it.width > 0) locked = with(density) { it.width.toDp() } },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            DialogTitleRow(title, onClose = close)
            val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.7f).dp
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(top = 4.dp)) {
                Explorer(
                    state, accept = { false }, viewKey = "sync-folders", browsable = { it.canRead() && guard.browsable(it) },
                    refresh = refresh, first = first,
                    actions = { d ->
                        PickerRow(Icons.Filled.Check, stringResource(R.string.sync_use_folder), null, accent = true, enabled = guard.allows(d.path)) {
                            onPick(d); close()
                        }
                        PickerRow(Icons.Outlined.CreateNewFolder, stringResource(R.string.sync_new_folder), null) { naming = true }
                    },
                ) {}
            }
        }
    }
}

private fun validName(name: String) = name.isNotBlank() && '/' !in name && name != "." && name != ".."
