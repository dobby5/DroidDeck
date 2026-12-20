// Standard-library code that ScriptSandboxTest runs on the engine: what an add-on's Kotlin relies on.
import com.droiddeck.addon.await
import com.droiddeck.addon.jso
import com.droiddeck.addon.obj
import com.droiddeck.addon.promise
import com.droiddeck.addon.toJs
import kotlin.js.Promise

private data class Port(val id: String, val size: Long, val tags: List<String>)

private sealed interface Shape
private class Circle(val r: Double) : Shape
private object Dot : Shape

private fun area(s: Shape): Double = when (s) {
    is Circle -> 3.0 * s.r * s.r
    Dot -> 0.0
}

@JsExport
fun collections(): dynamic {
    val ports = listOf(Port("b", 3, listOf("x")), Port("a", 1, listOf("x", "y")), Port("c", 2, emptyList()))
    val byTag = ports.flatMap { p -> p.tags.map { it to p.id } }.groupBy({ it.first }, { it.second })
    val seen = HashSet<String>().apply { addAll(listOf("a", "a", "b")) }
    val counts = mutableMapOf<String, Int>()
    for (word in "a b a c b a".split(" ")) counts[word] = (counts[word] ?: 0) + 1
    return obj(
        "sorted" to ports.sortedBy { it.size }.map { it.id },
        "byTag" to byTag,
        "seen" to seen.sorted(),
        "counts" to counts,
        "lazy" to generateSequence(1) { it * 2 }.takeWhile { it < 40 }.toList(),
        "equal" to (Port("a", 1, listOf("x")) == Port("a", 1, listOf("x"))),
        "area" to listOf(Circle(2.0), Dot).sumOf { area(it) },
        "array" to arrayOf(1, 2).plus(3),
    )
}

@JsExport
fun text(): dynamic = obj(
    "replace" to "a1b22a".replace("a", "<>"),
    "ignoring" to "Hello hello".replace("HELLO", "bye", ignoreCase = true),
    "built" to buildString { append("x"); repeat(3) { append(it) } },
    "trimmed" to "  pad  ".trim().padStart(5, '.'),
    "numbers" to listOf("42".toIntOrNull(), "x".toIntOrNull(), "2.5".toDouble(), "1e3".toDoubleOrNull()),
    "lines" to "one\ntwo\r\nthree".lines(),
    "chars" to "Kotlin".map { it.uppercaseChar() }.joinToString("") + 'a'.code,
    "template" to "${1 + 1} and ${listOf(1, 2)}",
    "umlaut" to "Über".lowercase() + "ß".uppercase(),
)

@JsExport
fun longs(): dynamic {
    val big = 1_234_567_890_123L * 3
    return obj("product" to big, "text" to big.toString(), "divided" to big / 7, "shifted" to (1L shl 40), "max" to Long.MAX_VALUE.toString())
}

@JsExport
fun patterns(): dynamic {
    val version = Regex("""(\d+)\.(\d+)""").find("v1.20-beta")
    return obj(
        "groups" to version?.groupValues,
        "replaced" to Regex("[0-9]+").replace("a1b22", "#"),
        "split" to "a, b,c".split(Regex(""",\s*""")),
        "matches" to Regex("^[a-z]+$", RegexOption.IGNORE_CASE).matches("DroidDeck"),
        "all" to Regex("[a-z]").findAll("a1b2").map { it.value }.toList(),
    )
}

@JsExport
fun refused(): String = try {
    Regex(listOf("(?<", "=a)b").joinToString("")).find("ab")
    "ran"
} catch (e: Throwable) {
    e.message ?: "no message"
}

private suspend fun twice(p: Promise<Int>): Int = p.await() * 2

@JsExport
fun later(): Promise<dynamic> = promise {
    val a = twice(Promise.resolve(10))
    val caught = try {
        Promise.reject(IllegalStateException("no")).await()
        "missed"
    } catch (e: IllegalStateException) {
        "caught ${e.message}"
    }
    obj("sum" to a + 22, "caught" to caught)
}

@JsExport
fun converted(): dynamic = toJs(mapOf("list" to listOf(1, 2), "set" to setOf("a"), "long" to 5L, "nested" to mapOf("pair" to listOf(listOf("k", 'v')))))

@JsExport
fun fast(): dynamic {
    val plain = jso<dynamic> { a = 1; b = "x" }
    val nested = jso<dynamic> { list = listOf(1, 2) }
    return obj(
        "hash" to "DroidDeck".hashCode(),
        "keys" to HashMap<String, Int>().apply { put("Aa", 1); put("BB", 2) }.keys.sorted(),
        "trimmed" to listOf("\u001c\u00a0 x \u3000\u200b".trim(), "\ufeffx".trim(), StringBuilder(" sb ").trim().toString()),
        "stable" to (0 until 30).map { it % 3 to it }.sortedBy { it.first }.map { it.second },
        "plain" to (toJs(plain) === plain),
        "nested" to toJs(nested),
    )
}

@JsExport
fun kotlinObject(): String = try {
    toJs(Port("a", 1, emptyList()))
    "sent"
} catch (e: IllegalArgumentException) {
    e.message ?: ""
}
