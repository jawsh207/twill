package com.android.messaging.ui.twill.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.messaging.R
import com.android.messaging.twill.TwillAttachment
import com.android.messaging.twill.TwillChatDetails
import com.android.messaging.twill.TwillError
import com.android.messaging.twill.TwillImages
import com.android.messaging.twill.TwillInvoices
import com.android.messaging.twill.TwillMember
import com.android.messaging.twill.TwillMessage
import com.android.messaging.twill.TwillProtocolId
import com.android.messaging.twill.TwillProtocolText
import com.android.messaging.twill.TwillScheduledTarget
import com.android.messaging.ui.common.components.bottomBarInsets
import com.android.messaging.ui.common.components.contentSurfaceShape
import com.android.messaging.ui.conversation.composer.ui.DelayedSendUi
import com.android.messaging.ui.conversation.composer.ui.LocalDelayedSendUi
import com.android.messaging.ui.conversation.composer.ui.LocalSendLongPressActions
import com.android.messaging.ui.conversation.composer.ui.SendLongPressAction
import com.android.messaging.ui.conversation.messages.ui.link.WebLinkPreviewCard
import com.android.messaging.ui.conversation.scheduled.ScheduleMessageDialog
import com.android.messaging.ui.conversation.scheduled.ScheduledMessagesListDialog
import com.android.messaging.ui.conversation.scheduled.ScheduledMessagesTopBarAction
import com.android.messaging.ui.conversation.scheduled.ScheduledMessagesViewModel
import com.android.messaging.ui.conversation.scheduled.rememberScheduledMessagesFor
import com.android.messaging.ui.conversation.screen.showBubbleResult
import com.android.messaging.ui.nostr.NostrForegroundHost
import com.android.messaging.ui.twill.TwillAvatarImage
import com.android.messaging.ui.twill.search.LocalTwillSearch
import com.android.messaging.ui.twill.search.TwillPendingSearch
import com.android.messaging.ui.twill.search.TwillSearchAction
import com.android.messaging.ui.twill.search.TwillSearchScrollEffect
import com.android.messaging.ui.twill.search.TwillSearchTopBar
import com.android.messaging.ui.twill.search.rememberTwillConversationSearch
import com.android.messaging.ui.twill.search.withTwillSearchHighlight
import java.io.File
import kotlinx.coroutines.launch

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
    val context = LocalContext.current
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val details by viewModel.details.collectAsStateWithLifecycle()
    val downloading by viewModel.downloading.collectAsStateWithLifecycle()
    val isWalletConnected by viewModel.isWalletConnected.collectAsStateWithLifecycle()
    val paidInvoices by viewModel.paidInvoices.collectAsStateWithLifecycle()
    var isZapSheetVisible by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    // The SMS compose bar only takes our text when this moves (see MessageComposeTextSync).
    var draftRevision by rememberSaveable { mutableIntStateOf(0) }
    var isInfoDialogVisible by rememberSaveable { mutableStateOf(false) }
    var viewerPath by remember { mutableStateOf<String?>(null) }
    var pendingSave by remember { mutableStateOf<TwillMessage?>(null) }
    // Replies and reactions (long-press a message), as in Zino.
    var replyToId by rememberSaveable(protocol, chatId) { mutableStateOf<String?>(null) }
    var acting by remember { mutableStateOf<TwillMessage?>(null) }
    var picking by remember { mutableStateOf<TwillMessage?>(null) }
    val listState = rememberLazyListState()
    val search = rememberTwillConversationSearch(
        key = protocol to chatId,
        pendingKey = TwillPendingSearch.chatKey(protocol.key, chatId),
    ) { query ->
        viewModel.search(query)
    }

    if (protocol == TwillProtocolId.Nostr) NostrForegroundHost()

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
    LaunchedEffect(messages.lastOrNull()?.id) {
        if (details?.isRequest != true) viewModel.markRead()
        if (messages.isNotEmpty()) listState.animateScrollToItem(0)
    }

    LaunchedEffect(Unit) {
        viewModel.errors.collect { error ->
            val text = when (error) {
                TwillError.UploadFailed -> protocolText.uploadFailed
                TwillError.FileTooLarge -> R.string.nostr_file_too_large
                TwillError.DownloadFailed -> R.string.nostr_download_failed
                TwillError.SendFailed -> R.string.twill_send_failed
                TwillError.NoMessageRelays -> R.string.nostr_no_message_relays
                TwillError.NotEveryoneReached -> R.string.nostr_not_everyone_reached
            }
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }
    }

    val pickPhoto = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri -> uri?.let(viewModel::sendFile) }
    val pickFile = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let(viewModel::sendFile) }
    val saveFile = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val path = pendingSave?.attachment?.localPath
        pendingSave = null
        if (uri != null && path != null) copyToUri(context, File(path), uri)
    }

    val scope = rememberCoroutineScope()
    val bubbleChat: () -> Unit = {
        scope.launch { showBubbleResult(context, viewModel.bubble(context)) }
    }

    val info = details
    val isGroup = info?.isGroup == true

    // As in SMS chats: "Delay sending" shows a countdown on the send button with an undo, a
    // long press on it schedules the message, and scheduled ones show by the title.
    val scheduler: ScheduledMessagesViewModel = hiltViewModel()
    val scheduleKey = remember(protocol, chatId) {
        TwillScheduledTarget.conversationId(protocol, chatId)
    }
    val scheduledHere = rememberScheduledMessagesFor(scheduler, scheduleKey)
    var isScheduleDialogVisible by rememberSaveable { mutableStateOf(false) }
    var isScheduledListVisible by rememberSaveable { mutableStateOf(false) }
    var isTimerDialogVisible by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<TwillMessage?>(null) }
    val disappearAfter by viewModel.disappearAfter.collectAsStateWithLifecycle()
    val held by viewModel.heldSend.collectAsStateWithLifecycle()
    val heldUi = held?.let {
        DelayedSendUi(
            startedAtElapsedMillis = it.startedAtElapsedMillis,
            durationMillis = it.durationMillis,
            onCancel = viewModel::undoSend,
        )
    }
    val scheduleLabel = stringResource(R.string.schedule_message_menu)
    val longPressActions = remember(scheduleLabel, info?.canSend) {
        if (info?.canSend == true) {
            listOf(
                SendLongPressAction(
                    label = scheduleLabel,
                    icon = Icons.Rounded.Schedule,
                    onClick = { isScheduleDialogVisible = true },
                ),
            )
        } else {
            emptyList()
        }
    }

    val linkPreviews by viewModel.linkPreviews.collectAsStateWithLifecycle()

    CompositionLocalProvider(
        LocalTwillLinkPreviews provides linkPreviews,
        LocalTwillSearch provides search.takeIf { it.isActive },
        LocalDelayedSendUi provides heldUi,
        LocalSendLongPressActions provides longPressActions,
    ) {
        Scaffold(
            modifier = modifier,
            topBar = {
                if (search.isActive) {
                    TwillSearchTopBar(search = search)
                } else {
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
                                    onClick = { isInfoDialogVisible = true },
                                )
                            }
                        },
                        actions = {
                            // Zap the person (Nostr one-to-one chats), beside search.
                            if (info != null && viewModel.canZap()) {
                                IconButton(onClick = { isZapSheetVisible = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Bolt,
                                        contentDescription = stringResource(R.string.nostr_zap),
                                    )
                                }
                            }
                            if (messages.isNotEmpty()) TwillSearchAction(onClick = search::open)
                            ScheduledMessagesTopBarAction(
                                count = scheduledHere.size,
                                onClick = { isScheduledListVisible = true },
                            )
                            val canSetTimer = viewModel.canDisappear && info?.canSend == true
                            if (disappearAfter > 0) {
                                IconButton(onClick = { isTimerDialogVisible = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Timer,
                                        contentDescription =
                                            stringResource(R.string.twill_disappearing_messages),
                                    )
                                }
                            }
                            if (info != null && (!isInBubble || canSetTimer)) {
                                ChatMenu(
                                    // A bubble can't open another bubble of itself.
                                    onBubble = { bubbleChat() }.takeIf { !isInBubble },
                                    onDisappearing = { isTimerDialogVisible = true }
                                        .takeIf { canSetTimer },
                                )
                            }
                        },
                    )
                }
            },
            bottomBar = {
                when {
                    info?.isRequest == true -> RequestBar(
                        onAccept = viewModel::accept,
                        onBlock = {
                            viewModel.block()
                            onNavigateBack()
                        },
                    )

                    else -> Column {
                        val replying = replyToId?.let { id -> messages.firstOrNull { it.id == id } }
                        if (replying != null) {
                            TwillReplyBar(
                                message = replying,
                                senderName = senderNameOf(replying, info),
                                onCancel = { replyToId = null },
                            )
                        }
                        TwillComposeBar(
                            text = draft,
                            textRevision = draftRevision,
                            isEnabled = info?.canSend == true,
                            canSendVoice = viewModel.canSendVoice,
                            onTextChange = { text, revision ->
                                if (revision == draftRevision) draft = text
                            },
                            onSend = { voice, onSent ->
                                viewModel.submit(draft, replying?.id, voice) {
                                    draft = ""
                                    draftRevision++
                                    replyToId = null
                                    onSent()
                                }
                            },
                            onPickPhoto = {
                                pickPhoto.launch(
                                    PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageOnly,
                                    ),
                                )
                            },
                            onPickFile = { pickFile.launch(arrayOf("*/*")) },
                        )
                    }
                }
            },
        ) { contentPadding ->
            if (messages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .chatContentArea(contentPadding)
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(
                            when {
                                info?.isEncrypted == false -> protocolText.emptyChatUnencrypted
                                else -> protocolText.emptyChat
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val ordered = messages.asReversed()
                val members = info?.members.orEmpty()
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
                        // Reverse layout: the next item in the list is the earlier message.
                        val earlier = ordered.getOrNull(index + 1)
                        val showSender = isGroup &&
                            !message.isOutgoing &&
                            (
                                earlier == null ||
                                    earlier.isInfo ||
                                    earlier.senderId != message.senderId
                                )
                        val sender = members[message.senderId]
                        val replied = message.replyToId?.let { id ->
                            ordered.firstOrNull { it.id == id }
                        }
                        MessageBubble(
                            message = message,
                            replied = replied,
                            repliedName = replied?.let { senderNameOf(it, info) },
                            onLongPress = { acting = message },
                            onReact = { emoji -> viewModel.react(message, emoji) },
                            onOpenReply = {
                                val at = ordered.indexOfFirst { it.id == message.replyToId }
                                if (at >= 0) scope.launch { listState.animateScrollToItem(at) }
                            },
                            protocol = protocol,
                            sender = if (showSender) {
                                sender ?: TwillMember(
                                    message.senderId,
                                    "?",
                                    null
                                )
                            } else {
                                null
                            },
                            isDownloading = message.id in downloading,
                            isWalletConnected = isWalletConnected,
                            paidInvoices = paidInvoices,
                            onPay = viewModel::pay,
                            onRetry = { viewModel.retry(message) },
                            onDownload = { viewModel.download(message) },
                            onOpenImage = { path -> viewerPath = path },
                            onSaveFile = {
                                pendingSave = message
                                val attachment = message.attachment
                                saveFile.launch(
                                    attachment?.fileName
                                        ?: ("file." + extensionOf(attachment?.mimeType)),
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    if (isInfoDialogVisible && info != null) {
        ChatInfoDialog(
            details = info,
            protocol = protocol,
            renameHelp = protocolText.renameHelp,
            onRename = viewModel::rename,
            onDismiss = { isInfoDialogVisible = false },
            // Only members can invite (canRename means "you're in this group").
            onShowGroupQr = onShowGroupQr?.takeIf { info.isGroup && info.canRename }?.let { show ->
                {
                    isInfoDialogVisible = false
                    show()
                }
            },
        )
    }

    viewerPath?.let { path -> ImageViewer(path = path, onDismiss = { viewerPath = null }) }

    deleting?.let { message ->
        TwillDeleteMessageDialog(
            canDeleteForEveryone = viewModel.canDeleteForEveryone && message.isOutgoing &&
                message.status != TwillMessage.Status.Sending &&
                message.status != TwillMessage.Status.Failed,
            onDeleteForMe = {
                deleting = null
                viewModel.deleteForMe(message)
            },
            onDeleteForEveryone = {
                deleting = null
                viewModel.deleteForEveryone(message)
            },
            onDismiss = { deleting = null },
        )
    }
    if (isTimerDialogVisible) {
        TwillDisappearingDialog(
            current = disappearAfter,
            isShared = protocol == TwillProtocolId.DeltaChat,
            onPick = { seconds ->
                isTimerDialogVisible = false
                viewModel.setDisappearAfter(seconds)
            },
            onDismiss = { isTimerDialogVisible = false },
        )
    }
    if (isScheduledListVisible && scheduledHere.isNotEmpty()) {
        ScheduledMessagesListDialog(
            messages = scheduledHere,
            onCancel = scheduler::cancel,
            onDismiss = { isScheduledListVisible = false },
        )
    }
    if (isScheduleDialogVisible) {
        ScheduleMessageDialog(
            conversationId = scheduleKey,
            controller = scheduler,
            messageText = draft,
            subjectText = "",
            selfParticipantId = null,
            hasAttachments = false,
            onScheduled = {
                isScheduleDialogVisible = false
                // The message now lives in the schedule, so empty the message box.
                draft = ""
                draftRevision++
                replyToId = null
                Toast.makeText(
                    context,
                    R.string.schedule_message_scheduled_toast,
                    Toast.LENGTH_SHORT
                )
                    .show()
            },
            onDismiss = { isScheduleDialogVisible = false },
        )
    }

    acting?.let { message ->
        val canReplyAndReact = viewModel.canReplyAndReact &&
            message.status != TwillMessage.Status.Sending &&
            message.status != TwillMessage.Status.Failed &&
            info?.canSend == true
        TwillMessageActions(
            canReplyAndReact = canReplyAndReact,
            onDismiss = { acting = null },
            onReact = { emoji ->
                acting = null
                viewModel.react(message, emoji)
            },
            onMoreReactions = {
                acting = null
                picking = message
            },
            onReply = {
                acting = null
                replyToId = message.id
            },
            onDelete = {
                acting = null
                deleting = message
            },
            onCopy = message.text.takeIf { it.isNotBlank() }?.let { text ->
                {
                    acting = null
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(null, text))
                }
            },
        )
    }
    picking?.let { message ->
        TwillEmojiSheet(
            onPick = { emoji ->
                picking = null
                viewModel.react(message, emoji)
            },
            onDismiss = { picking = null },
        )
    }

    if (isZapSheetVisible && info != null) {
        TwillZapSheet(
            name = info.title,
            isWalletConnected = isWalletConnected,
            onZap = viewModel::zap,
            onDismiss = { isZapSheetVisible = false },
        )
    }
}

/** The title bar's name, picture and subtitle; tapping it opens the chat's info. */
@Composable
private fun ChatTitle(details: TwillChatDetails, protocol: TwillProtocolId, onClick: () -> Unit) {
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
private fun extensionOf(mimeType: String?): String =
    mimeType?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) } ?: "bin"

/** The picture's width over height, or a usual photo shape when its size isn't known. */
private fun TwillAttachment.aspectRatio(): Float {
    val w = width ?: return DEFAULT_PHOTO_RATIO
    val h = height ?: return DEFAULT_PHOTO_RATIO
    return if (w > 0 && h > 0) w.toFloat() / h else DEFAULT_PHOTO_RATIO
}

private const val DEFAULT_PHOTO_RATIO = 4f / 3f

/** Load older messages when this close to the oldest one shown. */
private const val LOAD_OLDER_THRESHOLD = 10

/** A centred notice in the chat, such as "Alice joined the group". */
@Composable
private fun InfoMessage(text: String) {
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

/**
 * One message: its bubble (text, picture, voice or file, any quote it replies to),
 * reactions under it, and the time and delivery status.
 */
@Composable
private fun MessageBubble(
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
    val context = LocalContext.current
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
            Surface(
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .combinedClickable(
                        onClick = { if (isFailed) onRetry() },
                        onLongClick = onLongPress,
                        onLongClickLabel = stringResource(R.string.twill_message_actions),
                    ),
                shape = RoundedCornerShape(18.dp),
                color = when {
                    message.isOutgoing -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceBright
                },
                contentColor = when {
                    message.isOutgoing -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onSurface
                },
            ) {
                Column {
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
                        Text(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            text = text.withTwillSearchHighlight(),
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
                        if (attachment == null && invoices.isEmpty()) {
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
            }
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
                color = when {
                    isFailed -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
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

/** A picture that is on the phone, at its own shape; tapping opens it full screen. */
@Composable
private fun DownloadedImage(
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
private fun AttachmentPlaceholder(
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
private fun FileRow(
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
private fun ImageViewer(path: String, onDismiss: () -> Unit) {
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

/** The chat's details: who it's with, or a group's name, members and invite code. */
@Composable
private fun ChatInfoDialog(
    details: TwillChatDetails,
    protocol: TwillProtocolId,
    renameHelp: Int?,
    onRename: (String) -> Unit,
    onDismiss: () -> Unit,
    onShowGroupQr: (() -> Unit)? = null,
) {
    val groupName = if (details.isGroup) details.title else ""
    var name by rememberSaveable(groupName) { mutableStateOf(groupName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    if (details.isGroup) R.string.nostr_group_info else R.string.nostr_contact_info,
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (details.canRename) {
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth(),
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text(text = stringResource(R.string.inbox_group_name_hint)) },
                        supportingText = renameHelp?.let { help ->
                            { Text(text = stringResource(help)) }
                        },
                    )
                }
                if (onShowGroupQr != null) {
                    FilledTonalButton(modifier = Modifier.fillMaxWidth(), onClick = onShowGroupQr) {
                        Icon(
                            imageVector = Icons.Rounded.QrCode2,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            modifier = Modifier.padding(start = 8.dp),
                            text = stringResource(R.string.deltachat_qr_group_invite),
                        )
                    }
                }
                if (details.isGroup) {
                    HorizontalDivider()
                    Text(
                        text = stringResource(
                            R.string.nostr_group_members,
                            details.members.size + 1,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                details.members.values.forEach { member ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TwillAvatarImage(avatar = member.avatar, protocol = protocol, size = 40.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = member.name,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            member.detail?.let { detail ->
                                Text(
                                    text = if (member.isVerified) "✓ $detail" else detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                if (details.isGroup) {
                    Text(
                        text = stringResource(R.string.nostr_group_you),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (details.canRename && name.trim() != groupName && name.isNotBlank()) {
                        onRename(name.trim())
                    }
                    onDismiss()
                },
            ) {
                Text(text = stringResource(android.R.string.ok))
            }
        },
    )
}

/** Shown instead of the message box for a chat from someone new: Accept or Block. */
@Composable
private fun RequestBar(onAccept: () -> Unit, onBlock: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // Clears the camera cutout in landscape too, unlike navigationBarsPadding.
                .windowInsetsPadding(bottomBarInsets())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.twill_request_explainer),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(modifier = Modifier.weight(1f), onClick = onBlock) {
                    Text(text = stringResource(R.string.twill_request_block))
                }
                Button(modifier = Modifier.weight(1f), onClick = onAccept) {
                    Text(text = stringResource(R.string.twill_request_accept))
                }
            }
        }
    }
}

/** Copies a downloaded file to where the user chose to save it. */
private fun copyToUri(context: Context, source: File, target: Uri) {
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

/** The chat's ⋮ menu. */
@Composable
private fun ChatMenu(onBubble: (() -> Unit)?, onDisappearing: (() -> Unit)?) {
    var isExpanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { isExpanded = true }) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = stringResource(R.string.twill_chat_more_options),
            )
        }
        DropdownMenu(expanded = isExpanded, onDismissRequest = { isExpanded = false }) {
            onBubble?.let {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.twill_bubble_chat)) },
                    onClick = {
                        isExpanded = false
                        it()
                    },
                )
            }
            onDisappearing?.let {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.twill_disappearing_messages)) },
                    onClick = {
                        isExpanded = false
                        it()
                    },
                )
            }
        }
    }
}

/** Who wrote [message], for quotes: the member's name in groups, else the chat's title. */
private fun senderNameOf(message: TwillMessage, details: TwillChatDetails?): String? =
    details?.members?.get(message.senderId)?.name
        ?: details?.title?.takeIf { details.isGroup.not() }

/**
 * The messages' area, as in SMS chats: between the title bar and the message box rather than
 * under them, so messages don't scroll behind the message box, with the same rounded corners.
 */
@Composable
private fun Modifier.chatContentArea(contentPadding: PaddingValues): Modifier = this
    .padding(
        top = contentPadding.calculateTopPadding(),
        bottom = contentPadding.calculateBottomPadding(),
    )
    .background(MaterialTheme.colorScheme.surfaceContainer)
    .clip(MaterialTheme.contentSurfaceShape)
    .background(MaterialTheme.colorScheme.background)
