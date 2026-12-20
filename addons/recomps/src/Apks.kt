// Which installed app is which port, and whether the add-on may update it. Android checks the package and signer again
// when the host installs a release.
import com.droiddeck.addon.PackageInfo

/**
 * OK: signed by a key a fork lists, or, for forks that list none, installed by this add-on (Recompa's rule); only these
 * are updated. UNVERIFIED: a fork with no listed key, installed elsewhere. OLD_KEY: a key the fork used before, so its new
 * release needs an uninstall first. UNKNOWN_SIGNER: someone else's build.
 */
enum class Trust { OK, UNVERIFIED, OLD_KEY, UNKNOWN_SIGNER }

data class Installed(val pkg: String, val version: String?, val tag: String?, val repo: String?, val trust: Trust)

/** What the add-on noted when it installed a package; it holds only while the app's version and update time match. */
external interface InstallRecord {
    val tag: String?
    val repo: String?
    val versionCode: Double
    val updatedAt: Double
}

class Scan(val installed: List<Installed>, val conflicts: List<String>)

class Facts(
    /** Installed apps by package. */
    val info: Map<String, PackageInfo>,
    val records: Map<String, InstallRecord>,
    /** The package the add-on last installed for each port. */
    val portPackages: Map<String, String>,
    /** The SHA-256 of an installed package's APK, asked only when a fork's known hashes could place it. */
    val digest: suspend (String) -> String?,
)

/** How a port reads files left on shared storage, when it needs something from the player to do so. */
enum class StorageAccess { ALL_FILES, STORAGE_MISSING }

object Apks {
    private val PACKAGE = Regex("^[A-Za-z]\\w*(?:\\.[A-Za-z]\\w*)+$")

    fun validPackage(pkg: String): Boolean = PACKAGE.containsMatchIn(pkg)

    fun normalize(version: String): String {
        var v = version.trim().lowercase()
        if (v.startsWith("version")) v = v.substring("version".length)
        v = v.trim()
        if (v.startsWith("v")) v = v.substring(1)
        return v.trim()
    }

    fun tagFor(apk: Apk, sha256: String?, versionName: String?): String? {
        if (sha256 != null) {
            val known = apk.knownTags[sha256.lowercase()]
            if (!known.isNullOrEmpty()) return known
        }
        val version = if (versionName != null) normalize(versionName) else ""
        if (version == "") return null
        return apk.tags.ifEmpty { listOf(apk.tag) }.find { normalize(it) == version }
    }

    /**
     * The fork an install belongs to: one whose listed key signed it (the recorded repo first, as forks can share a key),
     * else, for forks that list no key, the one the add-on recorded installing.
     */
    fun owner(forks: List<Apk>, signers: List<String>, recordedRepo: String?, recorded: Boolean): Apk? {
        val signed = forks.filter { f -> f.signers.isNotEmpty() && signers.any { it in f.signers } }
        val mine = signed.find { it.repo == recordedRepo }
        if (mine != null) return mine
        if (signed.isNotEmpty()) return signed[0]
        return if (recorded) forks.find { it.repo == recordedRepo && it.signers.isEmpty() } else null
    }

    fun trust(own: Apk?, forks: List<Apk>, pkg: String, signers: List<String>): Trust {
        if (own != null) return Trust.OK
        if (forks.any { f -> f.formerLines.any { (it.pkg == null || it.pkg == pkg) && it.signer != null && it.signer in signers } }) return Trust.OLD_KEY
        if (forks.all { it.signers.isEmpty() }) return Trust.UNVERIFIED
        return Trust.UNKNOWN_SIGNER
    }

    /** Unrelated ports can share Unity's placeholder package name. */
    fun isPackageConflict(pkg: String, t: Trust): Boolean = pkg == "com.company.game" && t == Trust.UNKNOWN_SIGNER

    /**
     * Every build of [port] on the device, the one the add-on last installed first: forks with their own package can sit
     * side by side. Its release is the one recorded, else the one whose sha256 matches the APK, else the one whose tag
     * reads as its version name, as Recompa places installs it has no record of.
     */
    suspend fun scan(port: Port, facts: Facts): Scan {
        val out = ArrayList<Installed>()
        val conflicts = ArrayList<String>()
        val names = (listOfNotNull(facts.portPackages[port.id]) + Catalog.packages(port)).filter { it != "" && validPackage(it) }.distinct()
        for (pkg in names) {
            val info = facts.info[pkg] ?: continue
            val record = facts.records[pkg]
            val current = if (record != null && record.versionCode == info.versionCode && record.updatedAt == info.updatedAt) record else null
            val forks = port.apks.filter { it.pkg == null || it.pkg == pkg }
            val choices = forks.ifEmpty { port.apks }
            val signers = info.signers.toList()
            val own = owner(choices, signers, current?.repo, current != null)
            val t = trust(own, choices, pkg, signers)
            if (isPackageConflict(pkg, t)) {
                conflicts += pkg
                continue
            }
            val apk = own ?: choices.find { it.repo == current?.repo } ?: choices[0]
            val recordedTag = current?.tag
            var tag = if (current != null && !recordedTag.isNullOrEmpty() && apk.repo == current.repo) recordedTag else null
            if (tag == null) {
                val sha = if (apk.knownTags.isNotEmpty()) facts.digest(pkg) else null
                tag = tagFor(apk, sha, info.versionName)
            }
            out += Installed(pkg, info.versionName, tag, own?.repo ?: current?.repo, t)
        }
        return Scan(out, conflicts)
    }

    /** A fork that installs over what is there, else the first one with code for this device. */
    fun preferredApk(port: Port, inst: Installed?, incompatible: List<String>): Apk? {
        if (inst != null) {
            val same = port.apks.find { (it.pkg ?: inst.pkg) == inst.pkg && (inst.repo == null || it.repo == inst.repo) }
                ?: port.apks.find { it.pkg == inst.pkg }
            if (same != null) return same
        }
        val usable = port.apks.filter { !(it.pkg != null && it.pkg in incompatible) }
        val ranked = usable.sortedWith(compareBy<Apk> { if (it.beta) 1 else 0 }.thenByDescending { it.downloads })
        return ranked.firstOrNull() ?: port.apks.firstOrNull()
    }

    /** A newer release of the fork [inst] came from, signed so that it installs over it. */
    fun updateFor(port: Port, inst: Installed): Apk? {
        if (inst.trust != Trust.OK || inst.tag == null) return null
        val apk = port.apks.find { (it.pkg ?: inst.pkg) == inst.pkg && (inst.repo == null || it.repo == inst.repo) } ?: return null
        return if (apk.tag != "" && normalize(apk.tag) != normalize(inst.tag)) apk else null
    }

    fun storageAccess(info: PackageInfo?, sdk: Int): StorageAccess? {
        if (info == null) return null
        val asked = info.permissions
        if ("android.permission.MANAGE_EXTERNAL_STORAGE" in asked && sdk >= 30) return StorageAccess.ALL_FILES
        val legacy = info.targetSdk < 30
        val granted = info.granted.unsafeCast<Array<String>?>() ?: emptyArray()
        if (legacy && "android.permission.READ_EXTERNAL_STORAGE" in asked && "android.permission.READ_EXTERNAL_STORAGE" !in granted) {
            return StorageAccess.STORAGE_MISSING
        }
        return null
    }
}
