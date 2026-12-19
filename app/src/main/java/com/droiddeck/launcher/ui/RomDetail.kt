@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.emulators.AndroidEmulatorLaunch
import com.droiddeck.launcher.emulators.EmulatorChoices
import com.droiddeck.launcher.emulators.RomPlatforms
import com.droiddeck.launcher.emulators.SwitchTitles
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.stores.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val ROM_KEY = "app:rom:"
internal const val LIBRARY_EMULATORS = "emulators"

internal fun romEntries(roms: List<Library.Rom>): List<LibraryEntry> =
    roms.map { LibraryEntry(ROM_KEY + it.id, LIBRARY_EMULATORS, it.name, null, null, true, it) }

internal const val PLATFORM_PC = "pc"
internal const val PLATFORM_CLOUD = "cloud"

/** The platform an entry is grouped under: a ROM's own, otherwise PC, or cloud for a streamed game. */
internal fun platformOf(e: LibraryEntry): String =
    e.rom?.platform ?: if (e.game?.library == Library.XBOX_CLOUD) PLATFORM_CLOUD else PLATFORM_PC

/** [list] with PC games first, then the ROM platforms in their order; a stable sort keeps the order within each. */
internal fun byPlatform(list: List<LibraryEntry>): List<LibraryEntry> {
    val order = RomPlatforms.all.withIndex().associate { (i, p) -> p.id to i + 2 }
    return list.sortedBy { e ->
        when (val platform = platformOf(e)) {
            PLATFORM_PC -> 0
            PLATFORM_CLOUD -> 1
            else -> order[platform] ?: Int.MAX_VALUE
        }
    }
}

@Composable
internal fun libraryPlatformLabel(platform: String): String = when (platform) {
    PLATFORM_PC -> stringResource(R.string.library_platform_pc)
    PLATFORM_CLOUD -> stringResource(R.string.xbox_cloud_gaming)
    else -> RomPlatforms.byId(platform)?.name ?: stringResource(R.string.rom_platform_unknown)
}

internal fun romBadge(e: LibraryEntry): String? = e.rom?.platform?.let { RomPlatforms.byId(it)?.short }

private enum class RomTab { INFO, ADDONS }

/** How [rom] starts in [e]: in DroidDeck, in the Android app, or null when neither is installed. */
internal fun romLaunchWith(context: android.content.Context, e: Library.Emulator, rom: Library.Rom, saved: String? = EmulatorChoices.launchWith(context, e.id)): String? =
    EmulatorChoices.resolve(saved, e.installed && e.runsInContainer(rom), e.androidInstalled != null && e.runsOnAndroid(rom))

@Composable
private fun launchKindLabel(e: Library.Emulator, how: String?): String = when {
    how == EmulatorChoices.CONTAINER -> stringResource(R.string.rom_launch_container)
    how == EmulatorChoices.ANDROID && e.android != null -> stringResource(when (AndroidEmulatorLaunch.kind(e.android)) {
        AndroidEmulatorLaunch.Kind.DOCUMENT_URI, AndroidEmulatorLaunch.Kind.PROVIDER_URI -> R.string.rom_launch_uri
        AndroidEmulatorLaunch.Kind.FILE_PATH -> R.string.rom_launch_path
        AndroidEmulatorLaunch.Kind.ID_FILE -> R.string.rom_launch_id_file
        AndroidEmulatorLaunch.Kind.TITLE_ID -> R.string.rom_launch_title_id
        AndroidEmulatorLaunch.Kind.DEEP_LINK -> R.string.rom_launch_deep_link
        AndroidEmulatorLaunch.Kind.OPEN_APP -> R.string.rom_launch_open_app
    })
    else -> stringResource(R.string.rom_launch_none)
}

