package com.android.messaging.nostr.net

import com.android.messaging.nostr.FakeRelay
import com.android.messaging.nostr.core.Draft
import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.Filter
import com.android.messaging.nostr.core.Keys
import com.android.messaging.nostr.core.Kind
import com.android.messaging.nostr.core.LocalSigner
import com.android.messaging.nostr.core.nowSeconds
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Relay connections, against a relay on this computer (NIP-01, NIP-42). */
@RunWith(RobolectricTestRunner::class)
internal class RelayPoolTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val me = LocalSigner(Keys.generate())
    private val pool = RelayPool(scope) { me }
    private val relays = ArrayList<FakeRelay>()
    private val notes = listOf(Filter(kinds = listOf(Kind.NOTE), limit = 100))

    @After
    fun tearDown() {
        relays.forEach { it.close() }
        scope.cancel()
    }

    private fun relay(cap: Int = Int.MAX_VALUE, needsAuth: Boolean = false) =
        FakeRelay(cap, needsAuth).also { relays += it }

    private fun note(text: String) =
        me.signNow(Draft(me.pubkey, nowSeconds(), Kind.NOTE, emptyList(), text))

    private suspend fun eventually(check: () -> Boolean) = withTimeoutOrNull(8_000) {
        while (!check()) delay(20)
        true
    } ?: false

    @Test
    fun nothingConnectsUntilAsked() = runBlocking {
        val relay = relay()
        assertTrue(pool.query(setOf(relay.url), notes, 300) { _, _ -> }.isEmpty())
        assertEquals(0, relay.connections.get())
    }

    @Test
    fun storedEventsArriveAndDeadRelaysDontCountAsAnswers() = runBlocking {
        val relay = relay().apply { add(note("one")) }
        val closedPort = ServerSocket(0).use { it.localPort }
        val found = CopyOnWriteArrayList<Event>()
        val answered = pool.whileConnected {
            pool.query(setOf(relay.url, "ws://127.0.0.1:$closedPort"), notes, 3_000) { e, _ ->
                found += e
            }
        }
        assertEquals(setOf(relay.url), answered)
        assertEquals(listOf("one"), found.map { it.content })
    }

    @Test
    fun forgedEventsAreDropped() = runBlocking {
        val real = note("real")
        val relay = relay()
        relay.add(real)
        relay.add(
            Event(
                Draft(me.pubkey, real.createdAt, Kind.NOTE, emptyList(), "forged").id,
                me.pubkey,
                real.createdAt,
                Kind.NOTE,
                emptyList(),
                "forged",
                real.sig,
            ),
        )
        relay.add(
            Event("f".repeat(64), me.pubkey, 1, Kind.NOTE, emptyList(), "wrong id", real.sig),
        )
        val found = CopyOnWriteArrayList<Event>()
        pool.whileConnected { pool.query(setOf(relay.url), notes) { e, _ -> found += e } }
        assertEquals(listOf("real"), found.map { it.content })
    }

    @Test
    fun aPostIsTakenOrRefusedWithAReason() = runBlocking {
        val relay = relay()
        pool.whileConnected {
            assertTrue(pool.publishFirst(note("yes"), setOf(relay.url)).ok)
            relay.refusal = "blocked: no"
            val refused = pool.publishFirst(note("no"), setOf(relay.url))
            assertFalse(refused.ok)
            assertEquals("blocked: no", refused.message)
        }
    }

    @Test
    fun signsInWhenARelayAsks() = runBlocking {
        val relay = relay(needsAuth = true).apply { add(note("members only")) }
        val found = CopyOnWriteArrayList<Event>()
        pool.whileConnected {
            assertEquals(
                setOf(relay.url),
                pool.query(setOf(relay.url), notes, 5_000) { e, _ -> found += e },
            )
            assertTrue(pool.publishFirst(note("mine"), setOf(relay.url)).ok)
        }
        assertEquals(listOf("members only"), found.map { it.content })
    }

    @Test
    fun listeningResumesAfterADroppedConnection() = runBlocking {
        val relay = relay()
        val found = CopyOnWriteArrayList<String>()
        pool.setActive(true)
        pool.subscribe(setOf(relay.url), notes) { e, _ -> found += e.content }
        assertTrue(eventually { relay.requests.size == 1 })
        relay.dropAll()
        assertTrue(eventually { relay.requests.size == 2 })
        relay.add(note("after"))
        assertTrue(eventually { "after" in found })
    }
}
