package com.droiddeck.launcher.addons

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
import com.droiddeck.addons.runtime.stringArg
import com.droiddeck.addons.script.ScriptError
import com.droiddeck.launcher.update.ApkSessions
import com.droiddeck.launcher.update.SelfInstaller
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * `app.packages`: what is installed (`packages.query`), opening apps and their settings (`packages.launch`), and the
 * install permission and uninstalls (`packages.install`). Installs themselves are queue jobs of `app.downloads`.
 */
internal class PackagesCapability(private val context: Context) : Capability {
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
        )
    }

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
