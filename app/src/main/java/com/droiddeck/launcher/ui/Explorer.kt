package com.droiddeck.launcher.ui

import android.content.Context
import android.os.StatFs
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.SdCard
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.ViewModule
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.files.FavoritesStore
import com.droiddeck.launcher.files.PeIconExtractor
import com.droiddeck.launcher.stores.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** How big the Explorer draws its entries. */
internal enum class ExplorerView { LIST, GRID, LARGE }

internal object ExplorerViews {
    private fun prefs(context: Context) = context.getSharedPreferences("file_manager", Context.MODE_PRIVATE)

    fun get(context: Context, key: String, default: ExplorerView = ExplorerView.LIST): ExplorerView =
        prefs(context).getString("view.$key", null)?.let { v -> ExplorerView.entries.firstOrNull { it.name == v } } ?: default

    fun set(context: Context, key: String, view: ExplorerView) {
        prefs(context).edit().putString("view.$key", view.name).apply()
    }

    fun next(view: ExplorerView): ExplorerView = ExplorerView.entries[(view.ordinal + 1) % ExplorerView.entries.size]
}

internal class ExplorerPlace(val dir: File, val label: String, val icon: ImageVector)

internal class Space(val free: Long, val total: Long) {
    val used: Float get() = if (total <= 0) 0f else ((total - free).toFloat() / total).coerceIn(0f, 1f)
}

internal fun space(dir: File): Space? = runCatching { StatFs(dir.path).let { Space(it.availableBytes, it.totalBytes) } }.getOrNull()?.takeIf { it.total > 0 }

/** The drives, then the folders worth reaching in one step. */
internal fun explorerStorage(context: Context): List<ExplorerPlace> =
    pickVolumes(context).map { ExplorerPlace(it.root, it.label, if (it.removable) Icons.Outlined.SdCard else Icons.Outlined.Smartphone) }

internal fun explorerQuick(context: Context): List<ExplorerPlace> = buildList {
    File("/storage/emulated/0/Download").takeIf { it.isDirectory }?.let { add(ExplorerPlace(it, context.getString(R.string.fm_rail_downloads), Icons.Outlined.Download)) }
    com.droiddeck.launcher.session.SessionPrefs.romsDir(context).takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isDirectory }
        ?.let { add(ExplorerPlace(it, context.getString(R.string.fm_rail_roms), Icons.Outlined.SportsEsports)) }
    for (share in com.droiddeck.launcher.addons.AddonShares.live.all().distinctBy { it.path }) {
        if (share.file.isDirectory && none { it.dir.absolutePath == share.path }) add(ExplorerPlace(share.file, share.label.ifEmpty { share.file.name }, Icons.Outlined.FolderShared))
    }
    File("/storage/emulated/0/Pictures").takeIf { it.isDirectory }?.let { add(ExplorerPlace(it, context.getString(R.string.fm_rail_pictures), Icons.Outlined.Image)) }
}

internal class ExplorerEntry(val file: File, val readable: Boolean)

internal class ExplorerListing(val folders: List<ExplorerEntry>, val files: List<File>)

/** [dir]'s folders and the files [accept] takes, A to Z, without dot entries unless [showHidden]. */
internal fun explorerListing(dir: File, accept: (File) -> Boolean, showHidden: Boolean = false, browsable: (File) -> Boolean = { true }): ExplorerListing {
    val all = dir.listFiles()?.filter { showHidden || !it.name.startsWith(".") }.orEmpty().sortedBy { it.name.lowercase() }
    return ExplorerListing(
        all.filter { it.isDirectory && browsable(it) }.map { ExplorerEntry(it, it.canRead() && it.list() != null) },
        all.filter { it.isFile && accept(it) },
    )
}

internal class FolderStats(val folders: Int, val files: Int, val games: Int)

private val GAME_EXTS = setOf("exe", "appimage", "nsp", "xci", "nsz")

