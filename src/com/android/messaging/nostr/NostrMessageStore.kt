package com.android.messaging.nostr

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.runtime.Immutable
import com.android.messaging.nostr.core.MILLIS_PER_SECOND
import com.android.messaging.nostr.core.nowSeconds
import com.android.messaging.twill.TwillMessageHit
import com.android.messaging.twill.TwillSearchHit
import com.android.messaging.twill.escapeLike
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An encrypted file sent with NIP-17 (kind 15). */
@Immutable
internal data class NostrAttachment(
    val url: String,
    val mimeType: String?,
    val keyHex: String,
    val nonceHex: String,
    val algorithm: String,
    val encryptedHash: String?,
    val size: Long?,
    val width: Int?,
    val height: Int?,
    val fileName: String?,
    /** Decrypted copy on this device, once downloaded. */
    val localPath: String?,
) {
    val isImage: Boolean
        get() = mimeType?.startsWith("image/") == true

    val isDownloaded: Boolean
        get() = localPath != null && File(localPath).exists()
}

/**
 * A Nostr message as stored on the phone: who sent it, the text or file, when, and
 * whether it was sent, delivered or failed. Opened from its gift wrap when it arrived.
 */
@Immutable
internal data class NostrMessage(
    val id: String,
    val chatKey: String,
    val senderPubKey: String,
    val content: String,
    val createdAtSeconds: Long,
    val isOutgoing: Boolean,
    val isRead: Boolean,
    val status: Status,
    val attachment: NostrAttachment? = null,
    /** NIP-17: the message this one answers (its first `e` tag). */
    val replyTo: String? = null,
    val reactions: List<NostrReaction> = emptyList(),
    /** When a disappearing message is deleted (NIP-40, seconds), or null to keep it. */
    val expiresAtSeconds: Long? = null,
    /** NIP-30 pictures for the custom emoji in [content], by name. */
    val customEmoji: Map<String, String> = emptyMap(),
) {
    enum class Status(
        val code: Int,
    ) {
        Sent(0),
        Sending(1),
        Failed(2),
        ;

        companion object {
            fun from(code: Int) = entries.firstOrNull { it.code == code } ?: Sent
        }
    }
}

/**
 * A Nostr chat in the inbox: who it's with, its latest message, the unread count and
 * whether it's pinned.
 */
@Immutable
internal data class NostrConversation(
    val chatKey: String,
    /** Profile name for one-to-one chats, or the group's name. */
    val displayName: String?,
    /** Names (or null) of each other member, in [NostrChatKey.members] order. */
    val memberNames: List<String?>,
    /** Profile picture URL of the other person (one-to-one chats only). */
    val pictureUrl: String?,
    val lastMessage: NostrMessage,
    val unreadCount: Int,
    val isPinned: Boolean,
) {
    val isGroup: Boolean
        get() = NostrChatKey.isGroup(chatKey)
}

/**
 * A person's public Nostr profile (kind 0): name, picture, NIP-05 address, Lightning
 * address. Cached so chats show names without asking relays each time.
 */
@Immutable
internal data class NostrProfile(
    val pubKey: String,
    val name: String?,
    val picture: String?,
    val nip05: String?,
    val isNip05Verified: Boolean = false,
)

/** A NIP-25 reaction sent inside a chat (NIP-17), so only the chat's members see it. */
@Immutable
internal data class NostrReaction(
    val id: String,
    val target: String,
    val sender: String,
    val emoji: String,
    val createdAtSeconds: Long,
    val isOutgoing: Boolean,
    /** The picture when [emoji] is a custom emoji's `:name:` (NIP-30). */
    val emojiUrl: String? = null,
)

/** Someone the user might want to message, for the new-chat suggestions. */
@Immutable
internal data class NostrPerson(
    val pubKey: String,
    val npub: String,
    val profile: NostrProfile?,
    /** Where they were found: [NostrPeopleSource] bits. */
    val sources: Int,
    /** The profile's NIP-05 address hasn't been checked yet. */
    val isNip05Unchecked: Boolean,
)

