package com.droiddeck.addon

/** Letters and digits without the look-alikes 0, O, 1, I and l. */
const val TOKEN_ALPHABET = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

/** [count] bytes, each 0 to 255, from the device's secure random source (`crypto.getRandomValues`). */
fun randomBytes(count: Int): IntArray {
    require(count in 0..65_536) { "randomBytes takes 0 to 65536 bytes" }
    val bytes: dynamic = js("new Uint8Array(count)")
    js("crypto").getRandomValues(bytes)
    return IntArray(count) { bytes[it].unsafeCast<Int>() }
}

/** [length] characters drawn evenly from [alphabet] with the secure random source, for passwords and keys. */
fun randomToken(length: Int = 32, alphabet: String = TOKEN_ALPHABET): String {
    require(alphabet.length in 2..256) { "randomToken takes an alphabet of 2 to 256 characters" }
    val limit = 256 - 256 % alphabet.length
    val out = StringBuilder()
    while (out.length < length) {
        for (b in randomBytes(length - out.length + 8)) {
            if (b < limit && out.length < length) out.append(alphabet[b % alphabet.length])
        }
    }
    return out.toString()
}
