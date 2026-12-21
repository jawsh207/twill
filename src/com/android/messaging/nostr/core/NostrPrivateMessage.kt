package com.android.messaging.nostr.core

/** An encrypted file's details, as a kind 15 message carries them (NIP-17). */
internal data class PrivateFile(
    val url: String,
    val mimeType: String?,
    val keyHex: String,
    val nonceHex: String,
    /** SHA-256 of the encrypted file. */
    val encryptedHash: String?,
    /** SHA-256 of the file before encryption. */
    val originalHash: String? = null,
    val size: Long?,
    val width: Int?,
    val height: Int?,
)

/**
 * What every private message has. [people] is everyone in the chat: the author and everyone in a
 * `p` tag, which together are what make a NIP-17 chat.
 */
internal interface RumorHeader {
    val id: String
    val author: String
    val createdAt: Long
    val people: Set<String>
}

/** A [RumorHeader] read from a rumor. Tags that aren't keys are left out of the chat. */
private class HeaderOf(
    rumor: Draft,
) : RumorHeader {
    override val id = rumor.id
    override val author = rumor.pubkey
    override val createdAt = rumor.createdAt
    override val people = (rumor.tags.values("p").filter(Hex::isKey) + rumor.pubkey).toSet()
}

/** What a NIP-17 rumor says, once its tags are read and checked. */
internal sealed interface PrivateMessage : RumorHeader {

    /** A text (kind 14) or file (kind 15) message. Exactly one of [text] and [file] matters. */
    class Chat(
        rumor: Draft,
        val text: String,
        val file: PrivateFile?,
        /** The message this one answers. */
        val replyTo: String?,
        /** The chat's name, when this message sets one. */
        val subject: String?,
        /** NIP-30 pictures for the `:name:`s in [text], by name. */
        val customEmoji: Map<String, String> = emptyMap(),
    ) : PrivateMessage,
        RumorHeader by HeaderOf(rumor)

    /** An emoji on an earlier message (NIP-25, kind 7). */
    class Reaction(
        rumor: Draft,
        val target: String,
        val emoji: String,
        /** The picture when [emoji] is a custom emoji's `:name:` (NIP-30). */
        val emojiUrl: String? = null,
    ) : PrivateMessage,
        RumorHeader by HeaderOf(rumor)

    /** Its author takes back earlier messages or reactions (kind 5). */
    class Deletion(
        rumor: Draft,
        val targets: List<String>,
    ) : PrivateMessage,
        RumorHeader by HeaderOf(rumor)
}

/** Builds and reads the rumors NIP-17 allows in a chat. Pure protocol, no Android. */
internal object PrivateMessages {
    const val FILE_ALGORITHM = "aes-gcm"

    /** A like ("+" or nothing) shows as a purple heart. */
    const val LIKE = "\uD83D\uDC9C"

    /** A text message to [members], answering [replyTo] and naming the chat [subject] if given. */
    fun text(
        author: String,
        members: List<String>,
        text: String,
        replyTo: String? = null,
        subject: String? = null,
        createdAt: Long = nowSeconds(),
    ) = Draft(
        pubkey = author,
        createdAt = createdAt,
        kind = Kind.DM,
        tags = people(members) + listOfNotNull(
            replyTo?.let { listOf("e", it) },
            subject?.let { listOf("subject", it) },
        ),
        content = text,
    )

    /** A file message to [members]; [file] is already encrypted and uploaded. */
    fun file(author: String, members: List<String>, file: PrivateFile) = Draft(
        pubkey = author,
        createdAt = nowSeconds(),
        kind = Kind.FILE_DM,
        tags = people(members) + listOfNotNull(
            listOf("file-type", file.mimeType ?: "application/octet-stream"),
            listOf("encryption-algorithm", FILE_ALGORITHM),
            listOf("decryption-key", file.keyHex),
            listOf("decryption-nonce", file.nonceHex),
            file.encryptedHash?.let { listOf("x", it) },
            file.originalHash?.let { listOf("ox", it) },
            file.size?.let { listOf("size", it.toString()) },
            file.width?.let { width -> file.height?.let { listOf("dim", "${width}x$it") } },
        ),
        content = file.url,
    )

    /**
     * [emoji] on the message [target], which is a file message if [isFile]. A custom emoji's
     * `:name:` needs its picture, [emojiUrl], which goes in an `emoji` tag (NIP-30).
     */
    fun reaction(
        author: String,
        members: List<String>,
        target: String,
        isFile: Boolean,
        emoji: String,
        emojiUrl: String? = null,
    ): Draft {
        val picture = emojiUrl?.takeIf { isCustomEmoji(emoji) }
            ?.let { CustomEmoji.tag(emoji.trim(':'), it) }
        return about(author, members, Kind.REACTION, target, isFile, emoji, listOfNotNull(picture))
    }

