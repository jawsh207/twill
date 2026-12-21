package com.android.messaging.ui.twill.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.messaging.R
import com.android.messaging.twill.TwillChatDetails
import com.android.messaging.twill.TwillMember
import com.android.messaging.twill.TwillProtocolId
import com.android.messaging.ui.common.components.bottomBarInsets
import com.android.messaging.ui.twill.TwillAvatarImage

/** The chat's details: who it's with, or a group's name, members and invite code. */
@Composable
internal fun ChatInfoDialog(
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
            ChatInfoContent(
                details = details,
                protocol = protocol,
                name = name,
                onNameChange = { name = it },
                renameHelp = renameHelp,
                onShowGroupQr = onShowGroupQr,
            )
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

/** The dialog's body: the group name field, the invite button and who's in the chat. */
@Composable
private fun ChatInfoContent(
    details: TwillChatDetails,
    protocol: TwillProtocolId,
    name: String,
    onNameChange: (String) -> Unit,
    renameHelp: Int?,
    onShowGroupQr: (() -> Unit)?,
) {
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
                onValueChange = onNameChange,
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
        details.members.values.forEach { member -> MemberRow(member = member, protocol = protocol) }
        if (details.isGroup) {
            Text(
                text = stringResource(R.string.nostr_group_you),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One person in the chat: picture, name and address (with a tick once checked). */
@Composable
private fun MemberRow(member: TwillMember, protocol: TwillProtocolId) {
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

/** Shown instead of the message box for a chat from someone new: Accept or Block. */
@Composable
internal fun RequestBar(onAccept: () -> Unit, onBlock: () -> Unit) {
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

/** The chat's ⋮ menu. */
@Composable
internal fun ChatMenu(onBubble: (() -> Unit)?, onDisappearing: (() -> Unit)?) {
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
