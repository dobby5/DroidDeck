package com.droiddeck.launcher.emulators

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import java.io.File
import java.net.URLEncoder

/** Builds the intent that starts a game in a native Android emulator, from the catalog's launch template. */
object AndroidEmulatorLaunch {
    private const val TAG = "AndroidEmulatorLaunch"

    enum class Kind { DOCUMENT_URI, PROVIDER_URI, FILE_PATH, ID_FILE, TITLE_ID, DEEP_LINK, OPEN_APP }

    class Game(val file: File?, val platform: RomPlatforms.Platform?, val titleId: String? = null)

    class Built(val intent: Intent, val grants: List<Uri>)

    private val PLACEHOLDER = Regex("\\{([a-z]+)(:url)?\\}")

    private val FLAGS = mapOf(
        "CLEAR_TASK" to Intent.FLAG_ACTIVITY_CLEAR_TASK,
        "CLEAR_TOP" to Intent.FLAG_ACTIVITY_CLEAR_TOP,
        "NO_HISTORY" to Intent.FLAG_ACTIVITY_NO_HISTORY,
        "SINGLE_TOP" to Intent.FLAG_ACTIVITY_SINGLE_TOP,
        "MULTIPLE_TASK" to Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
    )

    /** How the template hands the game over, for the game page. */
    fun kind(app: AndroidEmulators.App): Kind {
        val launch = app.launch ?: return Kind.OPEN_APP
        val used = (listOfNotNull(launch.data) + launch.extras.flatMap { listOf(it.value) + it.values }).joinToString(" ")
        return when {
            launch.data?.contains("://") == true && launch.data.startsWith("{").not() -> Kind.DEEP_LINK
            "{id}" in used -> Kind.ID_FILE
            "{uri}" in used -> Kind.DOCUMENT_URI
            "{provider}" in used -> Kind.PROVIDER_URI
            "{titleid}" in used -> Kind.TITLE_ID
            "{path" in used -> Kind.FILE_PATH
            else -> Kind.OPEN_APP
        }
    }

    /** The text of an ID file (Game.psvita, Game.ps4): the title ID the emulator should boot. */
    internal fun readIdFile(file: File): String? = runCatching {
        if (file.length() > 4096) return null
        file.readText().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    }.getOrNull()

    class Values(
        val path: String?,
        val uri: String?,
        val provider: String?,
        val id: String?,
        val titleId: String?,
        val pkg: String,
        val core: String?,
    ) {
        fun of(name: String): String? = when (name) {
            "path" -> path; "uri" -> uri; "provider" -> provider; "id" -> id; "titleid" -> titleId
            "package" -> pkg; "core" -> core; else -> null
        }
    }

    /** Fills a template; null when it names a value this game doesn't have. */
    internal fun expand(template: String, values: Values): String? {
        var missing = false
        val out = PLACEHOLDER.replace(template) { m ->
            val value = values.of(m.groupValues[1])
            if (value == null) { missing = true; "" }
            else if (m.groupValues[2].isNotEmpty()) URLEncoder.encode(value, "UTF-8").replace("+", "%20")
            else value
        }
        return if (missing) null else out
    }

    fun values(context: Context, pkg: String, game: Game): Values {
        val file = game.file
        val idFile = game.platform?.idFile == true && file != null && file.extension.equals(game.platform.id, ignoreCase = true)
        return Values(
            path = file?.absolutePath,
            uri = file?.let { RomDocumentProvider.documentUri(context, it) ?: RomFileProvider.uri(context, it) }?.toString(),
            provider = file?.let { RomFileProvider.uri(context, it) }?.toString(),
            id = if (idFile) readIdFile(file!!) else null,
            titleId = game.titleId,
            pkg = pkg,
            core = game.platform?.retroArchCore,
        )
    }

    fun build(app: AndroidEmulators.App, pkg: String, values: Values): Built? {
        val launch = app.launch ?: return null
        val intent = Intent()
        val grants = ArrayList<Uri>()
        fun content(value: String) { if (value.startsWith("content://")) grants += Uri.parse(value) }

        launch.component?.let { c ->
            val spec = expand(c, values) ?: return null
            val owner = spec.substringBefore('/', pkg)
            val cls = spec.substringAfter('/', spec).let { if (it.startsWith(".")) owner + it else it }
            intent.component = ComponentName(owner, cls)
        } ?: intent.setPackage(pkg)
        launch.action?.let { intent.action = it }
        launch.categories.forEach { intent.addCategory(it) }
        launch.data?.let { d ->
            val data = expand(d, values) ?: return null
            intent.data = Uri.parse(data)
            content(data)
        }
        for (extra in launch.extras) {
            if (extra.type == "string_array") {
                val items = extra.values.map { expand(it, values) }
                if (items.any { it == null }) { if (extra.optional) continue else return null }
                intent.putExtra(extra.key, items.filterNotNull().toTypedArray())
                items.forEach { content(it!!) }
                continue
            }
            val value = expand(extra.value, values) ?: if (extra.optional) continue else return null
            when (extra.type) {
                "bool" -> intent.putExtra(extra.key, value.toBoolean())
                "int" -> intent.putExtra(extra.key, value.toIntOrNull() ?: return null)
                "long" -> intent.putExtra(extra.key, value.toLongOrNull() ?: return null)
                else -> { intent.putExtra(extra.key, value); content(value) }
            }
        }
        launch.flags.forEach { f -> FLAGS[f]?.let { intent.addFlags(it) } }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (grants.isNotEmpty()) intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        return Built(intent, grants)
    }

    /** The emulator's launcher activity, for an app that can't be handed a game. */
    fun openApp(context: Context, pkg: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * Starts [game] in [app]. Grants the emulator the URIs the intent carries (an extra's URI isn't granted by the
     * intent's flags) and, for a document URI, the ROM folder's tree, so a disc image's other files open too.
     * Returns false when the emulator could not be started at all.
     */
    fun start(context: Context, app: AndroidEmulators.App, pkg: String, game: Game): Boolean {
        val built = build(app, pkg, values(context, pkg, game))
        if (built != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val target = built.intent.component?.packageName ?: pkg
            for (uri in built.grants) {
                runCatching { context.grantUriPermission(target, uri, flags) }
                if (uri.authority == RomDocumentProvider.authority(context)) runCatching {
                    val tree = android.provider.DocumentsContract.getTreeDocumentId(uri)
                    context.grantUriPermission(target, RomDocumentProvider.treeUri(context, tree),
                        flags or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                }
            }
            val started = runCatching { context.startActivity(built.intent) }
                .onFailure { Log.w(TAG, "${app.id}: ${built.intent}: $it") }.isSuccess
            if (started) return true
        }
        val open = openApp(context, pkg) ?: return false
        return runCatching { context.startActivity(open) }.isSuccess
    }
}
