package com.android.messaging.ui.twill.chat

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.messaging.R
import com.android.messaging.twill.TwillAttachment
import com.android.messaging.twill.TwillChatDetails
import com.android.messaging.twill.TwillImages
import com.android.messaging.twill.TwillMessage
import com.android.messaging.twill.TwillProtocolId
import com.android.messaging.twill.TwillProtocolText
import com.android.messaging.twill.TwillScheduledTarget
import com.android.messaging.ui.common.components.contentSurfaceShape
import com.android.messaging.ui.conversation.composer.ui.DelayedSendUi
import com.android.messaging.ui.conversation.composer.ui.LocalDelayedSendUi
import com.android.messaging.ui.conversation.composer.ui.LocalSendLongPressActions
import com.android.messaging.ui.conversation.scheduled.ScheduledMessagesViewModel
import com.android.messaging.ui.conversation.scheduled.rememberScheduledMessagesFor
import com.android.messaging.ui.nostr.NostrForegroundHost
import com.android.messaging.ui.twill.TwillAvatarImage
import com.android.messaging.ui.twill.search.LocalTwillSearch
import com.android.messaging.ui.twill.search.TwillConversationSearch
import com.android.messaging.ui.twill.search.TwillPendingSearch
import com.android.messaging.ui.twill.search.rememberTwillConversationSearch
import java.io.File

/**
 * An open Nostr or Delta Chat conversation: messages, the SMS-style message box,
 * search, zaps, replies and reactions. Also used inside a bubble ([isInBubble]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TwillChatScreen(
    protocol: TwillProtocolId,
    protocolText: TwillProtocolText,
    chatId: String,
    viewModel: TwillChatViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Shows the group's invite QR code (Delta Chat groups); null for other protocols. */
    onShowGroupQr: (() -> Unit)? = null,
    /** Shown in a notification bubble: its notification must stay. */
    isInBubble: Boolean = false,
) {
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val details by viewModel.details.collectAsStateWithLifecycle()
    val info = details
    val downloading by viewModel.downloading.collectAsStateWithLifecycle()
    val isWalletConnected by viewModel.isWalletConnected.collectAsStateWithLifecycle()
    val paidInvoices by viewModel.paidInvoices.collectAsStateWithLifecycle()
    val disappearAfter by viewModel.disappearAfter.collectAsStateWithLifecycle()
    val state = rememberTwillChatState(protocol, chatId)
    val listState = rememberLazyListState()
    val search = rememberTwillConversationSearch(
        key = protocol to chatId,
        pendingKey = TwillPendingSearch.chatKey(protocol.key, chatId),
        search = viewModel::search,
    )

    if (protocol == TwillProtocolId.Nostr) NostrForegroundHost()
    TwillChatEffects(
        viewModel = viewModel,
        protocol = protocol,
        chatId = chatId,
        protocolText = protocolText,
        isInBubble = isInBubble,
        listState = listState,
        lastMessageId = messages.lastOrNull()?.id,
        isRequest = info?.isRequest == true,
    )
    val files = rememberChatFiles(viewModel, state)
    val scheduling = rememberChatScheduling(protocol, chatId)

    TwillChatScaffold(
        info = info,
        messages = messages,
        protocol = protocol,
        protocolText = protocolText,
        viewModel = viewModel,
        state = state,
        search = search,
        listState = listState,
        files = files,
        scheduledCount = scheduling.scheduledHere.size,
        bubbleState = MessageBubbleState(downloading, isWalletConnected, paidInvoices),
        isInBubble = isInBubble,
        onNavigateBack = onNavigateBack,
        modifier = modifier,
    )

    ChatDialogs(
        info = info,
        protocol = protocol,
        protocolText = protocolText,
        viewModel = viewModel,
        state = state,
        scheduling = scheduling,
        disappearAfter = disappearAfter,
        isWalletConnected = isWalletConnected,
        onShowGroupQr = onShowGroupQr,
    )
    MessageOverlays(info, viewModel, state)
}

/**
 * As in SMS chats: "Delay sending" shows a countdown on the send button with an undo, a long
 * press on it schedules the message, and scheduled ones show by the title.
 */
