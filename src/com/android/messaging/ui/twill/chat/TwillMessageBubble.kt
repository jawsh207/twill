package com.android.messaging.ui.twill.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.android.messaging.R
import com.android.messaging.twill.TwillInvoices
import com.android.messaging.twill.TwillMember
import com.android.messaging.twill.TwillMessage
import com.android.messaging.twill.TwillProtocolId
import com.android.messaging.ui.conversation.messages.ui.link.WebLinkPreviewCard
import com.android.messaging.ui.twill.TwillAvatarImage
import com.android.messaging.ui.twill.search.withTwillSearchHighlight

/**
 * One message: its bubble (text, picture, voice or file, any quote it replies to),
 * reactions under it, and the time and delivery status.
 */
@Composable
internal fun MessageBubble(
    message: TwillMessage,
    replied: TwillMessage?,
    repliedName: String?,
    onLongPress: () -> Unit,
    onReact: (String) -> Unit,
    onOpenReply: () -> Unit,
    protocol: TwillProtocolId,
    sender: TwillMember?,
    isDownloading: Boolean,
    isWalletConnected: Boolean,
    paidInvoices: Set<String>,
    onPay: suspend (String) -> Unit,
    onRetry: () -> Unit,
    onDownload: () -> Unit,
    onOpenImage: (String) -> Unit,
    onSaveFile: () -> Unit,
) {
    val isFailed = message.status == TwillMessage.Status.Failed

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.isOutgoing) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (sender != null) {
            TwillAvatarImage(
                modifier = Modifier.padding(end = 8.dp, bottom = 20.dp),
                avatar = sender.avatar,
                protocol = protocol,
                size = 28.dp,
            )
        }
        Column(
            horizontalAlignment = if (message.isOutgoing) Alignment.End else Alignment.Start,
        ) {
            if (sender != null) {
                Text(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    text = sender.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            BubbleSurface(
                isOutgoing = message.isOutgoing,
                onClick = { if (isFailed) onRetry() },
                onLongPress = onLongPress,
            ) {
                if (message.replyToId != null || message.quote != null) {
                    TwillReplyQuote(
                        message = replied,
                        senderName = repliedName,
                        fallback = message.quote,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
                        onClick = onOpenReply.takeIf { replied != null },
                        onLongClick = onLongPress,
                    )
                }
                MessageAttachment(
                    message = message,
                    isDownloading = isDownloading,
                    onOpenImage = onOpenImage,
                    onDownload = onDownload,
                    onSaveFile = onSaveFile,
                )
                MessageBody(
                    message = message,
                    isWalletConnected = isWalletConnected,
                    paidInvoices = paidInvoices,
                    onPay = onPay,
                )
            }
            BubbleFooter(message, onReact)
        }
    }
}

/** The small line under a message: its time, plus Sending, Delivered, Read or Failed. */
@Composable
private fun statusLine(context: Context, message: TwillMessage): String {
    val time = DateUtils.formatDateTime(
        context,
        message.timeMillis,
        DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
    )
    return when (message.status) {
        TwillMessage.Status.Sending -> stringResource(R.string.nostr_status_sending)
        TwillMessage.Status.Failed -> stringResource(R.string.nostr_status_failed)
        TwillMessage.Status.Sent -> time
        TwillMessage.Status.Delivered -> "$time ✓"
        TwillMessage.Status.Read -> "$time ✓✓"
    }
}

