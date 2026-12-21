package com.android.messaging.ui.twill.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.android.messaging.R
import com.android.messaging.data.conversation.model.ConversationId
import com.android.messaging.data.scheduled.ScheduledMessage
import com.android.messaging.twill.TwillChatDetails
import com.android.messaging.twill.TwillError
import com.android.messaging.twill.TwillMember
import com.android.messaging.twill.TwillMessage
import com.android.messaging.twill.TwillProtocolId
import com.android.messaging.twill.TwillProtocolText
import com.android.messaging.ui.conversation.composer.ui.SendLongPressAction
import com.android.messaging.ui.conversation.scheduled.ScheduleMessageDialog
import com.android.messaging.ui.conversation.scheduled.ScheduledMessagesListDialog
import com.android.messaging.ui.conversation.scheduled.ScheduledMessagesTopBarAction
import com.android.messaging.ui.conversation.scheduled.ScheduledMessagesViewModel
import com.android.messaging.ui.conversation.screen.showBubbleResult
import com.android.messaging.ui.twill.search.TwillConversationSearch
import com.android.messaging.ui.twill.search.TwillSearchAction
import com.android.messaging.ui.twill.search.TwillSearchScrollEffect
import com.android.messaging.ui.twill.search.TwillSearchTopBar
import java.io.File
import kotlinx.coroutines.launch

/** Opening pictures and files to send, and saving a received file where the user picks. */
internal class ChatFiles(
    val pickPhoto: () -> Unit,
    val pickFile: () -> Unit,
    val save: (TwillMessage) -> Unit,
)

/** The pickers behind [ChatFiles]; picked files are sent at once. */
@Composable
internal fun rememberChatFiles(viewModel: TwillChatViewModel, state: TwillChatState): ChatFiles {
    val context = LocalContext.current
    val pickPhoto = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri -> uri?.let(viewModel::sendFile) }
    val pickFile = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let(viewModel::sendFile) }
    val saveFile = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val path = state.pendingSave?.attachment?.localPath
        state.pendingSave = null
        if (uri != null && path != null) copyToUri(context, File(path), uri)
    }
    return ChatFiles(
        pickPhoto = {
            pickPhoto.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        },
        pickFile = { pickFile.launch(arrayOf("*/*")) },
        save = { message ->
            state.pendingSave = message
            val attachment = message.attachment
            saveFile.launch(
                attachment?.fileName ?: ("file." + extensionOf(attachment?.mimeType)),
            )
        },
    )
}

/**
 * The chat's background work while it's on screen: no notifications for it, settings read
 * again on return, older pages loaded near the top, read marks, and errors as toasts.
 */
@Composable
internal fun TwillChatEffects(
    viewModel: TwillChatViewModel,
    protocol: TwillProtocolId,
    chatId: String,
    protocolText: TwillProtocolText,
    isInBubble: Boolean,
    listState: LazyListState,
    lastMessageId: String?,
    isRequest: Boolean,
) {
    val context = LocalContext.current
    // While this chat is on screen, its messages don't raise notifications.
    DisposableEffect(protocol, chatId) {
        viewModel.bind(protocol, chatId)
        viewModel.setActive(true, isInBubble)
        onDispose { viewModel.setActive(false, isInBubble) }
    }
    // Settings may have changed while away (link previews).
    LifecycleResumeEffect(Unit) {
        viewModel.refreshSettings()
        onPauseOrDispose {}
    }
    // Near the oldest loaded message (the top, in this reversed list), load an older page.
    val isNearOldest by remember {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = listState.layoutInfo.totalItemsCount
            total > 0 && lastVisible >= total - LOAD_OLDER_THRESHOLD
        }
    }
    LaunchedEffect(isNearOldest) {
        if (isNearOldest) viewModel.loadOlder()
    }
    // Viewing the chat marks it read, including messages that arrive while it's open.
    LaunchedEffect(lastMessageId) {
        if (!isRequest) viewModel.markRead()
        if (lastMessageId != null) listState.animateScrollToItem(0)
    }
    LaunchedEffect(Unit) {
        viewModel.errors.collect { error ->
            Toast.makeText(context, errorText(error, protocolText), Toast.LENGTH_LONG).show()
        }
    }
}

/** What to tell the user about [error]. */
@StringRes
private fun errorText(error: TwillError, protocolText: TwillProtocolText): Int = when (error) {
    TwillError.UploadFailed -> protocolText.uploadFailed
    TwillError.FileTooLarge -> R.string.nostr_file_too_large
    TwillError.DownloadFailed -> R.string.nostr_download_failed
    TwillError.SendFailed -> R.string.twill_send_failed
    TwillError.NoMessageRelays -> R.string.nostr_no_message_relays
    TwillError.NotEveryoneReached -> R.string.nostr_not_everyone_reached
}

