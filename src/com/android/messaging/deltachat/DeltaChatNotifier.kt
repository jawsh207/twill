package com.android.messaging.deltachat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.DrawableRes
import com.android.messaging.twill.TwillAppVisibility
import com.android.messaging.twill.TwillImages
import com.android.messaging.twill.TwillNotificationMessage
import com.android.messaging.twill.TwillNotifications
import com.android.messaging.twill.TwillProtocolId
import com.android.messaging.twill.catchingFailures
import com.android.messaging.util.LogUtil
import java.io.File

/** Delta Chat message notifications, built from what the core says about each message. */
internal class DeltaChatNotifier(
    private val context: Context,
    private val rpc: DeltaChatRpc,
    private val visibility: TwillAppVisibility,
    @param:DrawableRes private val icon: Int,
    private val account: () -> Int,
) {
    /** Shows message [msgId] of [chatId], unless that chat is muted or open on screen. */
    suspend fun notify(chatId: Int, msgId: Int) {
        if (visibility.isViewing(TwillProtocolId.DeltaChat, chatId.toString())) return
        catchingFailures {
            val account = account()
            if (rpc.call("is_chat_muted", account, chatId) == true) return
            val info = rpc.callObject("get_message_notification_info", account, msgId)
            val message = rpc.callObject("get_messages", account, listOf(msgId))
                .optJSONObject(msgId.toString())
            val sender = message?.optJSONObject("sender")
            val chat = rpc.callObject("get_full_chat_by_id", account, chatId)
            val isGroup = chat.optString("chatType") != "Single"
            val senderName = sender?.optString("displayName")?.takeIf { it.isNotBlank() }
                ?: info.optStringOrNull("summaryPrefix")?.takeIf { it.isNotBlank() }
                ?: info.optString("chatName")
            TwillNotifications.showMessage(
                context = context,
                protocol = TwillProtocolId.DeltaChat,
                icon = icon,
                chatId = chatId.toString(),
                title = info.optString("chatName"),
                isGroup = isGroup,
                chatPicture = chat.optStringOrNull("profileImage")
                    ?.let { TwillImages.loadLocalAvatar(it) },
                message = TwillNotificationMessage(
                    id = msgId.toString(),
                    senderKey = message?.optInt("fromId")?.toString() ?: senderName,
                    senderName = senderName,
                    senderPicture = sender?.optStringOrNull("profileImage")
                        ?.let { TwillImages.loadLocalAvatar(it) },
                    text = info.optString("summaryText"),
                    timeMillis = message?.optLong("timestamp")?.takeIf { it > 0 }
                        ?.let { it * MILLIS_PER_SECOND }
                        ?: System.currentTimeMillis(),
                ),
            )
        }.getOrElse { exception ->
            LogUtil.w(TAG, "Notification failed: ${exception.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "DeltaChatProtocol"
        const val MILLIS_PER_SECOND = 1000L
    }
}

/**
 * A copy of [uri] in the cache, under its own name, for the core to send (it copies the file
 * again into its own storage).
 */
internal fun Context.copyForDeltaChat(uri: Uri): File {
    val name =
        contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            ?.replace('/', '_')
            ?: "file"
    val dir = File(cacheDir, "deltachat-outgoing/" + System.nanoTime()).apply {
        mkdirs()
    }
    val target = File(dir, name)
    contentResolver.openInputStream(uri)?.use { input ->
        target.outputStream().use { input.copyTo(it) }
    } ?: throw DeltaChatRpcException("Can't read the file")
    return target
}
