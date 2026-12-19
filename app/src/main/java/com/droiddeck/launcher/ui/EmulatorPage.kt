package com.droiddeck.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.emulators.AndroidEmulatorInstaller
import com.droiddeck.launcher.emulators.AndroidEmulatorUpdates
import com.droiddeck.launcher.emulators.AndroidEmulators
import com.droiddeck.launcher.emulators.ContainerEmulatorUpdates
import com.droiddeck.launcher.emulators.EmulatorChoices
import com.droiddeck.launcher.emulators.RomPlatforms
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.runtime.DesktopCatalog
import com.droiddeck.launcher.stores.download.DownloadEntry
import com.droiddeck.launcher.stores.download.DownloadState
import com.droiddeck.launcher.stores.formatBytes

@Composable
internal fun emulatorSystems(e: Library.Emulator): String =
    if (e.systemRes != 0) stringResource(e.systemRes) else e.system.replaceFirstChar { it.uppercase() }

@Composable
internal fun EmulatorPage(e: Library.Emulator, s: FrontEndState, a: FrontEndActions, onSelect: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val narrow = LocalNarrowPane.current
    val density = LocalDensity.current.density
    var versionsFor by remember(e.id) { mutableStateOf<Boolean?>(null) }
    Rise(1) {
        Row(
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        ) {
            EmulatorArt(e, 64.dp)
            Column {
                Text(e.name, fontSize = if (narrow) 24.sp else 30.sp, fontWeight = FontWeight.Black, color = colors.onBackground)
                Text(
                    emulatorSystems(e).let { if (e.anyInstalled) it else stringResource(R.string.content_not_installed_suffix, it) },
                    fontSize = 14.sp, color = colors.onSurfaceVariant,
                )
                Text(
                    listOfNotNull(
                        pluralStringResource(R.plurals.mode_added_count, e.games.size, e.games.size),
                        pluralStringResource(R.plurals.emu_folder_count, s.emu.folders.size, s.emu.folders.size).takeIf { s.emu.folders.isNotEmpty() },
                    ).joinToString(" · "),
                    fontSize = 13.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    Rise(2) {
        Actions {
            OpenButton(e, s, a) { versionsFor = it }
            SecondaryButton(stringResource(com.droiddeck.plugins.emulators.R.string.emu_roms_title), onClick = a.onRoms)
            BusyChip(s)
        }
    }
    Rise(3) { SectionTitle(stringResource(R.string.content_games), e.games.size.toString()) }
    if (e.games.isEmpty()) Rise(4) {
        Note(when {
            s.emu.folders.isEmpty() -> stringResource(R.string.content_choose_roms)
            e.android?.bundled != null -> stringResource(R.string.emu_bundled_none)
            else -> stringResource(R.string.emu_no_games, e.platforms.mapNotNull { RomPlatforms.byId(it)?.short }.joinToString(", "))
        })
    } else Rise(4, Modifier.fillMaxWidth()) {
        Column {
            val platforms = remember(e.games) { e.games.mapNotNull { it.platform }.distinct() }
            var platform by rememberSaveable(e.id) { mutableStateOf<String?>(null) }
            if (platforms.size > 1) Box(Modifier.padding(top = 10.dp)) {
                val labels = listOf(stringResource(R.string.desktop_all_systems)) + platforms.map { RomPlatforms.byId(it)?.short ?: it }
                SheetChips(labels, if (platform == null) 0 else platforms.indexOf(platform) + 1) { i -> platform = if (i == 0) null else platforms[i - 1] }
            }
            val shown = e.games.filter { platform == null || it.platform == platform }
            ArtGrid(shown.map { g ->
                val key = "rom:${e.id}:${g.id}"
                val sub = RomPlatforms.byId(g.platform)?.short ?: if (g.hostPath.isDirectory) stringResource(R.string.content_rom_folder) else g.hostPath.extension.uppercase()
                Tile(g.name, sub, g.art, key, e.iconRes) {
                    TileBounds.mark(key, g.art ?: e.iconRes, 12f * density)
                    onSelect(key)
                }
            }, wide = e.games.none { it.art != null })
        }
    }
    versionsFor?.let { android -> EmulatorVersionDialog(e, android, a) { versionsFor = null } }
}

/**
 * Opens the emulator the way it was last started. The arrow lists both ways, in DroidDeck's Linux session and as the
 * Android app, with everything to install, update or remove each; picking one starts it and is remembered, as on the
 * game pages.
 */
@Composable
private fun OpenButton(e: Library.Emulator, s: FrontEndState, a: FrontEndActions, onVersions: (android: Boolean) -> Unit) {
    val ctx = LocalContext.current
    var saved by remember(e.id) { mutableStateOf(EmulatorChoices.launchWith(ctx, e.id)) }
    val how = EmulatorChoices.resolve(saved, e.installed, e.androidInstalled != null)
    var menu by remember { mutableStateOf(false) }
    fun open(way: String) = if (way == EmulatorChoices.CONTAINER) a.onEmulator(e) else a.emuActions.onOpenAndroid(e)
    val pick: (String) -> Unit = { way ->
        menu = false
        saved = way
        a.emuActions.onLaunchWith(e, way)
        open(way)
    }
    val versions: (Boolean) -> Unit = { android -> menu = false; onVersions(android) }
    val density = LocalDensity.current
    var below by remember { mutableStateOf<Dp?>(null) }
    Box(Modifier.onGloballyPositioned { c ->
        val room = with(density) { (c.findRootCoordinates().size.height - c.boundsInWindow().bottom).toDp() } - 24.dp
        below = room.takeIf { it >= 220.dp }
    }) {
        SplitPrimaryButton(
            when (how) {
                EmulatorChoices.CONTAINER -> stringResource(R.string.emu_open_droiddeck)
                EmulatorChoices.ANDROID -> stringResource(R.string.emu_open_android)
                else -> stringResource(R.string.content_install_named, e.name)
            },
            menuDescription = stringResource(R.string.emu_start_options), onMenu = { menu = true },
            enabled = how != EmulatorChoices.CONTAINER || !s.busy, main = true, modifier = Modifier.testTag("emu-open"),
        ) { if (how == null) menu = true else open(how) }
        AnchoredMenu(menu, onDismiss = { menu = false }, title = stringResource(R.string.emu_start_options), compact = true, width = 460.dp, maxHeight = below) { first ->
            CompositionLocalProvider(LocalFrontFocus provides null) {
                val leadAndroid = e.android != null && (how == EmulatorChoices.ANDROID || (how == null && (!e.hasContainer || !s.ready)))
                if (e.hasContainer) ContainerOptions(e, s, a, how, first.takeIf { !leadAndroid }, pick, versions)
                if (e.hasContainer && e.android != null) Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(LocalPalette.current.line))
                if (e.android != null) AndroidOptions(e, e.android, s, a, how, first.takeIf { leadAndroid }, pick, versions)
            }
        }
    }
}

@Composable
private fun Details(content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 6.dp, top = 2.dp, bottom = 6.dp)) {
        content()
    }
}

@Composable
private fun Line(text: String, warn: Boolean = false) {
    Text(text, fontSize = 13.sp, lineHeight = 17.sp, color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

private class MenuAct(val label: String, val primary: Boolean = false, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * A start option's buttons. [entry] marks the first one that can be pressed, so down from the option lands there rather
 * than on the button nearest its middle; [lead] is the menu's first focus when the option itself cannot be started.
 */
@Composable
private fun MenuActions(acts: List<MenuAct>, entry: FocusRequester, lead: FocusRequester?, extra: @Composable () -> Unit = {}) {
    val first = acts.indexOfFirst { it.enabled }
    Actions {
        acts.forEachIndexed { i, act ->
            val focus = if (i != first) Modifier else Modifier.focusRequester(entry).then(lead?.let { Modifier.focusRequester(it) } ?: Modifier)
            // As in MenuItem: the popup is a window of its own, so the controller's A is handled on the button itself.
            val m = focus.controllerConfirm(act.enabled, act.onClick)
            if (act.primary) PrimaryButton(act.label, enabled = act.enabled, compact = true, modifier = m, onClick = act.onClick)
            else SecondaryButton(act.label, enabled = act.enabled, compact = true, modifier = m, onClick = act.onClick)
        }
        extra()
    }
}

private fun Modifier.downTo(entry: FocusRequester, acts: List<MenuAct>) =
    if (acts.any { it.enabled }) focusProperties { down = entry } else this

@Composable
private fun ContainerOptions(
    e: Library.Emulator, s: FrontEndState, a: FrontEndActions, how: String?, lead: FocusRequester?,
    onPick: (String) -> Unit, onVersions: (Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    val pkg = Library.packageId(e.id)?.let { id -> s.packages?.firstOrNull { it.id == id } }
    val version = remember(e) { Library.packageId(e.id)?.let { DesktopCatalog.installed(ctx, it) } }
    val pinned = remember(e) { Library.packageId(e.id)?.let { ContainerEmulatorUpdates.pinned(ctx, it) } }
    val busyHere = pkg != null && s.packageBusyId == pkg.id
    val canChange = !s.busy && s.packageBusyId == null && s.ready && !s.packageCatalogLoading && !s.sessionRunning
    val startable = e.installed && !s.busy
    val entry = remember { FocusRequester() }
    val acts = buildList {
        when {
            pkg == null -> {}
            !e.installed -> add(MenuAct(
                if (busyHere) stringResource(R.string.store_installing) else stringResource(R.string.content_install_named, e.name),
                primary = true, enabled = canChange,
            ) { a.emuActions.onInstallContainer(e, null) })
            e.containerUpdate != null -> add(MenuAct(stringResource(R.string.emu_update_to, e.containerUpdate), primary = true, enabled = canChange) {
                a.emuActions.onInstallContainer(e, null)
            })
        }
        if (pkg != null && s.ready) add(MenuAct(stringResource(R.string.emu_versions), enabled = canChange) { onVersions(false) })
        if (pinned != null) add(MenuAct(stringResource(R.string.emu_resume_updates)) { a.emuActions.onResumeUpdates(e, false) })
        if (pkg != null && e.installed) add(MenuAct(
            if (pkg.kind == "appimage") stringResource(R.string.store_remove) else stringResource(R.string.common_hide),
            enabled = canChange,
        ) { a.onRemovePackage(pkg.id) })
    }
    MenuItem(
        stringResource(R.string.emu_section_container), checked = how == EmulatorChoices.CONTAINER, enabled = startable,
        detail = when {
            e.installed && !version.isNullOrEmpty() -> stringResource(R.string.emu_installed_version, version)
            e.installed -> stringResource(R.string.emu_installed)
            else -> stringResource(R.string.content_not_installed)
        },
        focusRequester = lead.takeIf { startable }, modifier = Modifier.testTag("emu-open-container").downTo(entry, acts),
    ) { onPick(EmulatorChoices.CONTAINER) }
    Details {
        if (pinned != null) Line(stringResource(R.string.emu_pinned, pinned))
        MenuActions(acts, entry, lead.takeIf { !startable }) {
            if (s.sessionRunning) ActionChip(stringResource(R.string.content_stop_to_install), ok = false)
            else if (!s.ready) ActionChip(stringResource(R.string.content_runtime_required), ok = false)
        }
        if (busyHere) {
            val stage = s.packageStage
            Line(if (stage != null && s.packagePercent >= 0) stringResource(R.string.store_busy_percent_short, stage, s.packagePercent) else stage ?: stringResource(R.string.store_starting))
            if (s.packagePercent >= 0) LinearProgressIndicator(progress = { s.packagePercent / 100f }, modifier = Modifier.fillMaxWidth().height(4.dp))
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp))
        }
        when {
            s.packageCatalogLoading -> Line(stringResource(R.string.content_loading_details))
            pkg == null -> Line(stringResource(R.string.content_details_unavailable))
            !e.installed && pkg.notes.isNotBlank() -> Line(pkg.notes)
        }
    }
}

@Composable
private fun AndroidOptions(
    e: Library.Emulator, app: AndroidEmulators.App, s: FrontEndState, a: FrontEndActions, how: String?, lead: FocusRequester?,
    onPick: (String) -> Unit, onVersions: (Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    val inst = e.androidInstalled
    val download = AndroidEmulatorInstaller.entry(app.id)
    val active = download?.takeIf { it.isActive }
    val pinned = remember(e) { AndroidEmulatorUpdates.pinned(ctx, app.id) }
    val source = remember(inst) { inst?.let { AndroidEmulators.installerLabel(ctx, it) } }
    val entry = remember { FocusRequester() }
    val acts = buildList {
        if (inst == null && active == null) {
            val play = app.play != null && s.emu.playStore
            if (play) add(MenuAct(stringResource(R.string.emu_get_play), primary = true) { a.emuActions.onGooglePlay(e) })
            if (app.canDownload) add(MenuAct(stringResource(R.string.emu_get_direct), primary = !play) { a.emuActions.onInstallAndroid(e, null, false) })
        }
        if (inst != null && e.androidUpdate != null && active == null) add(MenuAct(stringResource(R.string.emu_update_to, e.androidUpdate.version), primary = true) {
            a.emuActions.onInstallAndroid(e, e.androidUpdate, false)
        })
        if (app.canDownload && active == null && inst?.origin != AndroidEmulators.Origin.PLAY) add(MenuAct(stringResource(R.string.emu_versions)) { onVersions(true) })
        if (pinned != null) add(MenuAct(stringResource(R.string.emu_resume_updates)) { a.emuActions.onResumeUpdates(e, true) })
        app.manual?.let { url -> add(MenuAct(stringResource(R.string.emu_project_page)) { a.emuActions.onOpenLink(url) }) }
        if (inst != null && active == null) add(MenuAct(stringResource(R.string.emu_uninstall)) { a.emuActions.onUninstallAndroid(e) })
    }
    MenuItem(
        stringResource(R.string.emu_section_android), checked = how == EmulatorChoices.ANDROID, enabled = inst != null,
        detail = inst?.let { stringResource(R.string.emu_installed_version, it.versionName.ifEmpty { it.versionCode.toString() }) }
            ?: stringResource(R.string.content_not_installed),
        focusRequester = lead.takeIf { inst != null }, modifier = Modifier.testTag("emu-open-android").downTo(entry, acts),
    ) { onPick(EmulatorChoices.ANDROID) }
    Details {
        if (inst != null) when {
            inst.origin == AndroidEmulators.Origin.PLAY -> Line(stringResource(R.string.emu_from_play))
            inst.origin == AndroidEmulators.Origin.OTHER && !inst.official -> Line(stringResource(R.string.emu_foreign_key, source ?: stringResource(R.string.emu_source_unknown)), warn = true)
            inst.origin == AndroidEmulators.Origin.OTHER -> Line(stringResource(R.string.emu_from_other, source ?: stringResource(R.string.emu_source_unknown)))
        }
        if (pinned != null) Line(stringResource(R.string.emu_pinned, pinned))
        if (app.notes.isNotBlank()) Line(app.notes)
        MenuActions(acts, entry, lead.takeIf { inst == null })
        if (download != null && (download.isActive || download.state == DownloadState.FAILED)) DownloadProgress(download) { a.emuActions.onCancelAndroid(e) }
    }
}

@Composable
private fun DownloadProgress(d: DownloadEntry, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(d.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    when {
                        d.state == DownloadState.FAILED -> d.error?.let { stringResource(R.string.stores_dl_failed_reason, it) } ?: stringResource(R.string.ports_download_failed)
                        d.bytesTotal > 0 -> "${formatBytes(d.bytesDone)} / ${formatBytes(d.bytesTotal)}" + d.detail.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                        d.detail.isNotBlank() -> d.detail
                        else -> stringResource(R.string.store_starting)
                    },
                    fontSize = 12.sp, color = if (d.state == DownloadState.FAILED) colors.error else colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (d.isActive && d.interruptible) SecondaryButton(stringResource(R.string.common_cancel), compact = true, onClick = onCancel)
        }
        if (d.isActive) {
            if (d.bytesTotal > 0) LinearProgressIndicator(progress = { (d.bytesDone.toFloat() / d.bytesTotal).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(4.dp))
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp))
        }
    }
}
