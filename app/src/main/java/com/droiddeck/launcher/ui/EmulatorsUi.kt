package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.emulators.AndroidEmulatorUpdates
import com.droiddeck.launcher.emulators.EmulatorReleases
import com.droiddeck.launcher.emulators.RomFolders
import com.droiddeck.launcher.frontend.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class EmulatorsState(
    val roms: List<Library.Rom> = emptyList(),
    val folders: List<RomFolders.Folder> = emptyList(),
    val interval: String = AndroidEmulatorUpdates.DAILY,
    val lastCheck: Long = 0L,
    val checking: Boolean = false,
    val prompt: EmulatorUpdatePrompt? = null,
    val playStore: Boolean = true,
)

/** An update to ask about before [rom] starts in [emulator]'s Android app. */
class EmulatorUpdatePrompt(val emulator: Library.Emulator, val release: EmulatorReleases.Release, val rom: Library.Rom)

class EmulatorsActions(
    val onAddFolder: () -> Unit = {},
    val onRemoveFolder: (String) -> Unit = {},
    val onMoveFolder: (String, Int) -> Unit = { _, _ -> },
    val onInterval: (String) -> Unit = {},
    val onCheck: () -> Unit = {},
    /** Downloads the Android app: [release] null for the newest; [pin] keeps that version. */
    val onInstallAndroid: (Library.Emulator, EmulatorReleases.Release?, Boolean) -> Unit = { _, _, _ -> },
    val onCancelAndroid: (Library.Emulator) -> Unit = {},
    val onGooglePlay: (Library.Emulator) -> Unit = {},
    val onOpenAndroid: (Library.Emulator) -> Unit = {},
    val onUninstallAndroid: (Library.Emulator) -> Unit = {},
    val onOpenLink: (String) -> Unit = {},
    /** The versions to pick from, newest first: of the Android app when [android], else of the DroidDeck package. Runs off the main thread. */
    val versions: (Library.Emulator, android: Boolean) -> List<EmulatorReleases.Release> = { _, _ -> emptyList() },
    val onInstallContainer: (Library.Emulator, EmulatorReleases.Release?) -> Unit = { _, _ -> },
    val onResumeUpdates: (Library.Emulator, android: Boolean) -> Unit = { _, _ -> },
    val onLaunchWith: (Library.Emulator, String) -> Unit = { _, _ -> },
    val onPlatformEmulator: (platform: String, emulatorId: String) -> Unit = { _, _ -> },
    val onPromptUpdate: () -> Unit = {},
    val onPromptSkip: () -> Unit = {},
    val onPromptLater: () -> Unit = {},
    val onPromptDismiss: () -> Unit = {},
)

/** What to draw for [e]: its own picture, the installed app's icon, or the catalog's logo. */
@Composable
internal fun emulatorArt(e: Library.Emulator): Any {
    if (e.ownIcon) return e.iconRes
    val ctx = LocalContext.current
    val pkg = e.androidInstalled?.pkg
    val icon = remember(pkg) { pkg?.let { runCatching { ctx.packageManager.getApplicationIcon(it) }.getOrNull() } }
    return icon ?: e.iconUrl ?: e.iconRes
}

@Composable
internal fun EmulatorArt(e: Library.Emulator, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    when (val art = emulatorArt(e)) {
        is Int -> androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(art), null, modifier = modifier.size(size))
        else -> coil.compose.AsyncImage(art, null, modifier = modifier.size(size))
    }
}

@Composable
internal fun intervalLabel(interval: String): String = stringResource(when (interval) {
    AndroidEmulatorUpdates.START -> R.string.emu_interval_start
    AndroidEmulatorUpdates.WEEKLY -> R.string.emu_interval_weekly
    AndroidEmulatorUpdates.NEVER -> R.string.emu_interval_never
    else -> R.string.emu_interval_daily
})

