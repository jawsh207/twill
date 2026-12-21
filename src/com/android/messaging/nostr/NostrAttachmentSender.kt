package com.android.messaging.nostr

import android.net.Uri
import com.android.messaging.nostr.core.Draft
import com.android.messaging.nostr.core.Hex
import com.android.messaging.nostr.core.PrivateFile
import com.android.messaging.nostr.core.PrivateMessages
import com.android.messaging.nostr.core.Signer
import com.android.messaging.nostr.core.nowSeconds
import com.android.messaging.nostr.core.sha256
import com.android.messaging.twill.TwillError
import com.android.messaging.twill.catchingFailures
import com.android.messaging.util.LogUtil

/**
 * The first half of sending a file in a Nostr chat (NIP-17 kind 15): encrypts it, shows it in
 * the chat as sending, uploads it to the media server, and builds the file message. Sealing
 * and sending that message is [NostrMessenger]'s, as for text.
 */
internal class NostrAttachmentSender(
    private val store: NostrMessageStore,
    private val media: NostrMedia,
    private val mediaServer: () -> String,
    private val onError: (TwillError) -> Unit,
) {
    /**
     * Uploads [uri] for [chatKey] and returns the file message with when it should disappear
     * ([expiresAt], asked once uploaded). Null when that failed: [onError] has been told.
     */
    suspend fun upload(
        chatKey: String,
        uri: Uri,
        signer: Signer,
        expiresAt: () -> Long?,
    ): Pair<Draft, Long?>? {
        val prepared = prepare(uri) ?: return null
        val placeholderId = "upload-" + System.nanoTime()
        val pending = pendingAttachment(prepared)
        store.insertMessage(
            NostrMessage(
                id = placeholderId,
                chatKey = chatKey,
                senderPubKey = signer.pubkey,
                content = "",
                createdAtSeconds = nowSeconds(),
                isOutgoing = true,
                isRead = true,
                status = NostrMessage.Status.Sending,
                attachment = pending,
            ),
        )
        val (url, encryptedHash, rumor) =
            uploadFile(prepared, NostrChatKey.members(chatKey), signer) ?: run {
                store.updateStatus(placeholderId, NostrMessage.Status.Failed)
                return null
            }
        val expiry = expiresAt()
        // Swap the placeholder for the real message (same local file).
        store.insertMessage(
            NostrMessage(
                id = rumor.id,
                chatKey = chatKey,
                senderPubKey = signer.pubkey,
                content = "",
                createdAtSeconds = rumor.createdAt,
                isOutgoing = true,
                isRead = true,
                status = NostrMessage.Status.Sending,
                attachment = pending.copy(url = url, encryptedHash = encryptedHash),
                expiresAtSeconds = expiry,
            ),
            rumorJson = rumor.toJson(),
        )
        removePlaceholderKeepingFile(placeholderId)
        if (expiry != null) store.deleteExpired()
        return rumor to expiry
    }

    private suspend fun prepare(uri: Uri): PreparedUpload? = catchingFailures {
        media.prepare(uri)
    }.onFailure { exception ->
        onError(
            if (exception.message == "File is too large") {
                TwillError.FileTooLarge
            } else {
                TwillError.UploadFailed
            },
        )
    }.getOrNull()

    /** How the file shows in the chat while it uploads: from its local copy. */
    private fun pendingAttachment(prepared: PreparedUpload) = NostrAttachment(
        url = "",
        mimeType = prepared.mimeType,
        keyHex = Hex.encode(prepared.key),
        nonceHex = Hex.encode(prepared.nonce),
        algorithm = PrivateMessages.FILE_ALGORITHM,
        encryptedHash = null,
        size = prepared.encrypted.size.toLong(),
        width = prepared.width,
        height = prepared.height,
        fileName = prepared.fileName,
        localPath = prepared.localCopy.absolutePath,
    )

    /** The upload's address, the encrypted file's hash and the file message; null if it failed. */
    private suspend fun uploadFile(
        prepared: PreparedUpload,
        members: List<String>,
        signer: Signer,
    ): Triple<String, String, Draft>? = catchingFailures {
        val url = media.upload(
            encrypted = prepared.encrypted,
            server = mediaServer(),
            signer = signer,
        )
        val encryptedHash = Hex.encode(sha256(prepared.encrypted))
        val rumor = PrivateMessages.file(
            author = signer.pubkey,
            members = members,
            file = PrivateFile(
                url = url,
                mimeType = prepared.mimeType,
                keyHex = Hex.encode(prepared.key),
                nonceHex = Hex.encode(prepared.nonce),
                encryptedHash = encryptedHash,
                originalHash = prepared.originalHash,
                size = prepared.encrypted.size.toLong(),
                width = prepared.width,
                height = prepared.height,
            ),
        )
        Triple(url, encryptedHash, rumor)
    }.onFailure { exception ->
        LogUtil.w(TAG, "Upload failed: ${exception.javaClass.simpleName}: ${exception.message}")
        onError(TwillError.UploadFailed)
    }.getOrNull()

    private fun removePlaceholderKeepingFile(placeholderId: String) {
        // deleteMessage removes the local file, which the real message now points at.
        store.setAttachmentLocalPath(placeholderId, "")
        store.deleteMessage(placeholderId)
    }

    private companion object {
        const val TAG = "NostrMessenger"
    }
}
