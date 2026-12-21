package com.android.messaging.nostr

import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.Keys
import com.android.messaging.nostr.core.Kind
import com.android.messaging.nostr.core.nowSeconds
import com.android.messaging.nostr.core.values
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Twill never replaces a message relay list another app published (NIP-17, kind 10050). */
@RunWith(RobolectricTestRunner::class)
internal class NostrOwnRelayListTest : RelayTestBase() {
    private val pool = newPool()
    private val lookup = relay()
    private val twills = listOf("wss://one", "wss://two")
    private var clock = nowSeconds()

    private fun own(vararg relays: String = arrayOf(lookup.url)): NostrOwnRelayList {
        val lookupRelays = { relays.toList() }
        return NostrOwnRelayList(
            pool = pool,
            lists = NostrRelayLists(pool, store, lookupRelays, normalize = { it }),
            store = store,
            lookupRelays = lookupRelays,
            // Twill's relays in these tests have made-up names: don't try to reach them.
            normalize = { url -> url.takeIf { it.startsWith("ws://") } },
            now = { clock },
        )
    }

    private fun sync(own: NostrOwnRelayList, relays: List<String> = twills) =
        runBlocking { own.sync(relays, me) }

    private fun otherApps(vararg relays: String, at: Long = clock) =
        list(me, Kind.DM_RELAYS, relays.map { listOf("relay", it) }, at)

    private fun published(): List<Event> = lookup.events.filter { it.kind == Kind.DM_RELAYS }

    @Test
    fun aListFromAnotherAppIsTakenOverNotReplaced() {
        lookup.add(otherApps("wss://theirs", at = 1_000))
        assertEquals(listOf("wss://theirs"), sync(own()))
        assertEquals(1, published().size)
        assertNull(sync(own(), listOf("wss://theirs")))
        assertEquals(1, published().size)
    }

    @Test
    fun withNoListAnywhereTwillPublishesItsOwn() {
        assertNull(sync(own()))
        assertEquals(twills, published().single().tags.values("relay"))
        assertFalse(own().isDue(twills))
    }

    @Test
    fun nothingIsPublishedWhenItCantBeSure() {
        assertNull(sync(own(lookup.url, deadRelay(), deadRelay())))
        assertTrue(published().isEmpty())
        assertTrue(own().isDue(twills))
    }

    @Test
    fun aChangeMadeInTwillIsPublishedEvenOverANewerDate() {
        sync(own())
        // Another app's clock is ahead; the change must still win.
        lookup.add(otherApps("wss://theirs", at = clock + 500))
        val changed = twills + "wss://three"
        assertTrue(own().isDue(changed))
        assertNull(sync(own(), changed))
        assertEquals(changed, published().maxBy { it.createdAt }.tags.values("relay"))
    }

    @Test
    fun aLaterChangeInAnotherAppIsTakenOver() {
        sync(own())
        assertFalse(own().isDue(twills))
        clock += 3_601
        assertTrue(own().isDue(twills))
        lookup.add(otherApps("wss://theirs"))
        assertEquals(listOf("wss://theirs"), sync(own()))
    }

    @Test
    fun anUpgradeFromATwillThatDidntRecordTheDateStillListens() {
        store.writeState("published_dm_relays", twills.joinToString(","))
        lookup.add(otherApps("wss://theirs", at = 1_000))
        assertEquals(listOf("wss://theirs"), sync(own()))
    }

    @Test
    fun aListTwillCantUseIsLeftAlone() {
        val lists = NostrRelayLists(pool, store, { listOf(lookup.url) }, normalize = { null })
        val own = NostrOwnRelayList(pool, lists, store, { listOf(lookup.url) }, { it }, { clock })
        lookup.add(otherApps("ws://abc.onion"))
        assertNull(sync(own))
        assertEquals(1, published().size)
    }

    @Test
    fun aSignerThatRefusesIsAskedAgain() {
        val refusing = FakeSigner(Keys.generate(), refuseSign = true)
        val result = runCatching { runBlocking { own().sync(twills, refusing) } }
        assertTrue(result.isFailure)
        assertTrue(own().isDue(twills))
    }

    @Test
    fun itsSpreadToTheRelaysWeWriteTo() {
        val home = relay()
        lookup.add(list(me, Kind.RELAYS, listOf(listOf("r", home.url))))
        sync(own())
        assertEquals(1, home.events.size)
    }
}
