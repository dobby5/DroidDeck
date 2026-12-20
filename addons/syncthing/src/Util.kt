import com.droiddeck.addon.app
import com.droiddeck.addon.await
import com.droiddeck.addon.keys
import com.droiddeck.addon.promise
import kotlin.js.Promise

/** Starts [block] without waiting for it; a failure is logged. */
fun launch(block: suspend () -> Unit) {
    promise {
        try {
            block()
        } catch (e: Throwable) {
            app.log.error(message(e))
        }
    }
}

fun message(e: Throwable): String = e.message ?: e.toString()

suspend fun sleep(ms: Int) {
    Promise<Unit> { resolve, _ -> app.tasks.after(ms) { resolve(Unit) } }.await()
}

/**
 * Runs blocks one after another, each after the last has ended, as the start, the stop and the resets of the program
 * must.
 */
class Serial {
    private var tail: Promise<Unit> = Promise.resolve(Unit)

    fun run(block: suspend () -> Unit) {
        tail = tail.then { promise { try { block() } catch (e: Throwable) { app.log.error(message(e)) } } }.unsafeCast<Promise<Unit>>()
    }

    /** Waits until every block queued so far has ended. */
    suspend fun idle() {
        val done = Promise<Unit> { resolve, _ -> run { resolve(Unit) } }
        done.await()
    }
}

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

/** The keys of the object [v], or none. */
internal fun fields(v: dynamic): List<String> {
    val o = record(v) ?: return emptyList()
    return keys(o.unsafeCast<Any>()).toList()
}

internal fun str(o: dynamic, key: String): String? {
    val r = record(o) ?: return null
    val v = r[key]
    return if (jsTypeOf(v) == "string") v.unsafeCast<String>() else null
}

internal fun text(o: dynamic, key: String): String = str(o, key) ?: ""

internal fun num(o: dynamic, key: String): Double {
    val r = record(o) ?: return 0.0
    val v = r[key]
    return if (jsTypeOf(v) == "number") v.unsafeCast<Double>() else 0.0
}

internal fun flag(o: dynamic, key: String): Boolean {
    val r = record(o) ?: return false
    return r[key] == true
}

/** The value under [key] when [o] is an object, else null. */
internal fun at(o: dynamic, key: String): dynamic {
    val r = record(o) ?: return null
    return r[key]
}