@Composable
private fun rememberChatScheduling(protocol: TwillProtocolId, chatId: String): ChatScheduling {
    val scheduler: ScheduledMessagesViewModel = hiltViewModel()
    val key = remember(protocol, chatId) { TwillScheduledTarget.conversationId(protocol, chatId) }
    return ChatScheduling(
        scheduler = scheduler,
        key = key,
        scheduledHere = rememberScheduledMessagesFor(scheduler, key),
    )
}

/**
 * The chat's page: title bar, messages and message box, with what the SMS compose bar reads
 * from composition locals (link previews, search, delayed send, Schedule).
 */
@Composable
private fun TwillChatScaffold(
    info: TwillChatDetails?,
    messages: List<TwillMessage>,
    protocol: TwillProtocolId,
    protocolText: TwillProtocolText,
    viewModel: TwillChatViewModel,
    state: TwillChatState,
    search: TwillConversationSearch,
    listState: LazyListState,
    files: ChatFiles,
    scheduledCount: Int,
    bubbleState: MessageBubbleState,
    isInBubble: Boolean,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val disappearAfter by viewModel.disappearAfter.collectAsStateWithLifecycle()
    val held by viewModel.heldSend.collectAsStateWithLifecycle()
    val linkPreviews by viewModel.linkPreviews.collectAsStateWithLifecycle()
    val showsCustomEmoji by viewModel.showsCustomEmoji.collectAsStateWithLifecycle()
    val customEmoji = remember(viewModel, showsCustomEmoji) {
        TwillCustomEmojiLoader(viewModel::loadCustomEmoji).takeIf { showsCustomEmoji }
    }
    CompositionLocalProvider(
        LocalTwillLinkPreviews provides linkPreviews,
        LocalTwillCustomEmoji provides customEmoji,
        LocalTwillSearch provides search.takeIf { it.isActive },
        LocalDelayedSendUi provides held?.let {
            DelayedSendUi(it.startedAtElapsedMillis, it.durationMillis, viewModel::undoSend)
        },
        LocalSendLongPressActions provides rememberScheduleAction(info?.canSend == true) {
            state.isScheduleDialogVisible = true
        },
    ) {
        Scaffold(
            modifier = modifier,
            topBar = {
                ChatTopBar(
                    info = info,
                    protocol = protocol,
                    viewModel = viewModel,
                    state = state,
                    search = search,
                    hasMessages = messages.isNotEmpty(),
                    scheduledCount = scheduledCount,
                    disappearAfter = disappearAfter,
                    isInBubble = isInBubble,
                    onNavigateBack = onNavigateBack,
                )
            },
            bottomBar = { ChatBottomBar(info, messages, viewModel, state, files, onNavigateBack) },
        ) { contentPadding ->
            ChatMessages(
                messages = messages,
                info = info,
                protocol = protocol,
                protocolText = protocolText,
                contentPadding = contentPadding,
                listState = listState,
                viewModel = viewModel,
                state = state,
                files = files,
                bubbleState = bubbleState,
            )
        }
    }
}

