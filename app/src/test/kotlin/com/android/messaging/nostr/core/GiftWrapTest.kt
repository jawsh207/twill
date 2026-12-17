package com.android.messaging.nostr.core

import com.android.messaging.nostr.FakeSigner
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** NIP-59 gift wraps and the checks NIP-17 requires, including the spec's own example. */
@RunWith(RobolectricTestRunner::class)
internal class GiftWrapTest {
    private val alice = LocalSigner(Keys.generate())
    private val bobKey = Keys.generate()
    private val bob = LocalSigner(bobKey)
    private val mallory = LocalSigner(Keys.generate())
    private val hello = PrivateMessages.text(alice.pubkey, listOf(bob.pubkey), "Hello")

    private fun open(wrap: Event, signer: Signer = bob) = runBlocking {
        GiftWrap.open(wrap, signer)
    }

    /** Wraps [seal] for Bob as anyone could, skipping the checks our own code makes. */
    private fun wrapped(seal: String, tags: Tags = emptyList()): Event {
        val key = Keys.generate()
        val wrapper = LocalSigner(key)
        val content = Nip44.encrypt(seal, Nip44.conversationKey(key, bob.pubkey))
        val allTags = listOf(listOf("p", bob.pubkey)) + tags
        return wrapper.signNow(
            Draft(wrapper.pubkey, nowSeconds(), Kind.GIFT_WRAP, allTags, content),
        )
    }

    private fun sealed(
        rumor: Draft,
        by: LocalSigner,
        kind: Int = Kind.SEAL,
        tags: Tags = emptyList(),
    ): Event = runBlocking {
        val content = by.nip44Encrypt(rumor.toJson(), bob.pubkey)
        by.signNow(Draft(by.pubkey, nowSeconds(), kind, tags, content))
    }

    @Test
    fun theSpecsExampleOpens() = runBlocking {
        val example = JSONObject(
            javaClass.classLoader!!.getResource("nostr/nip17.example.json")!!.readText(),
        )
        for ((wrap, key) in listOf("toRecipient" to "recipient", "toSender" to "sender")) {
            val event = Event.parse(example.getJSONObject(wrap))!!
            assertTrue(event.isValid())
            val signer = LocalSigner(Nip19.secretKey(example.getString(key))!!)
            val opened = GiftWrap.open(event, signer) as OpenedWrap.Message
            val message = PrivateMessages.read(opened.rumor) as PrivateMessage.Chat
            assertEquals(example.getString("text"), message.text)
            assertEquals(
                LocalSigner(Nip19.secretKey(example.getString("sender"))!!).pubkey,
                message.author,
            )
        }
    }

    @Test
    fun aWrapHidesItsAuthorAndTime() = runBlocking {
        val first = GiftWrap.wrap(hello.toJson(), bob.pubkey, alice)
        val second = GiftWrap.wrap(hello.toJson(), bob.pubkey, alice)
        assertEquals(Kind.GIFT_WRAP, first.kind)
        assertEquals(listOf(listOf("p", bob.pubkey)), first.tags)
        assertNotEquals(alice.pubkey, first.pubkey)
        assertNotEquals(first.pubkey, second.pubkey)
        assertTrue(first.createdAt in nowSeconds() - 2 * 86_400..nowSeconds())
        assertTrue(first.isValid())
        assertTrue(alice.pubkey !in first.toJson())
    }

    @Test
    fun aWrapOpensToTheSameMessage() = runBlocking {
        val opened = open(GiftWrap.wrap(hello.toJson(), bob.pubkey, alice)) as OpenedWrap.Message
        assertEquals(hello.id, opened.rumor.id)
        assertNull(opened.expiresAt)
    }

    @Test
    fun writingAsSomeoneElseIsRefused() {
        // Mallory seals, with her own valid signature, a message that claims to be Alice's.
        val forged = wrapped(sealed(hello, by = mallory).toJson())
        assertTrue(open(forged) is OpenedWrap.Invalid)
    }

    @Test
    fun aSealWithABadSignatureIsRefused() {
        val seal = sealed(hello, by = alice)
        val tampered = seal.toJson().replace(seal.sig, "0".repeat(128))
        assertTrue(open(wrapped(tampered)) is OpenedWrap.Invalid)
    }

    @Test
    fun otherKindsAndTagsAreNotSeals() {
        assertTrue(
            open(wrapped(sealed(hello, alice, kind = 1).toJson())) is OpenedWrap.Invalid,
        )
        val tagged = sealed(hello, alice, tags = listOf(listOf("p", bob.pubkey)))
        assertTrue(open(wrapped(tagged.toJson())) is OpenedWrap.Invalid)
    }

    @Test
    fun garbageInsideIsRefused() {
        assertTrue(open(wrapped("not json")) is OpenedWrap.Invalid)
        assertTrue(open(wrapped("{}")) is OpenedWrap.Invalid)
    }

    @Test
    fun expirationIsReadFromTheWrapTheSealOrBoth() {
        fun expiration(at: Long) = listOf(listOf("expiration", "$at"))
        val plain = sealed(hello, alice).toJson()
        val dated = sealed(hello, alice, tags = expiration(5_000)).toJson()
        fun expiry(wrap: Event) = (open(wrap) as OpenedWrap.Message).expiresAt
        assertEquals(9_000L, expiry(wrapped(plain, expiration(9_000))))
        assertEquals(5_000L, expiry(wrapped(dated)))
        assertEquals(5_000L, expiry(wrapped(dated, expiration(9_000))))
    }

    @Test
    fun aDisappearingMessageHasItsExpirationOnTheWrapOnly() = runBlocking {
        val wrap = GiftWrap.wrap(hello.toJson(), bob.pubkey, alice, expiresAt = 9_000)
        assertEquals("9000", wrap.tags.value("expiration"))
        val seal = Event.parse(bob.nip44Decrypt(wrap.content, wrap.pubkey))!!
        assertTrue(seal.tags.isEmpty())
        assertEquals(9_000L, (open(wrap) as OpenedWrap.Message).expiresAt)
    }

    @Test
    fun aWrapForSomeoneElseIsInvalidWithOurOwnKey() = runBlocking {
        val notForBob = GiftWrap.wrap(hello.toJson(), mallory.pubkey, alice)
        assertTrue(open(notForBob) is OpenedWrap.Invalid)
    }

    @Test
    fun aSignerAppThatRefusesEitherStepIsAskedAgain() = runBlocking {
        val wrap = GiftWrap.wrap(hello.toJson(), bob.pubkey, alice)
        for (step in 1..2) {
            val refusing = FakeSigner(bobKey, refuseFrom = step)
            assertEquals(OpenedWrap.SignerUnavailable, open(wrap, refusing))
        }
        assertTrue(open(wrap, FakeSigner(bobKey)) is OpenedWrap.Message)
    }
}
