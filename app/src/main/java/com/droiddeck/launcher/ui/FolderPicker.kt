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
import java.io.File

internal class FolderLocation(val root: File, val label: String, val icon: ImageVector)

/**
 * What a [FolderPicker] shows and lets the user choose: the folder it opens in, the locations in its side list,
 * which folders can be entered and which can be picked.
 */
internal class FolderRules(
    val start: (Context) -> File?,
    val locations: (Context) -> List<FolderLocation>,
    val browsable: (File) -> Boolean = { true },
    val allows: (File) -> Boolean = { true },
)

internal fun containerHome(context: Context) = File(LinuxRuntime.rootDir(context), "root")

/** DroidDeck's private data folder, then the app folder on each storage volume. */
internal fun appStorageRoots(context: Context): List<File> =
    listOf(context.dataDir) + context.getExternalFilesDirs(null).filterNotNull().mapNotNull { it.parentFile }

/** The container's home, [extra], DroidDeck's folder on shared storage and each card, then its private files. */
internal fun folderLocations(context: Context, extra: List<FolderLocation> = emptyList()): List<FolderLocation> {
    val volumes = pickVolumes(context)
    val roots = appStorageRoots(context)
    val shared = roots.drop(1).mapIndexed { i, root ->
        val volume = volumes.firstOrNull { root.path.startsWith(it.root.path + "/") }
        if (i == 0) FolderLocation(root, context.getString(R.string.sync_location_shared), Icons.Outlined.Smartphone)
        else FolderLocation(root, context.getString(R.string.sync_location_card, volume?.label ?: root.path), Icons.Outlined.SdCard)
    }
    val home = containerHome(context).takeIf { it.isDirectory }?.let { FolderLocation(it, context.getString(R.string.sync_location_home), Icons.Outlined.Home) }
    return listOfNotNull(home) + extra + shared + FolderLocation(roots.first(), context.getString(R.string.sync_location_app), Icons.Outlined.Folder)
}

internal fun within(dir: File, roots: List<File>): Boolean {
    val target = runCatching { dir.canonicalFile }.getOrNull() ?: return false
    return roots.any { root ->
        val r = runCatching { root.canonicalFile }.getOrDefault(root)
        target == r || target.path.startsWith(r.path + File.separator)
    }
}

@Composable
internal fun FolderPicker(
    title: String, suggestedName: String?, rules: FolderRules, onDismiss: () -> Unit,
    tag: String = "folderPicker", viewKey: String = "folders", onPick: (File) -> Unit,
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val shown = rememberShown(onDismiss)
    val close = { shown.targetState = false }
    val locations = remember { rules.locations(ctx).onEach { it.root.mkdirs() } }
    val start = remember { rules.start(ctx) ?: locations.firstOrNull()?.root }
    val state = rememberExplorerState(
        start,
        storage = { locations.map { ExplorerPlace(it.root, it.label, it.icon) } },
        quick = { c -> explorerQuick(c).filter { rules.browsable(it.dir) } },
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
            if (parent != null && validFolderName(name)) {
                val created = File(parent, name)
                if (created.isDirectory || created.mkdirs()) { state.dir = created; refresh++ }
            }
        }
    }
    AppDialog(
        shown, close, tag, wide = false, maxWidth = 640.dp, width = locked, fitContent = locked == null, back = back,
        modifier = Modifier.onSizeChanged { if (locked == null && it.width > 0) locked = with(density) { it.width.toDp() } },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            DialogTitleRow(title, onClose = close)
            val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.7f).dp
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(top = 4.dp)) {
                Explorer(
                    state, accept = { false }, viewKey = viewKey, browsable = { it.canRead() && rules.browsable(it) },
                    refresh = refresh, first = first,
                    actions = { d ->
                        PickerRow(Icons.Filled.Check, stringResource(R.string.sync_use_folder), null, accent = true, enabled = rules.allows(d)) {
                            onPick(d); close()
                        }
                        PickerRow(Icons.Outlined.CreateNewFolder, stringResource(R.string.sync_new_folder), null) { naming = true }
                    },
                ) {}
            }
        }
    }
}

internal fun validFolderName(name: String) = name.isNotBlank() && '/' !in name && name != "." && name != ".."