/** Where a person in the directory was found (bits of `people.sources`). */
internal object NostrPeopleSource {
    /** Someone with a chat in Twill. */
    const val CHAT = 1

    /** On the user's follow list (kind 3), shared by every Nostr client. */
    const val FOLLOW = 2

    /** Older-style DMs (NIP-04, kind 4) sent or received in another client. */
    const val LEGACY_DM = 4

    /** Replied to, mentioned, reacted to or zapped the user, or the other way round. */
    const val INTERACTION = 8

    /** Follows the user. */
    const val FOLLOWER = 16

    /** Found by a search relay (only when relay search is on). */
    const val SEARCH = 32

    /** On the user's public mute list: never suggested. */
    const val MUTED = 64

    /** Sources that mean the user knows them, ranked above the rest. */
    const val CLOSE = CHAT or FOLLOW or LEGACY_DM
}

/**
 * A Nostr chat's name, as set by anyone in it (the NIP-17 `subject` tag): a group's name, or
 * what a one-to-one chat is about.
 */
@Immutable
internal data class NostrGroupInfo(
    val chatKey: String,
    val name: String?,
)

/**
 * Nostr DMs, profiles and sync state in Twill's own database (Nostr messages can't live in
 * Android's SMS provider). Reads are cheap queries re-run whenever [changes] ticks.
 */
