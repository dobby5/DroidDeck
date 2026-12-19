package com.droiddeck.launcher.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.droiddeck.launcher.plugins.BundledPlugins
import com.droiddeck.launcher.plugins.PluginRegistry
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugins.example.EXAMPLE_ID
import com.droiddeck.plugins.example.HELLO_ROUTE

/** The launcher with the bundled plugins installed, the example plugin turned on, opened on [route]. */
@Composable
private fun WithPlugins(route: String) {
    val context = LocalContext.current
    remember {
        PluginGate.save(context, EXAMPLE_ID, true)
        PluginRegistry.install(context, BundledPlugins.descriptors)
        true
    }
    DisposableEffect(Unit) { onDispose { PluginRegistry.uninstall() } }
    PreviewHost { FrontEndScreen(sampleState(navigate = route), sampleActions) }
}

@DroidDeckPreviews @Composable private fun PluginManagerPreview() = WithPlugins("settings:${SettingsSection.PLUGINS.key}")
@DroidDeckPreviews @Composable private fun ExamplePluginPreview() = WithPlugins(HELLO_ROUTE)

internal val pluginsPreviewCases: List<PreviewCase> = listOf(
    PreviewCase("plugin-manager") { WithPlugins("settings:${SettingsSection.PLUGINS.key}") },
    PreviewCase("plugin-example") { WithPlugins(HELLO_ROUTE) },
)
