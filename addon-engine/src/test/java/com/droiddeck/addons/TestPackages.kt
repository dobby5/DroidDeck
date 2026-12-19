package com.droiddeck.addons

import com.droiddeck.addons.format.Archive
import com.droiddeck.addons.format.SignatureFile
import com.droiddeck.addons.format.Signatures
import com.droiddeck.addons.format.TrustStore
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Builds `.dlc` archives for tests, the way `tools/addons/dlc.py pack` does. */
object TestPackages {
    fun keyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun publicKey(pair: KeyPair): String = Signatures.encode(pair.public.encoded)

    fun trust(pair: KeyPair, privileged: Boolean = false) =
        TrustStore(listOf(TrustStore.TrustedKey(Signatures.keyId(publicKey(pair)), publicKey(pair), "test", privileged)))

    fun manifest(id: String = "com.example.hello", extra: String = "") = """
        {"id": "$id", "name": "Hello", "version": "1.0.0", "apiVersion": 1, "entryPoint": "scripts/main.js"$extra}
    """.trimIndent()

    fun files(manifest: String = manifest(), main: String = "exports.onEnable = function () {};") = mapOf(
        "manifest.json" to manifest,
        "scripts/main.js" to main,
    )

    /** Writes [files] with a `signature.json`, signed by [signer] when given; [tamper] changes files after signing. */
    fun dlc(dir: File, files: Map<String, String>, signer: KeyPair? = null, tamper: Map<String, String> = emptyMap()): File {
        val digests = files.mapValues { Archive.sha256(it.value.toByteArray()) }
        val sig = if (signer != null) {
            SignatureFile.encode(digests, publicKey(signer), Signatures.sign(Signatures.payload(digests), signer.private))
        } else SignatureFile.encode(digests)
        val out = File(dir, "pkg-${System.nanoTime()}.dlc")
        zip(out, files + tamper + ("signature.json" to sig))
        return out
    }

    fun zip(out: File, entries: Map<String, String>) {
        ZipOutputStream(out.outputStream()).use { z ->
            entries.forEach { (name, text) ->
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
    }
}
