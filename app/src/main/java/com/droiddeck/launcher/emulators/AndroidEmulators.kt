package com.droiddeck.launcher.emulators

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Native Android emulators DroidDeck can install and start games in, from assets/android-emulators.json. */
object AndroidEmulators {
    private const val TAG = "AndroidEmulators"
    const val ASSET = "android-emulators.json"
    const val PLAY_STORE = "com.android.vending"

    class Extra(val key: String, val type: String, val value: String, val values: List<String>, val optional: Boolean)

    class Launch(
        val component: String?,
        val action: String?,
        val categories: List<String>,
        val data: String?,
        val flags: List<String>,
        val extras: List<Extra>,
    )

    class App(
        val id: String,
        val name: String,
        val icon: String?,
        val platforms: Set<String>,
        val exts: Set<String>?,
        val packages: List<String>,
        val play: String?,
        val signers: Set<String>,
        val download: EmulatorReleases.Source?,
        val launch: Launch?,
        val notes: String,
        val manual: String?,
        val bundled: String?,
        val frontend: Boolean,
    ) {
        fun supports(platform: String?): Boolean = platform != null && ("*" in platforms || platform in platforms)

        fun accepts(platform: String?, ext: String): Boolean =
            supports(platform) && (exts == null || ext.lowercase() in exts)

        val canDownload: Boolean get() = download != null && signers.isNotEmpty()
        val takesGames: Boolean get() = launch != null
    }

    enum class Origin { DROIDDECK, PLAY, OTHER }

    class Installed(
        val pkg: String,
        val versionName: String,
        val versionCode: Long,
        val updated: Long,
        /** Signed with a key the catalog lists, so DroidDeck's downloads can update it. */
        val official: Boolean,
        val installer: String?,
        val origin: Origin,
    )

    @Volatile private var cached: List<App>? = null

    fun catalog(context: Context): List<App> = cached ?: synchronized(this) {
        cached ?: runCatching { parse(context.assets.open(ASSET).bufferedReader().use { it.readText() }) }
            .onFailure { Log.w(TAG, "catalog: $it") }.getOrDefault(emptyList()).also { cached = it }
    }

    fun byId(context: Context, id: String): App? = catalog(context).firstOrNull { it.id == id }

    private fun strings(arr: JSONArray?): List<String> = arr?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()

    fun parse(json: String): List<App> {
        val apps = JSONObject(json).getJSONArray("apps")
        return (0 until apps.length()).map { i ->
            val o = apps.getJSONObject(i)
            App(
                id = o.getString("id"),
                name = o.getString("name"),
                icon = o.optString("icon").takeIf { it.isNotEmpty() },
                platforms = strings(o.optJSONArray("platforms")).toSet(),
                exts = o.optJSONArray("exts")?.let { strings(it).map(String::lowercase).toSet() },
                packages = strings(o.optJSONArray("packages")),
                play = o.optString("play").takeIf { it.isNotEmpty() },
                signers = strings(o.optJSONArray("signers")).map(String::lowercase).toSet(),
                download = EmulatorReleases.source(o.optJSONObject("download")),
                launch = o.optJSONObject("launch")?.let(::launch),
                notes = o.optString("notes"),
                manual = o.optString("manual").takeIf { it.isNotEmpty() },
                bundled = o.optString("bundled").takeIf { it.isNotEmpty() },
                frontend = o.optBoolean("frontend", false),
            )
        }
    }

    private fun launch(o: JSONObject): Launch {
        val extras = o.optJSONArray("extras")
        return Launch(
            component = o.optString("component").takeIf { it.isNotEmpty() },
            action = o.optString("action").takeIf { it.isNotEmpty() },
            categories = strings(o.optJSONArray("categories")),
            data = o.optString("data").takeIf { it.isNotEmpty() },
            flags = strings(o.optJSONArray("flags")),
            extras = (0 until (extras?.length() ?: 0)).map { j ->
                val e = extras!!.getJSONObject(j)
                Extra(e.getString("key"), e.optString("type", "string"), e.optString("value"),
                    strings(e.optJSONArray("values")), e.optBoolean("optional", false))
            },
        )
    }

    @Suppress("DEPRECATION")
    private fun packageInfo(pm: PackageManager, pkg: String): PackageInfo? = runCatching {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        pm.getPackageInfo(pkg, flags)
    }.getOrNull()

    @Suppress("DEPRECATION")
    internal fun signerDigests(info: PackageInfo): Set<String> {
        val certs = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.let { s ->
            if (s.hasMultipleSigners()) s.apkContentsSigners.toList() else s.signingCertificateHistory.orEmpty().toList()
        } else null
        return (certs ?: info.signatures.orEmpty().toList()).map { cert ->
            MessageDigest.getInstance("SHA-256").digest(cert.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    fun installerOf(context: Context, pkg: String): String? = runCatching {
        if (Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(pkg).installingPackageName
        else @Suppress("DEPRECATION") context.packageManager.getInstallerPackageName(pkg)
    }.getOrNull()

    fun installed(context: Context, app: App): Installed? {
        val pm = context.packageManager
        for (pkg in app.packages) {
            val info = packageInfo(pm, pkg) ?: continue
            val installer = installerOf(context, pkg)
            val digests = signerDigests(info)
            @Suppress("DEPRECATION")
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            return Installed(
                pkg = pkg,
                versionName = info.versionName.orEmpty(),
                versionCode = code,
                updated = info.lastUpdateTime,
                official = app.signers.isNotEmpty() && digests.any { it in app.signers },
                installer = installer,
                origin = when (installer) {
                    context.packageName -> Origin.DROIDDECK
                    PLAY_STORE -> Origin.PLAY
                    else -> Origin.OTHER
                },
            )
        }
        return null
    }

    /** Installed from somewhere DroidDeck can't update, or signed with a key the catalog doesn't list. */
    fun foreign(app: App, installed: Installed): Boolean =
        installed.origin != Origin.DROIDDECK && (!installed.official || installed.origin == Origin.PLAY)

    fun installerLabel(context: Context, installed: Installed): String? {
        val pkg = installed.installer ?: return null
        return runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }
}
