package com.android.messaging.nostr

import android.content.Context
import com.android.messaging.R
import com.android.messaging.twill.TwillAppVisibility
import com.android.messaging.twill.TwillNotificationMessage
import com.android.messaging.twill.TwillNotifications
import com.android.messaging.twill.TwillProtocolId
import kotlinx.coroutines.flow.first

/** Nostr message notifications: who sent it (name, picture) and which chat it's in. */
internal class NostrNotifier(
    private val context: Context,
    private val accountStore: NostrAccountStore,
    private val store: NostrMessageStore,
    private val media: NostrMedia,
    private val visibility: TwillAppVisibility,
) {
    /** Posts a notification for [message] unless its chat is open on screen. */
    suspend fun notify(message: NostrMessage) {
        // Uses the real on-screen state, not the delayed one that keeps relays connected.
        if (visibility.isViewing(TwillProtocolId.Nostr, message.chatKey)) return
        val attachment = message.attachment
        val sender = message.senderPubKey
        val picture = if (accountStore.loadProfilePictures.value) {
            store.profile(sender).first()?.picture?.let { url ->
                runCatching { media.loadAvatar(url) }.getOrNull()
            }
        } else {
            null
        }
        TwillNotifications.showMessage(
            context = context,
            protocol = TwillProtocolId.Nostr,
            icon = R.drawable.ic_notification_nostr,
            chatId = message.chatKey,
            title = chatTitle(message.chatKey),
            isGroup = NostrChatKey.isGroup(message.chatKey),
            chatPicture = null,
            message = TwillNotificationMessage(
                id = message.id,
                senderKey = sender,
                senderName = nameOf(sender),
                senderPicture = picture,
                text = when {
                    attachment?.isImage == true -> context.getString(R.string.nostr_photo)
                    attachment != null -> context.getString(R.string.nostr_file)
                    else -> message.content
                },
                timeMillis = message.createdAtSeconds * 1000,
            ),
        )
    }

    private suspend fun nameOf(pubKey: String): String =
        store.profile(pubKey).first()?.name ?: NostrSignerProvider.shortNpub(pubKey)

    /** One-to-one: the person's name; a group: its name, else the first few members' names. */
    private suspend fun chatTitle(chatKey: String): String {
        if (!NostrChatKey.isGroup(chatKey)) return nameOf(chatKey)
        store.group(chatKey).first().name?.let { return it }
        return NostrChatKey.members(chatKey).take(TITLE_NAMES).map { nameOf(it) }.joinToString(", ")
    }

    private companion object {
        /** A group without a name is called after this many of its people. */
        const val TITLE_NAMES = 3
    }
}