/** A file that may start a game: a Windows program, an AppImage or a ROM of a known system. */
internal fun possibleGame(file: File): Boolean {
    if (file.isDirectory) return file.name == "PS3_GAME"
    val ext = file.extension.lowercase()
    return ext in GAME_EXTS || (ext.isNotEmpty() && ext !in setOf("bin", "img", "zip", "7z", "gz") && ext in com.droiddeck.launcher.frontend.Library.romExtensions)
}

internal fun folderStats(dir: File, showHidden: Boolean = false): FolderStats {
    val all = dir.listFiles()?.filter { showHidden || !it.name.startsWith(".") }.orEmpty()
    return FolderStats(all.count { it.isDirectory }, all.count { it.isFile }, all.count(::possibleGame))
}

private val statsCache = ConcurrentHashMap<String, Pair<Long, FolderStats>>()

@Composable
internal fun rememberFolderStats(dir: File): FolderStats? {
    val stamp = remember(dir.path) { dir.lastModified() }
    val stats by produceState(statsCache[dir.path]?.takeIf { it.first == stamp }?.second, dir.path, stamp) {
        if (value == null) value = withContext(Dispatchers.IO) { runCatching { folderStats(dir) }.getOrNull() }?.also { statsCache[dir.path] = stamp to it }
    }
    return stats
}

@Composable
internal fun folderStatsText(stats: FolderStats?): String? {
    stats ?: return null
    if (stats.folders == 0 && stats.files == 0) return stringResource(R.string.explorer_empty)
    return listOfNotNull(
        pluralStringResource(R.plurals.explorer_folders, stats.folders, stats.folders).takeIf { stats.folders > 0 },
        pluralStringResource(R.plurals.explorer_files, stats.files, stats.files).takeIf { stats.files > 0 },
        pluralStringResource(R.plurals.explorer_games, stats.games, stats.games).takeIf { stats.games > 0 },
    ).joinToString(" · ")
}

@Composable
internal fun rememberExeIcon(file: File): ImageBitmap? {
    if (!file.isFile || !file.name.lowercase().endsWith(".exe")) return null
    val icon by produceState<ImageBitmap?>(null, file.path) {
        value = withContext(Dispatchers.IO) { runCatching { PeIconExtractor.extract(file)?.asImageBitmap() }.getOrNull() }
    }
    return icon
}

/** Opens [onMenu] with a controller's Y or a keyboard's Menu key. */
internal fun Modifier.explorerMenuKey(onMenu: (() -> Unit)?): Modifier = if (onMenu == null) this else onPreviewKeyEvent { e ->
    if (e.key == Key.ButtonY || e.key == Key.Menu) {
        if (e.type == KeyEventType.KeyUp) onMenu()
        true
    } else false
}

internal class ExplorerState(val storage: List<ExplorerPlace>, val quick: List<ExplorerPlace>, start: File?) {
    var dir by mutableStateOf(start?.takeIf { it.isDirectory })

    fun placeOf(d: File): ExplorerPlace? =
        (storage + quick).filter { d.path == it.dir.path || d.path.startsWith(it.dir.path + "/") }.maxByOrNull { it.dir.path.length }

    fun up() {
        val d = dir ?: return
        val place = placeOf(d)
        dir = if (place == null || d.path == place.dir.path) null else d.parentFile
    }

    /** One step back: false when already on the start page. */
    fun back(): Boolean {
        if (dir == null) return false
        up()
        return true
    }
}

@Composable
internal fun rememberExplorerState(
    start: File?,
    storage: (Context) -> List<ExplorerPlace> = ::explorerStorage,
    quick: (Context) -> List<ExplorerPlace> = ::explorerQuick,
): ExplorerState {
    val ctx = LocalContext.current
    return remember { ExplorerState(storage(ctx), quick(ctx), start) }
}

