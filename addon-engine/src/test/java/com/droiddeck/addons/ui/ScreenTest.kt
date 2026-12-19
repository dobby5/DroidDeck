package com.droiddeck.addons.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenTest {
    private class MapScope(val roots: Map<String, Any?>) : Scope {
        override fun root(name: String) = roots[name]
        override fun call(name: String, args: List<Any?>): Result<Any?>? =
            if (name == "t") Result.success("<${args.joinToString()}>") else null
    }

    private val scope = MapScope(mapOf("state" to mapOf("count" to 3L, "items" to listOf(mapOf("name" to "a"), mapOf("name" to "b")), "name" to "Deck")))

    private fun eval(text: String) = Expr.parse(text).eval(scope)

    @Test fun expressionsEvaluate() {
        assertEquals(true, eval("state.count > 2 && len(state.items) == 2"))
        assertEquals("b", eval("state.items[1].name"))
        assertEquals(4L, eval("state.count + 1"))
        assertEquals("Deck!", eval("state.name + '!'"))
        assertEquals("many", eval("state.count > 1 ? 'many' : 'one'"))
        assertNull(eval("state.missing.deeper"))
        assertEquals(1.5, eval("3 / 2"))
        assertEquals(false, eval("!state.count"))
        assertEquals("<x, 3>", eval("t('x', state.count)"))
    }

    @Test fun templatesMixTextAndValues() {
        assertEquals("Hello Deck, 3 items", Template.parse("Hello \${state.name}, \${state.count} items").eval(scope))
        assertEquals(3L, Template.parse("\${state.count}").eval(scope))
        assertEquals("costs \$5", Template.parse("costs \$\$5").eval(scope))
    }

    @Test fun badExpressionsAreRejected() {
        for (bad in listOf("state.", "1 +", "foo(1)", "state[0", "'open")) {
            try { Expr.parse(bad); fail("accepted '$bad'") } catch (e: ExprException) { }
        }
    }

    private val parser = ScreenParser(files = setOf("ui/main.json", "ui/detail.json", "assets/icon.png"), localeKeys = setOf("title", "run"))

    @Test fun aScreenWithEveryNodeTypeParses() {
        val screen = parser.parse("ui/main.json", """
            {"type": "Screen", "title": "@locale:title", "onOpen": "loaded", "children": [
              {"type": "Column", "padding": 16, "spacing": 8, "children": [
                {"type": "Text", "text": "Hi ${'$'}{state.name}", "style": "title"},
                {"type": "Row", "children": [{"type": "Icon", "name": "star"}, {"type": "Image", "src": "@asset:assets/icon.png", "size": 48}]},
                {"type": "Card", "onClick": {"navigate": "ui/detail.json", "params": {"id": "state.count"}}, "children": [{"type": "Text", "text": "x"}]},
                {"type": "Box", "children": [{"type": "Spacer", "size": 4}, {"type": "Divider"}]},
                {"type": "Button", "text": "@locale:run", "onClick": ["run", {"set": "state.busy", "value": true}], "enabled": "!state.busy"},
                {"type": "TextField", "value": "state.name", "label": "Name", "validate": {"required": true, "maxLength": 20, "pattern": "^[A-Za-z]+${'$'}"}},
                {"type": "Checkbox", "checked": "state.done", "label": "Done"},
                {"type": "Switch", "checked": "settings.enabled", "label": "On"},
                {"type": "Slider", "value": "state.volume", "min": 0, "max": 10, "steps": 9},
                {"type": "Dropdown", "selected": "state.mode", "options": [{"value": "a", "label": "A"}]},
                {"type": "LazyColumn", "items": "state.items", "key": "name", "item": {"type": "Text", "text": "${'$'}{item.name}"}, "empty": {"type": "Text", "text": "none"}},
                {"type": "ProgressIndicator", "progress": "state.count / 10", "style": "linear"},
                {"type": "Dialog", "visible": "state.ask", "title": "Sure?", "confirm": {"text": "Yes", "onClick": "confirm"}, "dismiss": {"text": "No", "onClick": {"set": "state.ask", "value": false}}}
              ]}
            ]}
        """)
        val column = screen.root.children.single()
        assertEquals(13, column.children.size)
        val button = column.children[4]
        assertTrue((button.prop<Prop.Act>("onClick")!!.action as Action.Sequence).actions.size == 2)
    }

    @Test fun mistakesInScreensAreAllReported() {
        val e = try {
            parser.parse("ui/main.json", """
                {"type": "Screen", "children": [
                  {"type": "Blink"},
                  {"type": "Text", "text": "@locale:nope", "colour": "red"},
                  {"type": "Button", "text": "x", "onClick": {"navigate": "ui/missing.json"}},
                  {"type": "TextField", "value": "params.id"},
                  {"type": "Image", "src": "@asset:assets/missing.png"},
                  {"type": "Text", "text": "${'$'}{1 +}"},
                  {"type": "Text", "text": "x", "children": []}
                ]}
            """)
            fail("accepted a broken screen"); return
        } catch (e: ScreenException) { e }
        listOf("unknown node type 'Blink'", "missing locale key 'nope'", "unknown property 'colour'", "ui/missing.json", "state. or settings.", "assets/missing.png", "unexpected end", "cannot have children")
            .forEach { want -> assertTrue("missing '$want' in ${e.problems}", e.problems.any { want in it }) }
    }

    @Test fun theRootMustBeAScreen() {
        try { parser.parse("ui/main.json", """{"type": "Column"}"""); fail() } catch (e: ScreenException) { assertTrue(e.problems.any { "root" in it }) }
    }
}
