package com.android.messaging.nostr

import com.android.messaging.nostr.core.Event
import java.util.concurrent.ConcurrentHashMap

/** The message database's delivery tables, in memory, for tests that don't need Android. */
internal class MemoryStore :
    InboxStore,
    OutboxStore,
    StateStore {
    val wraps = ConcurrentHashMap<String, Event>()
    val syncs = ConcurrentHashMap<String, RelaySync>()
    val state = ConcurrentHashMap<String, String>()
    private val queue = LinkedHashMap<String, OutgoingWrap>()

    override fun keepWrap(wrap: Event) {
        wraps[wrap.id] = wrap
    }

    override fun relaySync(url: String) = syncs[url]

    override fun saveRelaySync(url: String, sync: RelaySync) {
        syncs[url] = sync
    }

    override fun addOutgoing(wraps: List<OutgoingWrap>) = synchronized(queue) {
        wraps.forEach { queue[it.event.id] = it }
    }

    override fun outgoing(rumorId: String?) = synchronized(queue) {
        queue.values.filter { rumorId == null || it.rumorId == rumorId }
    }

    override fun releaseOutgoing(wrapId: String) = synchronized(queue) {
        queue.computeIfPresent(wrapId) { _, wrap -> wrap.copy(isReleased = true) }
        Unit
    }

    override fun removeOutgoing(wrapId: String) = synchronized(queue) {
        queue.remove(wrapId)
        Unit
    }

    override fun readState(key: String) = state[key]

    override fun writeState(key: String, value: String) {
        state[key] = value
    }
}
