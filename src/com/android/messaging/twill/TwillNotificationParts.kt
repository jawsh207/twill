package com.android.messaging.twill

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.LocusIdCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.android.messaging.R
import com.android.messaging.datamodel.BugleNotifications
import com.android.messaging.twill.TwillNotificationPictures.ringedIcon
import com.android.messaging.twill.TwillNotificationTargets.bubbleIntent
import com.android.messaging.twill.TwillNotificationTargets.tag
import com.android.messaging.twill.TwillNotifications.ACTION_DELETE
import com.android.messaging.twill.TwillNotifications.ACTION_MARK_READ
import com.android.messaging.twill.TwillNotifications.ACTION_REPLY
import com.android.messaging.twill.TwillNotifications.BUBBLE_HEIGHT_DP
import com.android.messaging.twill.TwillNotifications.EXTRA_CHAT_ID
import com.android.messaging.twill.TwillNotifications.EXTRA_MESSAGE_IDS
import com.android.messaging.twill.TwillNotifications.EXTRA_PROTOCOL
import com.android.messaging.twill.TwillNotifications.EXTRA_REPLY
import com.android.messaging.ui.MainActivity
import com.android.messaging.ui.conversation.ConversationActivity
import com.android.messaging.util.AvatarUriUtil
import com.android.messaging.util.LogUtil
import java.security.MessageDigest
import java.util.Locale

/** The pictures in Twill's notifications: avatars, conversation icons and protocol icons. */
internal object TwillNotificationPictures {
    private const val SELF_KEY = "twill:self"

    fun selfPerson(context: Context) = Person.Builder()
        .setName(context.getString(R.string.unknown_self_participant))
        .setKey(SELF_KEY)
        .build()

    /** A circular picture, or SMS's letter avatar for [name] when there is no picture. */
    fun avatarBitmap(
        context: Context,
        picture: Bitmap?,
        name: String,
        identifier: String,
    ): Bitmap? = picture?.let { circular(context, it) }
        ?: runCatching {
            BugleNotifications.getAvatarBitmap(
                context,
                AvatarUriUtil.createAvatarUri(null, name, identifier, null),
            )
        }.getOrNull()

    /**
     * The chat's conversation icon (bubble, Conversations section): the avatar inside a ring
     * in the protocol's colour, where Android puts a white one around SMS avatars.
     */
    fun ringedIcon(protocol: TwillProtocolId, avatar: Bitmap): IconCompat {
        // An adaptive icon: Android shows the middle 72 of its 108 units, cut to a circle.
        val side = RING_ICON_SIZE
        val visible = side * 72f / 108f
        val output = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(ringColor(protocol))
        val inner = visible * RING_AVATAR_FRACTION
        val scale = inner / minOf(avatar.width, avatar.height)
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(
                (side - avatar.width * scale) / 2f,
                (side - avatar.height * scale) / 2f,
            )
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(avatar, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                .apply { setLocalMatrix(matrix) }
        }
        canvas.drawCircle(side / 2f, side / 2f, inner / 2f, paint)
        return IconCompat.createWithAdaptiveBitmap(output)
    }

    /** Nostr's purple and a neutral grey, around avatars in notifications. */
    private val NOSTR_RING = Color.rgb(0x8E, 0x30, 0xEB)

    private val DELTA_CHAT_RING = Color.rgb(0x9E, 0x9E, 0x9E)

    private fun ringColor(protocol: TwillProtocolId) = when (protocol) {
        TwillProtocolId.Nostr -> NOSTR_RING
        TwillProtocolId.DeltaChat -> DELTA_CHAT_RING
    }

    private const val RING_ICON_SIZE = 288

    private const val RING_AVATAR_FRACTION = 0.78f

