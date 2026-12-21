package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.addons.AddonEntries
import com.droiddeck.launcher.addons.AddonGone
import com.droiddeck.launcher.addons.AddonManager
import com.droiddeck.launcher.addons.AddonPage

/** The detail pane of an add-on's Library entry: the entry's screen, over its art. */
@Composable
internal fun AddonEntryDetail(key: String, lead: FocusRequester, backLabel: String, onBack: () -> Unit) {
    val item = AddonEntries.item(key)
    val inst = item?.let { AddonManager.running[it.addon] }
    val inset = LocalDetailInset.current
    val screen = item?.screen
    val route = remember(inst, key, screen, item?.params) {
        if (inst == null || screen == null) null else runCatching { inst.push(screen, item.params, parent = "games") }.getOrNull()
    }
    GameBackdrop(item?.wide ?: item?.image, item?.image, hueOf(item?.title ?: key), fadeTop = inset.top < 8.dp, artBlur = 24.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = inset.horizontal).padding(top = inset.top)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.layout.Box(Modifier.glass(CircleShape)) { BackLink(backLabel, compact = true, onClick = onBack) }
                Spacer(Modifier.weight(1f))
                if (item != null) SourceBadge(item.source)
            }
            val entry = route?.let { inst?.entry(it) }
            if (inst == null || entry == null) AddonGone(Modifier) else AddonPage(inst, entry.screen, entry.params, route, Modifier.fillMaxWidth(), embedded = true)
        }
    }
}
