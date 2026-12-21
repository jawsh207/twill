package com.android.messaging.deltachat

import com.android.messaging.twill.TwillAttachment
import com.android.messaging.twill.TwillAvatar
import com.android.messaging.twill.TwillChat
import com.android.messaging.twill.TwillMember
import com.android.messaging.twill.TwillMessage
import com.android.messaging.twill.TwillProtocolId
import com.android.messaging.twill.TwillQuote
import com.android.messaging.twill.TwillReaction
import org.json.JSONArray
import org.json.JSONObject

/** The contact id the core gives the user. */
private const val DC_CONTACT_ID_SELF = 1

// Outgoing message states, as the core numbers them.
private const val DC_STATE_OUT_PREPARING = 18
private const val DC_STATE_OUT_PENDING = 20
private const val DC_STATE_OUT_FAILED = 24
private const val DC_STATE_OUT_DELIVERED = 26
private const val DC_STATE_OUT_MDN_RCVD = 28
private val OUTGOING_STATES = 18..28

/**
 * Loaded messages by message id, so a refresh only fetches messages that are new or that
 * an event said changed. Events evict entries; nothing else does, besides size.
 */
internal class DeltaChatCachedMessage(
    val message: TwillMessage,
    val state: Int,
    val isDownloading: Boolean,
)

/** A chat list entry (`ChatListItem`) as [protocol]'s chat; null for any other kind. */
internal fun JSONObject.toChat(protocol: TwillProtocolId): TwillChat? {
    if (optString("kind") != "ChatListItem") return null
    val chatId = optInt("id")
    val name = optString("name")
    val isGroup = optString("chatType") != "Single"
    val status = optInt("summaryStatus")
    val isOutgoing = status in OUTGOING_STATES
    val senderLabel = optString("summaryText1")
    return TwillChat(
        protocol = protocol,
        chatId = chatId.toString(),
        title = name,
        avatar = TwillAvatar(
            name = name,
            ref = optStringOrNull("avatarPath"),
            isGroup = isGroup
        ),
        isGroup = isGroup,
        isPinned = optBoolean("isPinned"),
        unreadCount = optInt("freshMessageCounter"),
        lastMessage = TwillMessage(
            id = optInt("lastMessageId").toString(),
            chatId = chatId.toString(),
            senderId = "",
            text = optString("summaryText2"),
            timeMillis = optLong("lastUpdated"),
            isOutgoing = isOutgoing,
            status = deltaChatStatus(status, isOutgoing),
        ),
        lastSenderName = senderLabel.takeIf { isGroup && !isOutgoing && it.isNotBlank() },
        isRequest = optBoolean("isContactRequest"),
    )
}

/** The core's summary of a message's reactions: each emoji, its count, and whether ours. */
private fun reactionsOf(message: JSONObject): List<TwillReaction> {
    val list = message.optJSONObject("reactions")?.optJSONArray("reactions")
        ?: return emptyList()
    return (0 until list.length()).mapNotNull { index ->
        val reaction = list.optJSONObject(index) ?: return@mapNotNull null
        TwillReaction(
            emoji = reaction.optString("emoji").ifBlank { return@mapNotNull null },
            count = reaction.optInt("count"),
            isMine = reaction.optBoolean("isFromSelf"),
        )
    }.sortedByDescending { it.count }
}

/**
 * The file's type. Voice and audio messages always count as audio, so they play in the
 * chat whichever client recorded them (some name WebM or Ogg recordings as video).
 */
private fun mimeOf(message: JSONObject): String? {
    val mime = message.optStringOrNull("fileMime")
    val viewType = message.optString("viewType")
    return when {
        viewType != "Voice" && viewType != "Audio" -> mime
        mime?.startsWith("audio/") == true -> mime
        else -> "audio/" + (mime?.substringAfter('/', "")?.ifBlank { null } ?: "mp4")
    }
}

/** A message as the core describes it, ready to show and cache. */
internal fun JSONObject.toCached(): DeltaChatCachedMessage {
    val fromId = optInt("fromId")
    val isOutgoing = fromId == DC_CONTACT_ID_SELF
    val file = optStringOrNull("file")
    val downloadState = optString("downloadState")
    val state = optInt("state")
    return DeltaChatCachedMessage(
        message = TwillMessage(
            id = optInt("id").toString(),
            chatId = optInt("chatId").toString(),
            senderId = fromId.toString(),
            text = optString("text"),
            timeMillis = optLong("timestamp") * 1000,
            isOutgoing = isOutgoing,
            status = deltaChatStatus(state, isOutgoing),
            isInfo = optBoolean("isInfo"),
            replyToId = optJSONObject("quote")
                ?.takeIf { it.optString("kind") == "WithMessage" }
                ?.optInt("messageId")
                ?.takeIf { it > 0 }
                ?.toString(),
            quote = optJSONObject("quote")?.let { quote ->
                TwillQuote(
                    author = quote.optStringOrNull("overrideSenderName")
                        ?: quote.optStringOrNull("authorDisplayName"),
                    text = quote.optString("text"),
                )
            },
            reactions = reactionsOf(this),
            attachment = when {
                file != null || downloadState == "Available" -> TwillAttachment(
                    mimeType = mimeOf(this),
                    fileName = optStringOrNull("fileName"),
                    size = optLong("fileBytes").takeIf { it > 0 },
                    width = optInt("dimensionsWidth").takeIf { it > 0 },
                    height = optInt("dimensionsHeight").takeIf { it > 0 },
                    localPath = file.takeIf { downloadState == "Done" },
                )

                else -> null
            },
        ),
        state = state,
        isDownloading = downloadState == "InProgress",
    )
}

/** A contact as a chat member. */
internal fun JSONObject.toMember(): TwillMember {
    val name = optString("displayName").ifBlank { optString("address") }
    return TwillMember(
        id = optInt("id").toString(),
        name = name,
        detail = optStringOrNull("address"),
        avatar = TwillAvatar(name = name, ref = optStringOrNull("profileImage")),
    )
}

/** What a message's core state means in Twill; incoming messages are simply "sent". */
internal fun deltaChatStatus(state: Int, isOutgoing: Boolean): TwillMessage.Status = when {
    !isOutgoing -> TwillMessage.Status.Sent
    state == DC_STATE_OUT_FAILED -> TwillMessage.Status.Failed
    state == DC_STATE_OUT_MDN_RCVD -> TwillMessage.Status.Read
    state == DC_STATE_OUT_DELIVERED -> TwillMessage.Status.Delivered
    state == DC_STATE_OUT_PENDING -> TwillMessage.Status.Sending
    state == DC_STATE_OUT_PREPARING -> TwillMessage.Status.Sending
    else -> TwillMessage.Status.Sent
}

/** The array's numbers (ids, mostly). */
internal fun JSONArray.ints(): List<Int> = (0 until length()).map { getInt(it) }

/** The text at [name]; null when it's missing, null or empty. */
internal fun JSONObject.optStringOrNull(name: String): String? =
    if (has(name) && !isNull(name)) optString(name).takeIf { it.isNotEmpty() } else null