@Singleton
internal class NostrMessageStore @Inject constructor(
    @param:ApplicationContext context: Context,
) : StateStore {
    private val helper = NostrMessageDatabase(context)

    /** Messages on their way in and out (see [NostrInbox] and [NostrOutbox]). */
    val delivery = NostrDeliveryTables { helper.writableDatabase }
    private val changes = MutableStateFlow(0L)

    /** The people directory and the profiles fetched for it (see [NostrDirectory]). */
    val people = NostrPeopleTables(
        database = { helper.writableDatabase },
        onChange = { notifyChanged() },
    )

    /** Per-chat counters, so an open chat only re-reads its messages when they change. */
    private val chatVersions = ConcurrentHashMap<String, MutableStateFlow<Long>>()

    private fun chatVersion(chatKey: String) =
        chatVersions.getOrPut(chatKey) { MutableStateFlow(0L) }

    /** Wakes up when the next disappearing message is due, to delete it. */
    private val expiryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var expiryJob: Job? = null

    /**
     * Deletes disappearing messages whose time has come, then waits for the next one. Run on
     * startup and whenever a disappearing message is stored.
     */
    fun deleteExpired() {
        val now = nowSeconds()
        val db = helper.writableDatabase
        val expired = db.rawQuery(
            "SELECT id, peer FROM messages WHERE expires_at IS NOT NULL AND expires_at <= ?",
            arrayOf(now.toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1))
            }
        }
        expired.forEach { (id, _) -> deleteMessage(id) }
        val next = db.rawQuery(
            "SELECT MIN(expires_at) FROM messages WHERE expires_at IS NOT NULL",
            null,
        ).use { cursor ->
            if (cursor.moveToFirst() &&
                !cursor.isNull(0)
            ) {
                cursor.getLong(0)
            } else {
                null
            }
        }
        expiryJob?.cancel()
        if (next != null) {
            expiryJob = expiryScope.launch {
                delay(((next - now).coerceAtLeast(1)) * MILLIS_PER_SECOND)
                deleteExpired()
            }
        }
    }

    /** How long new messages in [chatKey] last (seconds), or 0 when they don't disappear. */
    fun disappearAfter(chatKey: String): Flow<Long> =
        chatVersion(chatKey).map { queryDisappearAfter(chatKey) }.flowOn(Dispatchers.IO)

    fun disappearAfterNow(chatKey: String): Long = queryDisappearAfter(chatKey)

    /**
     * Sets how long new messages in [chatKey] last. Nostr has no shared chat setting for it, so
     * this only affects messages sent from here (each carries its own expiration).
     */
    fun setDisappearAfter(chatKey: String, seconds: Long) {
        val db = helper.writableDatabase
        if (seconds <= 0) {
            db.delete("timers", "peer = ?", arrayOf(chatKey))
        } else {
            db.insertWithOnConflict(
                "timers",
                null,
                ContentValues().apply {
                    put("peer", chatKey)
                    put("seconds", seconds)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
        notifyChanged(chatKey)
    }

    private fun queryDisappearAfter(chatKey: String): Long = helper.readableDatabase.rawQuery(
        "SELECT seconds FROM timers WHERE peer = ?",
        arrayOf(chatKey),
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }

    fun conversations(): Flow<List<NostrConversation>> =
        changes.map { queryConversations() }.flowOn(Dispatchers.IO)

    /** The newest [limit] messages of [chatKey], oldest first. Re-read only when it changes. */
    fun messages(chatKey: String, limit: Int): Flow<List<NostrMessage>> =
        chatVersion(chatKey).map { queryMessages(chatKey, limit) }.flowOn(Dispatchers.IO)

    fun profile(pubKey: String): Flow<NostrProfile?> =
        changes.map { queryProfile(pubKey) }.flowOn(Dispatchers.IO)

    fun profiles(pubKeys: List<String>): Flow<Map<String, NostrProfile>> =
        changes.map { pubKeys.mapNotNull(::queryProfile).associateBy(NostrProfile::pubKey) }
            .flowOn(Dispatchers.IO)

    fun group(chatKey: String): Flow<NostrGroupInfo> =
        changes.map { NostrGroupInfo(chatKey, queryGroupName(chatKey)) }.flowOn(Dispatchers.IO)

    /**
     * People whose name, NIP-05 address, npub or hex key contains [query], best matches first:
     * names and addresses starting with it, then people the user knows (chats, follows, DMs),
     * then the most interactions. Muted people are left out. Re-read when the store changes.
     */
    fun suggestPeople(query: String, limit: Int): Flow<List<NostrPerson>> =
        changes.map { people.search(query.trim(), limit) }.flowOn(Dispatchers.IO)

    /** Everyone with a chat (one-to-one or group member), for seeding the directory. */
    fun chatPeople(): List<String> {
        helper.readableDatabase.rawQuery("SELECT DISTINCT peer FROM messages", null).use { cursor ->
            return buildList {
                while (cursor.moveToNext()) addAll(NostrChatKey.members(cursor.getString(0)))
            }.distinct()
        }
    }

    /**
     * Inserts a message unless one with the same id already exists. Returns true if added. One
     * that was deleted, even before it arrived, isn't added. [rumorJson] is what our own message
     * said exactly, kept so trying again sends the same one.
     */
    fun insertMessage(message: NostrMessage, rumorJson: String? = null): Boolean {
        if (isDeleted(message.id, message.chatKey, message.senderPubKey)) return false
        val rowId = helper.writableDatabase.insertWithOnConflict(
            "messages",
            null,
            message.toValues().apply { put("rumor", rumorJson) },
            SQLiteDatabase.CONFLICT_IGNORE,
        )
        if (rowId != -1L) notifyChanged(message.chatKey)
        return rowId != -1L
    }

    /** Adds a reaction in [chatKey] unless stored or deleted already. True if added. */
    fun insertReaction(chatKey: String, reaction: NostrReaction): Boolean {
        if (isDeleted(reaction.id, chatKey, reaction.sender)) return false
        val values = ContentValues().apply {
            put("id", reaction.id)
            put("peer", chatKey)
            put("target", reaction.target)
            put("sender", reaction.sender)
            put("content", reaction.emoji)
            put("created_at", reaction.createdAtSeconds)
            put("outgoing", if (reaction.isOutgoing) 1 else 0)
            put("emoji_url", reaction.emojiUrl)
        }
        val rowId = helper.writableDatabase.insertWithOnConflict(
            "reactions",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE,
        )
        if (rowId != -1L) notifyChanged(chatKey)
        return rowId != -1L
    }

    /** The picture of the first [emoji] reaction on [messageId], to send it on (NIP-30). */
    fun customEmojiOn(chatKey: String, messageId: String, emoji: String): String? =
        queryReactions(chatKey)[messageId]?.firstNotNullOfOrNull { reaction ->
            reaction.emojiUrl?.takeIf { reaction.emoji == emoji }
        }

    fun message(id: String): NostrMessage? {
        return helper.readableDatabase.rawQuery(
            "SELECT * FROM messages WHERE id = ?",
            arrayOf(id),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.toMessage() else null }
    }

    /** What our own message [id] said exactly, if it was kept. */
    fun rumorJson(id: String): String? = helper.readableDatabase.rawQuery(
        "SELECT rumor FROM messages WHERE id = ?",
        arrayOf(id),
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    /**
     * Marks messages cut off while sending (Twill was closed during an upload, say) as not sent.
     * Those with copies still in the outbox are left alone: they go out by themselves.
     */
    fun failInterrupted(beforeSeconds: Long) {
        val failed = ContentValues().apply { put("status", NostrMessage.Status.Failed.code) }
        val changed = helper.writableDatabase.update(
            "messages",
            failed,
            "status = ? AND created_at < ? AND id NOT IN (SELECT rumor_id FROM outbox)",
            arrayOf(NostrMessage.Status.Sending.code.toString(), beforeSeconds.toString()),
        )
        if (changed > 0) notifyChanged()
    }

    fun updateStatus(id: String, status: NostrMessage.Status) {
        helper.writableDatabase.update(
            "messages",
            ContentValues().apply { put("status", status.code) },
            "id = ?",
            arrayOf(id),
        )
        notifyChanged(chatKeyOf(id))
    }

    fun setAttachmentLocalPath(id: String, path: String) {
        helper.writableDatabase.update(
            "messages",
            ContentValues().apply { put("local_path", path) },
            "id = ?",
            arrayOf(id),
        )
        notifyChanged(chatKeyOf(id))
    }

    fun deleteMessage(id: String) {
        val message = message(id)
        message?.attachment?.localPath?.let { File(it).delete() }
        delivery.cancelOutgoing(id)
        helper.writableDatabase.delete("messages", "id = ?", arrayOf(id))
        helper.writableDatabase.delete("reactions", "target = ?", arrayOf(id))
        notifyChanged(message?.chatKey)
    }

    /**
     * Removes the messages and reactions among [ids] that [sender] wrote in [chatKey]: a
     * NIP-17 deletion, which may only take back the deleter's own messages. Relays send in no
     * particular order, so one that arrives before its message is remembered until it does.
     */
    fun deleteFromSender(chatKey: String, ids: List<String>, sender: String) {
        if (ids.isEmpty()) return
        val db = helper.writableDatabase
        ids.forEach { id ->
            rememberDeleted(id, chatKey, sender)
            val message = message(id)
            if (message != null && message.chatKey == chatKey && message.senderPubKey == sender) {
                deleteMessage(id)
            }
            db.delete(
                "reactions",
                "id = ? AND peer = ? AND sender = ?",
                arrayOf(id, chatKey, sender),
            )
        }
        notifyChanged(chatKey)
    }

    /** Deletes the message [id], which stays away even if it's ever sent to us again. */
    fun deleteForGood(id: String) {
        message(id)?.let { rememberDeleted(id, it.chatKey, it.senderPubKey) }
        deleteMessage(id)
    }

    /** Kept with chat and sender, so nobody can delete what someone else wrote. */
    private fun rememberDeleted(id: String, chatKey: String, sender: String) {
        val values = ContentValues().apply {
            put("id", id)
            put("peer", chatKey)
            put("sender", sender)
        }
        helper.writableDatabase.insertWithOnConflict(
            "deleted",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE,
        )
    }

    private fun isDeleted(id: String, chatKey: String, sender: String): Boolean =
        helper.readableDatabase.rawQuery(
            "SELECT 1 FROM deleted WHERE id = ? AND peer = ? AND sender = ?",
            arrayOf(id, chatKey, sender),
        ).use { it.moveToFirst() }

    fun markConversationRead(chatKey: String) {
        val updated = helper.writableDatabase.update(
            "messages",
            ContentValues().apply { put("is_read", 1) },
            "peer = ? AND is_read = 0",
            arrayOf(chatKey),
        )
        if (updated > 0) notifyChanged(chatKey)
    }

    fun setConversationRead(chatKey: String, isRead: Boolean) {
        if (isRead) {
            markConversationRead(chatKey)
            return
        }
        // "Mark as unread" flags the newest incoming message.
        helper.writableDatabase.execSQL(
            "UPDATE messages SET is_read = 0 WHERE id = (" +
                "SELECT id FROM messages WHERE peer = ? AND outgoing = 0 " +
                "ORDER BY created_at DESC LIMIT 1)",
            arrayOf(chatKey),
        )
        notifyChanged(chatKey)
    }

    fun setPinned(chatKey: String, isPinned: Boolean) {
        val db = helper.writableDatabase
        if (isPinned) {
            db.insertWithOnConflict(
                "pinned",
                null,
                ContentValues().apply { put("peer", chatKey) },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
        } else {
            db.delete("pinned", "peer = ?", arrayOf(chatKey))
        }
        notifyChanged()
    }

    fun deleteConversation(chatKey: String) {
        val db = helper.writableDatabase
        db.rawQuery(
            "SELECT local_path FROM messages WHERE peer = ? AND local_path IS NOT NULL",
            arrayOf(chatKey),
        ).use { cursor -> while (cursor.moveToNext()) File(cursor.getString(0)).delete() }
        db.execSQL(
            "DELETE FROM outbox WHERE rumor_id IN (SELECT id FROM messages WHERE peer = ?)",
            arrayOf(chatKey),
        )
        db.delete("messages", "peer = ?", arrayOf(chatKey))
        db.delete("reactions", "peer = ?", arrayOf(chatKey))
        db.delete("pinned", "peer = ?", arrayOf(chatKey))
        db.delete("groups", "chat_key = ?", arrayOf(chatKey))
        db.delete("timers", "peer = ?", arrayOf(chatKey))
        notifyChanged(chatKey)
    }

    fun upsertProfile(profile: NostrProfile) {
        helper.writableDatabase.insertWithOnConflict(
            "profiles",
            null,
            ContentValues().apply {
                put("pubkey", profile.pubKey)
                put("name", profile.name)
                put("picture", profile.picture)
                put("nip05", profile.nip05)
                put("nip05_verified", if (profile.isNip05Verified) 1 else 0)
                put("nip05_checked", 1)
                put("updated_at", System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        notifyChanged()
    }

    fun profileUpdatedAt(pubKey: String): Long? {
        helper.readableDatabase.rawQuery(
            "SELECT updated_at FROM profiles WHERE pubkey = ?",
            arrayOf(pubKey),
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getLong(0) else null
        }
    }

    /**
     * Records a group name. Names arrive as NIP-17 `subject` tags; the newest one wins.
     * [isPendingSend] marks a name the user set here that still needs to go out with the
     * next message.
     */
    fun setGroupName(
        chatKey: String,
        name: String?,
        atSeconds: Long,
        isPendingSend: Boolean = false,
    ) {
        val db = helper.writableDatabase
        val currentAt = db.rawQuery(
            "SELECT name_at FROM groups WHERE chat_key = ?",
            arrayOf(chatKey),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
        if (currentAt != null && currentAt > atSeconds && !isPendingSend) return

        db.insertWithOnConflict(
            "groups",
            null,
            ContentValues().apply {
                put("chat_key", chatKey)
                put("name", name?.takeIf { it.isNotBlank() })
                put("name_at", atSeconds)
                put("subject_pending", if (isPendingSend) 1 else 0)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        notifyChanged()
    }

    /** A locally set group name that hasn't been sent yet ("" to clear it), or null. */
    fun pendingGroupSubject(chatKey: String): String? {
        helper.readableDatabase.rawQuery(
            "SELECT name FROM groups WHERE chat_key = ? AND subject_pending = 1",
            arrayOf(chatKey),
        ).use { cursor -> return if (cursor.moveToFirst()) cursor.getString(0) ?: "" else null }
    }

    fun clearPendingGroupSubject(chatKey: String) {
        helper.writableDatabase.update(
            "groups",
            ContentValues().apply { put("subject_pending", 0) },
            "chat_key = ?",
            arrayOf(chatKey),
        )
    }

    override fun readState(key: String): String? {
        helper.readableDatabase.rawQuery(
            "SELECT value FROM state WHERE key = ?",
            arrayOf(key),
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    override fun writeState(key: String, value: String) {
        helper.writableDatabase.insertWithOnConflict(
            "state",
            null,
            ContentValues().apply {
                put("key", key)
                put("value", value)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    /** Wipes everything; used when the user signs out. */
    fun clearAll() {
        val db = helper.writableDatabase
        db.rawQuery("SELECT local_path FROM messages WHERE local_path IS NOT NULL", null)
            .use { cursor -> while (cursor.moveToNext()) File(cursor.getString(0)).delete() }
        val tables = NostrDeliveryTables.TABLES + listOf(
            "messages",
            "seen_wraps",
            "profiles",
            "pinned",
            "state",
            "groups",
            "people",
            "reactions",
            "timers",
            "deleted",
        )
        tables.forEach { table -> db.delete(table, null, null) }
        notifyChanged()
        chatVersions.values.forEach { it.value += 1 }
    }

    /**
     * Tells readers something changed: the conversation list always, and [chatKey]'s messages
     * when given (null for changes that don't touch messages, like profiles or pins).
     */
    private fun notifyChanged(chatKey: String? = null) {
        changes.value = changes.value + 1
        chatKey?.let { chatVersions[it]?.let { version -> version.value += 1 } }
    }

    private fun chatKeyOf(messageId: String): String? =
        helper.readableDatabase.rawQuery(
            "SELECT peer FROM messages WHERE id = ?",
            arrayOf(messageId),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    private fun queryConversations(): List<NostrConversation> {
        val db = helper.readableDatabase
        val pinned = db.rawQuery("SELECT peer FROM pinned", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        val profiles = db.rawQuery("SELECT pubkey, name, picture FROM profiles", null)
            .use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) {
                        put(cursor.getString(0), cursor.getString(1) to cursor.getString(2))
                    }
                }
            }
        val groupNames = db.rawQuery("SELECT chat_key, name FROM groups", null).use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1)) }
        }

        val sql = """
            SELECT m.*,
                (SELECT COUNT(*) FROM messages u
                    WHERE u.peer = m.peer AND u.is_read = 0 AND u.outgoing = 0) AS unread
            FROM messages m
            WHERE m.created_at = (SELECT MAX(created_at) FROM messages x WHERE x.peer = m.peer)
            GROUP BY m.peer
            ORDER BY m.created_at DESC
        """.trimIndent()

        return db.rawQuery(sql, null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val message = cursor.toMessage()
                    val key = message.chatKey
                    val isGroup = NostrChatKey.isGroup(key)
                    add(
                        NostrConversation(
                            chatKey = key,
                            displayName = if (isGroup) groupNames[key] else profiles[key]?.first,
                            memberNames = NostrChatKey.members(key).map { profiles[it]?.first },
                            pictureUrl = if (isGroup) null else profiles[key]?.second,
                            lastMessage = message,
                            unreadCount = cursor.getInt(cursor.getColumnIndexOrThrow("unread")),
                            isPinned = key in pinned,
                        ),
                    )
                }
            }
        }
    }

    /**
     * Messages of [chatKey] whose text contains [query] (ignoring ASCII case), newest first, each
     * with how many of the chat's newest messages must be loaded to include it.
     */
    suspend fun search(chatKey: String, query: String): List<TwillSearchHit> =
        withContext(Dispatchers.IO) {
            helper.readableDatabase.rawQuery(
                """
                SELECT m.id,
                    (SELECT COUNT(*) FROM messages n WHERE n.peer = m.peer AND
                        (n.created_at > m.created_at OR
                            (n.created_at = m.created_at AND n.rowid >= m.rowid)))
                FROM messages m
                WHERE m.peer = ? AND m.content LIKE ? ESCAPE '\'
                ORDER BY m.created_at DESC, m.rowid DESC
                LIMIT $MAX_SEARCH_HITS
                """.trimIndent(),
                arrayOf(chatKey, "%" + escapeLike(query) + "%"),
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(TwillSearchHit(cursor.getString(0), cursor.getInt(1)))
                    }
                }
            }
        }

    /** Messages in any chat whose text contains [query] (ignoring ASCII case), newest first. */
    suspend fun searchAll(query: String): List<TwillMessageHit> = withContext(Dispatchers.IO) {
        helper.readableDatabase.rawQuery(
            """
            SELECT id, peer, content, created_at, outgoing FROM messages
            WHERE content LIKE ? ESCAPE '\'
            ORDER BY created_at DESC, rowid DESC
            LIMIT $MAX_GLOBAL_SEARCH_HITS
            """.trimIndent(),
            arrayOf("%" + escapeLike(query) + "%"),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        TwillMessageHit(
                            chatId = cursor.getString(cursor.getColumnIndexOrThrow("peer")),
                            messageId = cursor.getString(cursor.getColumnIndexOrThrow("id")),
                            text = cursor.getString(cursor.getColumnIndexOrThrow("content")),
                            timeMillis = MILLIS_PER_SECOND *
                                cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
                            isOutgoing =
                                cursor.getInt(cursor.getColumnIndexOrThrow("outgoing")) != 0,
                        ),
                    )
                }
            }
        }
    }

    private fun queryMessages(chatKey: String, limit: Int): List<NostrMessage> {
        val messages = helper.readableDatabase.rawQuery(
            "SELECT * FROM messages WHERE peer = ? ORDER BY created_at DESC, rowid DESC LIMIT ?",
            arrayOf(chatKey, limit.toString()),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.toMessage()) }
        }.asReversed()
        val reactions = queryReactions(chatKey)
        if (reactions.isEmpty()) return messages
        return messages.map { message ->
            reactions[message.id]?.let { message.copy(reactions = it) } ?: message
        }
    }

    /** [chatKey]'s reactions by the message they're on, oldest first. */
    private fun queryReactions(chatKey: String): Map<String, List<NostrReaction>> =
        helper.readableDatabase.rawQuery(
            "SELECT * FROM reactions WHERE peer = ? ORDER BY created_at",
            arrayOf(chatKey),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        NostrReaction(
                            id = cursor.getString(cursor.getColumnIndexOrThrow("id")),
                            target = cursor.getString(cursor.getColumnIndexOrThrow("target")),
                            sender = cursor.getString(cursor.getColumnIndexOrThrow("sender")),
                            emoji = cursor.getString(cursor.getColumnIndexOrThrow("content")),
                            createdAtSeconds =
                                cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
                            isOutgoing =
                                cursor.getInt(cursor.getColumnIndexOrThrow("outgoing")) == 1,
                            emojiUrl = cursor.getStringOrNull("emoji_url"),
                        ),
                    )
                }
            }
        }.groupBy { it.target }

    private fun queryProfile(pubKey: String): NostrProfile? {
        return helper.readableDatabase.rawQuery(
            "SELECT * FROM profiles WHERE pubkey = ?",
            arrayOf(pubKey),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            NostrProfile(
                pubKey = pubKey,
                name = cursor.getStringOrNull("name"),
                picture = cursor.getStringOrNull("picture"),
                nip05 = cursor.getStringOrNull("nip05"),
                isNip05Verified = cursor.getIntOrNull("nip05_verified") == 1,
            )
        }
    }

    private fun queryGroupName(chatKey: String): String? {
        helper.readableDatabase.rawQuery(
            "SELECT name FROM groups WHERE chat_key = ?",
            arrayOf(chatKey),
        ).use { cursor -> return if (cursor.moveToFirst()) cursor.getString(0) else null }
    }

    companion object {
        /** Older messages don't raise notifications (`state` key, seconds). */
        const val STATE_NOTIFY_SINCE = "notify_since"

        /** When the user signed in: messages from before are history, not unread (seconds). */
        const val STATE_SIGNED_IN_AT = "signed_in_at"
        private const val MAX_SEARCH_HITS = 500
        private const val MAX_GLOBAL_SEARCH_HITS = 100
    }
}
