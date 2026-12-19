package com.droiddeck.plugin

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

/** Text the host shows for a plugin: a string resource, or text an add-on translates from its own locales. */
sealed class PluginText {
    abstract fun get(context: Context): String

    class Resource(@StringRes val id: Int) : PluginText() {
        override fun get(context: Context): String = context.getString(id)
    }

    class Provided(private val text: (Context) -> String) : PluginText() {
        override fun get(context: Context): String = text(context)
    }
}

/** [PluginText] in composition; follows the app's language. */
@Composable
fun PluginText.text(): String = when (this) {
    is PluginText.Resource -> stringResource(id)
    is PluginText.Provided -> {
        LocalConfiguration.current
        get(LocalContext.current)
    }
}
