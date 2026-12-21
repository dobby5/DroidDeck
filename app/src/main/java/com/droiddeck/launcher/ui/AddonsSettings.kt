package com.droiddeck.launcher.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.addons.format.Origin
import com.droiddeck.addons.format.Permissions
import com.droiddeck.addons.install.Installation
import com.droiddeck.launcher.R
import com.droiddeck.launcher.addons.AddonManager
import com.droiddeck.launcher.files.FileOps
import java.text.DateFormat
import java.util.Date

/** What the add-on part of Settings › Plugins is doing: a package waiting for confirmation, a message, a busy step. */
internal object AddonsUi {
    var pending by mutableStateOf<Installation.Prepared?>(null)
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var details by mutableStateOf<String?>(null)

    fun run(block: suspend () -> String?) {
        if (busy) return
        busy = true
        AddonManager.launch {
            message = try { block() } catch (e: Exception) { e.message ?: e.javaClass.simpleName } finally { busy = false }
        }
    }

    fun prepare(block: suspend () -> Installation.Prepared) = run {
        pending = block()
        null
    }
}

/** Installing, broken add-ons and developer tools, above and below the plugin list. */
@Composable
internal fun AddonActions() {
    if (!AddonManager.ready) return
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) AddonsUi.prepare { AddonManager.prepareImport(uri) }
    }
    AddonsUi.message?.let { text ->
        SettingsGroup(stringResource(R.string.addons_group)) {
            SettingsRow(text, null, sideBySide = true) {
                SecondaryButton(stringResource(R.string.common_ok), compact = true) { AddonsUi.message = null }
            }
        }
    }
    SettingsGroup(stringResource(R.string.addons_install_group)) {
        ActionRow(
            stringResource(R.string.addons_install_file), stringResource(R.string.addons_hint), stringResource(R.string.addons_choose),
            enabled = !AddonsUi.busy, sideBySide = true, modifier = Modifier.testTag("addons-install-file"),
            onClick = { picker.launch(arrayOf("*/*")) },
        )
        if (AddonManager.removedBundled.isNotEmpty()) {
            ActionRow(stringResource(R.string.addons_restore), null, stringResource(R.string.addons_restore_button), enabled = !AddonsUi.busy, sideBySide = true, onClick = {
                AddonsUi.run { AddonManager.restoreBundled(); null }
            })
        }
    }
    for ((id, why) in AddonManager.problems) {
        if (com.droiddeck.launcher.plugins.PluginRegistry.slot(id) != null) continue
        SettingsGroup(id) {
            SettingsRow(stringResource(R.string.addons_broken, why), null, sideBySide = true) {
                SecondaryButton(stringResource(R.string.addons_uninstall), compact = true) { AddonsUi.details = id }
            }
        }
    }
    AddonsUi.pending?.let { InstallDialog(it) }
    AddonsUi.details?.let { AddonDetailsDialog(it) }
    if (AddonsUi.busy) Note(stringResource(R.string.addons_working))
}

@Composable
internal fun AddonDeveloperSettings(host: MenuHost) {
    if (!AddonManager.ready) return
    var folder by remember { mutableStateOf(false) }
    SettingsGroup(stringResource(R.string.addons_developer_group)) {
        ToggleRow(host, "addons-developer", stringResource(R.string.addons_developer), stringResource(R.string.addons_developer_hint), AddonManager.developerMode, sideBySide = true) { on ->
            AddonsUi.run { AddonManager.setDeveloperMode(on); null }
        }
        if (AddonManager.developerMode) {
            ActionRow(stringResource(R.string.addons_folder), stringResource(R.string.addons_folder_hint), stringResource(R.string.addons_choose), sideBySide = true, onClick = { folder = true })
        }
    }
    if (folder) TextEntryDialog(stringResource(R.string.addons_folder_hint), "", onDismiss = { folder = false }) { path ->
        folder = false
        if (path.isNotBlank()) AddonsUi.prepare { AddonManager.prepareFolder(path) }
    }
}

/** Whether [id] is an installed add-on, which has details, a log and an uninstall button. */
internal fun isAddon(id: String): Boolean = AddonManager.ready && AddonManager.installed.any { it.id == id }

