import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigTest {
    private val outsideOnly = { path: String -> path != OUTSIDE }

    @Test
    fun xmlIsWrittenBackAsItWasRead() {
        val source = """<?xml version="1.0" encoding="UTF-8"?>
<!-- top -->
<a x="1 &amp; 2" y='q"uote'><b>t &lt;3 &#x41;&#66;</b><c/><![CDATA[raw <x>]]><!-- in --></a>
"""
        val doc = Xml.parse(source)
        assertEquals("1 & 2", doc.root.attributes["x"])
        assertEquals("q\"uote", doc.root.attributes["y"])
        assertEquals("t <3 AB", doc.root.child("b")!!.text())
        assertEquals(
            """<?xml version="1.0" encoding="UTF-8"?>
<!-- top -->
<a x="1 &amp; 2" y="q&quot;uote"><b>t &lt;3 AB</b><c></c>raw &lt;x&gt;<!-- in --></a>
""",
            Xml.write(doc),
        )
        assertEquals(Xml.write(doc), Xml.write(Xml.parse(Xml.write(doc))))
    }

    @Test
    fun brokenXmlIsRefused() {
        for (bad in listOf("", "<a>", "<a></b>", "<a x=1></a>", "<a>&nope;</a>", "text<a/>", "<a/><b/>")) {
            assertFailsWith<XmlError>(bad) { Xml.parse(bad) }
        }
    }

    @Test
    fun theApiKeyComesFromTheGui() {
        assertEquals("ABCDEFGHIJKLMNOP1234", Config.apiKey(GENERATED))
        assertNull(Config.apiKey("<configuration><gui><apikey> </apikey></gui></configuration>"))
    }

    @Test
    fun applyServesTheGuiOnTheSocketAndPausesWhatItMust() {
        val xml = Config.apply(GENERATED, Ports(22101, 21128), "/home/gui.sock", "/sync", pauseDevices = false, allows = outsideOnly)
        val root = Xml.parse(xml).root
        val gui = root.child("gui")!!
        assertEquals("false", gui.attributes["tls"])
        assertEquals(listOf("/home/gui.sock"), gui.elements("address").map { it.text() })
        assertEquals("600", gui.child("unixSocketPermissions")!!.text())
        assertEquals("ABCDEFGHIJKLMNOP1234", gui.child("apikey")!!.text())
        val options = root.child("options")!!
        assertEquals(
            listOf("tcp://:22101", "quic://:22101", "dynamic+https://relays.syncthing.net/endpoint"),
            options.elements("listenAddress").map { it.text() },
        )
        assertEquals("21128", options.child("localAnnouncePort")!!.text())
        assertEquals("-1", options.child("urAccepted")!!.text())
        assertEquals("0", options.child("autoUpgradeIntervalH")!!.text())
        assertEquals("/sync", root.child("defaults")!!.child("folder")!!.attributes["path"])
        val folders = root.elements("folder").associate { (it.attributes["id"] ?: "") to it.child("paused")!!.text() }
        assertEquals(mapOf("inside" to "false", "outside" to "true"), folders)
        assertEquals("false", root.child("device")!!.child("paused")!!.text())
        assertTrue(xml.contains("<!-- the web UI -->"))

        val paused = Config.apply(xml, Ports(22101, 21128), "/home/gui.sock", "/sync", pauseDevices = true, allows = outsideOnly)
        assertEquals("true", Xml.parse(paused).root.child("device")!!.child("paused")!!.text())
        assertEquals(xml, Config.apply(xml, Ports(22101, 21128), "/home/gui.sock", "/sync", pauseDevices = false, allows = outsideOnly))
    }

    @Test
    fun applyAddsWhatAnEmptyConfigLacks() {
        val root = Xml.parse(Config.apply("<configuration/>", Ports(1, 2), "/s", "/r", false) { true }).root
        assertEquals("/s", root.child("gui")!!.child("address")!!.text())
        assertEquals("2", root.child("options")!!.child("localAnnouncePort")!!.text())
        assertEquals("/r", root.child("defaults")!!.child("folder")!!.attributes["path"])
        assertFalse(root.elements("folder").isNotEmpty())
    }
}