@Composable
internal fun RomDetail(
    id: String, s: FrontEndState, a: FrontEndActions, lead: FocusRequester, backLabel: String,
    onBack: () -> Unit, onSelect: (String) -> Unit, prefer: String? = null,
) {
    val ctx = LocalContext.current
    val narrow = LocalNarrowPane.current
    val stacked = narrow || LocalConfiguration.current.screenWidthDp < 700
    val rom = s.emu.roms.firstOrNull { it.id == id }
    LaunchedEffect(rom == null) { if (rom == null) onBack() }
    if (rom == null) return
    val able = remember(s.emulators, rom.id) { Library.emulatorsFor(s.emulators, rom) }
    var picked by remember(rom.id) { mutableStateOf(prefer) }
    val e = able.firstOrNull { it.id == (picked ?: rom.emulatorId) } ?: able.firstOrNull()
    var saved by remember(e?.id) { mutableStateOf(e?.let { EmulatorChoices.launchWith(ctx, it.id) }) }
    val how = e?.let { romLaunchWith(ctx, it, rom, saved) }
    val platform = RomPlatforms.byId(rom.platform)
    val art: Any? = rom.art ?: rom.artUrl
    val inset = LocalDetailInset.current
    val tabs = buildList { add(RomTab.INFO); if (rom.addons.isNotEmpty()) add(RomTab.ADDONS) }
    var tab by remember(rom.id) { mutableStateOf(RomTab.INFO) }
    GameBackdrop(art, art, hueOf(rom.name), fadeTop = inset.top < 8.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = inset.horizontal).padding(top = inset.top)) {
            Rise(0) {
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.glass(CircleShape)) { BackLink(backLabel, compact = true, onClick = onBack) }
                    Spacer(Modifier.weight(1f))
                    CompositionLocalProvider(LocalPillButtons provides true) { FavoriteButton(ROM_KEY + rom.id) }
                }
            }
            Rise(1) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Spacer(Modifier.height(if (narrow) 8.dp else 20.dp))
                    GameTitle(rom.name, null, if (narrow) 30.sp else 40.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        platform?.let { StatusChip(it.name) }
                        if (rom.isFile) StatusChip(if (rom.hostPath.isDirectory) stringResource(R.string.content_rom_folder) else rom.hostPath.extension.uppercase())
                        rom.addons.firstOrNull { it.kind == SwitchTitles.Kind.UPDATE }?.let { u ->
                            StatusChip(u.version?.let { stringResource(R.string.rom_update_version, it.toString()) } ?: stringResource(R.string.rom_addon_update))
                        }
                        rom.addons.count { it.kind == SwitchTitles.Kind.DLC }.takeIf { it > 0 }?.let { StatusChip(stringResource(R.string.rom_dlc_count, it)) }
                    }
                    Spacer(Modifier.height(2.dp))
                    CompositionLocalProvider(LocalPillButtons provides true, LocalGradientOutline provides true) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            when {
                                e == null -> Note(stringResource(R.string.rom_no_emulator))
                                how != null -> PrimaryButton(
                                    stringResource(R.string.stores_play), enabled = !s.busy, main = true, icon = Icons.Filled.PlayArrow,
                                    modifier = Modifier.focusRequester(lead).testTag("rom-play"),
                                ) { a.onRom(rom.with(emulatorId = e.id)) }
                                else -> PrimaryButton(
                                    stringResource(R.string.content_install_named, e.name), main = true, icon = Icons.Outlined.Download,
                                    modifier = Modifier.focusRequester(lead),
                                ) { onSelect("emu:${e.id}") }
                            }
                            if (e != null) SecondaryButton(stringResource(R.string.rom_go_to, e.name)) { onSelect("emu:${e.id}") }
                        }
                    }
                    if (e != null && e.androidUpdate != null && how == EmulatorChoices.ANDROID) {
                        StatusChip(stringResource(R.string.emu_update_available, e.androidUpdate.version), Icons.Outlined.Android)
                    }
                }
            }
            if (e != null) Rise(2) {
                Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (able.size > 1) ChoiceLine(stringResource(R.string.rom_emulator)) {
                        able.forEach { x ->
                            TabChip(x.name, selected = x.id == e.id) {
                                picked = x.id
                                rom.platform?.let { a.emuActions.onPlatformEmulator(it, x.id) }
                            }
                        }
                    }
                    val container = e.runsInContainer(rom)
                    val android = e.runsOnAndroid(rom)
                    if (container && android) ChoiceLine(stringResource(R.string.rom_launch_with)) {
                        TabChip(stringResource(R.string.rom_with_droiddeck), selected = how == EmulatorChoices.CONTAINER) {
                            saved = EmulatorChoices.CONTAINER
                            a.emuActions.onLaunchWith(e, EmulatorChoices.CONTAINER)
                        }
                        TabChip(stringResource(R.string.rom_with_android), selected = how == EmulatorChoices.ANDROID) {
                            saved = EmulatorChoices.ANDROID
                            a.emuActions.onLaunchWith(e, EmulatorChoices.ANDROID)
                        }
                    }
                }
            }
            Rise(3) {
                Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (tabs.size > 1) GameTabBar(
                        tabs.map { stringResource(if (it == RomTab.INFO) R.string.rom_tab_info else R.string.rom_tab_addons) },
                        tabs.indexOf(tab), { tab = tabs[it] }, compact = stacked,
                    )
                    Column(Modifier.fillMaxWidth().tabPanel()) {
                        when (tab) {
                            RomTab.INFO -> RomFacts(rom, e, how)
                            RomTab.ADDONS -> RomAddons(rom)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceLine(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun RomFacts(rom: Library.Rom, e: Library.Emulator?, how: String?) {
    val size by produceState<Long?>(null, rom.hostPath) {
        value = withContext(Dispatchers.IO) {
            runCatching { if (rom.hostPath.isDirectory) rom.hostPath.walkTopDown().filter { it.isFile }.sumOf { it.length() } else rom.hostPath.length() }.getOrNull()
        }
    }
    FactRow(stringResource(R.string.rom_fact_platform), RomPlatforms.byId(rom.platform)?.name ?: stringResource(R.string.rom_platform_unknown))
    FactRow(stringResource(R.string.rom_fact_emulator), e?.name ?: "–")
    if (e != null) FactRow(stringResource(R.string.rom_fact_launch), launchKindLabel(e, how))
    rom.titleId?.let { FactRow(stringResource(R.string.rom_fact_title_id), it.uppercase()) }
    if (rom.isFile) {
        FactRow(stringResource(R.string.rom_fact_file), rom.hostPath.name)
        FactRow(stringResource(R.string.rom_fact_size), size?.let { formatBytes(it) } ?: "…")
        FactRow(stringResource(R.string.rom_fact_folder), rom.folder ?: rom.hostPath.parent.orEmpty())
    }
}

@Composable
private fun RomAddons(rom: Library.Rom) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rom.addons.forEach { addon ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                Text(
                    when (addon.kind) {
                        SwitchTitles.Kind.UPDATE -> addon.version?.let { stringResource(R.string.rom_update_version, it.toString()) } ?: stringResource(R.string.rom_addon_update)
                        else -> addon.name.ifBlank { stringResource(R.string.rom_addon_dlc) }
                    },
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOf(
                        stringResource(if (addon.kind == SwitchTitles.Kind.UPDATE) R.string.rom_addon_update else R.string.rom_addon_dlc),
                        addon.titleId.uppercase(), addon.file.name,
                    ).joinToString(" · "),
                    fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
