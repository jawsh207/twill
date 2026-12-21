package com.android.messaging.ui.twill.inbox

import android.text.format.DateUtils
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.messaging.R
import com.android.messaging.twill.TwillChat
import com.android.messaging.twill.TwillInvoices
import com.android.messaging.ui.twill.TwillAvatarImage

/**
 * Builds the sections from the inbox state, or null for the plain upstream SMS list (SMS on
 * and no other protocol set up). With the bottom bar, [pageTab] is the tab being drawn.
 */
@Composable
internal fun rememberConversationListSections(
    inbox: TwillInbox?,
    state: TwillInboxUiState,
    smsCount: Int,
    pageTab: TwillInboxTab? = null,
): ConversationListSections? {
    if (inbox == null || (state.isSmsEnabled && state.sections.isEmpty())) return null
    val controller = inbox.controller

    // With the bottom bar (Settings option, two or more services) a tab shows one service and
    // no headers; without it (null) every section shows under its header.
    return when (val tab = pageTab ?: inbox.currentTab(state)) {
        TwillInboxTab.Sms -> ConversationListSections(
            isSmsCollapsed = false,
            isSmsHidden = false,
            smsHeader = null,
            trailingItems = {},
            isSmsOnly = true,
        )

        is TwillInboxTab.Service -> {
            val section = state.sections.first { it.protocol == tab.protocol }
            ConversationListSections(
                isSmsCollapsed = false,
                isSmsHidden = true,
                smsHeader = null,
                trailingItems = {
                    protocolSection(
                        section = section.copy(isCollapsed = false),
                        controller = controller,
                        onOpen = { chat -> inbox.onOpenChat(chat.protocol, chat.chatId) },
                        showHeader = false,
                    )
                },
            )
        }

        null -> ConversationListSections(
            isSmsCollapsed = state.isSmsCollapsed,
            isSmsHidden = !state.isSmsEnabled,
            smsHeader = {
                InboxSectionHeader(
                    title = stringResource(R.string.inbox_section_sms),
                    count = smsCount,
                    isCollapsed = state.isSmsCollapsed,
                    onToggle = controller::toggleSmsCollapsed,
                )
            },
            trailingItems = {
                if (state.sections.isEmpty()) {
                    item(key = "twill_setup_hint") {
                        SetupHint(onOpenSettings = inbox.onOpenSettings)
                    }
                }
                state.sections.forEach { section ->
                    protocolSection(
                        section = section,
                        controller = controller,
                        onOpen = { chat -> inbox.onOpenChat(chat.protocol, chat.chatId) },
                    )
                }
            },
        )
    }
}

/** Shown when SMS is off and no other protocol is set up yet. */
@Composable
private fun SetupHint(onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.twill_setup_hint),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onOpenSettings) {
            Text(text = stringResource(R.string.twill_open_settings))
        }
    }
}

