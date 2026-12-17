package com.android.messaging.nostr

import com.android.messaging.nostr.core.GiftWrap
import com.android.messaging.nostr.core.Keys
import com.android.messaging.nostr.core.Kind
import com.android.messaging.nostr.core.LocalSigner
import com.android.messaging.nostr.core.OpenedWrap
import com.android.messaging.nostr.core.PrivateMessages
import com.android.messaging.nostr.core.nowSeconds
import com.android.messaging.nostr.core.value
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A message is sent once, to the right relays, and never shown as sent when it wasn't. */
@RunWith(RobolectricTestRunner::class)
internal class NostrOutboxTest : RelayTestBase() {
    private val pool = newPool()
    private val bob = LocalSigner(Keys.generate())
    private val carol = LocalSigner(Keys.generate())
    private val mine = relay()
    private val relaysOf = ConcurrentHashMap<String, MessageRelays>()
    private val deliveries = CopyOnWriteArrayList<Delivery>()
    private var clock = nowSeconds()
    private val outbox = NostrOutbox(
        pool = pool,
        store = store,
        relaysOf = {
            if (it == me.pubkey) listed(mine.url) else relaysOf[it] ?: MessageRelays.Unknown
        },
        onDelivery = { _, delivery -> deliveries += delivery },
        now = { clock },
    )

    private fun listed(vararg urls: String) = MessageRelays.Listed(urls.toList())

    private suspend fun send(
        vararg to: LocalSigner,
        expiresAt: Long? = null,
        text: String = "Hello",
    ) {
        val members = to.map { it.pubkey }
        val rumor = PrivateMessages.text(me.pubkey, members, text)
        outbox.send(rumor, members, me, expiresAt)
    }

    @Test
    fun eachPersonGetsTheirOwnCopyOnTheirOwnRelays() = runBlocking {
        val bobs = relay()
        val carols = relay()
        relaysOf[bob.pubkey] = listed(bobs.url)
        relaysOf[carol.pubkey] = listed(carols.url)
        send(bob, carol)
        assertEquals(listOf(Delivery(taken = 2)), deliveries)
        for ((relay, owner) in listOf(bobs to bob, carols to carol, mine to me)) {
            val copy = relay.events.single()
            assertEquals(owner.pubkey, copy.tags.value("p"))
            assertTrue(GiftWrap.open(copy, owner) is OpenedWrap.Message)
        }
        assertTrue(store.outgoing().isEmpty())
    }

    @Test
    fun someoneWithNoMessageRelaysIsNeverSentToAnywhere() = runBlocking {
        relaysOf[bob.pubkey] = MessageRelays.NotListed
        send(bob)
        assertEquals(listOf(Delivery(unreachable = 1)), deliveries)
        assertTrue(deliveries.single().isFailed)
        assertTrue(mine.events.isEmpty())
        assertTrue(store.outgoing().isEmpty())
    }

    @Test
    fun aFailedLookupWaitsInsteadOfGuessing() = runBlocking {
        val bobs = relay()
        send(bob)
        assertEquals(1, deliveries.single().waiting)
        assertTrue(mine.events.isEmpty())
        relaysOf[bob.pubkey] = listed(bobs.url)
        outbox.flushAll()
        assertEquals(1, deliveries.last().taken)
        assertEquals(1, bobs.events.size)
        assertEquals(1, mine.events.size)
    }

    @Test
    fun theSameEventGoesOutWhenTheRelayIsBack() = runBlocking {
        relaysOf[bob.pubkey] = listed(deadRelay())
        send(bob)
        val kept = store.outgoing().first { !it.isOwnCopy }.event.id
        val bobs = relay()
        relaysOf[bob.pubkey] = listed(bobs.url)
        // As after a restart: a new outbox over the same store.
        NostrOutbox(pool, store, { relaysOf[it] ?: listed(mine.url) }, { _, d -> deliveries += d })
            .flushAll()
        assertEquals(kept, bobs.events.single().id)
        assertEquals(1, deliveries.last().taken)
        assertTrue(store.outgoing().isEmpty())
    }

    @Test
    fun aRefusalIsAFailureAndABusyRelayIsnt() = runBlocking {
        val bobs = relay()
        relaysOf[bob.pubkey] = listed(bobs.url)
        bobs.refusal = "rate-limited: slow down"
        send(bob)
        assertEquals(1, deliveries.last().waiting)
        bobs.refusal = "blocked: go away"
        outbox.flushAll()
        assertEquals(1, deliveries.last().refused)
        assertTrue(deliveries.last().isFailed)
        assertTrue(store.outgoing().isEmpty())
        assertTrue(mine.events.isEmpty())
    }

    @Test
    fun aRelayThatAlreadyHasItCountsAsTaken() = runBlocking {
        val bobs = relay().apply { refusal = "duplicate: have it" }
        relaysOf[bob.pubkey] = listed(bobs.url)
        send(bob)
        assertEquals(1, deliveries.single().taken)
    }

    @Test
    fun offlineNothingIsTriedAndItGoesOutOnceBack() = runBlocking {
        val bobs = relay()
        relaysOf[bob.pubkey] = listed(bobs.url)
        pool.networkAvailable("wifi")
        pool.networkLost("wifi")
        send(bob)
        assertEquals(1, deliveries.single().waiting)
        assertEquals(0, bobs.connections.get())
        pool.networkAvailable("wifi")
        outbox.flushAll()
        assertEquals(1, deliveries.last().taken)
    }

    @Test
    fun afterThreeDaysOrItsOwnExpiryItGivesUp() = runBlocking {
        send(bob)
        send(bob, expiresAt = clock + 60, text = "Gone in a minute")
        deliveries.clear()
        clock += 61
        outbox.flushAll()
        assertEquals(1, deliveries.sumOf { it.refused })
        assertEquals(1, deliveries.sumOf { it.waiting })
        clock += 3 * 86_400
        outbox.flushAll()
        assertTrue(deliveries.last().isFailed)
        assertTrue(store.outgoing().isEmpty())
    }

    @Test
    fun aNoteToSelfGoesToOurOwnRelays() = runBlocking {
        send(me)
        assertEquals(1, deliveries.single().taken)
        assertEquals(1, mine.events.size)
    }

    @Test
    fun aSignerThatWontSealSendsNothing() = runBlocking {
        val refusing = FakeSigner(Keys.generate(), refuseSign = true)
        val rumor = PrivateMessages.text(refusing.pubkey, listOf(bob.pubkey), "Hello")
        try {
            outbox.send(rumor, listOf(bob.pubkey), refusing, null)
            fail("should have thrown")
        } catch (_: IllegalStateException) {
            assertTrue(store.outgoing().isEmpty())
        }
    }

    @Test
    fun relaysThatNeedASignInGetOne() = runBlocking {
        val bobs = relay(needsAuth = true)
        relaysOf[bob.pubkey] = listed(bobs.url)
        send(bob)
        assertEquals(1, deliveries.single().taken)
        assertEquals(Kind.GIFT_WRAP, bobs.events.single().kind)
    }
}
