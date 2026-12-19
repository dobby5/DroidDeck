package com.droiddeck.launcher.ui

import com.droiddeck.launcher.R
import com.droiddeck.plugin.PluginText
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsMapTest {
    private val catalog get() = SettingsIndex.catalog(com.droiddeck.launcher.plugins.BundledPlugins.descriptors)

    private val sections get() = SettingsSection.core +
        com.droiddeck.launcher.plugins.BundledPlugins.descriptors.mapNotNull { d -> d.settings?.let { SettingsSection(it.key, it.title, d.id) } }

    private val resources = listOf(File("src/main/res/values")) +
        File("../plugins").listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }.map { File(it, "src/main/res/values") }

    private val rClasses: List<Class<*>> = listOf(R.string::class.java) +
        File("../plugins").listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }
            .map { Class.forName("com.droiddeck.plugins.${it.name}.R\$string") }

    private val strings: Map<String, String> by lazy {
        resources.flatMap { dir -> dir.listFiles { f -> f.extension == "xml" }.orEmpty().toList() }.flatMap { file ->
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            (0 until nodes.length).map { i ->
                val n = nodes.item(i)
                n.attributes.getNamedItem("name").nodeValue to n.textContent.replace("\\'", "'").replace("\\\"", "\"")
            }
        }.toMap()
    }

    private val names: Map<Int, String> by lazy {
        rClasses.flatMap { it.fields.toList() }.associate { it.getInt(null) to it.name }
    }

    private fun text(id: Int): String = strings.getValue(names.getValue(id))

    // The core and the compiled plugins name everything with resources; installed add-ons are not part of the map.
    private fun id(t: PluginText): Int = (t as PluginText.Resource).id

    private fun text(t: PluginText): String = text(id(t))

    // No plugin is installed here, so a plugin's tab takes its title from the bundled catalog.
    private fun within(e: SettingsEntry): PluginText? =
        e.tab?.let { t -> com.droiddeck.launcher.plugins.BundledPlugins.descriptors.flatMap { it.tabs }.firstOrNull { it.route == t }?.title }
            ?: e.within

    private fun render(): String = buildString {
        appendLine("# Where settings live")
        appendLine()
        appendLine("Generated from `SettingsIndex.kt` by `SettingsMapTest`. Run `UPDATE_SETTINGS_MAP=1 ./gradlew :app:testDebugUnitTest --tests '*SettingsMapTest*'` after changing the index.")
        appendLine()
        appendLine("Links of the form `droiddeck://settings/<section>` open a Settings section directly.")
        appendLine()
        catalog.groupBy { it.place }.forEach { (place, entries) ->
            appendLine("## ${text(place.title)}")
            appendLine()
            appendLine("| Setting | Where | Also matches |")
            appendLine("| --- | --- | --- |")
            entries.forEach { e ->
                val where = listOfNotNull(text(place.title), within(e)?.let(::text)).joinToString(" › ") +
                    (e.section?.let { " (`droiddeck://settings/${it.key}`)" } ?: "")
                appendLine("| ${text(e.title)} | $where | ${e.words.joinToString(", ")} |")
            }
            appendLine()
        }
    }

    @Test
    fun everyIndexedStringExists() {
        catalog.forEach { e ->
            listOfNotNull(e.title, within(e)).map(::id).forEach { id -> assertTrue("missing string $id", names[id] in strings) }
        }
        sections.forEach { assertTrue(names[id(it.title)] in strings) }
    }

    @Test
    fun docsMatchIndex() {
        val doc = File("../docs/settings-map.md")
        val now = render()
        if (System.getenv("UPDATE_SETTINGS_MAP") == "1") doc.writeText(now)
        assertEquals("docs/settings-map.md is stale; regenerate it", now, doc.readText().replace("\r\n", "\n"))
    }

    @Test
    fun sectionKeysRoundTrip() {
        SettingsSection.core.forEach { assertEquals(it, SettingsSection.known(it.key)) }
        assertEquals("section keys must be unique", sections.size, sections.map { it.key }.toSet().size)
    }
}
