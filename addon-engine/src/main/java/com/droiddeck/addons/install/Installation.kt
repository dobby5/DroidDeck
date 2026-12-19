package com.droiddeck.addons.install

import com.droiddeck.addons.format.Archive
import com.droiddeck.addons.format.Json
import com.droiddeck.addons.format.Origin
import com.droiddeck.addons.format.PackageContents
import com.droiddeck.addons.format.PackageVerifier
import com.droiddeck.addons.format.Permissions
import com.droiddeck.addons.format.SignatureFile
import com.droiddeck.addons.format.Trust
import com.droiddeck.addons.format.TrustStore
import com.droiddeck.addons.format.VerifiedPackage
import com.droiddeck.addons.format.Version
import java.io.File
import java.io.IOException
import java.util.UUID

class InstallException(message: String) : Exception(message)

/** One installed add-on as `state.json` records it. */
class InstalledAddon(
    val id: String,
    val version: String,
    val origin: Origin,
    val signer: String?,
    val signerName: String?,
    val trusted: Boolean,
    val privileged: Boolean,
    val granted: Set<String>,
    val installedAt: Long,
    val updatedAt: Long,
    /** Where the package came from: `bundled`, `file`, `store:<repository>` or `folder`. */
    val source: String,
    /** A developer folder the add-on runs from in place, or null for an installed copy. */
    val folder: String?,
    /** The hook the next start runs: `install`, `update`, or null. */
    val pending: String?,
    val previous: String?,
) {
    val trust: Trust get() = Trust(origin, signer, signerName, trusted, privileged)

    fun copy(granted: Set<String> = this.granted, pending: String? = this.pending, previous: String? = this.previous) =
        InstalledAddon(id, version, origin, signer, signerName, trusted, privileged, granted, installedAt, updatedAt, source, folder, pending, previous)

    fun toJson(): Map<String, Any?> = mapOf(
        "version" to version, "origin" to origin.name, "signer" to signer, "signerName" to signerName, "trusted" to trusted,
        "privileged" to privileged, "granted" to granted.sorted(), "installedAt" to installedAt, "updatedAt" to updatedAt,
        "source" to source, "folder" to folder, "pending" to pending, "previous" to previous,
    )

    companion object {
        fun fromJson(id: String, m: Map<*, *>) = InstalledAddon(
            id, m["version"] as String, Origin.valueOf(m["origin"] as String), m["signer"] as? String, m["signerName"] as? String,
            m["trusted"] == true, m["privileged"] == true, (m["granted"] as? List<*>).orEmpty().filterIsInstance<String>().toSet(),
            (m["installedAt"] as? Number)?.toLong() ?: 0L, (m["updatedAt"] as? Number)?.toLong() ?: 0L,
            m["source"] as? String ?: "file", m["folder"] as? String, m["pending"] as? String, m["previous"] as? String,
        )
    }
}

/**
 * The add-ons installed under [root]: `packages/<id>` holds each package as verified, `data/<id>` its data, and
 * `state.json` what was installed from where with which grants. An update keeps the previous package until the new one
 * has started, so a failed start can roll back.
 */
