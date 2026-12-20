class Ports(val sync: Int, val discovery: Int)

/** What the add-on sets in config.xml before each start. */
object Config {
    const val GUI_USER = "droiddeck"
    private const val RELAYS = "dynamic+https://relays.syncthing.net/endpoint"

    fun apiKey(xml: String): String? =
        Xml.parse(xml).root.child("gui")?.child("apikey")?.text()?.trim()?.ifEmpty { null }

    /**
     * Serves the GUI on [socket] only, listens on [ports], turns off reporting and upgrades, makes [folderRoot] the
     * place for new folders, and pauses every folder [allows] refuses, and with [pauseDevices] every device.
     */
    fun apply(xml: String, ports: Ports, socket: String, folderRoot: String, pauseDevices: Boolean, allows: (String) -> Boolean): String {
        val doc = Xml.parse(xml)
        val root = doc.root
        val gui = root.childOrNew("gui")
        gui.attributes["tls"] = "false"
        gui.set("address", socket)
        gui.set("unixSocketPermissions", "600")
        val options = root.childOrNew("options")
        options.setList("listenAddress", listOf("tcp://:${ports.sync}", "quic://:${ports.sync}", RELAYS))
        options.set("localAnnouncePort", ports.discovery.toString())
        options.set("urAccepted", "-1")
        options.set("crashReportingEnabled", "false")
        options.set("autoUpgradeIntervalH", "0")
        options.set("startBrowser", "false")
        root.childOrNew("defaults").childOrNew("folder").attributes["path"] = folderRoot
        for (folder in root.elements("folder")) {
            if (!allows(folder.attributes["path"] ?: "")) folder.set("paused", "true")
        }
        if (pauseDevices) for (device in root.elements("device")) device.set("paused", "true")
        return Xml.write(doc)
    }
}
