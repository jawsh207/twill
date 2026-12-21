package com.android.messaging.twill

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationCompat.MessagingStyle
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.LocusIdCompat
import androidx.core.graphics.drawable.IconCompat
import com.android.messaging.R
import com.android.messaging.twill.TwillNotificationActions.deleteAction
import com.android.messaging.twill.TwillNotificationActions.markReadAction
import com.android.messaging.twill.TwillNotificationActions.replyAction
import com.android.messaging.twill.TwillNotificationConversations.activeNotification
import com.android.messaging.twill.TwillNotificationConversations.ensureConversationChannel
import com.android.messaging.twill.TwillNotificationConversations.messagesChannelId
import com.android.messaging.twill.TwillNotificationConversations.messagesChannelName
import com.android.messaging.twill.TwillNotificationConversations.post
import com.android.messaging.twill.TwillNotificationConversations.pushShortcut
import com.android.messaging.twill.TwillNotificationPictures.avatarBitmap
import com.android.messaging.twill.TwillNotificationPictures.protocolIcon
import com.android.messaging.twill.TwillNotificationPictures.selfPerson
import com.android.messaging.twill.TwillNotificationTargets.bubbleMetadata
import com.android.messaging.twill.TwillNotificationTargets.conversationKey
import com.android.messaging.twill.TwillNotificationTargets.openIntent
import com.android.messaging.twill.TwillNotificationTargets.tag
import com.android.messaging.util.LogUtil

/** A message to show in a Twill chat's notification. */
internal data class TwillNotificationMessage(
    /** The protocol's id for the message, used by the Delete button. */
    val id: String,
    /** Stays the same for one sender (a public key, a contact id). */
    val senderKey: String,
    val senderName: String,
    /** The sender's picture, if there is one to show; otherwise a letter avatar like SMS. */
    val senderPicture: Bitmap?,
    val text: String,
    val timeMillis: Long,
)

/**
 * Notifications for Twill's protocols, built like SMS/MMS ones (`BugleNotifications`): a
 * conversation notification per chat (MessagingStyle, sender avatars, a conversation shortcut
 * and its own channel under the protocol's), with Mark as read, Reply and Delete. Plus one
 * shared low-priority channel for the "always connected" service.
 */
internal object TwillNotifications {
    const val CONNECTION_CHANNEL_ID = "twill_connection"

    const val CONNECTION_NOTIFICATION_ID = 0x7417_0001

    const val EXTRA_PROTOCOL = "app.twill.extra.PROTOCOL"

    const val EXTRA_CHAT_ID = "app.twill.extra.CHAT_ID"

    const val EXTRA_MESSAGE_IDS = "app.twill.extra.MESSAGE_IDS"

    const val EXTRA_REPLY = "app.twill.extra.REPLY"

    const val ACTION_MARK_READ = "app.twill.action.NOTIFICATION_MARK_READ"

    const val ACTION_REPLY = "app.twill.action.NOTIFICATION_REPLY"

    const val ACTION_DELETE = "app.twill.action.NOTIFICATION_DELETE"

    private const val TAG = "TwillNotifications"

    /** Android keeps at most this many messages in a MessagingStyle. */
    private const val MAX_MESSAGES = MessagingStyle.MAXIMUM_RETAINED_MESSAGES

