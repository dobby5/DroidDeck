package com.droiddeck.launcher.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugins.emulators.EMULATORS_ID

private const val EXAMPLE_ID = "example"
private const val HELLO_ROUTE = "hello"

/** The launcher with the example add-on turned on as well, opened on [route]. */
@Composable
private fun WithPlugins(route: String) {
    val context = LocalContext.current
    remember {
        PluginGate.save(context, EXAMPLE_ID, true)
        PreviewPlugins.reinstall(context)
        true
    }
    DisposableEffect(Unit) {
        onDispose {
            PluginGate.save(context, EXAMPLE_ID, false)
            PreviewPlugins.reinstall(context)
        }
    }
    PreviewHost { FrontEndScreen(sampleState(navigate = route), sampleActions) }
}

@DroidDeckPreviews @Composable private fun PluginManagerPreview() = WithPlugins("settings:${SettingsSection.PLUGINS.key}")
@DroidDeckPreviews @Composable private fun ExamplePluginPreview() = WithPlugins(HELLO_ROUTE)
@DroidDeckPreviews @Composable private fun EmulatorsSettingsPreview() = PreviewHost { FrontEndScreen(sampleState(navigate = "settings:$EMULATORS_ID"), sampleActions) }

internal val pluginsPreviewCases: List<PreviewCase> = listOf(
    PreviewCase("plugin-manager") { WithPlugins("settings:${SettingsSection.PLUGINS.key}") },
    PreviewCase("plugin-example", ready = { com.droiddeck.launcher.addons.AddonManager.running[EXAMPLE_ID]?.state?.get(listOf("count")) != null }) { WithPlugins(HELLO_ROUTE) },
    PreviewCase("plugin-emulators-settings") { PreviewHost { FrontEndScreen(sampleState(navigate = "settings:$EMULATORS_ID"), sampleActions) } },
)
