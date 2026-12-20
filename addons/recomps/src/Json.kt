// JSON from the feeds and the add-on's own files, read field by field: a feed may leave out or change any field.

internal fun isArray(v: dynamic): Boolean = js("Array").isArray(v).unsafeCast<Boolean>()

/** [v] when it is a JSON object, else null. */
internal fun record(v: dynamic): dynamic = if (v != null && jsTypeOf(v) == "object" && !isArray(v)) v else null

/** The objects of the array [v]; anything else in it is skipped. */
internal fun records(v: dynamic): List<dynamic> {
    val out = ArrayList<dynamic>()
    if (!isArray(v)) return out
    for (item in v.unsafeCast<Array<dynamic>>()) {
        val o = record(item)
        if (o != null) out.add(o)
    }
    return out
}

/** The value under [keys] below [v], through objects only. */
internal fun at(v: dynamic, vararg keys: String): dynamic {
    var o: dynamic = v
    for (k in keys) {
        val r = record(o)
        if (r == null) return null
        o = r[k]
    }
    return o
}

private fun field(o: dynamic, key: String): dynamic = if (o == null) null else o[key]

/** A string with text in it, "null" excepted, which some feeds write for a missing value. */
internal fun str(o: dynamic, key: String): String? {
    val v = field(o, key)
    if (jsTypeOf(v) != "string") return null
    val s = v.unsafeCast<String>()
    return if (s.trim() != "" && s != "null") s else null
}

internal fun text(o: dynamic, key: String): String {
    val v = field(o, key)
    return when {
        jsTypeOf(v) == "string" -> v.unsafeCast<String>()
        v == null -> ""
        else -> js("String")(v).unsafeCast<String>()
    }
}

internal fun num(o: dynamic, key: String): Double {
    val v = field(o, key)
    if (jsTypeOf(v) == "number") return v.unsafeCast<Double>()
    if (jsTypeOf(v) == "string" && v.unsafeCast<String>().trim() != "") {
        val n = js("Number")(v).unsafeCast<Double>()
        if (!n.isNaN()) return n
    }
    return 0.0
}

internal fun bool(o: dynamic, key: String, otherwise: Boolean = false): Boolean {
    val v = field(o, key)
    return if (jsTypeOf(v) == "boolean") v.unsafeCast<Boolean>() else otherwise
}

/** The strings with text in them of the array [v]. */
internal fun strings(v: dynamic): List<String> {
    val out = ArrayList<String>()
    if (!isArray(v)) return out
    for (item in v.unsafeCast<Array<dynamic>>()) {
        if (jsTypeOf(item) == "string" && item.unsafeCast<String>().trim() != "") out.add(item.unsafeCast<String>())
    }
    return out
}

internal fun stringOrNull(v: dynamic): String? = if (jsTypeOf(v) == "string") v.unsafeCast<String>() else null

/** The entries of the JSON object [v], whose values are all strings. */
internal fun stringMap(v: dynamic): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    val o = record(v)
    if (o == null) return out
    for (k in com.droiddeck.addon.keys(o)) {
        val s = stringOrNull(o[k])
        if (s != null) out[k] = s
    }
    return out
}