@Composable
internal fun EmulatorSettings(s: FrontEndState, a: FrontEndActions, host: MenuHost) {
    val e = s.emu
    val colors = MaterialTheme.colorScheme
    SettingsGroup(stringResource(com.droiddeck.plugins.emulators.R.string.emu_roms_title), detail = e.folders.size.takeIf { it > 0 }?.toString()) {
        if (e.folders.isEmpty()) SettingsRow(stringResource(R.string.emu_roms_none), stringResource(R.string.emu_roms_none_hint)) {}
        e.folders.forEachIndexed { i, folder ->
            SettingsRow(
                folder.path,
                if (folder.reachable) stringResource(R.string.emu_roms_guest, folder.guest) else stringResource(R.string.emu_roms_unreachable),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!folder.reachable) Icon(Icons.Outlined.WarningAmber, null, tint = colors.error, modifier = Modifier.size(18.dp))
                    if (i > 0) SmallIconButton(Icons.Outlined.KeyboardArrowUp, stringResource(R.string.emu_roms_up), colors.onSurfaceVariant) { a.emuActions.onMoveFolder(folder.path, -1) }
                    if (i < e.folders.lastIndex) SmallIconButton(Icons.Outlined.KeyboardArrowDown, stringResource(R.string.emu_roms_down), colors.onSurfaceVariant) { a.emuActions.onMoveFolder(folder.path, 1) }
                    SmallIconButton(Icons.Outlined.Delete, stringResource(R.string.emu_roms_remove), colors.onSurfaceVariant) { a.emuActions.onRemoveFolder(folder.path) }
                }
            }
        }
        ActionRow(stringResource(R.string.emu_roms_add), stringResource(R.string.emu_roms_add_hint), stringResource(R.string.setup_choose), onClick = a.emuActions.onAddFolder)
    }
    SettingsGroup(stringResource(R.string.emu_updates_title)) {
        ChoiceRow(
            host, "emulator-updates", stringResource(com.droiddeck.plugins.emulators.R.string.emu_updates_interval), stringResource(R.string.emu_updates_interval_hint),
            AndroidEmulatorUpdates.INTERVALS.map { it to intervalLabel(it) }, e.interval, onPick = a.emuActions.onInterval,
        )
        SettingsRow(
            stringResource(com.droiddeck.plugins.emulators.R.string.emu_updates_check),
            if (e.lastCheck <= 0L) stringResource(R.string.emu_updates_never_checked)
            else if (System.currentTimeMillis() - e.lastCheck in 0 until 60_000) stringResource(R.string.agent_just_now)
            else android.text.format.DateUtils.getRelativeTimeSpanString(
                e.lastCheck, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
            ).toString(),
        ) {
            if (e.checking) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            else SecondaryButton(stringResource(R.string.emu_updates_check_now), compact = true, onClick = a.emuActions.onCheck)
        }
    }
}

@Composable
internal fun EmulatorUpdateDialog(state: EmulatorsState, actions: EmulatorsActions) {
    val prompt = state.prompt ?: return
    GlideAlertDialog(
        onDismissRequest = actions.onPromptDismiss,
        title = { Text(stringResource(R.string.emu_prompt_title, prompt.emulator.name)) },
        text = {
            Text(stringResource(R.string.emu_prompt_text, prompt.emulator.androidInstalled?.versionName.orEmpty().ifEmpty { "?" }, prompt.release.version))
        },
        confirmButton = {
            TextButton(onClick = actions.onPromptUpdate, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.emu_prompt_update)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = actions.onPromptSkip, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.emu_prompt_skip)) }
                TextButton(onClick = actions.onPromptLater, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.emu_prompt_later)) }
            }
        },
    )
}

/** Lists the versions of [e]'s Android app ([android]) or DroidDeck package to install one and keep it. */
@Composable
internal fun EmulatorVersionDialog(e: Library.Emulator, android: Boolean, a: FrontEndActions, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val versions by produceState<List<EmulatorReleases.Release>?>(null, e.id, android) {
        value = withContext(Dispatchers.IO) { runCatching { a.emuActions.versions(e, android) }.getOrDefault(emptyList()) }
    }
    GlideAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.emu_versions_title, e.name)) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(if (android) R.string.emu_versions_android_note else R.string.emu_versions_container_note),
                    fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp),
                )
                val list = versions
                when {
                    list == null -> CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                    list.isEmpty() -> Text(stringResource(R.string.emu_versions_none), fontSize = 13.sp, color = colors.onSurfaceVariant)
                    else -> list.forEach { r ->
                        val current = if (android) e.androidInstalled?.versionName else null
                        TextButton(onClick = {
                            onDismiss()
                            if (android) a.emuActions.onInstallAndroid(e, r, true) else a.emuActions.onInstallContainer(e, r)
                        }, modifier = Modifier.fillMaxWidth().focusGlide(CircleShape)) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(
                                    listOfNotNull(r.version, stringResource(R.string.emu_versions_prerelease).takeIf { r.prerelease },
                                        stringResource(R.string.emu_versions_installed).takeIf { current != null && current == r.version }).joinToString(" · "),
                                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                r.published.takeIf { it.isNotEmpty() }?.let {
                                    Text(it.substringBefore('T'), fontSize = 11.sp, color = colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}