/** The send button's long-press menu: Schedule, while the user can write here. */
@Composable
internal fun rememberScheduleAction(
    canSend: Boolean,
    onSchedule: () -> Unit,
): List<SendLongPressAction> {
    val scheduleLabel = stringResource(R.string.schedule_message_menu)
    return remember(scheduleLabel, canSend) {
        if (canSend) {
            listOf(
                SendLongPressAction(
                    label = scheduleLabel,
                    icon = Icons.Rounded.Schedule,
                    onClick = onSchedule,
                ),
            )
        } else {
            emptyList()
        }
    }
}

/**
 * The title bar: Back, the chat's name (tap for its info), and zap, search, scheduled
 * messages, the disappearing timer and the menu. While searching, the search bar instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatTopBar(
    info: TwillChatDetails?,
    protocol: TwillProtocolId,
    viewModel: TwillChatViewModel,
    state: TwillChatState,
    search: TwillConversationSearch,
    hasMessages: Boolean,
    scheduledCount: Int,
    disappearAfter: Long,
    isInBubble: Boolean,
    onNavigateBack: () -> Unit,
) {
    if (search.isActive) {
        TwillSearchTopBar(search = search)
        return
    }
    TopAppBar(
        // As on SMS chats, so the messages' rounded area stands out the same.
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        navigationIcon = {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                )
            }
        },
        title = {
            if (info != null) {
                ChatTitle(
                    details = info,
                    protocol = protocol,
                    onClick = { state.isInfoDialogVisible = true },
                )
            }
        },
        actions = {
            ChatTopBarActions(
                info = info,
                viewModel = viewModel,
                state = state,
                search = search,
                hasMessages = hasMessages,
                scheduledCount = scheduledCount,
                disappearAfter = disappearAfter,
                isInBubble = isInBubble,
            )
        },
    )
}

/** Zap, search, scheduled messages, the disappearing timer and the ⋮ menu. */
@Composable
private fun ChatTopBarActions(
    info: TwillChatDetails?,
    viewModel: TwillChatViewModel,
    state: TwillChatState,
    search: TwillConversationSearch,
    hasMessages: Boolean,
    scheduledCount: Int,
    disappearAfter: Long,
    isInBubble: Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Zap the person (Nostr one-to-one chats), beside search.
    if (info != null && viewModel.canZap()) {
        IconButton(onClick = { state.isZapSheetVisible = true }) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = stringResource(R.string.nostr_zap),
            )
        }
    }
    if (hasMessages) TwillSearchAction(onClick = search::open)
    ScheduledMessagesTopBarAction(
        count = scheduledCount,
        onClick = { state.isScheduledListVisible = true },
    )
    val canSetTimer = viewModel.canDisappear && info?.canSend == true
    if (disappearAfter > 0) {
        IconButton(onClick = { state.isTimerDialogVisible = true }) {
            Icon(
                imageVector = Icons.Rounded.Timer,
                contentDescription = stringResource(R.string.twill_disappearing_messages),
            )
        }
    }
    if (info != null && (!isInBubble || canSetTimer)) {
        ChatMenu(
            // A bubble can't open another bubble of itself.
            onBubble = {
                scope.launch { showBubbleResult(context, viewModel.bubble(context)) }
                Unit
            }.takeIf { !isInBubble },
            onDisappearing = { state.isTimerDialogVisible = true }.takeIf { canSetTimer },
        )
    }
}

/** A message request's Accept and Block, or the reply being written and the message box. */
@Composable
internal fun ChatBottomBar(
    info: TwillChatDetails?,
    messages: List<TwillMessage>,
    viewModel: TwillChatViewModel,
    state: TwillChatState,
    files: ChatFiles,
    onNavigateBack: () -> Unit,
) {
    if (info?.isRequest == true) {
        RequestBar(
            onAccept = viewModel::accept,
            onBlock = {
                viewModel.block()
                onNavigateBack()
            },
        )
        return
    }
    Column {
        val replying = state.replyToId?.let { id -> messages.firstOrNull { it.id == id } }
        if (replying != null) {
            TwillReplyBar(
                message = replying,
                senderName = senderNameOf(replying, info),
                onCancel = { state.replyToId = null },
            )
        }
        TwillComposeBar(
            text = state.draft,
            textRevision = state.draftRevision,
            isEnabled = info?.canSend == true,
            canSendVoice = viewModel.canSendVoice,
            onTextChange = { text, revision ->
                if (revision == state.draftRevision) state.draft = text
            },
            onSend = { voice, onSent ->
                viewModel.submit(state.draft, replying?.id, voice) {
                    state.clearDraft()
                    onSent()
                }
            },
            onPickPhoto = files.pickPhoto,
            onPickFile = files.pickFile,
        )
    }
}

