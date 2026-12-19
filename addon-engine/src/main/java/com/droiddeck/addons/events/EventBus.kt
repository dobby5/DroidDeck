package com.droiddeck.addons.events

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Host events (`app.foreground`, `app.session`, `addon.enabled`, …) and add-on events, which carry their sender's ID:
 * `<sender>:<name>`. Each subscription belongs to an owner, so ending an add-on drops all of its subscriptions at once.
 * Handlers run on the publishing thread and must hand work to their own add-on's thread.
 */
class EventBus {
    class Event(val name: String, val sender: String?, val payload: Any?)

    private class Subscription(val owner: String, val name: String, val handler: (Event) -> Unit)

    private val subscriptions = CopyOnWriteArrayList<Subscription>()

    fun subscribe(owner: String, name: String, handler: (Event) -> Unit): () -> Unit {
        val s = Subscription(owner, name, handler)
        subscriptions += s
        return { subscriptions.remove(s) }
    }

    fun publish(event: Event) {
        for (s in subscriptions) if (s.name == event.name) runCatching { s.handler(event) }
    }

    fun publish(name: String, payload: Any? = null, sender: String? = null) = publish(Event(name, sender, payload))

    fun removeOwner(owner: String) {
        subscriptions.removeAll { it.owner == owner }
    }

    fun count(owner: String) = subscriptions.count { it.owner == owner }

    companion object {
        const val FOREGROUND = "app.foreground"
        const val SESSION = "app.session"
        const val ENABLED = "addon.enabled"
        const val DISABLED = "addon.disabled"
        const val SETTINGS = "settings.changed"
        const val STORAGE = "storage.changed"
        val HOST = setOf(FOREGROUND, SESSION, ENABLED, DISABLED, SETTINGS, STORAGE)
    }
}
