package com.droiddeck.addons.runtime

import androidx.compose.runtime.mutableStateOf
import com.droiddeck.addons.format.Manifest
import com.droiddeck.addons.storage.KeyValueStore
import java.io.File

/**
 * The values of the settings an add-on declares in its manifest. Each write is checked against the declaration, so the
 * host-drawn rows and the add-on's own code always see a value of the declared type.
 */
class SettingsStore(file: File, val specs: List<Manifest.SettingSpec>) {
    private val store = KeyValueStore(file, quotaBytes = 256 shl 10)
    private val byKey = specs.associateBy { it.key }
    private val state = mutableStateOf(load())

    /** Every declared setting with its stored value or its default; reading it in composition observes changes. */
    val values: Map<String, Any?> get() = state.value

    fun spec(key: String): Manifest.SettingSpec? = byKey[key]

    fun get(key: String): Any? {
        require(key in byKey) { "no setting '$key' in the manifest" }
        return values[key]
    }

    /** Stores [value], or the default for null; returns whether the value changed. */
    fun set(key: String, value: Any?): Boolean {
        val spec = byKey[key] ?: throw IllegalArgumentException("no setting '$key' in the manifest")
        val v = if (value == null) null else check(spec, value)
        val next = v ?: spec.default
        if (values[key] == next) return false
        synchronized(this) {
            if (v == null) store.remove(key) else store.set(key, v)
            state.value = values + (key to next)
        }
        return true
    }

    private fun load(): Map<String, Any?> {
        val saved = runCatching { store.all() }.getOrDefault(emptyMap())
        return specs.associate { s -> s.key to (saved[s.key]?.let { runCatching { check(s, it) }.getOrNull() } ?: s.default) }
    }

    private fun check(spec: Manifest.SettingSpec, value: Any): Any = when (spec.type) {
        "text" -> (value as? String)?.takeIf { it.length <= MAX_TEXT } ?: throw IllegalArgumentException("${spec.key} takes text of at most $MAX_TEXT characters")
        "toggle" -> value as? Boolean ?: throw IllegalArgumentException("${spec.key} takes true or false")
        "number" -> {
            val d = (value as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: throw IllegalArgumentException("${spec.key} takes a number")
            if (spec.min != null && d < spec.min || spec.max != null && d > spec.max) throw IllegalArgumentException("${spec.key} must be between ${spec.min} and ${spec.max}")
            com.droiddeck.addons.format.Json.normalize(d)!!
        }
        else -> {
            val v = com.droiddeck.addons.format.Json.normalize(value)
            spec.options.firstOrNull { it.value == v }?.value ?: throw IllegalArgumentException("${spec.key} takes one of ${spec.options.joinToString { it.value.toString() }}")
        }
    }

    companion object {
        const val MAX_TEXT = 10_000
    }
}
