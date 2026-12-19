package com.droiddeck.launcher.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.droiddeck.addons.store.Offer
import com.droiddeck.launcher.R
import com.droiddeck.launcher.addons.AddonManager
import com.droiddeck.launcher.addons.AddonStore
import com.droiddeck.launcher.files.FileOps
import java.text.DateFormat
import java.util.Date

/** Settings › Plugins: what the user's repositories offer, and the repositories themselves. */
@Composable
internal fun AddonStoreSettings() {
    if (!AddonManager.ready) return
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { AddonStore.refresh(force = false) }
    val languages = AddonManager.languages()
    val sources = AddonStore.sources
    if (sources.any { it.repository != null }) {
        val offers = AddonStore.offers().sortedWith(compareByDescending<Offer> { it.update }.thenBy { it.listing.name.get(languages).lowercase() })
        SettingsGroup(stringResource(R.string.addons_store_group)) {
            if (offers.isEmpty()) Note(stringResource(R.string.addons_store_empty))
            for (offer in offers) OfferRow(offer, languages)
        }
    }
    AddonStore.downloading?.let { (id, bytes) -> Note(stringResource(R.string.addons_store_downloading, id, FileOps.formatBytes(context, bytes))) }
    SettingsGroup(stringResource(R.string.addons_store_sources)) {
        for (s in sources) {
            val name = s.repository?.name?.get(languages) ?: s.url
            val status = when {
                s.error != null -> stringResource(R.string.addons_store_failed, s.error)
                s.repository != null -> stringResource(R.string.addons_store_checked, s.repository.addons.size, DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.checkedAt)))
                else -> null
            }
            SettingsRow(name, listOfNotNull(s.url.takeIf { it != name }, status).joinToString("\n"), sideBySide = true) {
                SecondaryButton(stringResource(R.string.addons_store_remove), compact = true, enabled = !AddonsUi.busy, modifier = Modifier.testTag("addons-store-remove-${sources.indexOf(s)}")) {
                    AddonStore.remove(s.url)
                }
            }
        }
        ActionRow(
            stringResource(R.string.addons_store_add), stringResource(R.string.addons_store_hint), stringResource(R.string.addons_store_add_button),
            enabled = !AddonsUi.busy, sideBySide = true, modifier = Modifier.testTag("addons-store-add"), onClick = { adding = true },
        )
        if (sources.isNotEmpty()) {
            ActionRow(
                stringResource(R.string.addons_store_check), null, stringResource(R.string.addons_store_check_button),
                enabled = !AddonsUi.busy, sideBySide = true, modifier = Modifier.testTag("addons-store-check"),
                onClick = { AddonsUi.run { AddonStore.refresh(force = true); null } },
            )
        }
    }
    if (adding) TextEntryDialog(stringResource(R.string.addons_store_add_prompt), "https://", onDismiss = { adding = false }) { url ->
        adding = false
        if (url.isNotBlank() && url != "https://") AddonsUi.run { AddonStore.add(url) }
    }
}

@Composable
private fun OfferRow(offer: Offer, languages: List<String>) {
    val l = offer.listing
    val release = offer.release
    val version = if (offer.update) stringResource(R.string.addons_version_update, release.version.toString(), offer.installed.toString())
        else stringResource(R.string.addons_version, release.version.toString())
    val changes = release.changelog.get(languages).takeIf { offer.update && it.isNotBlank() }
    val hint = listOfNotNull(
        version,
        l.author.takeIf { it.isNotBlank() }?.let { stringResource(R.string.addons_author, it) },
        l.description.get(languages).takeIf { it.isNotBlank() },
        changes?.let { stringResource(R.string.addons_store_changes, it) },
        stringResource(R.string.addons_store_from, offer.repository.name.get(languages)),
    ).joinToString("\n")
    SettingsRow(l.name.get(languages), hint, sideBySide = true) {
        val label = stringResource(
            when {
                offer.current -> R.string.addons_store_installed
                offer.update -> R.string.addons_update
                else -> R.string.addons_install
            },
        )
        SecondaryButton(label, compact = true, enabled = !offer.current && !AddonsUi.busy, modifier = Modifier.testTag("addons-store-${l.id}")) {
            AddonsUi.prepare { AddonStore.prepare(offer) }
        }
    }
}
