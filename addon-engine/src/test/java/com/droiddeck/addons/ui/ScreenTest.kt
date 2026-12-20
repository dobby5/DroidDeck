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
        for (bad in listOf("state.", "1 +", "foo(1)", "state[0", "'open", "background", "state.run == open")) {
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

    @Test fun theLauncherStyledNodesParse() {
        val screen = parser.parse("ui/main.json", """
            {"type": "Screen", "children": [
              {"type": "Header", "title": "@locale:title", "count": "${'$'}{state.count}", "query": "state.query", "onQuery": "search", "children": [
                {"type": "Button", "text": "@locale:run", "style": "compact", "onClick": "run"}
              ]},
              {"type": "Row", "scroll": true, "children": [
                {"type": "Chip", "text": "All", "selected": "state.count == 3", "onClick": {"set": "state.filter", "value": "'all'"}},
                {"type": "Chip", "text": "Ready", "tone": "'ok'"}
              ]},
              {"type": "LazyGrid", "items": "state.items", "key": "name", "minWidth": 120,
               "item": {"type": "Tile", "title": "${'$'}{item.name}", "image": "item.cover", "shape": "capsule", "badge": "new", "badgeTone": "item.tone", "onClick": {"call": "open", "args": {"id": "item.name"}}},
               "empty": {"type": "Text", "text": "none"}},
              {"type": "Readiness", "passing": 1, "total": 2, "open": "state.open", "children": [
                {"type": "Check", "state": "'done'", "title": "Installed", "children": [{"type": "Button", "text": "Play", "style": "compact", "onClick": "play"}]}
              ]},
              {"type": "Group", "title": "Files", "children": [
                {"type": "Setting", "title": "From", "summary": "Steam", "children": [
                  {"type": "Choice", "label": "/storage/games", "selected": true, "copy": "/storage/games", "onClick": "pick"}
                ]}
              ]}
            ]}
        """)
        assertEquals(listOf("Header", "Row", "LazyGrid", "Readiness", "Group"), screen.root.children.map { it.type })
        assertEquals("Tile", screen.root.children[2].item!!.type)
    }

    @Test fun theLauncherStyledNodesCheckTheirProperties() {
        val e = try {
            parser.parse("ui/main.json", """
                {"type": "Screen", "children": [
                  {"type": "Tile", "title": "x", "shape": "round"},
                  {"type": "Readiness", "passing": 0, "total": 1, "open": "params.open"},
                  {"type": "Check", "title": "x"},
                  {"type": "LazyGrid", "items": "state.items"},
                  {"type": "Chip", "text": "x", "item": {"type": "Text", "text": "y"}}
                ]}
            """)
            fail("accepted a broken screen"); return
        } catch (e: ScreenException) { e }
        listOf("capsule, wide", "state. or settings.", "missing 'state'", "needs an item template", "only LazyColumn and LazyGrid")
            .forEach { want -> assertTrue("missing '$want' in ${e.problems}", e.problems.any { want in it }) }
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
