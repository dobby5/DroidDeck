package com.droiddeck.launcher.addons

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.droiddeck.addons.runtime.AddonContext
import com.droiddeck.addons.runtime.Capability
import com.droiddeck.addons.runtime.HostCall
import com.droiddeck.launcher.plugins.HostEvents
import com.droiddeck.launcher.runtime.LinuxRuntime
import java.util.concurrent.atomic.AtomicReference

/**
 * `app.launcher`: what the `app.foreground` and `app.session` events report, read now, whether the Linux runtime is
 * set up, and whether the device is on Wi-Fi or Ethernet. Once an add-on asked for `wifi()`, each change arrives as
 * `launcher.network` with `{ wifi }`.
 */
internal class LauncherCapability(
    private val context: Context,
    private val foreground: () -> Boolean = { HostEvents.foreground.value },
    private val session: () -> Boolean = { HostEvents.session.value },
    private val runtime: () -> Boolean = { LinuxRuntime.isInstalled(context) },
    private val watch: (Context, (Boolean) -> Unit) -> (() -> Unit) = ::watchWifi,
) : Capability {
    override val name = "launcher"
    override val events = setOf("network")

    override fun functions(addon: AddonContext): Map<String, HostCall> {
        val wifi = AtomicReference<Boolean?>()
        val unwatch = AtomicReference<(() -> Unit)?>()
        addon.onStop { unwatch.getAndSet(null)?.invoke() }
        return mapOf(
            "foreground" to HostCall.Now { foreground() },
            "session" to HostCall.Now { session() },
            "runtime" to HostCall.Now { runtime() },
            "wifi" to HostCall.Now {
                if (unwatch.get() == null) {
                    wifi.set(onWifi(context))
                    val stop = watch(context) { now ->
                        if (wifi.getAndSet(now) != now && addon.active) addon.deliver(NETWORK, mapOf("wifi" to now))
                    }
                    if (!unwatch.compareAndSet(null, stop)) stop()
                }
                wifi.get() ?: onWifi(context)
            },
        )
    }

    companion object {
        const val NETWORK = "launcher.network"

        private fun wifi(caps: NetworkCapabilities) =
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)

        fun onWifi(context: Context): Boolean {
            val c = context.getSystemService(ConnectivityManager::class.java) ?: return false
            return c.activeNetwork?.let(c::getNetworkCapabilities)?.let(::wifi) ?: false
        }

        private fun watchWifi(context: Context, changed: (Boolean) -> Unit): () -> Unit {
            val c = context.getSystemService(ConnectivityManager::class.java) ?: return {}
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = changed(wifi(caps))
                override fun onLost(network: Network) = changed(false)
            }
            if (runCatching { c.registerDefaultNetworkCallback(callback) }.isFailure) return {}
            return { runCatching { c.unregisterNetworkCallback(callback) } }
        }
    }
}
