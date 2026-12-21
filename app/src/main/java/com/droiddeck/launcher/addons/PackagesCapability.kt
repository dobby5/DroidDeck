package com.droiddeck.launcher.addons

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.addons.runtime.objectArg
import com.droiddeck.addons.runtime.stringArg
import com.droiddeck.addons.runtime.text
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.launcher.update.ApkSessions
import com.droiddeck.launcher.update.SelfInstaller
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * `app.packages`: what is installed (`packages.query`), opening apps, their activities and their settings
 * (`packages.launch`), and the install permission and uninstalls (`packages.install`). Installs themselves are queue
 * jobs of `app.downloads`.
 */
internal class PackagesCapability(
    private val context: Context,
    private val starter: (Intent) -> Unit = { context.startActivity(it) },
    private val granter: (String, Uri, Int) -> Unit = { pkg, uri, flags -> context.grantUriPermission(pkg, uri, flags) },
) : Capability {
    override val name = "packages"

    private val io = Executors.newFixedThreadPool(2) { r -> Thread(r, "addon-packages").apply { isDaemon = true } }
    private val digests = ConcurrentHashMap<String, String>()

    override fun functions(addon: AddonContext): Map<String, HostCall> = mapOf(
        "info" to HostCall.Later { args, result ->
            addon.require("packages.query")
            val names = names(args.getOrNull(0))
            io.execute { result(runCatching { names.mapNotNull(::info) }) }
        },
        "digest" to HostCall.Later { args, result ->
            addon.require("packages.query")
            val name = packageName(args.stringArg(0, "packages.digest"))
            io.execute { result(runCatching { digest(name) }) }
        },
        "abis" to HostCall.Now { Build.SUPPORTED_ABIS.toList() },
        "sdk" to HostCall.Now { Build.VERSION.SDK_INT },
        "launch" to HostCall.Now { args ->
            addon.require("packages.launch")
            ApkSessions.launch(context, packageName(args.stringArg(0, "packages.launch")))
        },
        "openSettings" to HostCall.Now { args ->
            addon.require("packages.launch")
            val name = packageName(args.stringArg(0, "packages.openSettings"))
            val uri = Uri.parse("package:$name")
            val page = when (args.getOrNull(1) ?: "details") {
                "details" -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
                "allFiles" -> if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, uri)
                    else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
                else -> throw ScriptError("packages.openSettings: the page is 'details' or 'allFiles'")
            }
            runCatching { context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.recoverCatching {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
        },
        "start" to HostCall.Now { args ->
            addon.require("packages.launch")
            val spec = args.objectArg(0, "packages.start")
            if (!addon.showing) throw ScriptError("packages.start works only while one of the add-on's screens is open")
            start(addon, spec)
        },
        "libraries" to HostCall.Later { args, result ->
            addon.require("packages.query")
            val name = packageName(args.stringArg(0, "packages.libraries"))
            io.execute { result(runCatching { libraries(name) }) }
        },
        "openStore" to HostCall.Now { args ->
            addon.require("packages.launch")
            val name = packageName(args.stringArg(0, "packages.openStore"))
            if (!addon.showing) throw ScriptError("packages.openStore works only while one of the add-on's screens is open")
            listOf("market://details?id=$name", "https://play.google.com/store/apps/details?id=$name").any { url ->
                runCatching { starter(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            }
        },
        "canInstall" to HostCall.Now { addon.require("packages.install"); SelfInstaller.canInstall(context) },
        "allowInstalls" to HostCall.Now {
            addon.require("packages.install")
            runCatching { context.startActivity(SelfInstaller.permissionIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        },
        "uninstall" to HostCall.Now { args ->
            addon.require("packages.install")
            val name = packageName(args.stringArg(0, "packages.uninstall"))
            if (name == context.packageName) throw ScriptError("packages.uninstall: an add-on cannot uninstall DroidDeck")
            ApkSessions.uninstall(context, name)
            null
        },
    )

    /**
     * Starts an activity of another app from [spec] and answers `started`, `opened` when only the app's launcher
     * activity opened (`fallback`), or null. Content URIs must be the host's own, for files of folders the add-on
     * shares; the target gets read and write access to each, and to the whole shared folder of a document, so a disc
     * image's other files open too.
     */
    private fun start(addon: AddonContext, spec: Map<String, Any?>): String? {
        val shares = AddonShares { listOf(AddonShares.Owner(addon.id, addon.dataDir)) }
        val component = spec.text("component")
        val target = component?.substringBefore('/')?.let(::packageName) ?: spec.text("package")?.let(::packageName)
            ?: throw ScriptError("packages.start needs a 'package' or a 'component'")
        if (target == context.packageName) throw ScriptError("packages.start cannot start DroidDeck's own activities")
        val intent = Intent()
        if (component != null) {
            val cls = component.substringAfter('/', "").ifEmpty { throw ScriptError("packages.start: a component is 'package/class'") }
            intent.component = ComponentName(target, if (cls.startsWith(".")) target + cls else cls)
        } else intent.setPackage(target)
        spec.text("action")?.let { intent.action = it }
        (spec["categories"] as? List<*>).orEmpty().forEach { intent.addCategory(it as? String ?: throw ScriptError("packages.start: categories are strings")) }
        val grants = ArrayList<Uri>()
        fun checked(value: String): String {
            if (value.startsWith("content://", ignoreCase = true)) { addon.require("files.share"); grants += shared(shares, Uri.parse(value)) }
            else if (value.startsWith("file:", ignoreCase = true)) throw ScriptError("packages.start: hand over a content URI from app.folders.uri, not a file URI")
            return value
        }
        val type = spec.text("type")
        val data = spec.text("data")?.let(::checked)?.let(Uri::parse)
        when {
            data != null && type != null -> intent.setDataAndType(data, type)
            data != null -> intent.data = data
            type != null -> intent.type = type
        }
        for (raw in (spec["extras"] as? List<*>).orEmpty()) {
            val extra = raw as? Map<*, *> ?: throw ScriptError("packages.start: an extra is { key, type, value }")
            val key = extra["key"] as? String ?: throw ScriptError("packages.start: an extra needs a 'key'")
            val value = extra["value"]
            when (extra["type"] ?: "string") {
                "string" -> intent.putExtra(key, checked(value as? String ?: throw ScriptError("packages.start: '$key' takes a string")))
                "bool" -> intent.putExtra(key, value as? Boolean ?: throw ScriptError("packages.start: '$key' takes a boolean"))
                "int" -> intent.putExtra(key, (value as? Number)?.toInt() ?: throw ScriptError("packages.start: '$key' takes a number"))
                "long" -> intent.putExtra(key, (value as? Number)?.toLong() ?: throw ScriptError("packages.start: '$key' takes a number"))
                "string_array" -> intent.putExtra(key, (extra["values"] as? List<*>).orEmpty().map { checked(it as? String ?: throw ScriptError("packages.start: '$key' takes strings")) }.toTypedArray())
                else -> throw ScriptError("packages.start: an extra's type is string, bool, int, long or string_array")
            }
        }
        for (f in (spec["flags"] as? List<*>).orEmpty()) intent.addFlags(FLAGS[f] ?: throw ScriptError("packages.start: the flags are ${FLAGS.keys.joinToString()}"))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (grants.isNotEmpty()) intent.addFlags(access)
        for (uri in grants) {
            runCatching { granter(target, uri, access) }
            if (uri.authority == AddonShares.documentsAuthority(context)) runCatching {
                val root = shares.owner(File(android.provider.DocumentsContract.getDocumentId(uri))) ?: return@runCatching
                granter(target, AddonShares.treeUri(context, root.path), access or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
            }
        }
        if (runCatching { starter(intent) }.onFailure { addon.log(com.droiddeck.addons.runtime.AddonLog.Level.WARN, "packages.start: $it") }.isSuccess) return "started"
        if (spec["fallback"] != true) return null
        val open = context.packageManager.getLaunchIntentForPackage(target)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return null
        return if (runCatching { starter(open) }.isSuccess) "opened" else null
    }

    /** [uri] when it is one of the host's own for a file the add-on shares, or a [ScriptError]. */
    private fun shared(shares: AddonShares, uri: Uri): Uri {
        val path = when (uri.authority) {
            AddonShares.documentsAuthority(context) -> runCatching { android.provider.DocumentsContract.getDocumentId(uri) }
                .recoverCatching { android.provider.DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            AddonShares.filesAuthority(context) -> uri.path
            else -> null
        } ?: throw ScriptError("packages.start: only content URIs from app.folders.uri can be handed over")
        if (!(File(path).isAbsolute || path.startsWith("/")) || shares.owner(File(path)) == null) throw ScriptError("packages.start: $path is in no folder the add-on shares")
        return uri
    }

    /** The native libraries [name]'s APKs carry, by file name, and those Android extracted for it. */
    private fun libraries(name: String): List<String> {
        val info = runCatching { context.packageManager.getApplicationInfo(name, 0) }.getOrNull() ?: return emptyList()
        val out = LinkedHashSet<String>()
        (listOfNotNull(info.sourceDir) + info.splitSourceDirs.orEmpty()).forEach { apk ->
            runCatching {
                java.util.zip.ZipFile(apk).use { z ->
                    z.entries().asSequence().filter { !it.isDirectory && it.name.startsWith("lib/") && it.name.endsWith(".so") }
                        .forEach { out += it.name.substringAfterLast('/') }
                }
            }
        }
        info.nativeLibraryDir?.let(::File)?.listFiles()?.forEach { if (it.name.endsWith(".so")) out += it.name }
        return out.sorted().take(MAX_LIBRARIES)
    }

    @Suppress("DEPRECATION")
    private fun info(name: String): Map<String, Any?>? {
        val flags = (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES) or PackageManager.GET_PERMISSIONS
        val info = runCatching { context.packageManager.getPackageInfo(name, flags) }.getOrNull() ?: return null
        return mapOf(
            "name" to info.packageName,
            "versionName" to info.versionName,
            "versionCode" to versionCode(info),
            "updatedAt" to info.lastUpdateTime,
            "signers" to runCatching { SelfInstaller.archiveSignerDigests(info).map { it.lowercase() } }.getOrDefault(emptyList()),
            "targetSdk" to (info.applicationInfo?.targetSdkVersion ?: 0),
            "permissions" to info.requestedPermissions.orEmpty().toList(),
            "granted" to info.requestedPermissions.orEmpty().filterIndexed { i, _ ->
                (info.requestedPermissionsFlags?.getOrNull(i) ?: 0) and android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
            },
            "launchable" to (context.packageManager.getLaunchIntentForPackage(name) != null),
            "label" to runCatching { info.applicationInfo?.loadLabel(context.packageManager)?.toString() }.getOrNull(),
            "installer" to installer(name),
        )
    }

    /** Who installed [name]: `launcher` for DroidDeck itself, otherwise the installing app's package, or null. */
    private fun installer(name: String): String? = runCatching {
        if (Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(name).installingPackageName
        else @Suppress("DEPRECATION") context.packageManager.getInstallerPackageName(name)
    }.getOrNull()?.let { if (it == context.packageName) LAUNCHER else it }

    /** The SHA-256 of [name]'s APK, kept until its path, size or modified time changes. */
    private fun digest(name: String): String? {
        val path = runCatching { context.packageManager.getApplicationInfo(name, 0).sourceDir }.getOrNull() ?: return null
        val file = File(path)
        val key = "${file.path}|${file.length()}|${file.lastModified()}"
        return digests[key] ?: sha256(file).also { digests[key] = it }
    }

    companion object {
        private val PACKAGE = Regex("[A-Za-z][\\w]*(?:\\.[A-Za-z][\\w]*)+")
        private const val MAX_NAMES = 500
        private const val MAX_LIBRARIES = 5000
        private const val LAUNCHER = "launcher"

        private val FLAGS = mapOf(
            "CLEAR_TASK" to Intent.FLAG_ACTIVITY_CLEAR_TASK,
            "CLEAR_TOP" to Intent.FLAG_ACTIVITY_CLEAR_TOP,
            "NO_HISTORY" to Intent.FLAG_ACTIVITY_NO_HISTORY,
            "SINGLE_TOP" to Intent.FLAG_ACTIVITY_SINGLE_TOP,
            "MULTIPLE_TASK" to Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
        )

        fun packageName(raw: String): String = raw.takeIf { it.length <= 255 && PACKAGE.matches(it) } ?: throw ScriptError("'$raw' is not a package name")

        private fun names(raw: Any?): List<String> {
            val list = raw as? List<*> ?: throw ScriptError("packages.info takes a list of package names")
            if (list.size > MAX_NAMES) throw ScriptError("packages.info takes at most $MAX_NAMES names")
            return list.map { packageName(it as? String ?: throw ScriptError("packages.info takes a list of package names")) }.distinct()
        }

        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered(1 shl 16).use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        @Suppress("DEPRECATION")
        fun versionCode(info: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }
}