    private fun circular(context: Context, source: Bitmap): Bitmap {
        val side = context.resources.getDimensionPixelSize(R.dimen.contact_icon_view_normal_size)
        val output = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val scale = side.toFloat() / minOf(source.width, source.height)
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(
                (side - source.width * scale) / 2f,
                (side - source.height * scale) / 2f,
            )
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                .apply { setLocalMatrix(matrix) }
        }
        Canvas(output).drawCircle(side / 2f, side / 2f, side / 2f, paint)
        return output
    }

    @DrawableRes
    fun protocolIcon(protocol: TwillProtocolId) = when (protocol) {
        TwillProtocolId.Nostr -> R.drawable.ic_notification_nostr
        TwillProtocolId.DeltaChat -> R.drawable.ic_notification_deltachat
    }
}

/**
 * What a Twill chat notification is filed under (tag, conversation key) and what tapping it
 * or its bubble opens.
 */
internal object TwillNotificationTargets {
    fun tag(protocol: TwillProtocolId, chatId: String) = protocol.key + ":" + chatId

    /**
     * The chat's shortcut, channel and locus id: "twill:<protocol>:<chat>", with long chat ids
     * (Nostr groups list every member's key) shortened to a hash.
     */
    fun conversationKey(protocol: TwillProtocolId, chatId: String): String {
        val id = if (chatId.length <= MAX_PLAIN_ID_LENGTH) {
            chatId
        } else {
            MessageDigest.getInstance("SHA-256").digest(chatId.toByteArray())
                .joinToString("") { "%02x".format(Locale.ROOT, it) }
                .take(HASHED_ID_LENGTH)
        }
        return "twill:" + protocol.key + ":" + id
    }

    private const val MAX_PLAIN_ID_LENGTH = 64

    private const val HASHED_ID_LENGTH = 32

