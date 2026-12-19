package com.droiddeck.launcher.emulators

import android.content.Context
import java.io.File
import java.util.zip.ZipFile

/** The native Switch ports bundled in DroidPlay: one libdmhost_<TitleID>.so per game, in its APK. */
object DroidPlayPorts {
    private val IN_APK = Regex("^lib/[^/]+/(?:lib)?dmhost_([0-9A-Fa-f]{16})\\.so$")
    private val IN_DIR = Regex("^(?:lib)?dmhost_([0-9A-Fa-f]{16})\\.so$")

    internal fun fromEntries(names: Sequence<String>, prefix: String = "libdmhost_"): List<String> {
        val apk = Regex("^lib/[^/]+/${Regex.escape(prefix)}([0-9A-Fa-f]{16})\\.so$")
        return names.mapNotNull { (apk.find(it) ?: IN_APK.find(it))?.groupValues?.get(1)?.uppercase() }.distinct().toList()
    }

    fun titleIds(context: Context, pkg: String, prefix: String = "libdmhost_"): List<String> {
        val info = runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.getOrNull() ?: return emptyList()
        val ids = LinkedHashSet<String>()
        for (path in listOfNotNull(info.sourceDir) + info.splitSourceDirs.orEmpty()) {
            runCatching { ZipFile(path).use { zip -> ids += fromEntries(zip.entries().asSequence().map { it.name }, prefix) } }
        }
        info.nativeLibraryDir?.let(::File)?.list()?.forEach { name ->
            IN_DIR.find(name)?.groupValues?.get(1)?.let { ids += it.uppercase() }
        }
        return ids.toList()
    }
}