/** The path from [place] down to [dir], each part a step to tap; the house returns to the start page. */
@Composable
internal fun ExplorerBreadcrumbs(place: ExplorerPlace?, dir: File?, onHome: () -> Unit, onOpen: (File) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    LaunchedEffect(dir) { scroll.animateScrollTo(scroll.maxValue) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = modifier.horizontalScroll(scroll)) {
        Crumb(null, Icons.Outlined.Home, stringResource(R.string.explorer_home), current = dir == null, onClick = onHome)
        if (dir != null && place != null) {
            val parts = dir.path.removePrefix(place.dir.path).split('/').filter { it.isNotEmpty() }
            Separator()
            Crumb(place.label, null, place.label, current = parts.isEmpty()) { onOpen(place.dir) }
            var at = place.dir
            parts.forEachIndexed { i, part ->
                at = File(at, part)
                val target = at
                Separator()
                Crumb(part, null, part, current = i == parts.lastIndex) { onOpen(target) }
            }
        } else if (dir != null) {
            Separator()
            Text(dir.path, fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun Separator() = Text("›", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Crumb(label: String?, icon: ImageVector?, description: String, current: Boolean, onClick: () -> Unit) {
    val pal = LocalPalette.current
    val src = remember { MutableInteractionSource() }
    val hot = rememberHot(src)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clip(Shape12).background(if (hot) pal.signal.copy(alpha = 0.14f) else androidx.compose.ui.graphics.Color.Transparent)
            .glideBorder(hot, Shape12, pal.signal)
            .hoverable(src).clickable(interactionSource = src, indication = LocalIndication.current, role = Role.Button, onClickLabel = description, onClick = onClick)
            .controllerConfirm(onClick = onClick).padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        if (icon != null) Icon(icon, description, tint = if (current) pal.signal else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
        if (label != null) Text(
            label, fontSize = 12.sp, fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
            color = if (current) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ExplorerViewButton(view: ExplorerView, onChange: (ExplorerView) -> Unit) {
    val next = ExplorerViews.next(view)
    SmallIconButton(
        when (next) { ExplorerView.LIST -> Icons.AutoMirrored.Outlined.ViewList; ExplorerView.GRID -> Icons.Outlined.GridView; ExplorerView.LARGE -> Icons.Outlined.ViewModule },
        stringResource(when (next) { ExplorerView.LIST -> R.string.explorer_view_list; ExplorerView.GRID -> R.string.explorer_view_grid; ExplorerView.LARGE -> R.string.explorer_view_large }),
        MaterialTheme.colorScheme.onSurfaceVariant,
    ) { onChange(next) }
}

/** The start page: drives with their free space, quick places and favourites. */
@Composable
internal fun ExplorerHome(storage: List<ExplorerPlace>, quick: List<ExplorerPlace>, first: FocusRequester?, onOpen: (File) -> Unit) {
    val ctx = LocalContext.current
    val favorites = remember { FavoritesStore.list(ctx).map(::File).filter { it.isDirectory } }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        HomeLabel(stringResource(R.string.explorer_storage))
        CardGrid(storage, 200.dp) { i, place -> StorageCard(place, if (i == 0) first else null) { onOpen(place.dir) } }
        if (quick.isNotEmpty()) {
            HomeLabel(stringResource(R.string.explorer_quick))
            CardGrid(quick, 160.dp) { _, place -> PlaceCard(place.icon, place.label, place.dir.path) { onOpen(place.dir) } }
        }
        if (favorites.isNotEmpty()) {
            HomeLabel(stringResource(R.string.explorer_favorites))
            CardGrid(favorites, 160.dp) { _, dir -> PlaceCard(Icons.Outlined.Star, dir.name, dir.path) { onOpen(dir) } }
        }
    }
}

@Composable
private fun HomeLabel(text: String) {
    Text(text.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun <T> CardGrid(items: List<T>, min: Dp, content: @Composable (Int, T) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 8.dp
        val cols = ((maxWidth + gap) / (min + gap)).toInt().coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            items.withIndex().chunked(cols).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.fillMaxWidth()) {
                    row.forEach { (i, item) -> Box(Modifier.weight(1f)) { content(i, item) } }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun CardBox(focus: FocusRequester? = null, enabled: Boolean = true, onMenu: (() -> Unit)? = null, onClick: () -> Unit, content: @Composable ColumnScope.(Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    val src = remember { MutableInteractionSource() }
    val hot = rememberHot(src) && enabled
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier).clip(Shape12)
            .alpha(if (enabled) 1f else 0.4f)
            .background(if (hot) pal.signal.copy(alpha = 0.14f) else colors.surface.copy(alpha = 0.6f))
            .glideBorder(hot, Shape12, pal.signal, pal.line)
            .explorerMenuKey(onMenu)
            .then(if (enabled) Modifier.hoverable(src).clickable(interactionSource = src, indication = LocalIndication.current, role = Role.Button, onClick = onClick)
                .controllerConfirm(onClick = onClick) else Modifier)
            .padding(12.dp),
    ) { content(hot) }
}

@Composable
private fun StorageCard(place: ExplorerPlace, focus: FocusRequester?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    val space by produceState<Space?>(null, place.dir.path) { value = withContext(Dispatchers.IO) { space(place.dir) } }
    CardBox(focus, onClick = onClick) { hot ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(place.icon, null, tint = if (hot) pal.signal else colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
            Text(place.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        space?.let { sp ->
            LinearProgressIndicator(progress = { sp.used }, color = if (sp.used > 0.9f) colors.error else pal.signal, trackColor = pal.line,
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(Shape12))
            Text(stringResource(R.string.explorer_free_of, formatBytes(sp.free), formatBytes(sp.total)), fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun PlaceCard(icon: ImageVector, label: String, path: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    CardBox(onClick = onClick) { hot ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null, tint = if (hot) pal.signal else colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(path, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * A folder browser for pickers: the start page, breadcrumbs and the entries in [view]. [accept] says which files are
 * listed; [actions] draws rows above the entries of the folder shown (choose it, add all, new folder…).
 */
@Composable
internal fun Explorer(
    state: ExplorerState,
    accept: (File) -> Boolean,
    viewKey: String,
    modifier: Modifier = Modifier,
    showHidden: Boolean = false,
    browsable: (File) -> Boolean = { true },
    refresh: Int = 0,
    fileIcon: ImageVector = Icons.Outlined.InsertDriveFile,
    first: FocusRequester? = null,
    tools: @Composable () -> Unit = {},
    actions: @Composable ColumnScope.(File) -> Unit = {},
    onFile: (File) -> Unit,
) {
    val ctx = LocalContext.current
    var view by remember { mutableStateOf(ExplorerViews.get(ctx, viewKey)) }
    var favTick by remember { mutableIntStateOf(0) }
    val dir = state.dir
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ExplorerBreadcrumbs(dir?.let(state::placeOf), dir, onHome = { state.dir = null }, onOpen = { state.dir = it }, modifier = Modifier.weight(1f))
            tools()
            if (dir != null) ExplorerViewButton(view) { view = it; ExplorerViews.set(ctx, viewKey, it) }
        }
        if (dir == null) {
            ExplorerHome(state.storage, state.quick, first) { state.dir = it }
            return@Column
        }
        val listing = remember(dir, showHidden, refresh) { explorerListing(dir, accept, showHidden, browsable) }
        PickerRow(Icons.AutoMirrored.Outlined.ArrowBack, "..", null, focus = first, onClick = state::up)
        actions(dir)
        if (listing.folders.isEmpty() && listing.files.isEmpty()) {
            Text(stringResource(R.string.fm_empty_directory), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
        }
        val entries: List<Pair<File, Boolean>> = listing.folders.map { it.file to it.readable } + listing.files.map { it to true }
        val menuFor = remember { mutableStateOf<File?>(null) }
        val open: (File) -> Unit = { f -> if (f.isDirectory) state.dir = f else onFile(f) }
        when (view) {
            ExplorerView.LIST -> entries.forEach { (f, readable) ->
                key(f.path) { EntryRow(f, readable, fileIcon, onMenu = { menuFor.value = f }) { open(f) } }
            }
            else -> CardGrid(entries, if (view == ExplorerView.LARGE) 168.dp else 110.dp) { _, (f, readable) ->
                key(f.path) { EntryCard(f, readable, fileIcon, large = view == ExplorerView.LARGE, onMenu = { menuFor.value = f }) { open(f) } }
            }
        }
        menuFor.value?.let { f ->
            EntryMenu(f, favTick, onDismiss = { menuFor.value = null }, onOpen = { menuFor.value = null; open(f) }) {
                FavoritesStore.toggle(ctx, f.absolutePath)
                favTick++
                menuFor.value = null
            }
        }
    }
}

@Composable
private fun EntryIcon(file: File, fileIcon: ImageVector, size: Dp, hot: Boolean) {
    val pal = LocalPalette.current
    val exe = rememberExeIcon(file)
    when {
        exe != null -> Image(exe, null, modifier = Modifier.size(size))
        file.isDirectory -> Icon(Icons.Outlined.Folder, null, tint = pal.signal, modifier = Modifier.size(size))
        else -> Icon(fileIcon, null, tint = if (hot) pal.signal else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(size))
    }
}

@Composable
private fun entryDetail(file: File): String? =
    if (file.isDirectory) folderStatsText(rememberFolderStats(file)) else formatBytes(file.length())

@Composable
private fun EntryRow(file: File, readable: Boolean, fileIcon: ImageVector, onMenu: () -> Unit, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    val src = remember { MutableInteractionSource() }
    val hot = rememberHot(src) && readable
    Row(
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().clip(Shape12).alpha(if (readable) 1f else 0.4f)
            .background(if (hot) pal.signal.copy(alpha = 0.14f) else colors.surface.copy(alpha = 0.6f))
            .glideBorder(hot, Shape12, pal.signal, pal.line)
            .explorerMenuKey(onMenu)
            .then(if (readable) Modifier.hoverable(src).clickable(interactionSource = src, indication = LocalIndication.current, role = Role.Button, onClick = onClick)
                .controllerConfirm(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        EntryIcon(file, fileIcon, 22.dp, hot)
        Column(Modifier.weight(1f)) {
            Text(file.name, fontSize = 14.sp, color = colors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            entryDetail(file)?.let { Text(it, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun EntryCard(file: File, readable: Boolean, fileIcon: ImageVector, large: Boolean, onMenu: () -> Unit, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    CardBox(enabled = readable, onMenu = onMenu, onClick = onClick) { hot ->
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { EntryIcon(file, fileIcon, if (large) 48.dp else 32.dp, hot) }
        Text(file.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
        entryDetail(file)?.let { Text(it, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = if (large) 3 else 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun EntryMenu(file: File, favTick: Int, onDismiss: () -> Unit, onOpen: () -> Unit, onFavorite: () -> Unit) {
    val ctx = LocalContext.current
    val favorite = remember(file.path, favTick) { FavoritesStore.isFavorite(ctx, file.absolutePath) }
    GlideAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PickerRow(if (file.isDirectory) Icons.Outlined.Folder else Icons.Outlined.InsertDriveFile, stringResource(R.string.fm_edit_open), null, onClick = onOpen)
                if (file.isDirectory) PickerRow(Icons.Outlined.Star, stringResource(if (favorite) R.string.fm_favorite_remove else R.string.fm_favorite_add), null, onClick = onFavorite)
                Text(file.path, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(1.dp))
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss, modifier = Modifier.focusGlide(androidx.compose.foundation.shape.CircleShape)) {
                Text(stringResource(R.string.common_close))
            }
        },
    )
}
