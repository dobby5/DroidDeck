package com.droiddeck.plugin

/**
 * One running instance of a plugin. The host creates a new instance each time the plugin turns on and drops it after
 * [stop]; nothing an old instance registers or reports reaches the next one.
 */
interface DroidDeckPlugin {
    /**
     * Prepares the instance before [register], off the main thread if it wants: an add-on loads its scripts here. A
     * failure leaves the plugin off with the error shown.
     */
    suspend fun load(host: PluginHost) {}

    /**
     * Registers pages, settings and providers, and starts work in [PluginHost.scope]. Runs on the main thread. The
     * host shows the registrations together once all of them are valid, and undoes all of them if this throws.
     */
    fun register(host: PluginHost)

    /**
     * Stops what the plugin runs: pause interruptible work, stop services, unregister callbacks. The host calls it
     * after every [PluginWork] ticket has ended, then runs [PluginHost.onStop] actions, removes the registrations and
     * cancels [PluginHost.scope]. An exception leaves the plugin off with the error shown.
     */
    suspend fun stop() {}
}