/** The messages, newest at the bottom, or a note while there are none. */
@Composable
internal fun ChatMessages(
    messages: List<TwillMessage>,
    info: TwillChatDetails?,
    protocol: TwillProtocolId,
    protocolText: TwillProtocolText,
    contentPadding: PaddingValues,
    listState: LazyListState,
    viewModel: TwillChatViewModel,
    state: TwillChatState,
    files: ChatFiles,
    bubbleState: MessageBubbleState,
) {
    if (messages.isEmpty()) {
        EmptyChat(info, protocolText, contentPadding)
        return
    }
    val scope = rememberCoroutineScope()
    val ordered = messages.asReversed()
    TwillSearchScrollEffect(
        messageIds = messages.map { it.id },
        listState = listState,
        onLoadOlder = viewModel::ensureLoaded,
    )
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .chatContentArea(contentPadding),
        state = listState,
        reverseLayout = true,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(items = ordered.indices.toList(), key = { ordered[it].id }) { index ->
            val message = ordered[index]
            if (message.isInfo) {
                InfoMessage(message.text)
                return@items
            }
            val replied = message.replyToId?.let { id -> ordered.firstOrNull { it.id == id } }
            MessageBubble(
                message = message,
                replied = replied,
                repliedName = replied?.let { senderNameOf(it, info) },
                onLongPress = { state.acting = message },
                onReact = { emoji -> viewModel.react(message, emoji) },
                onOpenReply = {
                    val at = ordered.indexOfFirst { it.id == message.replyToId }
                    if (at >= 0) scope.launch { listState.animateScrollToItem(at) }
                },
                protocol = protocol,
                // Reverse layout: the next item in the list is the earlier message.
                sender = shownSender(message, ordered.getOrNull(index + 1), info),
                isDownloading = message.id in bubbleState.downloading,
                isWalletConnected = bubbleState.isWalletConnected,
                paidInvoices = bubbleState.paidInvoices,
                onPay = viewModel::pay,
                onRetry = { viewModel.retry(message) },
                onDownload = { viewModel.download(message) },
                onOpenImage = { path -> state.viewerPath = path },
                onSaveFile = { files.save(message) },
            )
        }
    }
}