/** The title bar's name, picture and subtitle; tapping it opens the chat's info. */
@Composable
internal fun ChatTitle(details: TwillChatDetails, protocol: TwillProtocolId, onClick: () -> Unit) {
    Row(
        modifier = Modifier.clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TwillAvatarImage(avatar = details.avatar, protocol = protocol, size = 36.dp)
        Column {
            Text(text = details.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (details.isSubtitleVerified) {
                    Icon(
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(14.dp),
                        imageVector = Icons.Rounded.Verified,
                        contentDescription = stringResource(R.string.twill_verified),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = details.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** A file extension for [mimeType], for naming saved files. */
internal fun extensionOf(mimeType: String?): String =
    mimeType?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) } ?: "bin"

/** The picture's width over height, or a usual photo shape when its size isn't known. */
internal fun TwillAttachment.aspectRatio(): Float {
    val w = width ?: return DEFAULT_PHOTO_RATIO
    val h = height ?: return DEFAULT_PHOTO_RATIO
    return if (w > 0 && h > 0) w.toFloat() / h else DEFAULT_PHOTO_RATIO
}

private const val DEFAULT_PHOTO_RATIO = 4f / 3f

/** Load older messages when this close to the oldest one shown. */
internal const val LOAD_OLDER_THRESHOLD = 10

/** A centred notice in the chat, such as "Alice joined the group". */
@Composable
internal fun InfoMessage(text: String) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            modifier = Modifier
                .padding(horizontal = 24.dp, vertical = 4.dp)
                .background(
                    MaterialTheme.colorScheme.surfaceBright,
                    RoundedCornerShape(12.dp),
                )
                .padding(horizontal = 12.dp, vertical = 6.dp),
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** A picture that is on the phone, at its own shape; tapping opens it full screen. */
@Composable
internal fun DownloadedImage(
    path: String,
    fallbackRatio: Float,
    onOpen: (String) -> Unit,
) {
    val bitmap by produceState<ImageBitmap?>(null, path) {
        value = TwillImages.loadPreview(path)?.asImageBitmap()
    }
    val ratio = bitmap?.let { it.width.toFloat() / it.height } ?: fallbackRatio
    Box(
        modifier = Modifier
            .width(260.dp)
            .aspectRatio(ratio.coerceIn(0.5f, 2f))
            .clickable { onOpen(path) },
    ) {
        bitmap?.let {
            Image(
                bitmap = it,
                contentDescription = stringResource(R.string.nostr_photo),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** A picture not downloaded yet: tap to fetch it (a spinner shows while it loads). */
@Composable
internal fun AttachmentPlaceholder(
    icon: ImageVector,
    label: String,
    detail: String?,
    isBusy: Boolean,
    aspectRatio: Float,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .width(260.dp)
            .aspectRatio(aspectRatio.coerceIn(0.5f, 2f))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(enabled = !isBusy, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (isBusy) {
                CircularProgressIndicator(modifier = Modifier.size(32.dp))
            } else {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(32.dp))
                Text(
                    modifier = Modifier.padding(top = 6.dp),
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                )
                detail?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** A non-picture file: its name and size. Tap to download it, then tap again to save it. */
@Composable
internal fun FileRow(
    name: String,
    detail: String?,
    isDownloaded: Boolean,
    isBusy: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clickable(enabled = !isBusy, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(imageVector = Icons.AutoMirrored.Rounded.InsertDriveFile, contentDescription = null)
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(
                    detail,
                    stringResource(
                        when {
                            isDownloaded -> R.string.nostr_tap_to_save
                            else -> R.string.nostr_tap_to_download
                        },
                    ),
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        when {
            isBusy -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            !isDownloaded -> Icon(imageVector = Icons.Rounded.Download, contentDescription = null)
        }
    }
}

/** A picture full screen on black; tap to close. */
@Composable
internal fun ImageViewer(path: String, onDismiss: () -> Unit) {
    val bitmap by produceState<ImageBitmap?>(null, path) {
        value = TwillImages.loadPreview(path, maxSide = TwillImages.VIEWER_MAX_SIDE)
            ?.asImageBitmap()
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            val image = bitmap
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = stringResource(R.string.nostr_photo),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                CircularProgressIndicator()
            }
        }
    }
}

/** Copies a downloaded file to where the user chose to save it. */
internal fun copyToUri(context: Context, source: File, target: Uri) {
    runCatching {
        context.contentResolver.openOutputStream(target)?.use { out ->
            source.inputStream().use { it.copyTo(out) }
        }
    }.onSuccess {
        Toast.makeText(context, R.string.nostr_file_saved, Toast.LENGTH_SHORT).show()
    }.onFailure {
        Toast.makeText(context, R.string.nostr_file_save_failed, Toast.LENGTH_LONG).show()
    }
}

/** Who wrote [message], for quotes: the member's name in groups, else the chat's title. */
internal fun senderNameOf(message: TwillMessage, details: TwillChatDetails?): String? =
    details?.members?.get(message.senderId)?.name
        ?: details?.title?.takeIf { details.isGroup.not() }

/**
 * The messages' area, as in SMS chats: between the title bar and the message box rather than
 * under them, so messages don't scroll behind the message box, with the same rounded corners.
 */
@Composable
internal fun Modifier.chatContentArea(contentPadding: PaddingValues): Modifier = this
    .padding(
        top = contentPadding.calculateTopPadding(),
        bottom = contentPadding.calculateBottomPadding(),
    )
    .background(MaterialTheme.colorScheme.surfaceContainer)
    .clip(MaterialTheme.contentSurfaceShape)
    .background(MaterialTheme.colorScheme.background)
