package com.droiddeck.addons.format

/**
 * Every permission an add-on may ask for. [Level.DANGEROUS] permissions are listed apart when the user grants them;
 * [Level.PRIVILEGED] ones also require a package signed by a key the trust store marks as privileged.
 */
object Permissions {
    enum class Level { NORMAL, DANGEROUS, PRIVILEGED }

    class Permission(val name: String, val level: Level, val summary: String)

    val all: List<Permission> = listOf(
        Permission("notifications", Level.NORMAL, "Show notifications"),
        Permission("network", Level.DANGEROUS, "Connect to the hosts listed in the manifest"),
        Permission("downloads", Level.DANGEROUS, "Download files through the shared download queue"),
        Permission("packages.query", Level.NORMAL, "See which Android apps are installed"),
        Permission("packages.launch", Level.NORMAL, "Open Android apps"),
        Permission("packages.install", Level.DANGEROUS, "Install and uninstall Android apps, each after a confirmation"),
        Permission("folders", Level.DANGEROUS, "Read and write folders the user picks"),
        Permission("files.share", Level.DANGEROUS, "Share files from picked folders with other apps"),
        Permission("media.playback", Level.NORMAL, "Play audio through the launcher's player"),
        Permission("library.read", Level.DANGEROUS, "Read the game library"),
        Permission("library.manage", Level.DANGEROUS, "Install and uninstall store games"),
        Permission("library.entries", Level.NORMAL, "Add entries to the game library"),
        Permission("session.mounts", Level.DANGEROUS, "Make picked folders visible inside game sessions"),
        Permission("session.run", Level.DANGEROUS, "Start programs in a game session"),
        Permission("desktop.packages", Level.DANGEROUS, "Install and remove programs in the Linux runtime"),
        Permission("background.service", Level.DANGEROUS, "Keep working in the background with a notification"),
        Permission("web.view", Level.NORMAL, "Show web pages from the add-on or its hosts"),
        Permission("process.native", Level.PRIVILEGED, "Run native programs shipped with the add-on"),
    )

    private val byName = all.associateBy { it.name }

    fun get(name: String): Permission? = byName[name]

    fun known(name: String) = name in byName
}
