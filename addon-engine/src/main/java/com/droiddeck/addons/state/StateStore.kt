package com.droiddeck.addons.state

import androidx.compose.runtime.mutableStateOf
import com.droiddeck.addons.format.Json

/**
 * The values an add-on's screens bind to. Scripts write them through `app.state`, inputs write them through bindings,
 * and reading [root] in composition observes every change. Values are plain JSON; every write replaces the tree, so a
 * reader never sees half an update.
 */
class StateStore {
    private val state = mutableStateOf<Map<String, Any?>>(emptyMap())

    val root: Map<String, Any?> get() = state.value

    fun get(path: List<String>): Any? = path.fold(root as Any?) { node, key -> (node as? Map<*, *>)?.get(key) }

    fun set(path: List<String>, value: Any?) {
        require(path.isNotEmpty()) { "a state path needs at least one name" }
        val v = Json.normalize(value)
        synchronized(this) { state.value = put(root, path, v) }
    }

    /** Sets each top-level key of [values] in one change. */
    fun update(values: Map<String, Any?>) {
        val normalized = values.mapValues { Json.normalize(it.value) }
        synchronized(this) { state.value = root + normalized }
    }

    fun clear() {
        state.value = emptyMap()
    }

    private fun put(node: Map<String, Any?>, path: List<String>, value: Any?): Map<String, Any?> {
        val key = path.first()
        if (path.size == 1) return if (value == null) node - key else node + (key to value)
        @Suppress("UNCHECKED_CAST")
        val child = node[key] as? Map<String, Any?> ?: emptyMap()
        return node + (key to put(child, path.drop(1), value))
    }
}
