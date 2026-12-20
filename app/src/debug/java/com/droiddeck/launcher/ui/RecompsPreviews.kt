package com.droiddeck.launcher.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.droiddeck.addons.storage.KeyValueStore
import com.droiddeck.addons.ui.Action
import com.droiddeck.addons.ui.Prop
import com.droiddeck.launcher.addons.AddonManager
import com.droiddeck.launcher.plugins.PluginRegistry
import com.droiddeck.plugin.PluginGate
import com.droiddeck.plugin.PluginPhase
import kotlinx.coroutines.delay
import java.io.File

private const val RECOMPS_ID = "recomps"
private const val RECOMPS_ROUTE = "recomps"
private const val SAMPLE_PORT = "sm64"

private fun fork(repo: String, tag: String, pkg: String, extra: String = "") = """
    {"repo": "$repo", "asset_pattern": "(?i)\\.apk$", "downloads": 900, "package": "$pkg"$extra,
     "release": {"tag": "$tag", "published_at": "2026-12-01T00:00:00Z", "asset": {"name": "$repo.apk", "url": "https://example.invalid/$repo.apk", "size": 85262540}}}
"""

private fun port(id: String, name: String, game: String, forks: String, assets: String, downloads: Int, extra: String = "") = """
    {"id": "$id", "name": "$name", "game": "$game", "original_platform": "pc", "type": "port", "forks": [$forks], "requirements": {$extra},
     "assets": [$assets], "description": "Native port of the PC build with widescreen, touch controls and controller support.",
     "downloads": $downloads, "added_at": "2026-11-01T00:00:00Z", "upstream": "https://example.invalid/$id"}
"""

private fun folder(id: String, label: String, path: String, text: String) =
    """{"id": "$id", "label": "$label", "delivery": {"mode": "shared_folder", "path": "$path"}, "instructions_md": "$text"}"""

private const val PICKER_ASSET =
    """{"id": "content", "label": "Content folder", "delivery": {"mode": "in_app_picker"}, "instructions_md": "Copy the game folder, then pick it in the app's file picker."}"""

// A Recompa catalog in miniature: a port with a dual-screen beta build, ones that read their files from a shared folder,
// one that reads them through its own picker and needs Vulkan, and one without game files.
private val samplePorts = listOf(
    port(
        SAMPLE_PORT, "Super Mario 64 Port", "Super Mario 64",
        fork("sm64-droid", "v2.4", "com.example.sm64") + "," +
            fork("sm64-dual", "v1.9", "com.example.sm64dual", ", \"name\": \"Dual screen build\", \"dual_screen\": true, \"channel\": \"beta\""),
        folder("rom", "Game files", "Android/media/com.example.sm64/", "Copy `baserom.z64` into the app's folder."), 120000,
    ),
    port("doom", "DOOM Classic", "DOOM", fork("doom-droid", "v1.3", "com.example.doom"),
        folder("wad", "WAD files", "Doom/", "Copy `DOOM.WAD` to the folder the port reads."), 90000),
    port("hl", "Half-Life Port", "Half-Life", fork("hl-droid", "v0.5", "com.example.hl"),
        folder("valve", "valve folder", "xash/", "Copy the `valve` folder into `xash`."), 60000),
    port("celeste", "Celeste Classic", "Celeste", fork("celeste-droid", "v0.8", "com.example.celeste"), PICKER_ASSET, 40000, extra = "\"vulkan\": true"),
    port("sonic", "Sonic Mania Port", "Sonic Mania", fork("sm-droid", "v3.1", "com.example.sonic"),
        folder("data", "Data.rsdk", "Android/data/com.example.sonic/files/", "Copy `Data.rsdk`."), 75000),
    port("pizza", "Pizza Tower Port", "Pizza Tower", fork("pt-droid", "v1.0", "com.example.pt"), "", 22000),
)

private val sampleCatalog = "{\"schema_version\": 1, \"ports\": [" + samplePorts.joinToString(",") + "]}"

/** Writes [sampleCatalog] as the add-on's fresh feed cache before it loads, so it reads no network. */
private fun seedRecomps(context: Context) {
    val dir = File(context.filesDir, "addons/data/$RECOMPS_ID")
    val feeds = File(dir, "files/feeds").apply { mkdirs() }
    File(feeds, "recompa.json").writeText(sampleCatalog)
    File(feeds, "decomp-buddy.json").writeText("""{"games": []}""")
    File(feeds, "decomp-buddy-plans.json").writeText("""{"plans": {}}""")
    val fresh = mapOf("etag" to null, "at" to System.currentTimeMillis())
    KeyValueStore(File(dir, "kv.json")).set("feeds", listOf("recompa", "decomp-buddy", "decomp-buddy-plans").associateWith { fresh })
    File(dir, "files/ports.json").delete()
}

/** The running instance once its plugin is active and the page it opens is shown, not the turned-off offer. */
private fun recomps() = AddonManager.running[RECOMPS_ID]
    ?.takeIf { PluginRegistry.slot(RECOMPS_ID)?.status?.phase == PluginPhase.ACTIVE && PluginOffer.pending == null }

private fun listed(): Boolean = ((recomps()?.state?.get(listOf("list")) as? Map<*, *>)?.get("shown") as? List<*>).orEmpty().isNotEmpty()

private fun portShown(): Boolean = recomps()?.state?.get(listOf("port")) != null

/** The launcher on the Recomps list, read from [sampleCatalog]; with [detail], on one port's page. */
@Composable
private fun RecompsPreview(detail: Boolean) {
    val context = LocalContext.current
    remember {
        seedRecomps(context)
        PluginGate.save(context, RECOMPS_ID, true)
        PreviewPlugins.reinstall(context)
        true
    }
    DisposableEffect(Unit) {
        onDispose {
            PluginGate.save(context, RECOMPS_ID, false)
            PreviewPlugins.reinstall(context)
        }
    }
    if (detail) LaunchedEffect(Unit) {
        while (!listed()) delay(50)
        recomps()?.let { it.perform(Action.Call("openPort", mapOf("id" to Prop.Value(SAMPLE_PORT, null))), it.scope()) }
    }
    PreviewHost { FrontEndScreen(sampleState(navigate = RECOMPS_ROUTE), sampleActions) }
}

@DroidDeckPreviews @Composable private fun RecompsListPreview() = RecompsPreview(detail = false)
@DroidDeckPreviews @Composable private fun RecompsPortPreview() = RecompsPreview(detail = true)

internal val recompsPreviewCases: List<PreviewCase> = listOf(
    PreviewCase("recomps", ready = ::listed) { RecompsPreview(detail = false) },
    PreviewCase("recomps-port", ready = ::portShown) { RecompsPreview(detail = true) },
)
