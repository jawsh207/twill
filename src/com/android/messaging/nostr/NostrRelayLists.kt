package com.android.messaging.nostr

import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.Filter
import com.android.messaging.nostr.core.Kind
import com.android.messaging.nostr.core.normalizeRelay
import com.android.messaging.nostr.core.values
import com.android.messaging.nostr.net.RelayPool
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/** Where someone receives private messages (NIP-17, kind 10050). */
internal sealed interface MessageRelays {
    data class Listed(
        val urls: List<String>,
    ) : MessageRelays

    /** They publish no list: their app isn't set up for private messages. */
    data object NotListed : MessageRelays

    /** Too few relays answered to say. */
    data object Unknown : MessageRelays
}

/** Remembers small facts between runs; the message database's `state` table. */
internal interface StateStore {
    fun readState(key: String): String?

    fun writeState(key: String, value: String)
}

/**
 * Finds the relays people receive messages on. Apps publish that list in different places, so
 * it's looked for on our own relays ([lookupRelays]) and then on the relays the person writes to
 * (their NIP-65 list). "They have none" and "couldn't find out" are kept apart, because NIP-17
 * says not to send in the first case, and sending has to wait in the second.
 */
internal class NostrRelayLists(
    private val pool: RelayPool,
    private val store: StateStore,
    private val lookupRelays: () -> List<String>,
    private val normalize: (String) -> String? = ::normalizeRelay,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Cached(
        val until: Long,
        val relays: MessageRelays,
    )

    private val cache = ConcurrentHashMap<String, Cached>()

    /** Relays already known for [pubKey], without asking anyone. */
    fun known(pubKey: String): List<String> = saved(pubKey)?.second.orEmpty()

    fun forgetAll() = cache.clear()

    /** Asks again for [pubKey]'s list next time, however recently that was done. */
    fun lookAgain(pubKey: String) {
        cache.remove(pubKey)
    }

    /** Where to send [pubKey]'s messages. Asked at most once an hour while the answer holds. */
    suspend fun messageRelaysOf(pubKey: String): MessageRelays {
        cache[pubKey]?.takeIf { clock() < it.until }?.let { return it.relays }
        val found = find(pubKey)
        found.newest?.let { save(pubKey, it) }
        val saved = saved(pubKey)?.second.orEmpty()
        val relays = when {
            saved.isNotEmpty() -> MessageRelays.Listed(saved)
            found.isCertain -> MessageRelays.NotListed
            else -> MessageRelays.Unknown
        }
        if (relays != MessageRelays.Unknown) {
            // Someone with no list may be setting up their app right now, and a list found while
            // some relays were down may be old: look again sooner.
            val isSettled = saved.isNotEmpty() && found.isCertain
            cache[pubKey] = Cached(clock() + if (isSettled) SETTLED_MS else LOOK_AGAIN_MS, relays)
        }
        return relays
    }

    /** The newest list found, and whether enough relays answered to trust there's no other. */
    internal class Found(
        val newest: Event?,
        val isCertain: Boolean,
        /** The relays the person writes to, where their list should be too. */
        val writeRelays: List<String>,
    )

    internal suspend fun find(pubKey: String): Found {
        val lookup = lookupRelays().toSet()
        val events = Collections.synchronizedList(ArrayList<Event>())
        val answered = ask(lookup, pubKey, listOf(Kind.DM_RELAYS, Kind.RELAYS), events)
        val writeRelays = newest(events, Kind.RELAYS)?.let(::writeRelays).orEmpty()
        val others = (writeRelays - lookup).toSet()
        val answeredThere = ask(others, pubKey, listOf(Kind.DM_RELAYS), events)
        val isCertain = answered.isNotEmpty() && answered.size * 2 >= lookup.size &&
            (others.isEmpty() || answeredThere.isNotEmpty())
        return Found(newest(events, Kind.DM_RELAYS), isCertain, writeRelays)
    }

    private suspend fun ask(
        relays: Set<String>,
        pubKey: String,
        kinds: List<Int>,
        into: MutableList<Event>,
    ): Set<String> {
        val filter = Filter(kinds = kinds, authors = listOf(pubKey))
        return pool.whileConnected {
            pool.query(relays, listOf(filter), TIMEOUT_MS) { event, _ ->
                if (event.pubkey == pubKey && event.kind in kinds) into += event
            }
        }
    }

    private fun newest(events: List<Event>, kind: Int): Event? = synchronized(events) {
        events.filter { it.kind == kind }.maxByOrNull { it.createdAt }
    }

    /** NIP-65: an `r` tag with no marker means both reading and writing. */
    private fun writeRelays(list: Event): List<String> = list.tags
        .filter { it.size >= 2 && it[0] == "r" && it.getOrNull(2) != "read" }
        .mapNotNull { normalize(it[1]) }
        .distinct()
        .take(MAX_WRITE_RELAYS)

    /** Keeps [list] unless a newer one is saved, so messages can go out after a restart. */
    private fun save(pubKey: String, list: Event) {
        if ((saved(pubKey)?.first ?: 0) > list.createdAt) return
        val relays = relaysIn(list).joinToString(" ")
        store.writeState(STATE_PREFIX + pubKey, "${list.createdAt} $relays")
    }

    private fun saved(pubKey: String): Pair<Long, List<String>>? {
        val parts = store.readState(STATE_PREFIX + pubKey)?.split(" ") ?: return null
        return (parts[0].toLongOrNull() ?: 0) to parts.drop(1).filter { it.isNotEmpty() }
    }

    /** The relays in a kind 10050 [list] that Twill can use. */
    fun relaysIn(list: Event): List<String> =
        list.tags.values("relay").mapNotNull(normalize).distinct()

    private companion object {
        const val STATE_PREFIX = "dm_relays:"
        const val TIMEOUT_MS = 8_000L
        const val MAX_WRITE_RELAYS = 4
        const val SETTLED_MS = 60 * 60 * 1000L
        const val LOOK_AGAIN_MS = 10 * 60 * 1000L
    }
}
