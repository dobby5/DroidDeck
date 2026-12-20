package com.droiddeck.addons.ui

import com.droiddeck.addons.format.Json
import com.droiddeck.addons.format.PackagePaths

class ScreenException(val problems: List<String>) : IllegalArgumentException(problems.joinToString("; "))

/** A value of a screen property, compiled once when the screen loads. */
sealed class Prop {
    /** Text: `@locale:key`, or a [Template]. */
    class Text(val locale: String?, val template: Template?) : Prop()

    /** A computed value: a JSON literal, or an expression string. */
    class Value(val literal: Any?, val expr: Expr?) : Prop() {
        fun eval(scope: Scope): Any? = expr?.eval(scope) ?: literal
    }

    /** A two-way binding to `state.…` or `settings.…`. */
    class Binding(val root: String, val path: List<String>) : Prop() {
        override fun toString() = (listOf(root) + path).joinToString(".")
    }

    class Act(val action: Action) : Prop()

    class Num(val value: Double) : Prop()

    class Choice(val value: String) : Prop()

    class Padding(val start: Double, val top: Double, val end: Double, val bottom: Double) : Prop()

    /** `{ "text": …, "onClick": … }` of a dialog's buttons. */
    class DialogButton(val text: Text, val action: Action?) : Prop()

    class Rules(
        val required: Boolean,
        val minLength: Int?,
        val maxLength: Int?,
        val pattern: Regex?,
        val min: Double?,
        val max: Double?,
        val message: Text?,
    ) : Prop()
}

sealed class Action {
    /** Calls the entry module's export [function] with an event object built from [args]. */
    class Call(val function: String, val args: Map<String, Prop.Value>) : Action()
    class Navigate(val screen: String, val params: Map<String, Prop.Value>) : Action()
    object Back : Action()
    class Set(val target: Prop.Binding, val value: Prop.Value) : Action()
    class Toggle(val target: Prop.Binding) : Action()
    class Open(val route: String) : Action()
    class Sequence(val actions: List<Action>) : Action()
}

class Node(
    val type: String,
    val id: String?,
    val props: Map<String, Prop>,
    val children: List<Node>,
    /** A list's template for each item, and what it shows when the list is empty. */
    val item: Node?,
    val empty: Node?,
) {
    inline fun <reified T : Prop> prop(name: String): T? = props[name] as? T
}

class Screen(val path: String, val root: Node)

/**
 * Parses screen files. Unknown node types and properties are errors, as are locale keys, assets and screens the
 * package does not have, so a screen that loads draws without surprises.
 */