    /** Channels from older builds, replaced by [CONNECTION_CHANNEL_ID]. */
    private val OBSOLETE_CHANNELS = listOf("nostr_connection")

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        TwillProtocolId.entries.forEach { protocol ->
            manager.createNotificationChannel(
                NotificationChannel(
                    messagesChannelId(protocol),
                    context.getString(messagesChannelName(protocol)),
                    NotificationManager.IMPORTANCE_HIGH,
                ),
            )
        }
        manager.createNotificationChannel(
            NotificationChannel(
                CONNECTION_CHANNEL_ID,
                context.getString(R.string.twill_channel_connection),
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = context.getString(R.string.twill_channel_connection_description)
                setShowBadge(false)
            },
        )
        OBSOLETE_CHANNELS.forEach(manager::deleteNotificationChannel)
    }

    /** The persistent notification of the shared "always connected" service. */
    fun connectionNotification(context: Context, protocols: List<TwillProtocol>): Notification {
        ensureChannels(context)
        val names = protocols.joinToString(", ") { context.getString(it.text.sectionTitle) }
        val icon = protocols.singleOrNull()?.text?.notificationIcon
            ?: R.drawable.ic_notification_sms
        return Notification.Builder(context, CONNECTION_CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle(context.getString(R.string.twill_connection_title, names))
            .setContentText(context.getString(R.string.twill_connection_text))
            .setContentIntent(openIntent(context, protocol = null, chatId = null))
            .setOngoing(true)
            .build()
    }

    /**
     * Adds [message] to [chatId]'s notification (posting it if there is none), as SMS does:
     * earlier messages still shown stay, up to Android's limit. Call off the main thread.
     */
    fun showMessage(
        context: Context,
        protocol: TwillProtocolId,
        @DrawableRes icon: Int,
        chatId: String,
        title: String,
        isGroup: Boolean,
        /** The group's picture; null for a letter avatar. Unused for one-to-one chats. */
        chatPicture: Bitmap?,
        message: TwillNotificationMessage,
    ) {
        if (!canNotify(context, protocol)) return
        val tag = tag(protocol, chatId)
        val active = activeNotification(context, tag)
        val shownIds = active?.extras?.getStringArray(EXTRA_MESSAGE_IDS)?.toList().orEmpty()
        if (message.id in shownIds) return
        val key = conversationKey(protocol, chatId)
        val senderAvatar =
            avatarBitmap(context, message.senderPicture, message.senderName, message.senderKey)
        val senderKey = protocol.key + ":" + message.senderKey
        val sender = person(message.senderName, senderKey, senderAvatar)
        val style = styleKeepingEarlier(context, active, sender, isGroup, title)
        // Invoices in one line, as in Struthio ("Lightning invoice for 100 sats").
        val text = TwillInvoices.summarize(context, message.text)
        style.addMessage(MessagingStyle.Message(text, message.timeMillis, sender))
        val ids = (shownIds + message.id).takeLast(MAX_MESSAGES)

        val chatAvatar = if (isGroup) avatarBitmap(context, chatPicture, title, chatId) else null
        val conversationPerson = if (isGroup) person(title, key, chatAvatar) else sender
        val avatar = if (isGroup) chatAvatar else senderAvatar
        pushShortcut(context, protocol, chatId, key, title, conversationPerson, avatar)
        ensureConversationChannel(context, protocol, key, title)

        val builder = NotificationCompat.Builder(context, key)
            .setSmallIcon(icon)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(openIntent(context, protocol, chatId))
            .setAutoCancel(true)
            .setWhen(message.timeMillis)
            .setShowWhen(true)
            .setShortcutId(key)
            .setLocusId(LocusIdCompat(key))
            // A bubble, as on SMS: the shortcut's screen in a floating window.
            .setBubbleMetadata(bubbleMetadata(key))
            .addPerson(sender)
            .addExtras(Bundle().apply { putStringArray(EXTRA_MESSAGE_IDS, ids.toTypedArray()) })
            .addAction(markReadAction(context, protocol, chatId, ids))
            .addAction(replyAction(context, protocol, chatId))
            .addAction(deleteAction(context, protocol, chatId, ids))
        post(NotificationManagerCompat.from(context), tag, builder.build())
    }

    /**
     * Shows a reply sent from the notification in it, as SMS does, without sounding again.
     */
    fun showReply(context: Context, protocol: TwillProtocolId, chatId: String, text: String) {
        val tag = tag(protocol, chatId)
        val active = activeNotification(context, tag) ?: return
        val style = MessagingStyle.extractMessagingStyleFromNotification(active) ?: return
        style.addMessage(
            MessagingStyle.Message(text, System.currentTimeMillis(), selfPerson(context)),
        )
        val builder = NotificationCompat.Builder(context, active)
            .setStyle(style)
            .setOnlyAlertOnce(true)
        post(NotificationManagerCompat.from(context), tag, builder.build())
    }

    /**
     * Removes [chatId]'s notification, except while the chat is a bubble; see
     * [cancelKeepingBubble].
     */
    fun cancelChat(context: Context, protocol: TwillProtocolId, chatId: String) {
        cancelKeepingBubble(context, tag(protocol, chatId), 0)
    }

    /**
     * Removes a conversation notification (any protocol, SMS included), except while it is a
     * bubble: Android closes a bubble along with its notification, so then the notification
     * is only hidden from the shade and the bubble stays open.
     */
    @JvmStatic
    fun cancelKeepingBubble(context: Context, tag: String?, id: Int) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val active = manager.activeNotifications.firstOrNull { it.tag == tag && it.id == id }
            ?.notification
        val bubble = active?.bubbleMetadata
        val shortcutId = bubble?.shortcutId
        if (active == null || active.flags and Notification.FLAG_BUBBLE == 0 ||
            shortcutId == null
        ) {
            manager.cancel(tag, id)
            return
        }
        if (bubble.isNotificationSuppressed) return
        val hidden = Notification.Builder.recoverBuilder(context, active)
            .setOnlyAlertOnce(true)
            .setBubbleMetadata(
                Notification.BubbleMetadata.Builder(shortcutId)
                    .setDesiredHeight(BUBBLE_HEIGHT_DP)
                    .setSuppressNotification(true)
                    .build(),
            )
            .build()
        runCatching { manager.notify(tag, id, hidden) }
    }

    /** What [bubbleChat] and [postBubble] did. */
    enum class BubbleResult { Opened, NotAllowed, Failed }

    /**
     * Opens [chatId] in a floating bubble now, from the chat's menu. Android only shows it if
     * Twill may bubble this conversation (Settings > Notifications > Bubbles); otherwise
     * nothing is posted and the caller can send the user there. Call off the main thread.
     */
    fun bubbleChat(
        context: Context,
        protocol: TwillProtocolId,
        chatId: String,
        title: String,
        isGroup: Boolean,
        picture: Bitmap?,
    ): BubbleResult {
        if (!canBubbleAtAll(context)) return BubbleResult.NotAllowed
        ensureChannels(context)
        val key = conversationKey(protocol, chatId)
        val avatar = avatarBitmap(context, picture, title, chatId)
        val person = person(title, if (isGroup) key else protocol.key + ":" + chatId, avatar)
        pushShortcut(context, protocol, chatId, key, title, person, avatar)
        ensureConversationChannel(context, protocol, key, title)
        return postBubble(
            context = context,
            tag = tag(protocol, chatId),
            id = 0,
            channelId = key,
            shortcutId = key,
            person = person,
            title = title,
            isGroup = isGroup,
            smallIcon = protocolIcon(protocol),
            contentIntent = openIntent(context, protocol, chatId),
        )
    }

    /** Notifications and bubbles are on for Twill at all. */
    @JvmStatic
    fun canBubbleAtAll(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return manager.areNotificationsEnabled() && manager.areBubblesEnabled()
    }

    /**
     * Shows a conversation (its shortcut [shortcutId] and channel [channelId] already set up)
     * as an expanded bubble: its current notification if there is one, else an empty
     * conversation notification. Hidden from the shade either way.
     */
    @JvmStatic
    fun postBubble(
        context: Context,
        tag: String?,
        id: Int,
        channelId: String,
        shortcutId: String,
        person: Person,
        title: String,
        isGroup: Boolean,
        @DrawableRes smallIcon: Int,
        contentIntent: PendingIntent,
    ): BubbleResult {
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return BubbleResult.Failed
        val allowed = when (manager.bubblePreference) {
            NotificationManager.BUBBLE_PREFERENCE_ALL -> true
            NotificationManager.BUBBLE_PREFERENCE_SELECTED ->
                manager.getNotificationChannel(channelId)?.canBubble() == true
            else -> false
        }
        if (!allowed) return BubbleResult.NotAllowed

        val metadata = NotificationCompat.BubbleMetadata.Builder(shortcutId)
            .setDesiredHeight(BUBBLE_HEIGHT_DP)
            .setAutoExpandBubble(true)
            .setSuppressNotification(true)
            .build()
        val active = manager.activeNotifications.firstOrNull { it.tag == tag && it.id == id }
            ?.notification
        val builder = if (active != null) {
            NotificationCompat.Builder(context, active)
        } else {
            val style = MessagingStyle(selfPerson(context))
                .setGroupConversation(isGroup)
                .setConversationTitle(if (isGroup) title else null)
            NotificationCompat.Builder(context, channelId)
                .setSmallIcon(smallIcon)
                .setStyle(style)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentTitle(title)
                .setContentIntent(contentIntent)
                .setShortcutId(shortcutId)
                .setLocusId(LocusIdCompat(shortcutId))
                .addPerson(person)
        }
        builder.setBubbleMetadata(metadata).setOnlyAlertOnce(true).setSilent(true)
        return catchingFailures {
            NotificationManagerCompat.from(context).notify(tag, id, builder.build())
            BubbleResult.Opened
        }.getOrElse { exception ->
            // Notifications turned off; anything else is the system refusing this bubble.
            if (exception is SecurityException) {
                BubbleResult.NotAllowed
            } else {
                LogUtil.w(TAG, "Could not bubble chat: ${exception.javaClass.simpleName}")
                BubbleResult.Failed
            }
        }
    }

    /** Where the user lets Twill's conversations bubble. */
    @JvmStatic
    fun bubbleSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Bubble height for every protocol, SMS included. */
    const val BUBBLE_HEIGHT_DP = 600
}