/** Shown before the first message: whether this chat is end-to-end encrypted. */
@Composable
private fun EmptyChat(
    info: TwillChatDetails?,
    protocolText: TwillProtocolText,
    contentPadding: PaddingValues,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .chatContentArea(contentPadding)
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(
                if (info?.isEncrypted == false) {
                    protocolText.emptyChatUnencrypted
                } else {
                    protocolText.emptyChat
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** What message bubbles need from the chat beyond the message itself. */
internal class MessageBubbleState(
    val downloading: Set<String>,
    val isWalletConnected: Boolean,
    val paidInvoices: Set<String>,
)

/**
 * In a group, who wrote [message], shown above the first of their messages in a row (after
 * [earlier]); null in one-to-one chats, for the user's own messages, and further in a row.
 */
private fun shownSender(
    message: TwillMessage,
    earlier: TwillMessage?,
    info: TwillChatDetails?,
): TwillMember? {
    val isFirstInRow = earlier == null || earlier.isInfo || earlier.senderId != message.senderId
    val isShown = info?.isGroup == true && !message.isOutgoing && isFirstInRow
    return if (isShown) {
        info.members[message.senderId] ?: TwillMember(message.senderId, "?", null)
    } else {
        null
    }
}

/** The chat's dialogs and sheets: info, disappearing timer, scheduling, and zaps. */
@Composable
internal fun ChatDialogs(
    info: TwillChatDetails?,
    protocol: TwillProtocolId,
    protocolText: TwillProtocolText,
    viewModel: TwillChatViewModel,
    state: TwillChatState,
    scheduling: ChatScheduling,
    disappearAfter: Long,
    isWalletConnected: Boolean,
    onShowGroupQr: (() -> Unit)?,
) {
    if (state.isInfoDialogVisible && info != null) {
        ChatInfoDialog(
            details = info,
            protocol = protocol,
            renameHelp = protocolText.renameHelp,
            onRename = viewModel::rename,
            onDismiss = { state.isInfoDialogVisible = false },
            // Only members can invite (canRename means "you're in this group").
            onShowGroupQr = onShowGroupQr
                ?.takeIf { info.isGroup && info.canRename }
                ?.let { show ->
                    {
                        state.isInfoDialogVisible = false
                        show()
                    }
                },
        )
    }
    if (state.isTimerDialogVisible) {
        TwillDisappearingDialog(
            current = disappearAfter,
            isShared = protocol == TwillProtocolId.DeltaChat,
            onPick = { seconds ->
                state.isTimerDialogVisible = false
                viewModel.setDisappearAfter(seconds)
            },
            onDismiss = { state.isTimerDialogVisible = false },
        )
    }
    ChatScheduleDialogs(state, scheduling)
    if (state.isZapSheetVisible && info != null) {
        TwillZapSheet(
            name = info.title,
            isWalletConnected = isWalletConnected,
            onZap = viewModel::zap,
            onDismiss = { state.isZapSheetVisible = false },
        )
    }
}

/**
 * Scheduling here, as in SMS chats: the shared scheduler, this chat's key in it, and the
 * messages scheduled for it.
 */
internal class ChatScheduling(
    val scheduler: ScheduledMessagesViewModel,
    val key: ConversationId,
    val scheduledHere: List<ScheduledMessage>,
)

/** The scheduled messages list, and the dialog that schedules the message being written. */
@Composable
private fun ChatScheduleDialogs(state: TwillChatState, scheduling: ChatScheduling) {
    val context = LocalContext.current
    if (state.isScheduledListVisible && scheduling.scheduledHere.isNotEmpty()) {
        ScheduledMessagesListDialog(
            messages = scheduling.scheduledHere,
            onCancel = scheduling.scheduler::cancel,
            onDismiss = { state.isScheduledListVisible = false },
        )
    }
    if (state.isScheduleDialogVisible) {
        ScheduleMessageDialog(
            conversationId = scheduling.key,
            controller = scheduling.scheduler,
            messageText = state.draft,
            subjectText = "",
            selfParticipantId = null,
            hasAttachments = false,
            onScheduled = {
                state.isScheduleDialogVisible = false
                // The message now lives in the schedule, so empty the message box.
                state.clearDraft()
                Toast.makeText(
                    context,
                    R.string.schedule_message_scheduled_toast,
                    Toast.LENGTH_SHORT,
                ).show()
            },
            onDismiss = { state.isScheduleDialogVisible = false },
        )
    }
}

/** What a long-pressed message offers, and what follows: delete, more reactions, a picture. */
@Composable
internal fun MessageOverlays(
    info: TwillChatDetails?,
    viewModel: TwillChatViewModel,
    state: TwillChatState,
) {
    state.viewerPath?.let { path ->
        ImageViewer(path = path, onDismiss = { state.viewerPath = null })
    }
    state.deleting?.let { message ->
        TwillDeleteMessageDialog(
            canDeleteForEveryone = viewModel.canDeleteForEveryone && message.isOutgoing &&
                message.status != TwillMessage.Status.Sending &&
                message.status != TwillMessage.Status.Failed,
            onDeleteForMe = {
                state.deleting = null
                viewModel.deleteForMe(message)
            },
            onDeleteForEveryone = {
                state.deleting = null
                viewModel.deleteForEveryone(message)
            },
            onDismiss = { state.deleting = null },
        )
    }
    state.acting?.let { message -> MessageActionsFor(message, info, viewModel, state) }
    state.picking?.let { message ->
        TwillEmojiSheet(
            onPick = { emoji ->
                state.picking = null
                viewModel.react(message, emoji)
            },
            onDismiss = { state.picking = null },
        )
    }
}

/** The long-press actions for [message]: react, reply, delete, copy. */
@Composable
private fun MessageActionsFor(
    message: TwillMessage,
    info: TwillChatDetails?,
    viewModel: TwillChatViewModel,
    state: TwillChatState,
) {
    val context = LocalContext.current
    val isSettled = message.status != TwillMessage.Status.Sending &&
        message.status != TwillMessage.Status.Failed
    TwillMessageActions(
        canReplyAndReact = viewModel.canReplyAndReact && isSettled && info?.canSend == true,
        onDismiss = { state.acting = null },
        onReact = { emoji ->
            state.acting = null
            viewModel.react(message, emoji)
        },
        onMoreReactions = {
            state.acting = null
            state.picking = message
        },
        onReply = {
            state.acting = null
            state.replyToId = message.id
        },
        onDelete = {
            state.acting = null
            state.deleting = message
        },
        onCopy = message.text.takeIf { it.isNotBlank() }?.let { text ->
            {
                state.acting = null
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(null, text))
            }
        },
    )
}
