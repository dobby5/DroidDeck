package com.droiddeck.addons.format

/** Where a package came from, which decides what a missing or unknown signature means. */
enum class Origin {
    /** Shipped inside the APK; the APK's own signature vouches for it. */
    BUNDLED,

    /** Imported from a file or a store. */
    IMPORTED,

    /** An unpacked folder or an untrusted package, accepted only in developer mode. */
    DEVELOPER,
}

/** What the verifier learned about a package's signer. */
class Trust(val origin: Origin, val signer: String?, val signerName: String?, val trusted: Boolean, val privileged: Boolean)

class VerifiedPackage(val contents: PackageContents, val manifest: Manifest, val trust: Trust)

class PackageException(message: String) : Exception(message)

object PackageVerifier {
    /**
     * Checks that [contents] are exactly the files `signature.json` lists, that a signature, if any, is valid, and that
     * the manifest and every file it names are in place. [developerMode] admits unsigned and untrusted packages, never
     * as privileged ones.
     */
    fun verify(contents: PackageContents, origin: Origin, trust: TrustStore, developerMode: Boolean): VerifiedPackage {
        val sigText = contents.text(SignatureFile.FILE)
        val files = contents.digests - SignatureFile.FILE
        val sig = when {
            sigText != null -> try { SignatureFile.parse(sigText) } catch (e: ArchiveException) { throw PackageException(e.message ?: "invalid signature.json") }
            origin == Origin.DEVELOPER && developerMode -> null
            else -> throw PackageException("the package has no signature.json")
        }
        if (sig != null) {
            (files.keys - sig.files.keys).firstOrNull()?.let { throw PackageException("'$it' is not listed in signature.json") }
            (sig.files.keys - files.keys).firstOrNull()?.let { throw PackageException("'$it' is listed in signature.json but missing") }
            files.entries.firstOrNull { (path, sha) -> sig.files[path] != sha }?.let { throw PackageException("'${it.key}' does not match its digest") }
        }
        val signer = if (sig?.signed == true) {
            if (!Signatures.verify(Signatures.payload(sig.files), sig.signature!!, sig.publicKey!!)) throw PackageException("the signature is invalid")
            Signatures.keyId(sig.publicKey)
        } else null
        val key = trust.find(signer)
        val result = when (origin) {
            Origin.BUNDLED -> Trust(origin, signer, key?.name, trusted = true, privileged = true)
            Origin.IMPORTED, Origin.DEVELOPER -> when {
                key != null -> Trust(origin, signer, key.name, trusted = true, privileged = key.privileged)
                developerMode -> Trust(Origin.DEVELOPER, signer, null, trusted = false, privileged = false)
                signer == null -> throw PackageException("the package is not signed")
                else -> throw PackageException("the package is signed by an unknown key")
            }
        }

        val manifestText = contents.text(Manifest.FILE) ?: throw PackageException("the package has no manifest.json")
        val manifest = try { Manifest.parse(manifestText) } catch (e: ManifestException) { throw PackageException(e.message ?: "invalid manifest") }
        val needed = listOfNotNull(manifest.entryPoint, manifest.icon, manifest.storage, manifest.settingsScreen) + manifest.navigation.map { it.screen }
        needed.firstOrNull { it !in files }?.let { throw PackageException("manifest.json names '$it', which is not in the package") }
        files.keys.firstOrNull { it.startsWith("bin/") && !program(it, manifest) }?.let {
            throw PackageException("'$it' is not bin/<abi>/<program> for a program manifest.json lists")
        }
        if (!result.privileged) {
            manifest.permissions.firstOrNull { Permissions.get(it)?.level == Permissions.Level.PRIVILEGED }?.let {
                throw PackageException("the permission '$it' needs a package signed by a privileged key")
            }
        }
        return VerifiedPackage(contents, manifest, result)
    }

    private fun program(path: String, manifest: Manifest): Boolean {
        val parts = path.split('/')
        return parts.size == 3 && parts[1] in Manifest.ABIS && parts[2] in manifest.programs
    }

    /**
     * Whether [candidate] may replace an installed version signed as [installed]: by the same signer, or by any trusted
     * key when the installed one came unsigned with the APK, or freely in developer mode.
     */
    fun mayUpdate(installed: Trust, candidate: Trust, developerMode: Boolean): Boolean = when {
        developerMode && candidate.origin == Origin.DEVELOPER -> true
        candidate.origin == Origin.BUNDLED -> true
        installed.signer != null -> candidate.signer == installed.signer
        installed.origin == Origin.BUNDLED -> candidate.trusted
        else -> candidate.trusted
    }
}