class Installation(
    val root: File,
    private val trust: () -> TrustStore,
    private val appVersion: Version,
    private val developerMode: () -> Boolean,
) {
    private val packages = File(root, "packages")
    private val data = File(root, "data")
    private val staging = File(root, "staging")
    private val stateFile = File(root, "state.json")
    private var state: State? = null

    private class State(val addons: MutableMap<String, InstalledAddon>, val removed: MutableSet<String>)

    /** A verified package waiting for the user to confirm it, with what keeps it from being installed. */
    inner class Prepared internal constructor(
        val pkg: VerifiedPackage,
        val existing: InstalledAddon?,
        val problems: List<String>,
        private val source: String,
        private val folder: File?,
    ) {
        val manifest get() = pkg.manifest

        /** Permissions new to this version, which the user is asked about. */
        val newPermissions: List<String> get() = manifest.permissions.filter { existing == null || it !in existing.granted && it !in previousDeclared() }

        private fun previousDeclared(): Set<String> = existing?.let { e -> runCatching { open(e.id).manifest.permissions.toSet() }.getOrNull() } ?: emptySet()

        /** Installs the package with [granted] permissions; normal permissions are always granted. */
        fun commit(granted: Set<String> = emptySet()): InstalledAddon = install(this, granted, source, folder)

        fun discard() {
            if (folder == null) pkg.contents.dir.deleteRecursively()
        }
    }

    @Synchronized
    fun list(): List<InstalledAddon> = load().addons.values.sortedBy { it.id }

    @Synchronized
    fun get(id: String): InstalledAddon? = load().addons[id]

    /** Bundled add-ons the user uninstalled; bundled sync leaves them out. */
    @Synchronized
    fun removedBundled(): Set<String> = load().removed.toSet()

    fun dataDir(id: String) = File(data, id)

    /** The SHA-256 of the installed package's `signature.json`, which changes with any of its files; null for a folder. */
    fun signatureDigest(id: String): String? = signatureOf(File(packages, id))

    private fun signatureOf(dir: File): String? = File(dir, SignatureFile.FILE).takeIf { it.isFile }?.inputStream()?.use(Archive::sha256)

    fun dataSize(id: String): Long = dataDir(id).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Extracts and verifies [archive] without installing it. */
    fun prepare(archive: File, origin: Origin, source: String): Prepared {
        staging.mkdirs()
        val dir = File(staging, UUID.randomUUID().toString())
        val contents = try { Archive.extract(archive, dir) } catch (e: IOException) { dir.deleteRecursively(); throw InstallException(e.message ?: "unreadable archive") }
        return try {
            check(PackageVerifier.verify(contents, origin, trust(), developerMode()), source, null)
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e as? InstallException ?: InstallException(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Verifies an unpacked folder that runs in place; developer mode only. */
    fun prepareFolder(folder: File): Prepared {
        if (!developerMode()) throw InstallException("developer mode is off")
        val contents = try { Archive.scan(folder) } catch (e: IOException) { throw InstallException(e.message ?: "unreadable folder") }
        val pkg = try { PackageVerifier.verify(contents, Origin.DEVELOPER, trust(), true) } catch (e: Exception) { throw InstallException(e.message ?: "invalid package") }
        return check(pkg, "folder", folder)
    }

    private fun check(pkg: VerifiedPackage, source: String, folder: File?): Prepared {
        val m = pkg.manifest
        val problems = mutableListOf<String>()
        m.minAppVersion?.let { if (it > appVersion) problems += "needs DroidDeck $it or newer" }
        val installed = list().associateBy { it.id }
        for (d in m.dependencies.filter { !it.optional }) {
            val v = installed[d.id]?.version?.let(Version::parse)
            if (v == null) problems += "needs the add-on ${d.id} (${d.range})"
            else if (!d.range.matches(v)) problems += "needs ${d.id} ${d.range}, but $v is installed"
        }
        val existing = installed[m.id]
        if (existing != null) {
            if (!PackageVerifier.mayUpdate(existing.trust, pkg.trust, developerMode())) problems += "the update is not signed by the key that signed the installed version"
            val old = Version.parse(existing.version)
            if (old != null && m.version < old && !developerMode()) problems += "version ${m.version} is older than the installed ${existing.version}"
        }
        return Prepared(pkg, existing, problems, source, folder)
    }

    @Synchronized
    private fun install(p: Prepared, granted: Set<String>, source: String, folder: File?): InstalledAddon {
        if (p.problems.isNotEmpty()) throw InstallException(p.problems.joinToString("; "))
        val m = p.manifest
        val target = File(packages, m.id)
        val previous = File(packages, "${m.id}.previous")
        packages.mkdirs()
        if (folder == null) {
            previous.deleteRecursively()
            if (target.exists() && !move(target, previous)) throw InstallException("cannot move the installed version aside")
            if (!move(p.pkg.contents.dir, target)) {
                move(previous, target)
                throw InstallException("cannot move the package into place")
            }
        }
        val e = p.existing
        val normal = m.permissions.filter { Permissions.get(it)?.level == Permissions.Level.NORMAL }
        val kept = e?.granted.orEmpty().intersect(m.permissions.toSet())
        val now = System.currentTimeMillis()
        val t = p.pkg.trust
        val entry = InstalledAddon(
            m.id, m.version.toString(), t.origin, t.signer, t.signerName, t.trusted, t.privileged,
            (kept + normal + granted.intersect(m.permissions.toSet())).toSet(), e?.installedAt ?: now, now, source,
            folder?.absolutePath, if (e == null) PENDING_INSTALL else PENDING_UPDATE, e?.version,
        )
        val s = load()
        s.addons[m.id] = entry
        if (source == "bundled" || e == null) s.removed -= m.id
        save(s)
        return entry
    }

    /** The installed package of [id], verified again against its digests, signature and today's trust store. */
    fun open(id: String): VerifiedPackage {
        val e = get(id) ?: throw InstallException("$id is not installed")
        if (e.folder != null) {
            if (!developerMode()) throw InstallException("developer mode is off")
            return PackageVerifier.verify(Archive.scan(File(e.folder)), Origin.DEVELOPER, trust(), true)
        }
        val dir = File(packages, id)
        val sigFile = File(dir, SignatureFile.FILE)
        if (!sigFile.isFile) throw InstallException("$id has no signature.json")
        val sig = SignatureFile.parse(sigFile.readText())
        val contents = PackageContents(dir, sig.files + (SignatureFile.FILE to sigFile.inputStream().use(Archive::sha256)))
        sig.files.keys.firstOrNull { !File(dir, it).isFile }?.let { throw InstallException("$id is missing $it") }
        val pkg = PackageVerifier.verify(contents, e.origin, trust(), developerMode())
        if (pkg.manifest.id != id) throw InstallException("the package in $id is ${pkg.manifest.id}")
        return pkg
    }

    /** The new version started: forget the previous package and the pending hook. */
    @Synchronized
    fun confirm(id: String) {
        File(packages, "$id.previous").deleteRecursively()
        val s = load()
        val e = s.addons[id] ?: return
        if (e.pending != null || e.previous != null) { s.addons[id] = e.copy(pending = null, previous = null); save(s) }
    }

    /** Puts the previous package back after the new one failed to start. Returns false when there is none. */
    @Synchronized
    fun rollback(id: String): Boolean {
        val s = load()
        val e = s.addons[id] ?: return false
        val previous = File(packages, "$id.previous")
        if (e.previous == null || !previous.isDirectory) return false
        val target = File(packages, id)
        target.deleteRecursively()
        if (!move(previous, target)) return false
        val pkg = runCatching { open(id) }.getOrNull()
        val t = pkg?.trust ?: e.trust
        s.addons[id] = InstalledAddon(
            id, e.previous, t.origin, t.signer, t.signerName, t.trusted, t.privileged, e.granted.intersect(pkg?.manifest?.permissions?.toSet() ?: e.granted),
            e.installedAt, System.currentTimeMillis(), e.source, e.folder, null, null,
        )
        save(s)
        return true
    }

    @Synchronized
    fun setGranted(id: String, granted: Set<String>) {
        val s = load()
        val e = s.addons[id] ?: return
        s.addons[id] = e.copy(granted = granted)
        save(s)
    }

    /** Removes [id]'s package and, unless [keepData], its data. A bundled add-on stays out of later bundled syncs. */
    @Synchronized
    fun uninstall(id: String, keepData: Boolean) {
        val s = load()
        val e = s.addons.remove(id)
        File(packages, id).deleteRecursively()
        File(packages, "$id.previous").deleteRecursively()
        if (!keepData) dataDir(id).deleteRecursively()
        if (e?.source == "bundled") s.removed += id
        save(s)
    }

    /** Lets bundled add-ons the user removed come back with the next bundled sync. */
    @Synchronized
    fun restoreBundled(ids: Collection<String>) {
        val s = load()
        if (s.removed.removeAll(ids.toSet())) save(s)
    }

    /**
     * Installs or updates each bundled package ([id] to its `.dlc`) that is newer than the installed one, or of the same
     * version with other files (a development build), except those the user uninstalled. Bundled add-ons get every
     * permission they declare; permissions the user revoked stay revoked.
     * Returns the IDs that changed, and the problems of those that could not be installed.
     */
    fun syncBundled(bundled: Map<String, File>): Pair<List<String>, Map<String, String>> {
        val changed = mutableListOf<String>()
        val failed = mutableMapOf<String, String>()
        val removed = removedBundled()
        for ((id, file) in bundled) {
            if (id in removed) continue
            val existing = get(id)
            if (existing != null && existing.source != "bundled") continue
            val prepared = try { prepare(file, Origin.BUNDLED, "bundled") } catch (e: InstallException) { failed[id] = e.message ?: "invalid"; continue }
            val m = prepared.manifest
            when {
                m.id != id -> { prepared.discard(); failed[id] = "the package is ${m.id}" }
                existing != null && Version.parse(existing.version)?.let { m.version < it || (m.version == it && signatureOf(prepared.pkg.contents.dir) == signatureDigest(id)) } == true -> prepared.discard()
                prepared.problems.isNotEmpty() -> { prepared.discard(); failed[id] = prepared.problems.joinToString("; ") }
                else -> {
                    val revoked = existing?.let { e -> runCatching { open(id).manifest.permissions.toSet() - e.granted }.getOrDefault(emptySet()) }.orEmpty()
                    try {
                        prepared.commit(m.permissions.toSet() - revoked)
                        changed += id
                    } catch (e: InstallException) {
                        prepared.discard()
                        failed[id] = e.message ?: "not installed"
                    }
                }
            }
        }
        staging.listFiles()?.forEach { it.deleteRecursively() }
        return changed to failed
    }

    /** Renames [from] to [to], or copies it where a rename fails, as on Windows hosts while a scanner holds a new file open. */
    private fun move(from: File, to: File): Boolean {
        if (from.renameTo(to)) return true
        val copied = runCatching { from.copyRecursively(to, overwrite = true) }.getOrDefault(false)
        if (!copied) to.deleteRecursively() else from.deleteRecursively()
        return copied
    }

    private fun load(): State {
        state?.let { return it }
        val s = if (stateFile.isFile) runCatching {
            val json = Json.parseObject(stateFile.readText())
            val addons = (json["addons"] as? Map<*, *>).orEmpty().mapNotNull { (k, v) ->
                runCatching { (k as String) to InstalledAddon.fromJson(k, v as Map<*, *>) }.getOrNull()
            }.toMap(LinkedHashMap())
            State(addons, (json["removedBundled"] as? List<*>).orEmpty().filterIsInstance<String>().toMutableSet())
        }.getOrNull() else null
        return (s ?: State(LinkedHashMap(), mutableSetOf())).also { state = it }
    }

    private fun save(s: State) {
        root.mkdirs()
        val text = Json.encode(mapOf("format" to 1, "addons" to s.addons.mapValues { it.value.toJson() }, "removedBundled" to s.removed.sorted()))
        val tmp = File(root, "state.json.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(stateFile)) {
            stateFile.delete()
            if (!tmp.renameTo(stateFile)) throw IOException("cannot write state.json")
        }
    }

    companion object {
        const val PENDING_INSTALL = "install"
        const val PENDING_UPDATE = "update"
    }
}