/** A message's picture, voice message or file, if it has one. */
@Composable
private fun MessageAttachment(
    message: TwillMessage,
    isDownloading: Boolean,
    onOpenImage: (String) -> Unit,
    onDownload: () -> Unit,
    onSaveFile: () -> Unit,
) {
    val context = LocalContext.current
    val attachment = message.attachment
    when {
        attachment == null -> Unit

        attachment.isImage && attachment.isDownloaded -> DownloadedImage(
            path = requireNotNull(attachment.localPath),
            fallbackRatio = attachment.aspectRatio(),
            onOpen = onOpenImage,
        )

        attachment.isImage -> AttachmentPlaceholder(
            icon = Icons.Rounded.Image,
            label = stringResource(R.string.nostr_tap_to_load_photo),
            detail = attachment.size?.let {
                Formatter.formatShortFileSize(context, it)
            },
            isBusy = isDownloading || message.status == TwillMessage.Status.Sending,
            aspectRatio = attachment.aspectRatio(),
            onClick = onDownload,
        )

        attachment.isAudio && attachment.isDownloaded -> TwillAudioRow(
            path = requireNotNull(attachment.localPath),
        )

        else -> FileRow(
            name = attachment.fileName
                ?: attachment.mimeType
                ?: stringResource(R.string.nostr_file),
            detail = attachment.size?.let {
                Formatter.formatShortFileSize(context, it)
            },
            isDownloaded = attachment.isDownloaded,
            isBusy = isDownloading,
            onClick = if (attachment.isDownloaded) onSaveFile else onDownload,
        )
    }
}

/**
 * A message's text (with custom emoji pictures when turned on), its Lightning invoices as cards,
 * and a link preview when turned on.
 */
@Composable
private fun MessageBody(
    message: TwillMessage,
    isWalletConnected: Boolean,
    paidInvoices: Set<String>,
    onPay: suspend (String) -> Unit,
) {
    val context = LocalContext.current
    // Lightning invoices show as cards, as in Struthio, below any other text.
    val invoices = remember(message.text) { TwillInvoices.invoicesIn(message.text) }
    val text = remember(message.text, invoices) {
        if (invoices.isEmpty()) {
            message.text
        } else {
            TwillInvoices.replace(message.text) { "" }.trim()
        }
    }
    if (text.isNotEmpty()) {
        TextWithCustomEmoji(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            text = text.withTwillSearchHighlight(),
            pictures = message.customEmoji,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
    invoices.forEachIndexed { index, invoice ->
        TwillInvoiceCard(
            invoice = invoice,
            isWalletConnected = isWalletConnected,
            isPaid = invoice.text in paidInvoices,
            onPay = { onPay(invoice.text) },
            modifier = Modifier.padding(
                start = 8.dp,
                end = 8.dp,
                top = if (text.isEmpty() && index == 0) 8.dp else 0.dp,
                bottom = 8.dp,
            ),
        )
    }
    // As in SMS chats, only when turned on in Settings (they visit the site).
    val previews = LocalTwillLinkPreviews.current
    val previewUrl = remember(text, previews) {
        if (message.attachment == null && invoices.isEmpty()) {
            twillPreviewUrl(text, previews)
        } else {
            null
        }
    }
    if (previewUrl != null) {
        WebLinkPreviewCard(
            url = previewUrl,
            onOpen = { url ->
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            },
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
        )
    }
}

/** A message's rounded bubble, in the colours of who wrote it; failed ones retry on tap. */
@Composable
private fun BubbleSurface(
    isOutgoing: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier
            .widthIn(max = 300.dp)
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress,
                onLongClickLabel = stringResource(R.string.twill_message_actions),
            ),
        shape = RoundedCornerShape(18.dp),
        color = if (isOutgoing) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceBright
        },
        contentColor = if (isOutgoing) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
    ) {
        Column(content = content)
    }
}

/** Under a bubble: its reactions, then its time and delivery status. */
@Composable
private fun BubbleFooter(message: TwillMessage, onReact: (String) -> Unit) {
    val context = LocalContext.current
    if (message.reactions.isNotEmpty()) {
        TwillReactionChips(
            reactions = message.reactions,
            onReact = onReact,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    Text(
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        text = statusLine(context, message),
        style = MaterialTheme.typography.labelSmall,
        color = if (message.status == TwillMessage.Status.Failed) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    )
}
