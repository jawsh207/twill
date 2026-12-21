package com.android.messaging.nostr

import android.content.ContentValues
import android.database.Cursor
import com.android.messaging.nostr.core.CustomEmoji

/** How a `messages` row stores what kind of message it is: NIP-17's kinds. */
internal const val KIND_TEXT = 14
internal const val KIND_FILE = 15

/** The `messages` row for this message (without its rumor). */
internal fun NostrMessage.toValues() = ContentValues().apply {
    put("id", id)
    put("peer", chatKey)
    put("sender", senderPubKey)
    put("content", content)
    put("created_at", createdAtSeconds)
    put("expires_at", expiresAtSeconds)
    put("outgoing", if (isOutgoing) 1 else 0)
    put("is_read", if (isRead) 1 else 0)
    put("status", status.code)
    put("reply_to", replyTo)
    put("emoji", CustomEmoji.encode(customEmoji))
    val file = attachment
    if (file == null) {
        put("kind", KIND_TEXT)
    } else {
        put("kind", KIND_FILE)
        put("file_url", file.url)
        put("file_mime", file.mimeType)
        put("file_key", file.keyHex)
        put("file_nonce", file.nonceHex)
        put("file_algo", file.algorithm)
        put("file_hash", file.encryptedHash)
        put("file_size", file.size)
        put("file_width", file.width)
        put("file_height", file.height)
        put("file_name", file.fileName)
        put("local_path", file.localPath)
    }
}

/** The message in this `messages` row. */
internal fun Cursor.toMessage(): NostrMessage {
    val isFile = getIntOrNull("kind") == KIND_FILE
    return NostrMessage(
        id = getString(getColumnIndexOrThrow("id")),
        chatKey = getString(getColumnIndexOrThrow("peer")),
        senderPubKey = getString(getColumnIndexOrThrow("sender")),
        content = getString(getColumnIndexOrThrow("content")),
        createdAtSeconds = getLong(getColumnIndexOrThrow("created_at")),
        expiresAtSeconds = getLongOrNull("expires_at"),
        isOutgoing = getInt(getColumnIndexOrThrow("outgoing")) == 1,
        isRead = getInt(getColumnIndexOrThrow("is_read")) == 1,
        status = NostrMessage.Status.from(getInt(getColumnIndexOrThrow("status"))),
        replyTo = getStringOrNull("reply_to"),
        customEmoji = CustomEmoji.decode(getStringOrNull("emoji")),
        attachment = if (isFile) {
            NostrAttachment(
                url = getStringOrNull("file_url").orEmpty(),
                mimeType = getStringOrNull("file_mime"),
                keyHex = getStringOrNull("file_key").orEmpty(),
                nonceHex = getStringOrNull("file_nonce").orEmpty(),
                algorithm = getStringOrNull("file_algo") ?: "aes-gcm",
                encryptedHash = getStringOrNull("file_hash"),
                size = getLongOrNull("file_size"),
                width = getIntOrNull("file_width"),
                height = getIntOrNull("file_height"),
                fileName = getStringOrNull("file_name"),
                localPath = getStringOrNull("local_path"),
            )
        } else {
            null
        },
    )
}

/** The [column]'s text; null if it is null or the query didn't select it. */
internal fun Cursor.getStringOrNull(column: String): String? {
    val index = getColumnIndex(column)
    return if (index < 0 || isNull(index)) null else getString(index)
}

/** The [column]'s number; null if it is null or the query didn't select it. */
internal fun Cursor.getIntOrNull(column: String): Int? {
    val index = getColumnIndex(column)
    return if (index < 0 || isNull(index)) null else getInt(index)
}

/** The [column]'s number; null if it is null or the query didn't select it. */
internal fun Cursor.getLongOrNull(column: String): Long? {
    val index = getColumnIndex(column)
    return if (index < 0 || isNull(index)) null else getLong(index)
}