    private fun chatIntent(context: Context, protocol: TwillProtocolId?, chatId: String?): Intent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (protocol != null && chatId != null) {
            intent.putExtra(EXTRA_PROTOCOL, protocol.key).putExtra(EXTRA_CHAT_ID, chatId)
        }
        return intent
    }

    /**
     * The chat in the screen SMS bubbles use (`ConversationActivity`), the only one Android
     * can embed in a bubble. Also what the chat's launcher shortcut opens, as for SMS.
     */
    fun bubbleIntent(context: Context, protocol: TwillProtocolId, chatId: String) =
        Intent(context, ConversationActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_PROTOCOL, protocol.key)
            .putExtra(EXTRA_CHAT_ID, chatId)

    fun openIntent(
        context: Context,
        protocol: TwillProtocolId?,
        chatId: String?,
    ): PendingIntent = PendingIntent.getActivity(
        context,
        // A request code per chat, so each notification opens its own chat.
        if (protocol != null && chatId != null) tag(protocol, chatId).hashCode() else 0,
        chatIntent(context, protocol, chatId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * A bubble as on SMS: the shortcut's screen in a floating window. The height is in dp
     * rather than a resource id, since Android keeps bubbles across app updates, which can
     * renumber resources (a stale id leaves the bubble at Android's small default height).
     */
    fun bubbleMetadata(key: String) = NotificationCompat.BubbleMetadata.Builder(key)
        .setDesiredHeight(BUBBLE_HEIGHT_DP)
        .build()
}

/**
 * The per-chat parts Android needs to treat a notification as a conversation (channel and
 * shortcut), and posting it.
 */
internal object TwillNotificationConversations {
    private const val TAG = "TwillNotifications"

    fun messagesChannelId(protocol: TwillProtocolId) = protocol.key + "_messages"

    @StringRes
    fun messagesChannelName(protocol: TwillProtocolId) = when (protocol) {
        TwillProtocolId.Nostr -> R.string.nostr_channel_messages
        TwillProtocolId.DeltaChat -> R.string.deltachat_channel_messages
    }

    /** A channel for the chat under its protocol's, as SMS has under "Conversations". */
    fun ensureConversationChannel(
        context: Context,
        protocol: TwillProtocolId,
        key: String,
        title: String,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(key) != null) return
        val parent = manager.getNotificationChannel(messagesChannelId(protocol)) ?: return
        val channel = NotificationChannel(
            key,
            title.ifBlank { context.getString(messagesChannelName(protocol)) },
            parent.importance,
        ).apply {
            setSound(parent.sound, parent.audioAttributes)
            enableVibration(parent.shouldVibrate())
            setConversationId(parent.id, key)
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * A long-lived shortcut for the chat, which makes Android treat the notification as a
     * conversation (Conversations section, priority and bubble settings), as SMS does.
     */
    fun pushShortcut(
        context: Context,
        protocol: TwillProtocolId,
        chatId: String,
        key: String,
        title: String,
        person: Person,
        avatar: Bitmap?,
    ) {
        runCatching {
            val shortcut = ShortcutInfoCompat.Builder(context, key)
                .setShortLabel(title.ifBlank { context.getString(messagesChannelName(protocol)) })
                .setLocusId(LocusIdCompat(key))
                .setLongLived(true)
                .setPerson(person)
                .setIcon(
                    avatar?.let { ringedIcon(protocol, it) }
                        ?: IconCompat.createWithResource(
                            context,
                            R.drawable.ic_launcher_foreground
                        ),
                )
                .setIntent(bubbleIntent(context, protocol, chatId))
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
        }.onFailure { LogUtil.w(TAG, "Shortcut failed: ${it.javaClass.simpleName}") }
    }

    fun post(manager: NotificationManagerCompat, tag: String, notification: Notification) {
        catchingFailures { manager.notify(tag, 0, notification) }.onFailure { exception ->
            // A revoked notification permission needs no note.
            if (exception !is SecurityException) {
                LogUtil.w(TAG, "Could not post notification: ${exception.javaClass.simpleName}")
            }
        }
    }

    fun activeNotification(context: Context, tag: String): Notification? =
        context.getSystemService(NotificationManager::class.java)
            ?.activeNotifications
            ?.firstOrNull { it.tag == tag && it.id == 0 }
            ?.notification
}

/** The Mark as read, Reply and Delete buttons on a Twill chat notification. */
internal object TwillNotificationActions {
    fun markReadAction(
        context: Context,
        protocol: TwillProtocolId,
        chatId: String,
        messageIds: List<String>,
    ) = NotificationCompat.Action.Builder(
        0,
        context.getString(R.string.mark_as_read),
        actionIntent(context, ACTION_MARK_READ, protocol, chatId, messageIds, isMutable = false),
    )
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
        .setShowsUserInterface(false)
        .build()

    fun replyAction(
        context: Context,
        protocol: TwillProtocolId,
        chatId: String,
    ): NotificationCompat.Action {
        val label = context.getString(R.string.notification_reply_prompt)
        return NotificationCompat.Action.Builder(
            0,
            label,
            actionIntent(context, ACTION_REPLY, protocol, chatId, emptyList(), isMutable = true),
        )
            .addRemoteInput(RemoteInput.Builder(EXTRA_REPLY).setLabel(label).build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .setAllowGeneratedReplies(true)
            .build()
    }

    fun deleteAction(
        context: Context,
        protocol: TwillProtocolId,
        chatId: String,
        messageIds: List<String>,
    ) = NotificationCompat.Action.Builder(
        0,
        context.getString(R.string.action_delete),
        actionIntent(context, ACTION_DELETE, protocol, chatId, messageIds, isMutable = false),
    )
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_DELETE)
        .setShowsUserInterface(false)
        .build()

    private fun actionIntent(
        context: Context,
        action: String,
        protocol: TwillProtocolId,
        chatId: String,
        messageIds: List<String>,
        isMutable: Boolean,
    ): PendingIntent {
        val intent = Intent(context, TwillNotificationActionReceiver::class.java)
            .setAction(action)
            // One pending intent per chat and action; updated with the messages now shown.
            .setIdentifier(tag(protocol, chatId))
            .putExtra(EXTRA_PROTOCOL, protocol.key)
            .putExtra(EXTRA_CHAT_ID, chatId)
            .putExtra(EXTRA_MESSAGE_IDS, messageIds.toTypedArray())
        val mutability = if (isMutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(
            context,
            0,
            intent,
            mutability or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