/** Notifications are on, and so is [protocol]'s messages channel (creating the channels). */
private fun canNotify(context: Context, protocol: TwillProtocolId): Boolean {
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled()) return false
    TwillNotifications.ensureChannels(context)
    val parent = manager.getNotificationChannel(messagesChannelId(protocol))
    return parent?.importance != NotificationManager.IMPORTANCE_NONE
}

/** Someone in a notification: [key] stays the same for them, unlike their name or picture. */
private fun person(name: String, key: String, avatar: Bitmap?): Person = Person.Builder()
    .setName(name)
    .setKey(key)
    .setIcon(avatar?.let(IconCompat::createWithBitmap))
    .build()

/**
 * A style holding the messages [active] still shows. Earlier messages from [sender] take their
 * current name and picture (a profile can arrive after the first message, which then showed a
 * key).
 */
private fun styleKeepingEarlier(
    context: Context,
    active: Notification?,
    sender: Person,
    isGroup: Boolean,
    title: String,
): MessagingStyle {
    val style = MessagingStyle(selfPerson(context))
        .setGroupConversation(isGroup)
        .setConversationTitle(if (isGroup) title else null)
    active?.let(MessagingStyle::extractMessagingStyleFromNotification)
        ?.messages
        ?.forEach { earlier ->
            val person = if (earlier.person?.key == sender.key) sender else earlier.person
            style.addMessage(MessagingStyle.Message(earlier.text, earlier.timestamp, person))
        }
    return style
}
