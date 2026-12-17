package com.android.messaging.nostr

import com.android.messaging.nostr.core.Draft
import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.GiftWrap
import com.android.messaging.nostr.core.Signer
import com.android.messaging.nostr.core.nowSeconds
import com.android.messaging.nostr.core.value
import com.android.messaging.nostr.net.RelayPool
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** One sealed copy of a message, on its way to one person. */
internal data class OutgoingWrap(
    val event: Event,
    /** The message inside, which every copy shares. */
    val rumorId: String,
    val recipient: String,
    /** The copy for our own relays, so our other devices show the message. */
    val isOwnCopy: Boolean,
    /** Our own copy waits until somebody else has the message, so it never claims too much. */
    val isReleased: Boolean = false,
    val queuedAt: Long,
)

/** Where [NostrOutbox] keeps copies until a relay has them. */
internal interface OutboxStore {
    fun addOutgoing(wraps: List<OutgoingWrap>)

    /** The copies of one message still to go, or of every message, oldest first. */
    fun outgoing(rumorId: String? = null): List<OutgoingWrap>

    /** Our own copy may go out now. */
    fun releaseOutgoing(wrapId: String)

    fun removeOutgoing(wrapId: String)
}

/** How sending a message went, counting people rather than relays. */
internal data class Delivery(
    /** A relay of theirs has it. */
    val taken: Int = 0,
    /** Not yet: it's kept and tried again. */
    val waiting: Int = 0,
    /** They publish no message relays, so there's nowhere to send it (NIP-17). */
    val unreachable: Int = 0,
    /** Every relay of theirs said no, or it waited too long. */
    val refused: Int = 0,
) {
    /** Nobody has it and nothing more will be tried. */
    val isFailed: Boolean get() = taken == 0 && waiting == 0
}

/**
 * Sends sealed messages, keeping each person's copy until one of their relays takes it. Copies
 * are saved before the first try, so closing the app or losing the connection doesn't lose them,
 * and the very same event is sent each time: relays keep one copy of it, and no other app ever
 * shows the message twice.
 */
internal class NostrOutbox(
    private val pool: RelayPool,
    private val store: OutboxStore,
    private val relaysOf: suspend (String) -> MessageRelays,
    private val onDelivery: (rumorId: String, Delivery) -> Unit,
    private val now: () -> Long = ::nowSeconds,
) {
    /** Copies being sent right now, so two rounds don't send the same one. */
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /**
     * Seals [rumor] for each of [members] and for ourselves, and sends it. Throws if the signer
     * won't seal it; then nothing is sent to anyone.
     */
    suspend fun send(rumor: Draft, members: List<String>, signer: Signer, expiresAt: Long?) {
        val json = rumor.toJson()
        val others = members.filter { it != signer.pubkey }.distinct()
        val wraps = (others + signer.pubkey).map { recipient ->
            OutgoingWrap(
                event = GiftWrap.wrap(json, recipient, signer, expiresAt),
                rumorId = rumor.id,
                recipient = recipient,
                // In a note to self, our own copy is the message.
                isOwnCopy = recipient == signer.pubkey && others.isNotEmpty(),
                queuedAt = now(),
            )
        }
        store.addOutgoing(wraps)
        flush(rumor.id)
    }

    /** Tries everything waiting again, a few messages at a time. */
    suspend fun flushAll() {
        if (!pool.isOnline) return
        store.outgoing().map { it.rumorId }.distinct().chunked(AT_ONCE).forEach { ids ->
            coroutineScope { ids.map { async { flush(it) } }.awaitAll() }
        }
    }

    private suspend fun flush(rumorId: String) {
        val (own, others) = store.outgoing(rumorId).partition { it.isOwnCopy }
        val delivery = pool.whileConnected {
            val results = coroutineScope { others.map { async { attempt(it) } }.awaitAll() }
            results.fold(Delivery()) { sum, one -> sum + one }.also { sum ->
                if (sum.taken > 0) own.forEach { store.releaseOutgoing(it.event.id) }
                own.filter { it.isReleased || sum.taken > 0 }.forEach { attempt(it) }
            }
        }
        if (others.isEmpty()) return
        if (delivery.isFailed) {
            own.filterNot { it.isReleased }.forEach { store.removeOutgoing(it.event.id) }
        }
        onDelivery(rumorId, delivery)
    }

    private operator fun Delivery.plus(other: Delivery) = Delivery(
        taken = taken + other.taken,
        waiting = waiting + other.waiting,
        unreachable = unreachable + other.unreachable,
        refused = refused + other.refused,
    )

    private suspend fun attempt(copy: OutgoingWrap): Delivery {
        if (!inFlight.add(copy.event.id)) return WAITING
        return try {
            val outcome = if (isTooOld(copy)) REFUSED else sendTo(copy)
            if (outcome != WAITING) store.removeOutgoing(copy.event.id)
            outcome
        } finally {
            inFlight.remove(copy.event.id)
        }
    }

    private fun isTooOld(copy: OutgoingWrap): Boolean {
        val expiresAt = copy.event.tags.value("expiration")?.toLongOrNull()
        return now() - copy.queuedAt > KEEP_SECONDS || (expiresAt != null && expiresAt <= now())
    }

    private suspend fun sendTo(copy: OutgoingWrap): Delivery {
        if (!pool.isOnline) return WAITING
        return when (val relays = relaysOf(copy.recipient)) {
            MessageRelays.NotListed -> UNREACHABLE

            // Never guess: a message sent elsewhere would look sent but not arrive.
            MessageRelays.Unknown -> WAITING

            is MessageRelays.Listed -> {
                val result = pool.publishFirst(copy.event, relays.urls.toSet())
                when {
                    result.ok -> TAKEN
                    result.isRetryable -> WAITING
                    else -> REFUSED
                }
            }
        }
    }

    private companion object {
        val TAKEN = Delivery(taken = 1)
        val WAITING = Delivery(waiting = 1)
        val UNREACHABLE = Delivery(unreachable = 1)
        val REFUSED = Delivery(refused = 1)
        const val AT_ONCE = 5
        const val KEEP_SECONDS = 3 * 24 * 60 * 60L
    }
}
