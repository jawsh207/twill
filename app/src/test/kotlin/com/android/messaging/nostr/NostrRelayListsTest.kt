package com.android.messaging.nostr

import com.android.messaging.nostr.core.Keys
import com.android.messaging.nostr.core.Kind
import com.android.messaging.nostr.core.LocalSigner
import com.android.messaging.nostr.core.nowSeconds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Finding where people receive messages (NIP-17 kind 10050, through NIP-65 if need be). */
@RunWith(RobolectricTestRunner::class)
internal class NostrRelayListsTest : RelayTestBase() {
    private val pool = newPool()
    private val bob = LocalSigner(Keys.generate())
    private var now = 0L

    private fun lists(vararg lookup: String) =
        NostrRelayLists(pool, store, { lookup.toList() }, normalize = { it }, clock = { now })

    private fun inbox(url: String, at: Long = nowSeconds()) =
        list(bob, Kind.DM_RELAYS, listOf(listOf("relay", url)), at)

    private fun find(lists: NostrRelayLists) = runBlocking { lists.messageRelaysOf(bob.pubkey) }

    @Test
    fun theNewestListCounts() {
        val one = relay().apply { add(inbox("ws://old", at = 1_000)) }
        val two = relay().apply { add(inbox("ws://new", at = 2_000)) }
        assertEquals(MessageRelays.Listed(listOf("ws://new")), find(lists(one.url, two.url)))
    }

    @Test
    fun aListOnlyOnTheirOwnRelaysIsFound() {
        val home = relay().apply { add(inbox("ws://inbox")) }
        val lookup = relay().apply {
            add(list(bob, Kind.RELAYS, listOf(listOf("r", home.url, "write"))))
        }
        assertEquals(MessageRelays.Listed(listOf("ws://inbox")), find(lists(lookup.url)))
    }

    @Test
    fun noListAnywhereMeansNotSetUp() {
        val empty = relay().apply { add(list(bob, Kind.DM_RELAYS, emptyList())) }
        assertEquals(MessageRelays.NotListed, find(lists(relay().url)))
        assertEquals(MessageRelays.NotListed, find(lists(empty.url)))
    }

    @Test
    fun relaysThatDontAnswerMeanNotKnown() {
        assertEquals(MessageRelays.Unknown, find(lists(deadRelay())))
        assertEquals(
            MessageRelays.Unknown,
            find(lists(relay().url, deadRelay(), deadRelay())),
        )
        // Their own relays, where the list would be, are down.
        val lookup = relay().apply {
            add(list(bob, Kind.RELAYS, listOf(listOf("r", deadRelay()))))
        }
        assertEquals(MessageRelays.Unknown, find(lists(lookup.url)))
    }

    @Test
    fun aKnownListIsUsedWhenNobodyAnswers() {
        val relay = relay().apply { add(inbox("ws://inbox")) }
        find(lists(relay.url))
        assertEquals(MessageRelays.Listed(listOf("ws://inbox")), find(lists(deadRelay())))
    }

    @Test
    fun tryingAgainByHandAsksStraightAway() {
        val relay = relay()
        val lists = lists(relay.url)
        assertEquals(MessageRelays.NotListed, find(lists))
        relay.add(inbox("ws://inbox"))
        lists.lookAgain(bob.pubkey)
        assertEquals(MessageRelays.Listed(listOf("ws://inbox")), find(lists))
    }

    @Test
    fun aFailedLookupIsTriedAgainButAnAnswerIsKept() {
        val relay = relay()
        val lists = lists(relay.url)
        assertEquals(MessageRelays.NotListed, find(lists))
        relay.add(inbox("ws://inbox"))
        assertEquals(MessageRelays.NotListed, find(lists))
        now += 11 * 60 * 1000L
        assertEquals(MessageRelays.Listed(listOf("ws://inbox")), find(lists))
        val asked = relay.requests.size
        now += 30 * 60 * 1000L
        find(lists)
        assertEquals(asked, relay.requests.size)
    }
}
