package com.android.messaging.nostr

import com.android.messaging.nostr.core.Draft
import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.Keys
import com.android.messaging.nostr.core.Kind
import com.android.messaging.nostr.core.LocalSigner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The message database: what's kept on the way in and out, and what survives a restart. */
@RunWith(RobolectricTestRunner::class)
internal class NostrMessageStoreTest {
    private val store = NostrMessageStore(RuntimeEnvironment.getApplication())
    private val bob = "b".repeat(64)

    private fun event(text: String): Event {
        val key = LocalSigner(Keys.generate())
        return key.signNow(Draft(key.pubkey, 1_000, Kind.GIFT_WRAP, emptyList(), text))
    }

    private fun message(
        id: String,
        status: NostrMessage.Status = NostrMessage.Status.Sending,
        sender: String = bob,
    ) = NostrMessage(
        id = id,
        chatKey = bob,
        senderPubKey = sender,
        content = "Hello",
        createdAtSeconds = 1_000,
        isOutgoing = true,
        isRead = true,
        status = status,
    )

    private fun outgoing(rumorId: String, isOwnCopy: Boolean = false) =
        OutgoingWrap(event(rumorId), rumorId, bob, isOwnCopy = isOwnCopy, queuedAt = 5)

    @Test
    fun customEmojiPicturesAreKeptWithMessagesAndReactions() {
        val pictures = mapOf("soapbox" to "https://example.com/soapbox.png")
        store.insertMessage(message("m1").copy(content = "Hi :soapbox:", customEmoji = pictures))
        assertEquals(pictures, store.message("m1")!!.customEmoji)
        fun reaction(id: String, url: String?, at: Long) =
            NostrReaction(id, "m1", bob, ":soapbox:", at, isOutgoing = false, emojiUrl = url)
        store.insertReaction(bob, reaction("r1", "https://example.com/first.png", at = 1))
        store.insertReaction(bob, reaction("r2", "https://example.com/second.png", at = 2))
        // Tapping it sends the first picture on.
        assertEquals("https://example.com/first.png", store.customEmojiOn(bob, "m1", ":soapbox:"))
        assertNull(store.customEmojiOn(bob, "m1", ":other:"))
    }

    @Test
    fun aGiftWrapIsKeptUntilItsOpenedAndNeverComesBack() {
        val wrap = event("one")
        store.delivery.keepWrap(wrap)
        store.delivery.keepWrap(wrap)
        assertEquals(listOf(wrap.id), store.delivery.keptWrapIds())
        assertEquals(wrap.toJson(), store.delivery.keptWrap(wrap.id)!!.toJson())
        store.delivery.finishWrap(wrap.id)
        store.delivery.keepWrap(wrap)
        assertTrue(store.delivery.keptWrapIds().isEmpty())
    }

    @Test
    fun eachRelaysPlaceIsRemembered() {
        assertNull(store.delivery.relaySync("wss://a"))
        val sync = RelaySync(syncedTo = 10, olderUntil = 5, deepCheckAt = 7)
        store.delivery.saveRelaySync("wss://a", sync)
        assertEquals(sync, store.delivery.relaySync("wss://a"))
        store.delivery.saveRelaySync("wss://a", sync.copy(olderUntil = null))
        assertNull(store.delivery.relaySync("wss://a")!!.olderUntil)
        assertNull(store.delivery.relaySync("wss://b"))
    }

    @Test
    fun copiesWaitInOrderAndCanBeReleasedAndRemoved() {
        val first = outgoing("one")
        val own = outgoing("one", isOwnCopy = true)
        val second = outgoing("two")
        store.delivery.addOutgoing(listOf(first, own))
        store.delivery.addOutgoing(listOf(second))
        assertEquals(3, store.delivery.outgoing().size)
        assertEquals(
            listOf(first.event.id, own.event.id),
            store.delivery.outgoing("one").map { it.event.id },
        )
        store.delivery.releaseOutgoing(own.event.id)
        assertEquals(listOf(false, true), store.delivery.outgoing("one").map { it.isReleased })
        store.delivery.removeOutgoing(first.event.id)
        assertEquals(1, store.delivery.outgoing("one").size)
    }

    @Test
    fun deletingAMessageStopsSendingIt() {
        store.insertMessage(message("one"))
        store.delivery.addOutgoing(listOf(outgoing("one"), outgoing("two")))
        store.deleteMessage("one")
        assertEquals(listOf("two"), store.delivery.outgoing().map { it.rumorId })
    }

    @Test
    fun onlyMessagesWithNothingLeftToSendAreMarkedFailed() {
        store.insertMessage(message("waiting"))
        store.insertMessage(message("cut off"))
        store.insertMessage(message("sent", NostrMessage.Status.Sent))
        store.delivery.addOutgoing(listOf(outgoing("waiting")))
        store.failInterrupted(beforeSeconds = 2_000)
        assertEquals(NostrMessage.Status.Sending, store.message("waiting")!!.status)
        assertEquals(NostrMessage.Status.Failed, store.message("cut off")!!.status)
        assertEquals(NostrMessage.Status.Sent, store.message("sent")!!.status)
    }

    @Test
    fun ourOwnMessageIsKeptExactly() {
        store.insertMessage(message("one"), rumorJson = "{}")
        assertEquals("{}", store.rumorJson("one"))
        assertFalse(store.insertMessage(message("one"), rumorJson = "other"))
        assertEquals("{}", store.rumorJson("one"))
    }

    @Test
    fun aDeletionThatArrivesFirstStillCounts() {
        store.deleteFromSender(bob, listOf("one", "reaction"), sender = bob)
        assertFalse(store.insertMessage(message("one")))
        assertFalse(store.insertReaction(bob, reaction("reaction", sender = bob)))
        assertNull(store.message("one"))
    }

    @Test
    fun nobodyCanDeleteWhatSomeoneElseWrote() {
        val carol = "c".repeat(64)
        store.insertMessage(message("here already"))
        store.deleteFromSender(bob, listOf("here already", "later"), sender = carol)
        assertTrue(store.insertMessage(message("later")))
        assertEquals("Hello", store.message("here already")!!.content)
        // Nor in another chat.
        store.deleteFromSender("g:$bob,$carol", listOf("other chat"), sender = bob)
        assertTrue(store.insertMessage(message("other chat")))
    }

    @Test
    fun whatTheUserDeletedStaysAway() {
        store.insertMessage(message("one"))
        store.deleteForGood("one")
        assertFalse(store.insertMessage(message("one")))
    }

    private fun reaction(id: String, sender: String) = NostrReaction(
        id = id,
        target = "one",
        sender = sender,
        emoji = "👍",
        createdAtSeconds = 1_000,
        isOutgoing = false,
    )

    @Test
    fun signingOutForgetsEverything() {
        store.insertMessage(message("one"))
        store.delivery.keepWrap(event("x"))
        store.delivery.addOutgoing(listOf(outgoing("one")))
        store.delivery.saveRelaySync("wss://a", RelaySync(1, null, 1))
        store.clearAll()
        assertNull(store.message("one"))
        assertTrue(store.delivery.keptWrapIds().isEmpty())
        assertTrue(store.delivery.outgoing().isEmpty())
        assertNull(store.delivery.relaySync("wss://a"))
    }
}
