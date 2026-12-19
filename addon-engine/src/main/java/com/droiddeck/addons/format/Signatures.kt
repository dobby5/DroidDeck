package com.droiddeck.addons.format

import android.util.Base64
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * `signature.json`: the SHA-256 of every other file and, for a signed package, an ECDSA P-256 signature of that list
 * with the signer's public key (X.509 SubjectPublicKeyInfo, Base64).
 *
 * The signed bytes are one line per file, sorted by path: `<sha256>  <path>\n` in UTF-8, as `sha256sum` prints them.
 */
class SignatureFile(val files: Map<String, String>, val publicKey: String?, val signature: String?) {
    val signed get() = publicKey != null && signature != null

    companion object {
        const val FILE = "signature.json"
        private val SHA = Regex("[0-9a-f]{64}")

        fun parse(text: String): SignatureFile {
            val json = try { Json.parseObject(text) } catch (e: Exception) { throw ArchiveException("signature.json is not a JSON object") }
            (json.keys - setOf("format", "files", "signer", "signature")).firstOrNull()?.let { throw ArchiveException("signature.json has unknown field '$it'") }
            if (json["format"] != 1L) throw ArchiveException("signature.json has an unknown format")
            val files = json.obj("files") ?: throw ArchiveException("signature.json lists no files")
            val digests = files.mapValues { (path, sha) ->
                if (!PackagePaths.valid(path) || path == FILE) throw ArchiveException("signature.json lists an invalid path '$path'")
                (sha as? String)?.takeIf(SHA::matches) ?: throw ArchiveException("signature.json has an invalid digest for '$path'")
            }
            val key = json.obj("signer")?.string("publicKey")
            val signature = json.string("signature")
            if ((key == null) != (signature == null)) throw ArchiveException("signature.json needs both signer and signature, or neither")
            return SignatureFile(digests, key, signature)
        }

        fun encode(files: Map<String, String>, publicKey: String? = null, signature: String? = null): String = Json.encode(
            buildMap {
                put("format", 1L)
                put("files", files.toSortedMap())
                if (publicKey != null && signature != null) {
                    put("signer", mapOf("publicKey" to publicKey))
                    put("signature", signature)
                }
            },
        )
    }
}

object Signatures {
    fun payload(files: Map<String, String>): ByteArray =
        files.toSortedMap().entries.joinToString("") { (path, sha) -> "$sha  $path\n" }.toByteArray(Charsets.UTF_8)

    /** A key's ID: the SHA-256 of its encoded public key. */
    fun keyId(publicKey: String): String = Archive.sha256(decode(publicKey))

    fun publicKey(encoded: String): PublicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decode(encoded)))

    fun verify(payload: ByteArray, signature: String, publicKey: String): Boolean = try {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey(publicKey))
            update(payload)
            verify(decode(signature))
        }
    } catch (e: Exception) {
        false
    }

    fun sign(payload: ByteArray, key: PrivateKey): String = Signature.getInstance("SHA256withECDSA").run {
        initSign(key)
        update(payload)
        encode(sign())
    }

    fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decode(text: String): ByteArray = try {
        Base64.decode(text, Base64.DEFAULT)
    } catch (e: IllegalArgumentException) {
        throw ArchiveException("invalid Base64")
    }
}

/** Keys whose signatures make a package trusted; [TrustedKey.privileged] keys may also grant privileged permissions. */
class TrustStore(keys: List<TrustedKey>) {
    class TrustedKey(val id: String, val publicKey: String, val name: String, val privileged: Boolean)

    private val byId = keys.associateBy { it.id }
    val keys: List<TrustedKey> get() = byId.values.toList()

    fun find(id: String?): TrustedKey? = id?.let(byId::get)

    operator fun plus(other: TrustStore) = TrustStore(keys + other.keys)

    companion object {
        val EMPTY = TrustStore(emptyList())

        /** `{"keys": [{"name": …, "publicKey": …, "privileged": false}]}`. Each ID is derived from its key. */
        fun parse(text: String): TrustStore {
            val json = Json.parseObject(text)
            val keys = json.list("keys").orEmpty().map { k ->
                @Suppress("UNCHECKED_CAST")
                val m = k as? Map<String, Any?> ?: throw IllegalArgumentException("each trusted key must be an object")
                val key = m.string("publicKey") ?: throw IllegalArgumentException("a trusted key needs publicKey")
                Signatures.publicKey(key)
                TrustedKey(Signatures.keyId(key), key, m.string("name") ?: "", m.bool("privileged") ?: false)
            }
            return TrustStore(keys)
        }

        fun encode(store: TrustStore): String = Json.encode(
            mapOf("keys" to store.keys.map { mapOf("name" to it.name, "publicKey" to it.publicKey, "privileged" to it.privileged) }),
        )
    }
}