    /** Asks everyone in the chat to remove our message [target]. */
    fun deletion(author: String, members: List<String>, target: String, isFile: Boolean) =
        about(author, members, Kind.DELETION, target, isFile, content = "")

    private fun about(
        author: String,
        members: List<String>,
        kind: Int,
        target: String,
        isFile: Boolean,
        content: String,
        extraTags: Tags = emptyList(),
    ): Draft {
        val targetKind = if (isFile) Kind.FILE_DM else Kind.DM
        return Draft(
            pubkey = author,
            createdAt = nowSeconds(),
            kind = kind,
            tags = people(members) +
                listOf(listOf("e", target), listOf("k", targetKind.toString())) + extraTags,
            content = content,
        )
    }

    private fun people(members: List<String>): Tags = members.map { listOf("p", it) }

    /** What [rumor] says, or null when it's a kind or shape Twill doesn't show. */
    fun read(rumor: Draft): PrivateMessage? = RumorReader.read(rumor)

    /** Whether [text] is a custom emoji's `:name:` (NIP-30). */
    fun isCustomEmoji(text: String): Boolean = CustomEmoji.isOne(text)
}

/** Reads the rumors [PrivateMessages] builds, and other apps' rumors of the same kinds. */
private object RumorReader {
    private val WHITESPACE = Regex("\\s+")
    private const val MAX_SUBJECT_LENGTH = 100

    /** What [rumor] says, or null when it's a kind or shape Twill doesn't show. */
    fun read(rumor: Draft): PrivateMessage? = when (rumor.kind) {
        Kind.DM -> chat(rumor, text = rumor.content, file = null)
        Kind.FILE_DM -> fileOf(rumor)?.let { chat(rumor, text = "", file = it) }
        Kind.REACTION -> reactionOf(rumor)
        Kind.DELETION -> eventIds(rumor).takeIf { it.isNotEmpty() }
            ?.let { PrivateMessage.Deletion(rumor, it) }
        else -> null
    }

    private fun chat(rumor: Draft, text: String, file: PrivateFile?) = PrivateMessage.Chat(
        rumor = rumor,
        text = text,
        file = file,
        replyTo = eventIds(rumor).firstOrNull(),
        subject = rumor.tags.value("subject")
            ?.replace(WHITESPACE, " ")?.trim()?.take(MAX_SUBJECT_LENGTH),
        customEmoji = CustomEmoji.usedIn(text, CustomEmoji.fromTags(rumor.tags)),
    )

    private fun eventIds(rumor: Draft) = rumor.tags.values("e").filter(Hex::isKey)

    /** NIP-25: the last `e` tag is the message reacted to. */
    private fun reactionOf(rumor: Draft): PrivateMessage? {
        val target = eventIds(rumor).lastOrNull() ?: return null
        val emoji = reactionGlyph(rumor) ?: return null
        val picture = if (PrivateMessages.isCustomEmoji(emoji)) {
            CustomEmoji.fromTags(rumor.tags)[emoji.trim(':')]
        } else {
            null
        }
        return PrivateMessage.Reaction(rumor, target, emoji, picture)
    }

    /**
     * What a reaction shows; dislikes ("-") show nothing. A custom emoji counts only when the
     * reaction defines its picture (NIP-30).
     */
    private fun reactionGlyph(rumor: Draft): String? {
        val content = rumor.content
        return when {
            content == "+" || content.isEmpty() -> PrivateMessages.LIKE
            content == "-" -> null
            PrivateMessages.isCustomEmoji(content) ->
                content.takeIf { content.trim(':') in CustomEmoji.fromTags(rumor.tags) }
            else -> content
        }
    }

    private fun fileOf(rumor: Draft): PrivateFile? {
        val tags = rumor.tags
        val algorithm = tags.value("encryption-algorithm") ?: PrivateMessages.FILE_ALGORITHM
        val url = rumor.content.trim()
        val key = tags.value("decryption-key")
        val nonce = tags.value("decryption-nonce")
        val isReadable = algorithm.equals(PrivateMessages.FILE_ALGORITHM, ignoreCase = true) &&
            url.startsWith("https://", ignoreCase = true)
        if (!isReadable || key == null || nonce == null) return null
        val (width, height) = dimensions(tags.value("dim")) ?: (null to null)
        return PrivateFile(
            url = url,
            mimeType = tags.value("file-type"),
            keyHex = key,
            nonceHex = nonce,
            encryptedHash = tags.value("x"),
            originalHash = tags.value("ox"),
            size = tags.value("size")?.toLongOrNull(),
            width = width,
            height = height,
        )
    }

    private fun dimensions(dim: String?): Pair<Int, Int>? {
        val sides = dim?.split("x")?.mapNotNull { it.trim().toFloatOrNull()?.toInt() }.orEmpty()
        return if (sides.size == 2 && sides.all { it > 0 }) sides[0] to sides[1] else null
    }
}
