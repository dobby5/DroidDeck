package com.droiddeck.launcher.addons

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.droiddeck.addons.runtime.AddonInstance
import com.droiddeck.launcher.plugins.PluginRegistry
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.ui.SecondaryButton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Buttons that add-ons put on a game's page. The page calls each running add-on's `gameActions` export with the game;
 * the add-on answers with up to [MAX_PER_ADDON] `{ label, screen, params }`, and a button opens that screen.
 */
internal object AddonGameActions {
    private const val MAX_PER_ADDON = 3
    private const val TIMEOUT_MS = 3_000L

    class Action(val addon: String, val index: Int, val label: String, val screen: String, val params: Map<String, Any?>)

    suspend fun ask(game: Map<String, Any?>, running: Collection<AddonInstance> = AddonManager.running.values): List<Action> = coroutineScope {
        running.filter { it.manifest.gameActions != null && it.granted("library.read") }.sortedBy { it.id }.map { inst ->
            async { withTimeoutOrNull(TIMEOUT_MS) { call(inst, game) }.orEmpty() }
        }.awaitAll().flatten()
    }

    private suspend fun call(inst: AddonInstance, game: Map<String, Any?>): List<Action> = suspendCancellableCoroutine { cont ->
        inst.export(inst.manifest.gameActions!!, listOf(game), "launcher") { r ->
            val list = r.getOrNull() as? List<*> ?: emptyList<Any>()
            val actions = list.asSequence().mapNotNull { it as? Map<*, *> }.mapIndexedNotNull { i, a ->
                val label = (a["label"] as? String)?.trim()?.take(60)?.ifEmpty { null } ?: return@mapIndexedNotNull null
                val screen = a["screen"] as? String ?: return@mapIndexedNotNull null
                @Suppress("UNCHECKED_CAST")
                val params = (a["params"] as? Map<String, Any?>).orEmpty()
                Action(inst.id, i, label, screen, params)
            }.take(MAX_PER_ADDON).toList()
            if (cont.isActive) cont.resume(actions)
        }
    }

    fun open(action: Action) {
        val inst = AddonManager.running[action.addon] ?: return
        val route = runCatching { inst.push(action.screen, action.params, parent = null) }.getOrNull() ?: return
        PluginRegistry.openRequest = route
    }
}

/** The add-ons' buttons for the game a page shows; [store] and [id] name its store entry, [steamAppId] its Steam app. */
@Composable
internal fun AddonGameButtons(store: String?, id: String?, title: String?, steamAppId: Int?) {
    val game = remember(store, id, title, steamAppId) {
        val name = store?.let { s -> Store.entries.firstOrNull { it.id == s }?.let(LibraryCapability::apiName) ?: s }
        mapOf("store" to name, "id" to id, "title" to title, "steamAppId" to steamAppId)
    }
    var actions by remember(game) { mutableStateOf<List<AddonGameActions.Action>>(emptyList()) }
    val installed = AddonManager.installed
    LaunchedEffect(game, installed) { actions = AddonGameActions.ask(game) }
    for (a in actions) {
        SecondaryButton(a.label, modifier = Modifier.testTag("game-addon-${a.addon}-${a.index}")) { AddonGameActions.open(a) }
    }
}
