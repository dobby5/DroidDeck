package com.droiddeck.plugins.example

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiPeople
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.plugin.DroidDeckPlugin
import com.droiddeck.plugin.Placement
import com.droiddeck.plugin.PluginDescriptor
import com.droiddeck.plugin.PluginHost
import com.droiddeck.plugin.PluginSearchEntry
import com.droiddeck.plugin.PluginTab

const val EXAMPLE_ID = "example"
const val HELLO_ROUTE = "hello"

val ExampleDescriptor = PluginDescriptor(
    id = EXAMPLE_ID,
    title = R.string.example_title,
    description = R.string.example_description,
    enabledByDefault = false,
    tabs = listOf(PluginTab(HELLO_ROUTE, R.string.example_title, Icons.Filled.EmojiPeople, Placement.MORE)),
    search = listOf(PluginSearchEntry(R.string.example_name, listOf("hello", "example", "greeting"))),
    create = ::ExamplePlugin,
)

class ExamplePlugin : DroidDeckPlugin {
    override fun register(host: PluginHost) {
        val name = host.settings.text("name", default = "DroidDeck")
        val count = host.settings.integer("count", default = 0)
        host.settings.field("name", R.string.example_name, name)
        host.navigation.page(HELLO_ROUTE) { modifier ->
            Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.example_greeting, name.value), style = MaterialTheme.typography.headlineMedium)
                Text(pluralStringResource(R.plurals.example_count, count.value, count.value), style = MaterialTheme.typography.bodyLarge)
                Button(onClick = { count.value += 1 }) { Text(stringResource(R.string.example_press)) }
            }
        }
    }
}
