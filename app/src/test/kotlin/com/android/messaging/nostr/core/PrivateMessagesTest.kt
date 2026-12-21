package com.android.messaging.nostr.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The messages NIP-17 allows in a chat, and how their tags are read. */
@RunWith(RobolectricTestRunner::class)
internal class PrivateMessagesTest {
    private val me = "a".repeat(64)
    private val bob = "b".repeat(64)
    private val carol = "c".repeat(64)
    private val target = "d".repeat(64)

    private fun rumor(kind: Int, tags: Tags, content: String = "") =
        Draft(bob, 1_000, kind, listOf(listOf("p", me)) + tags, content)

    @Test
    fun aTextMessageNamesEveryoneItsReplyAndItsSubject() {
        val draft = PrivateMessages.text(me, listOf(bob, carol), "Hi", target, "Lunch")
        assertEquals(Kind.DM, draft.kind)
        assertEquals(listOf(bob, carol), draft.tags.values("p"))
        val read = PrivateMessages.read(draft) as PrivateMessage.Chat
        assertEquals("Hi", read.text)
        assertEquals(target, read.replyTo)
        assertEquals("Lunch", read.subject)
        assertEquals(setOf(me, bob, carol), read.people)
        assertEquals(draft.id, read.id)
    }

    @Test
    fun aFileMessageSurvivesTheRoundTrip() {
        val file = PrivateFile(
            url = "https://example.com/f",
            mimeType = "image/jpeg",
            keyHex = "11",
            nonceHex = "22",
            encryptedHash = "33",
            originalHash = "44",
            size = 5,
            width = 6,
            height = 7,
        )
        val draft = PrivateMessages.file(me, listOf(bob), file)
        assertEquals(Kind.FILE_DM, draft.kind)
        assertEquals(file, (PrivateMessages.read(draft) as PrivateMessage.Chat).file)
    }

    @Test
    fun filesTwillCantOpenAreLeftOut() {
        val key = listOf(listOf("decryption-key", "11"), listOf("decryption-nonce", "22"))
        val https = "https://example.com/f"
        val other = key + listOf(listOf("encryption-algorithm", "other"))
        assertNull(PrivateMessages.read(rumor(Kind.FILE_DM, other, https)))
        assertNull(PrivateMessages.read(rumor(Kind.FILE_DM, emptyList(), https)))
        assertNull(PrivateMessages.read(rumor(Kind.FILE_DM, key, "http://example.com/f")))
        assertTrue(PrivateMessages.read(rumor(Kind.FILE_DM, key, https)) is PrivateMessage.Chat)
    }

    @Test
    fun reactionsNameTheLastMessageTagged() {
        val tags = listOf(listOf("e", carol), listOf("e", target))
        fun emoji(content: String) =
            PrivateMessages.read(rumor(Kind.REACTION, tags, content)) as PrivateMessage.Reaction?
        assertEquals(target, emoji("🔥")!!.target)
        assertEquals("🔥", emoji("🔥")!!.emoji)
        assertEquals(PrivateMessages.LIKE, emoji("+")!!.emoji)
        assertEquals(PrivateMessages.LIKE, emoji("")!!.emoji)
        assertNull(emoji("-"))
        assertNull(PrivateMessages.read(rumor(Kind.REACTION, emptyList(), "🔥")))
    }

    @Test
    fun customEmojiShowTheirNameWhenTheyreDefined() {
        val known = listOf(
            listOf("e", target),
            listOf("emoji", "soapbox", "https://example.com/soapbox.png"),
        )
        fun emoji(content: String) =
            (PrivateMessages.read(rumor(Kind.REACTION, known, content)) as? PrivateMessage.Reaction)
                ?.emoji
        assertEquals(":soapbox:", emoji(":soapbox:"))
        assertNull(emoji(":other:"))
        assertEquals(":)", emoji(":)"))
    }

    @Test
    fun aSubjectIsOneShortLine() {
        val tags = listOf(listOf("subject", " Lunch\n\non  Friday " + "x".repeat(500)))
        val subject = (PrivateMessages.read(rumor(Kind.DM, tags, "Hi")) as PrivateMessage.Chat)
            .subject!!
        assertTrue(subject.startsWith("Lunch on Friday x"))
        assertEquals(100, subject.length)
    }

    @Test
    fun ourReactionsAndDeletionsReadBack() {
        val reaction = PrivateMessages.reaction(me, listOf(bob), target, isFile = true, "👍")
        assertEquals("15", reaction.tags.value("k"))
        assertEquals(target, (PrivateMessages.read(reaction) as PrivateMessage.Reaction).target)
        val deletion = PrivateMessages.deletion(me, listOf(bob), target, isFile = false)
        assertEquals("14", deletion.tags.value("k"))
        assertEquals(
            listOf(target),
            (PrivateMessages.read(deletion) as PrivateMessage.Deletion).targets,
        )
    }

    @Test
    fun brokenTagsDontChangeTheChat() {
        val tags = listOf(listOf("p", "nonsense,$carol"), listOf("p"), listOf("e", "nonsense"))
        val read = PrivateMessages.read(rumor(Kind.DM, tags, "Hi")) as PrivateMessage.Chat
        assertEquals(setOf(me, bob), read.people)
        assertNull(read.replyTo)
    }

    @Test
    fun otherKindsAreIgnored() {
        assertNull(PrivateMessages.read(rumor(1, emptyList(), "A public note")))
        assertNull(PrivateMessages.read(rumor(Kind.DELETION, emptyList())))
    }
}