/** One protocol's chats in the inbox list, under its own header. */
private fun LazyListScope.protocolSection(
    section: TwillInboxSection,
    controller: TwillInboxController,
    onOpen: (TwillChat) -> Unit,
    showHeader: Boolean = true,
) {
    val key = section.protocol.key
    if (showHeader) {
        item(key = "twill_${key}_header", contentType = "twill_section_header") {
            InboxSectionHeader(
                title = stringResource(section.text.sectionTitle),
                count = section.chats.size,
                isCollapsed = section.isCollapsed,
                onToggle = { controller.toggleCollapsed(section.protocol) },
            )
        }
    }
    if (section.isCollapsed) return
    if (section.chats.isEmpty()) {
        item(key = "twill_${key}_empty") {
            Text(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                text = stringResource(section.text.emptySection),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    itemsIndexed(
        items = section.chats,
        key = { _, chat -> "twill_$key:" + chat.chatId },
        contentType = { _, _ -> "twill_chat_row" },
    ) { index, chat ->
        ChatRow(
            chat = chat,
            controller = controller,
            onOpen = { onOpen(chat) },
            shape = TwillCards.shape(index, section.chats.size),
        )
    }
}

/** A protocol's heading in the inbox; tapping it folds the section away or opens it. */
@Composable
private fun InboxSectionHeader(
    title: String,
    count: Int,
    isCollapsed: Boolean,
    onToggle: () -> Unit,
) {
    val rotation by animateFloatAsState(
        targetValue = if (isCollapsed) 0f else 180f,
        label = "inbox_section_chevron",
    )
    val stateLabel = stringResource(
        if (isCollapsed) R.string.inbox_section_expand else R.string.inbox_section_collapse,
    )

    // Twill: title on the left, collapse chevron on the right; new chats come from a long
    // press on Start chat.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stateLabel, role = Role.Button, onClick = onToggle)
            .padding(start = 32.dp, end = 28.dp, top = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            modifier = Modifier.weight(1f),
            text = "$title · $count",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Icon(
            modifier = Modifier.rotate(rotation),
            imageVector = Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

/**
 * One chat in the inbox: picture, name, latest message, time and unread count.
 * Long-press to pin or delete it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    chat: TwillChat,
    controller: TwillInboxController,
    onOpen: () -> Unit,
    shape: Shape,
) {
    var isMenuExpanded by remember { mutableStateOf(false) }
    val isUnread = chat.unreadCount > 0

    Box(
        modifier = Modifier
            .padding(horizontal = TwillCards.SideMargin)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceBright),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onOpen,
                    onLongClick = { isMenuExpanded = true },
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            TwillAvatarImage(avatar = chat.avatar, protocol = chat.protocol)
            Column(modifier = Modifier.weight(1f)) {
                ChatRowTitle(chat, isUnread)
                ChatRowSnippet(chatSnippet(chat), isUnread, chat.unreadCount)
            }
        }
        ChatRowMenu(
            chat = chat,
            isUnread = isUnread,
            isExpanded = isMenuExpanded,
            onDismiss = { isMenuExpanded = false },
            controller = controller,
        )
    }
}

/** What the row says under the name: who wrote the latest message, and what it is. */
@Composable
private fun chatSnippet(chat: TwillChat): String {
    val context = LocalContext.current
    val last = chat.lastMessage
    val attachment = last?.attachment
    val body = when {
        last == null -> ""
        last.text.isNotEmpty() -> remember(last.text) {
            TwillInvoices.summarize(context, last.text).replace('\n', ' ')
        }
        attachment?.isImage == true -> stringResource(R.string.nostr_photo)
        attachment != null -> stringResource(R.string.nostr_file)
        else -> ""
    }
    val prefix = when {
        chat.isRequest -> stringResource(R.string.inbox_request_prefix)
        last?.isOutgoing == true -> stringResource(R.string.inbox_you_prefix)
        chat.lastSenderName != null -> chat.lastSenderName + ": "
        else -> ""
    }
    return prefix + body
}

/** The chat's name, pin and time of the latest message. */
@Composable
private fun ChatRowTitle(chat: TwillChat, isUnread: Boolean) {
    val last = chat.lastMessage
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            modifier = Modifier.weight(1f),
            text = chat.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (chat.isPinned) {
            Icon(
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(16.dp),
                imageVector = Icons.Rounded.PushPin,
                contentDescription = stringResource(R.string.inbox_pinned),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (last != null) {
            Text(
                modifier = Modifier.padding(start = 8.dp),
                text = DateUtils.getRelativeTimeSpanString(
                    last.timeMillis,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS,
                    DateUtils.FORMAT_ABBREV_ALL,
                ).toString(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The latest message in one line, and the unread count. */
@Composable
private fun ChatRowSnippet(text: String, isUnread: Boolean, unreadCount: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            modifier = Modifier.weight(1f),
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
            color = if (isUnread) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (isUnread) {
            Badge(modifier = Modifier.padding(start = 8.dp)) {
                Text(text = unreadCount.toString())
            }
        }
    }
}

/** The row's long-press menu: pin, read or unread, delete. */
@Composable
private fun ChatRowMenu(
    chat: TwillChat,
    isUnread: Boolean,
    isExpanded: Boolean,
    onDismiss: () -> Unit,
    controller: TwillInboxController,
) {
    DropdownMenu(
        containerColor = MaterialTheme.colorScheme.surfaceBright,
        expanded = isExpanded,
        onDismissRequest = onDismiss,
    ) {
        DropdownMenuItem(
            text = {
                Text(
                    text = stringResource(
                        if (chat.isPinned) R.string.inbox_unpin else R.string.inbox_pin,
                    ),
                )
            },
            onClick = {
                onDismiss()
                controller.setPinned(chat, !chat.isPinned)
            },
        )
        DropdownMenuItem(
            text = {
                Text(
                    text = stringResource(
                        if (isUnread) R.string.inbox_mark_read else R.string.inbox_mark_unread,
                    ),
                )
            },
            onClick = {
                onDismiss()
                controller.setRead(chat, isUnread)
            },
        )
        DropdownMenuItem(
            text = { Text(text = stringResource(R.string.inbox_delete_conversation)) },
            onClick = {
                onDismiss()
                controller.delete(chat)
            },
        )
    }
}
