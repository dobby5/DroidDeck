package com.droiddeck.launcher.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.droiddeck.launcher.R
import com.droiddeck.launcher.addons.AddonEntries
import com.droiddeck.launcher.frontend.Library

internal const val PLATFORM_PC = "pc"
internal const val PLATFORM_CLOUD = "cloud"
private const val GROUP = "group:"

/** The platform an entry is grouped under: an add-on entry's group, otherwise PC, or cloud for a streamed game. */
internal fun platformOf(e: LibraryEntry): String =
    e.addon?.group?.let { GROUP + it } ?: if (e.game?.library == Library.XBOX_CLOUD) PLATFORM_CLOUD else PLATFORM_PC

/** [list] with PC games first, then cloud games, then the add-ons' groups in the order they list them; stable within each. */
internal fun byPlatform(list: List<LibraryEntry>, groups: List<String> = AddonEntries.libraryItems().mapNotNull { it.group }.distinct()): List<LibraryEntry> {
    val order = groups.withIndex().associate { (i, g) -> GROUP + g to i + 2 }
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
    else -> platform.removePrefix(GROUP)
}