class ScreenParser(
    private val files: Set<String>,
    private val localeKeys: Set<String>,
) {
    private val problems = mutableListOf<String>()
    private var nodes = 0

    fun parse(path: String, text: String): Screen {
        val json = try { Json.parse(text) } catch (e: Exception) { throw ScreenException(listOf("$path is not valid JSON: ${e.message}")) }
        val root = node(json, "$path:", 0)
        if (root != null && root.type != "Screen") problems += "$path: the root node must be a Screen"
        if (problems.isNotEmpty() || root == null) throw ScreenException(problems.toList())
        return Screen(path, root)
    }

    private fun node(value: Any?, at: String, depth: Int): Node? {
        if (depth > MAX_DEPTH) return problem("$at nested deeper than $MAX_DEPTH nodes")
        if (++nodes > MAX_NODES) return problem("$at more than $MAX_NODES nodes")
        @Suppress("UNCHECKED_CAST")
        val m = value as? Map<String, Any?> ?: return problem("$at a node must be an object")
        val type = m["type"] as? String ?: return problem("$at a node needs a type")
        val spec = SPECS[type] ?: return problem("$at unknown node type '$type'")
        val here = "$at$type"
        val props = LinkedHashMap<String, Prop>()
        for ((key, raw) in m) {
            if (key in STRUCTURE) continue
            val kind = spec.props[key] ?: COMMON[key]
            if (kind == null) { problem("$here: unknown property '$key'"); continue }
            prop(kind, raw, "$here.$key")?.let { props[key] = it }
        }
        spec.required.filter { it !in props }.forEach { problem("$here: missing '$it'") }
        val children = (m["children"] as? List<*>)?.let { list ->
            if (!spec.container) { problem("$here: cannot have children"); emptyList() }
            else list.mapIndexedNotNull { i, c -> node(c, "$here[$i].", depth + 1) }
        }.orEmpty()
        if (m["children"] != null && m["children"] !is List<*>) problem("$here: children must be a list")
        val item = m["item"]?.let { if (type !in LISTS) problem("$here: only LazyColumn and LazyGrid have an item template") else node(it, "$here.item.", depth + 1) }
        val empty = m["empty"]?.let { if (type !in LISTS) problem("$here: only LazyColumn and LazyGrid have an empty node") else node(it, "$here.empty.", depth + 1) }
        if (type in LISTS && item == null) problem("$here: needs an item template")
        val id = m["id"]?.let { (it as? String)?.takeIf(ID::matches) ?: problem("$here: invalid id '$it'") }
        return Node(type, id, props, children, item, empty)
    }

    private fun prop(kind: Kind, raw: Any?, at: String): Prop? = when (kind) {
        Kind.TEXT -> text(raw, at)
        Kind.VALUE -> value(raw, at)
        Kind.BINDING -> binding(raw, at)
        Kind.ACTION -> action(raw, at)?.let { Prop.Act(it) }
        Kind.NUMBER -> (raw as? Number)?.toDouble()?.takeIf { it.isFinite() }?.let { Prop.Num(it) } ?: problem("$at must be a number")
        Kind.PADDING -> padding(raw, at)
        Kind.STYLE, Kind.ALIGN, Kind.ARRANGE, Kind.SIZE, Kind.KEYBOARD, Kind.SCALE, Kind.SHAPE -> choice(kind, raw, at)
        Kind.BUTTON -> button(raw, at)
        Kind.RULES -> rules(raw, at)
        Kind.ASSET -> asset(raw, at)
    }

    private fun text(raw: Any?, at: String): Prop.Text? {
        val s = raw as? String ?: return if (raw is Number || raw is Boolean) Prop.Text(null, Template.parse(Json.encode(raw))) else problem("$at must be text")
        if (s.startsWith(LOCALE)) {
            val key = s.removePrefix(LOCALE)
            if (key !in localeKeys) problem("$at uses missing locale key '$key'")
            return Prop.Text(key, null)
        }
        return compile(at) { Prop.Text(null, Template.parse(s)) }
    }

    private fun value(raw: Any?, at: String): Prop.Value? =
        if (raw is String) compile(at) { Prop.Value(null, Expr.parse(raw)) } else Prop.Value(Json.normalize(raw), null)

    private fun binding(raw: Any?, at: String): Prop.Binding? {
        val s = raw as? String ?: return problem("$at must be a path such as state.name")
        val parts = s.split('.')
        if (parts.size < 2 || parts[0] !in BINDABLE || parts.drop(1).any { !NAME.matches(it) }) return problem("$at must be a path under state. or settings.")
        return Prop.Binding(parts[0], parts.drop(1))
    }

    private fun action(raw: Any?, at: String): Action? = when (raw) {
        is String -> if (NAME.matches(raw)) Action.Call(raw, emptyMap()) else problem("$at: '$raw' is not a function name")
        is List<*> -> Action.Sequence(raw.mapIndexedNotNull { i, a -> action(a, "$at[$i]") })
        is Map<*, *> -> when {
            raw.containsKey("call") -> {
                val fn = raw["call"] as? String
                if (fn == null || !NAME.matches(fn)) problem("$at: call needs a function name")
                else Action.Call(fn, args(raw["args"], at))
            }
            raw.containsKey("navigate") -> {
                val screen = raw["navigate"] as? String
                if (screen == null || !PackagePaths.valid(screen) || screen !in files) problem("$at: screen '$screen' is not in the package")
                else Action.Navigate(screen, args(raw["params"], at))
            }
            raw.containsKey("back") -> Action.Back
            raw.containsKey("set") -> binding(raw["set"], "$at.set")?.let { b -> value(raw["value"], "$at.value")?.let { Action.Set(b, it) } }
            raw.containsKey("toggle") -> binding(raw["toggle"], "$at.toggle")?.let { Action.Toggle(it) }
            raw.containsKey("open") -> (raw["open"] as? String)?.takeIf { it.length in 1..200 }?.let { Action.Open(it) } ?: problem("$at: open needs a route")
            else -> problem("$at: unknown action")
        }
        else -> problem("$at must be an action")
    }

    private fun args(raw: Any?, at: String): Map<String, Prop.Value> {
        if (raw == null) return emptyMap()
        val m = raw as? Map<*, *> ?: return problem("$at: arguments must be an object").let { emptyMap() }
        return m.entries.mapNotNull { (k, v) ->
            val key = (k as? String)?.takeIf(NAME::matches) ?: return@mapNotNull problem("$at: invalid argument name '$k'")
            value(v, "$at.$key")?.let { key to it }
        }.toMap()
    }

    private fun padding(raw: Any?, at: String): Prop.Padding? {
        if (raw is Number) return raw.toDouble().let { Prop.Padding(it, it, it, it) }
        val m = raw as? Map<*, *> ?: return problem("$at must be a number or an object")
        fun side(vararg keys: String): Double = keys.firstNotNullOfOrNull { (m[it] as? Number)?.toDouble() } ?: 0.0
        (m.keys - setOf("horizontal", "vertical", "start", "top", "end", "bottom")).forEach { problem("$at: unknown side '$it'") }
        return Prop.Padding(side("start", "horizontal"), side("top", "vertical"), side("end", "horizontal"), side("bottom", "vertical"))
    }

    private fun choice(kind: Kind, raw: Any?, at: String): Prop.Choice? {
        val s = raw as? String
        val allowed = CHOICES.getValue(kind)
        return if (s != null && s in allowed) Prop.Choice(s) else problem("$at must be one of ${allowed.joinToString()}")
    }

    private fun button(raw: Any?, at: String): Prop.DialogButton? {
        val m = raw as? Map<*, *> ?: return problem("$at must be an object with text and onClick")
        val text = text(m["text"], "$at.text") ?: return null
        return Prop.DialogButton(text, m["onClick"]?.let { action(it, "$at.onClick") })
    }

    private fun rules(raw: Any?, at: String): Prop.Rules? {
        val m = raw as? Map<*, *> ?: return problem("$at must be an object")
        (m.keys - setOf("required", "minLength", "maxLength", "pattern", "min", "max", "message")).forEach { problem("$at: unknown rule '$it'") }
        val pattern = (m["pattern"] as? String)?.let { p ->
            if (p.length > 200) problem("$at: pattern longer than 200 characters")
            else runCatching { Regex(p) }.getOrElse { problem("$at: invalid pattern") }
        }
        return Prop.Rules(
            m["required"] == true, (m["minLength"] as? Number)?.toInt(), (m["maxLength"] as? Number)?.toInt(), pattern,
            (m["min"] as? Number)?.toDouble(), (m["max"] as? Number)?.toDouble(), m["message"]?.let { text(it, "$at.message") },
        )
    }

    private fun asset(raw: Any?, at: String): Prop? {
        val s = raw as? String ?: return problem("$at must be @asset:path or an expression")
        if (s.startsWith(ASSET)) {
            val path = s.removePrefix(ASSET)
            if (path !in files) problem("$at: asset '$path' is not in the package")
            return Prop.Value(path, null)
        }
        return value(s, at)
    }

    private inline fun <T> compile(at: String, block: () -> T): T? = try { block() } catch (e: ExprException) { problem("$at: ${e.message}") }

    private fun problem(message: String): Nothing? { problems += message; return null }

    enum class Kind { TEXT, VALUE, BINDING, ACTION, NUMBER, PADDING, STYLE, ALIGN, ARRANGE, SIZE, KEYBOARD, SCALE, SHAPE, BUTTON, RULES, ASSET }

    class Spec(val container: Boolean, val props: Map<String, Kind>, val required: Set<String> = emptySet())

    companion object {
        const val MAX_NODES = 2000
        const val MAX_DEPTH = 32
        const val LOCALE = "@locale:"
        const val ASSET = "@asset:"
        private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")
        private val ID = Regex("[A-Za-z_][A-Za-z0-9_-]{0,63}")
        private val BINDABLE = setOf("state", "settings")
        private val STRUCTURE = setOf("type", "children", "item", "empty", "id")
        val LISTS = setOf("LazyColumn", "LazyGrid")

        private val COMMON = mapOf(
            "visible" to Kind.VALUE, "padding" to Kind.PADDING, "width" to Kind.SIZE, "height" to Kind.SIZE,
            "weight" to Kind.NUMBER, "align" to Kind.ALIGN,
        )

        val CHOICES: Map<Kind, Set<String>> = mapOf(
            Kind.STYLE to setOf("title", "headline", "body", "label", "caption", "primary", "secondary", "compact", "text", "linear", "circular", "muted", "error", "accent", "ok", "warn"),
            Kind.ALIGN to setOf("start", "center", "end"),
            Kind.ARRANGE to setOf("start", "center", "end", "spaceBetween", "spaceAround"),
            Kind.SIZE to setOf("fill", "wrap"),
            Kind.KEYBOARD to setOf("text", "number", "email", "password", "uri"),
            Kind.SCALE to setOf("fit", "crop", "fill"),
            Kind.SHAPE to setOf("capsule", "wide"),
        )

        private fun spec(container: Boolean, required: Set<String> = emptySet(), vararg props: Pair<String, Kind>) = Spec(container, props.toMap(), required)

        val SPECS: Map<String, Spec> = mapOf(
            "Screen" to spec(true, emptySet(), "title" to Kind.TEXT, "onOpen" to Kind.ACTION, "scroll" to Kind.VALUE, "spacing" to Kind.NUMBER),
            "Column" to spec(true, emptySet(), "spacing" to Kind.NUMBER, "arrangement" to Kind.ARRANGE),
            "Row" to spec(true, emptySet(), "spacing" to Kind.NUMBER, "arrangement" to Kind.ARRANGE, "scroll" to Kind.VALUE),
            "Box" to spec(true, emptySet(), "contentAlign" to Kind.ALIGN),
            "Card" to spec(true, emptySet(), "onClick" to Kind.ACTION, "spacing" to Kind.NUMBER),
            "Text" to spec(false, setOf("text"), "text" to Kind.TEXT, "style" to Kind.STYLE, "color" to Kind.STYLE, "maxLines" to Kind.NUMBER),
            "Button" to spec(false, setOf("text"), "text" to Kind.TEXT, "onClick" to Kind.ACTION, "enabled" to Kind.VALUE, "style" to Kind.STYLE, "icon" to Kind.TEXT),
            "Icon" to spec(false, setOf("name"), "name" to Kind.TEXT, "size" to Kind.NUMBER, "color" to Kind.STYLE, "description" to Kind.TEXT),
            "Image" to spec(false, setOf("src"), "src" to Kind.ASSET, "size" to Kind.NUMBER, "scale" to Kind.SCALE, "shape" to Kind.SHAPE, "description" to Kind.TEXT),
            "Chip" to spec(false, setOf("text"), "text" to Kind.TEXT, "selected" to Kind.VALUE, "tone" to Kind.VALUE, "onClick" to Kind.ACTION, "enabled" to Kind.VALUE),
            "Tile" to spec(
                false, setOf("title"), "title" to Kind.TEXT, "image" to Kind.ASSET, "wide" to Kind.ASSET, "shape" to Kind.SHAPE, "subtitle" to Kind.TEXT,
                "badge" to Kind.TEXT, "badgeTone" to Kind.VALUE, "corner" to Kind.TEXT, "onClick" to Kind.ACTION,
            ),
            "TextField" to spec(
                false, setOf("value"), "value" to Kind.BINDING, "label" to Kind.TEXT, "placeholder" to Kind.TEXT,
                "onChange" to Kind.ACTION, "onSubmit" to Kind.ACTION, "validate" to Kind.RULES, "keyboard" to Kind.KEYBOARD,
                "singleLine" to Kind.VALUE, "enabled" to Kind.VALUE,
            ),
            "Checkbox" to spec(false, setOf("checked"), "checked" to Kind.BINDING, "label" to Kind.TEXT, "onChange" to Kind.ACTION, "enabled" to Kind.VALUE),
            "Switch" to spec(false, setOf("checked"), "checked" to Kind.BINDING, "label" to Kind.TEXT, "summary" to Kind.TEXT, "onChange" to Kind.ACTION, "enabled" to Kind.VALUE),
            "Slider" to spec(false, setOf("value"), "value" to Kind.BINDING, "label" to Kind.TEXT, "min" to Kind.NUMBER, "max" to Kind.NUMBER, "steps" to Kind.NUMBER, "onChange" to Kind.ACTION, "enabled" to Kind.VALUE),
            "Dropdown" to spec(
                false, setOf("selected", "options"), "selected" to Kind.BINDING, "options" to Kind.VALUE, "label" to Kind.TEXT, "icon" to Kind.TEXT,
                "onChange" to Kind.ACTION, "enabled" to Kind.VALUE,
            ),
            "Header" to spec(
                true, setOf("title", "query"), "title" to Kind.TEXT, "count" to Kind.TEXT, "query" to Kind.BINDING, "placeholder" to Kind.TEXT,
                "onQuery" to Kind.ACTION, "display" to Kind.VALUE,
            ),
            "Group" to spec(true, emptySet(), "title" to Kind.TEXT, "detail" to Kind.TEXT),
            "Setting" to spec(true, setOf("title"), "title" to Kind.TEXT, "summary" to Kind.TEXT, "stacked" to Kind.VALUE),
            "Check" to spec(true, setOf("state", "title"), "state" to Kind.VALUE, "title" to Kind.TEXT, "detail" to Kind.TEXT, "divider" to Kind.VALUE),
            "Readiness" to spec(
                true, setOf("passing", "total", "open"), "passing" to Kind.VALUE, "total" to Kind.VALUE, "line" to Kind.TEXT, "title" to Kind.TEXT,
                "ready" to Kind.VALUE, "open" to Kind.BINDING,
            ),
            "Choice" to spec(
                false, setOf("label"), "label" to Kind.TEXT, "status" to Kind.TEXT, "selected" to Kind.VALUE, "enabled" to Kind.VALUE,
                "onClick" to Kind.ACTION, "copy" to Kind.TEXT,
            ),
            "LazyColumn" to spec(false, setOf("items"), "items" to Kind.VALUE, "key" to Kind.TEXT, "spacing" to Kind.NUMBER, "resetOn" to Kind.VALUE),
            "LazyGrid" to spec(false, setOf("items"), "items" to Kind.VALUE, "key" to Kind.TEXT, "spacing" to Kind.NUMBER, "minWidth" to Kind.NUMBER, "resetOn" to Kind.VALUE),
            "Spacer" to spec(false, emptySet(), "size" to Kind.NUMBER),
            "Divider" to spec(false),
            "Dialog" to spec(true, setOf("visible"), "title" to Kind.TEXT, "text" to Kind.TEXT, "confirm" to Kind.BUTTON, "dismiss" to Kind.BUTTON, "onDismiss" to Kind.ACTION, "wide" to Kind.VALUE),
            "ProgressIndicator" to spec(false, emptySet(), "progress" to Kind.VALUE, "style" to Kind.STYLE),
            "Qr" to spec(false, setOf("value"), "value" to Kind.TEXT, "size" to Kind.NUMBER, "description" to Kind.TEXT),
        )
    }
}
