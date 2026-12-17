package com.android.messaging.nostr

import com.android.messaging.nostr.core.nowSeconds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** No message is missed, however a relay or connection misbehaves (NIP-01, NIP-42, NIP-67). */
@RunWith(RobolectricTestRunner::class)
internal class NostrInboxTest : RelayTestBase() {
    private val pool = newPool()
    private val inbox = NostrInbox(pool, store, scope, onKept = {}, pageSize = 50)

    @Test
    fun aRelayThatSendsAFewAtATimeIsReadToTheEnd() = runBlocking {
        val relay = relay(cap = 5)
        repeat(23) { relay.add(wrap(age = it * 86_400L)) }
        inbox.listen(me.pubkey, listOf(relay.url))
        assertTrue(eventually { store.wraps.size == 23 })
        assertTrue(eventually { store.syncs[relay.url]?.olderUntil == null })
        relay.add(wrap(age = 0))
        assertTrue(eventually { store.wraps.size == 24 })
    }

    @Test
    fun aRelayThatSaysThatWasAllIsntAskedAgain() = runBlocking {
        val relay = relay(hints = true)
        repeat(3) { relay.add(wrap(age = it * 100L)) }
        inbox.syncOnce(me.pubkey, listOf(relay.url))
        assertEquals(3, store.wraps.size)
        assertEquals(1, relay.requests.size)
    }

    @Test
    fun historyCutOffPartwayCarriesOnWhereItStopped() = runBlocking {
        val relay = relay(cap = 5)
        repeat(20) { relay.add(wrap(age = 10 * 86_400L + it * 86_400L)) }
        // As left behind by an earlier run that got ten messages back.
        val now = nowSeconds()
        store.syncs[relay.url] = RelaySync(now, olderUntil = now - 20 * 86_400L, now)
        inbox.syncOnce(me.pubkey, listOf(relay.url))
        assertNull(store.syncs[relay.url]!!.olderUntil)
        assertEquals(10, store.wraps.size)
    }

    @Test
    fun aRelayThatWasDownIsReadFromWhereItWasLeft() = runBlocking {
        val up = relay()
        val wasDown = relay()
        val now = nowSeconds()
        store.syncs[up.url] = RelaySync(now, null, now)
        store.syncs[wasDown.url] = RelaySync(now - 20 * 86_400L, null, now)
        wasDown.add(wrap(age = 15 * 86_400L))
        inbox.syncOnce(me.pubkey, listOf(up.url, wasDown.url))
        assertEquals(1, store.wraps.size)
        assertTrue(store.syncs[wasDown.url]!!.syncedTo >= now)
    }

    @Test
    fun aFailedCheckDoesntCountAsRead() = runBlocking {
        val relay = relay(cap = 2)
        repeat(6) { relay.add(wrap(age = it * 1_000L)) }
        val before = RelaySync(nowSeconds() - 86_400L, null, nowSeconds())
        store.syncs[relay.url] = before
        // The first answer arrives, then the relay goes away while it's being completed.
        val first = NostrInbox(pool, store, scope, onKept = { relay.dropRequests.set(99) })
        first.syncOnce(me.pubkey, listOf(relay.url))
        assertEquals(before, store.syncs[relay.url])
    }

    @Test
    fun anEmptyFirstAnswerProvesNothing() = runBlocking {
        val relay = relay()
        inbox.syncOnce(me.pubkey, listOf(relay.url))
        assertNull(store.syncs[relay.url])
    }

    @Test
    fun messagesLateAndBackdatedAreStillFound() = runBlocking {
        val relay = relay()
        val now = nowSeconds()
        store.syncs[relay.url] = RelaySync(now, null, now)
        relay.add(wrap(age = 2 * 86_400L))
        inbox.syncOnce(me.pubkey, listOf(relay.url))
        assertEquals(1, store.wraps.size)
        // Once a day it looks back further, for ones that waited days for a connection.
        relay.add(wrap(age = 5 * 86_400L))
        store.syncs[relay.url] = RelaySync(now, null, now - 2 * 86_400L)
        inbox.syncOnce(me.pubkey, listOf(relay.url))
        assertEquals(2, store.wraps.size)
    }

    @Test
    fun aFarFutureMessageCantHideLaterOnes() = runBlocking {
        val relay = relay()
        relay.add(wrap(age = -365 * 86_400L))
        inbox.syncOnce(me.pubkey, listOf(relay.url))
        relay.add(wrap(age = 0))
        inbox.syncOnce(me.pubkey, listOf(relay.url))
        assertEquals(2, store.wraps.size)
    }

    @Test
    fun aRelayThatWantsASignInGetsOne() = runBlocking {
        val relay = relay(needsAuth = true, cap = 2)
        repeat(5) { relay.add(wrap(age = it * 1_000L)) }
        inbox.listen(me.pubkey, listOf(relay.url))
        assertTrue(eventually { store.wraps.size == 5 })
        assertNotNull(store.syncs[relay.url])
    }

    @Test
    fun listeningSurvivesADropAndANetworkChange() = runBlocking {
        val relay = relay()
        pool.networkAvailable("wifi")
        inbox.listen(me.pubkey, listOf(relay.url))
        assertTrue(eventually { relay.requests.size == 1 })
        pool.networkLost("wifi")
        relay.dropAll()
        relay.add(wrap(age = 0))
        pool.networkAvailable("mobile")
        assertTrue(eventually { store.wraps.size == 1 })
        relay.add(wrap(age = 0))
        assertTrue(eventually { store.wraps.size == 2 })
    }
}