@Composable
private fun InstallDialog(p: Installation.Prepared) {
    val m = p.manifest
    val t = remember(p) { AddonManager.translator(p.pkg) }
    val close = { AddonsUi.pending = null; p.discard() }
    val shown = rememberShown(close)
    val dangerous = m.permissions.filter { Permissions.get(it)?.level != Permissions.Level.NORMAL }
    val choices = remember(p) { mutableStateMapOf<String, Boolean>().apply { dangerous.forEach { put(it, p.existing?.granted?.contains(it) ?: true) } } }
    AppDialog(shown, { shown.targetState = false }, "addonInstall", wide = false, maxWidth = 520.dp) {
        DialogTitleRow(stringResource(if (p.existing == null) R.string.addons_install_title else R.string.addons_update_title, t.resolve(m.name)), onClose = { shown.targetState = false })
        val version = if (p.existing == null) stringResource(R.string.addons_version, m.version.toString())
            else stringResource(R.string.addons_version_update, m.version.toString(), p.existing!!.version)
        Text(listOfNotNull(version, m.author.takeIf { it.isNotBlank() }?.let { stringResource(R.string.addons_author, it) }, t.resolve(m.description).takeIf { it.isNotBlank() }).joinToString("\n"),
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Note(trustText(p.pkg.trust.origin, p.pkg.trust.trusted, p.pkg.trust.signerName, p.pkg.trust.signer))
        if (p.problems.isNotEmpty()) Note(stringResource(R.string.addons_cannot_install, p.problems.joinToString("; ")))
        SettingsGroup(stringResource(R.string.addons_permissions)) {
            if (m.permissions.isEmpty()) Note(stringResource(R.string.addons_no_permissions))
            for (perm in m.permissions) {
                val label = permissionLabel(perm)
                val hint = if (perm == "network") m.networkHosts.joinToString(", ") else null
                if (perm in dangerous) {
                    SettingsRow(label, hint, sideBySide = true) { ToggleSwitch(choices[perm] == true, label = label) { choices[perm] = it } }
                } else {
                    SettingsRow(label, listOfNotNull(hint, stringResource(R.string.addons_permission_always)).joinToString("\n"), sideBySide = true) {}
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
            SecondaryButton(stringResource(R.string.common_cancel), compact = true) { shown.targetState = false }
            PrimaryButton(
                stringResource(if (p.existing == null) R.string.addons_install else R.string.addons_update),
                enabled = p.problems.isEmpty() && !AddonsUi.busy, compact = true, modifier = Modifier.testTag("addons-confirm"),
            ) {
                AddonsUi.pending = null
                val granted = choices.filterValues { it }.keys
                AddonsUi.run { AddonManager.install(p, granted) }
            }
        }
    }
}

@Composable
private fun trustText(origin: Origin, trusted: Boolean, name: String?, signer: String?): String = when {
    origin == Origin.BUNDLED -> stringResource(R.string.addons_bundled)
    trusted && name != null -> stringResource(R.string.addons_signed, name)
    trusted && signer != null -> stringResource(R.string.addons_signed, signer.take(16))
    else -> stringResource(R.string.addons_untrusted)
}

@Composable
private fun AddonDetailsDialog(id: String) {
    val context = LocalContext.current
    val close = { AddonsUi.details = null }
    val shown = rememberShown(close)
    val entry = AddonManager.installed.firstOrNull { it.id == id }
    val pkg = remember(id, entry?.version) { runCatching { AddonManager.installation.open(id) }.getOrNull() }
    val manifest = pkg?.manifest
    val title = remember(pkg) { pkg?.let { AddonManager.translator(it).resolve(it.manifest.name) } ?: id }
    var confirm by remember { mutableStateOf(false) }
    AppDialog(shown, { shown.targetState = false }, "addonDetails", wide = true) {
        DialogTitleRow(title, onClose = { shown.targetState = false })
        if (entry != null) {
            val lines = listOfNotNull(
                stringResource(R.string.addons_version, entry.version),
                manifest?.author?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.addons_author, it) },
                stringResource(R.string.plugins_id, id),
                trustText(entry.origin, entry.trusted, entry.signerName, entry.signer),
                stringResource(R.string.addons_installed_at, DateFormat.getDateTimeInstance().format(Date(entry.updatedAt))),
                stringResource(R.string.addons_data, FileOps.formatBytes(context, AddonManager.installation.dataSize(id))),
                entry.folder?.let { stringResource(R.string.addons_from_folder, it) },
                AddonManager.problems[id]?.let { stringResource(R.string.addons_broken, it) },
            )
            Text(lines.joinToString("\n"), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val declared = manifest?.permissions.orEmpty()
            if (declared.isNotEmpty()) SettingsGroup(stringResource(R.string.addons_permissions)) {
                for (perm in declared) {
                    val label = permissionLabel(perm)
                    if (Permissions.get(perm)?.level == Permissions.Level.NORMAL) {
                        SettingsRow(label, stringResource(R.string.addons_permission_always), sideBySide = true) {}
                    } else {
                        SettingsRow(label, if (perm == "network") manifest?.networkHosts?.joinToString(", ") else null, sideBySide = true) {
                            ToggleSwitch(perm in entry.granted, label = label, modifier = Modifier.testTag("addon-$id-perm-$perm")) { AddonManager.setGranted(id, perm, it) }
                        }
                    }
                }
            }
        }
        val log = AddonManager.log(id)
        log.version
        val entries = log.entries().takeLast(80)
        SettingsGroup(stringResource(R.string.addons_log)) {
            if (entries.isEmpty()) Note(stringResource(R.string.addons_log_empty))
            else Text(
                entries.joinToString("\n") { "${DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(it.time))} ${it.level.name.first()} ${it.message}" },
                fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
            if (AddonManager.developerMode) SecondaryButton(stringResource(R.string.addons_reload), compact = true, enabled = !AddonsUi.busy) {
                AddonsUi.run { AddonManager.reload(id) }
            }
            SecondaryButton(stringResource(R.string.addons_uninstall), compact = true, enabled = !AddonsUi.busy, modifier = Modifier.testTag("addon-$id-uninstall")) { confirm = true }
        }
    }
    if (confirm) {
        val closeConfirm = { confirm = false }
        val confirmShown = rememberShown(closeConfirm)
        AppDialog(confirmShown, { confirmShown.targetState = false }, "addonUninstall", wide = false, maxWidth = 480.dp) {
            DialogTitleRow(stringResource(R.string.addons_uninstall_title, title), onClose = { confirmShown.targetState = false })
            Text(stringResource(R.string.addons_uninstall_text), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
                SecondaryButton(stringResource(R.string.addons_keep_data), compact = true, modifier = Modifier.testTag("addon-$id-uninstall-keep")) {
                    confirm = false
                    AddonsUi.details = null
                    AddonsUi.run { AddonManager.uninstall(id, keepData = true); null }
                }
                SecondaryButton(stringResource(R.string.addons_delete_data), compact = true, modifier = Modifier.testTag("addon-$id-uninstall-delete")) {
                    confirm = false
                    AddonsUi.details = null
                    AddonsUi.run { AddonManager.uninstall(id, keepData = false); null }
                }
            }
        }
    }
}

@Composable
internal fun permissionLabel(permission: String): String = stringResource(
    when (permission) {
        "notifications" -> R.string.addons_perm_notifications
        "network" -> R.string.addons_perm_network
        "downloads" -> R.string.addons_perm_downloads
        "packages.query" -> R.string.addons_perm_packages_query
        "packages.launch" -> R.string.addons_perm_packages_launch
        "packages.install" -> R.string.addons_perm_packages_install
        "folders" -> R.string.addons_perm_folders
        "files.share" -> R.string.addons_perm_files_share
        "media.playback" -> R.string.addons_perm_media_playback
        "library.read" -> R.string.addons_perm_library_read
        "library.manage" -> R.string.addons_perm_library_manage
        "library.entries" -> R.string.addons_perm_library_entries
        "session.mounts" -> R.string.addons_perm_session_mounts
        "session.run" -> R.string.addons_perm_session_run
        "desktop.packages" -> R.string.addons_perm_desktop_packages
        "background.service" -> R.string.addons_perm_background_service
        "web.view" -> R.string.addons_perm_web_view
        "process.native" -> R.string.addons_perm_process_native
        else -> R.string.addons_perm_unknown
    },
)
