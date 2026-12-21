package com.android.messaging.ui.twill.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.messaging.R
import com.android.messaging.twill.TwillGroupResult
import com.android.messaging.twill.TwillMember
import com.android.messaging.twill.TwillProtocolId
import com.android.messaging.twill.TwillProtocolText
import com.android.messaging.ui.twill.TwillAvatarImage
import kotlinx.coroutines.launch

/** Starting a group chat: its name and the people to add. */
@Composable
internal fun NewGroupDialogContent(
    protocol: TwillProtocolId,
    text: TwillProtocolText,
    loadContacts: suspend () -> List<TwillMember>,
    createGroup: suspend (String, List<String>, List<String>) -> TwillGroupResult,
    onCreated: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var membersInput by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var invalidEntries by remember { mutableStateOf<List<String>>(emptyList()) }
    var isWorking by remember { mutableStateOf(false) }
    val contacts by produceState<List<TwillMember>?>(initialValue = null) {
        value = loadContacts()
    }

    val typed = if (text.canTypeGroupMembers) typedMembers(membersInput) else emptyList()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.inbox_new_group)) },
        text = {
            NewGroupForm(
                protocol = protocol,
                text = text,
                name = name,
                onNameChange = { name = it },
                contacts = contacts,
                selected = selected,
                onToggle = { id ->
                    selected = if (id in selected) selected - id else selected + id
                },
                membersInput = membersInput,
                onMembersInputChange = {
                    membersInput = it
                    invalidEntries = emptyList()
                },
                invalidEntries = invalidEntries,
                memberCount = selected.size + typed.size,
                isWorking = isWorking,
            )
        },
        confirmButton = {
            TextButton(
                enabled = (selected.isNotEmpty() || typed.isNotEmpty()) && !isWorking,
                onClick = {
                    isWorking = true
                    scope.launch {
                        when (val result = createGroup(name.trim(), selected.toList(), typed)) {
                            is TwillGroupResult.Created -> onCreated(result.chatId)
                            is TwillGroupResult.Invalid -> invalidEntries = result.entries
                        }
                        isWorking = false
                    }
                },
            ) {
                Text(text = stringResource(R.string.inbox_create_group))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}

/** The group's name, the people to add (picked or typed), and how many that is. */
@Composable
private fun NewGroupForm(
    protocol: TwillProtocolId,
    text: TwillProtocolText,
    name: String,
    onNameChange: (String) -> Unit,
    contacts: List<TwillMember>?,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    membersInput: String,
    onMembersInputChange: (String) -> Unit,
    invalidEntries: List<String>,
    memberCount: Int,
    isWorking: Boolean,
) {
    Column(
        modifier = Modifier
            .heightIn(max = 520.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth(),
            value = name,
            onValueChange = onNameChange,
            singleLine = true,
            enabled = !isWorking,
            label = { Text(text = stringResource(R.string.inbox_group_name_hint)) },
        )
        GroupContactList(
            contacts = contacts,
            canTypeMembers = text.canTypeGroupMembers,
            selected = selected,
            isEnabled = !isWorking,
            protocol = protocol,
            onToggle = onToggle,
        )
        if (text.canTypeGroupMembers) {
            GroupMembersField(
                text = text,
                value = membersInput,
                onValueChange = onMembersInputChange,
                isEnabled = !isWorking,
                invalidEntries = invalidEntries,
            )
        }
        if (memberCount > 0) {
            SuggestionChip(
                onClick = {},
                label = {
                    Text(
                        text = stringResource(
                            R.string.inbox_group_member_count,
                            memberCount,
                        ),
                    )
                },
            )
        }
    }
}

/** The contacts to pick for a group, ticked when [selected]; a spinner while they load. */
@Composable
private fun GroupContactList(
    contacts: List<TwillMember>?,
    canTypeMembers: Boolean,
    selected: Set<String>,
    isEnabled: Boolean,
    protocol: TwillProtocolId,
    onToggle: (String) -> Unit,
) {
    when {
        contacts == null -> CircularProgressIndicator(modifier = Modifier.size(24.dp))

        contacts.isEmpty() && !canTypeMembers -> Text(
            text = stringResource(R.string.inbox_group_no_contacts),
            style = MaterialTheme.typography.bodyMedium,
        )

        else -> contacts.forEach { member ->
            ContactCheckRow(
                member = member,
                isChecked = member.id in selected,
                isEnabled = isEnabled,
                protocol = protocol,
                onClick = { onToggle(member.id) },
            )
        }
    }
}

/** One contact with a tick box, picture, name and address. */
@Composable
private fun ContactCheckRow(
    member: TwillMember,
    isChecked: Boolean,
    isEnabled: Boolean,
    protocol: TwillProtocolId,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = isEnabled, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(checked = isChecked, onCheckedChange = null)
        TwillAvatarImage(avatar = member.avatar, protocol = protocol, size = 32.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = member.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            member.detail?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Where to type a group's members (addresses), naming any that weren't found. */
@Composable
private fun GroupMembersField(
    text: TwillProtocolText,
    value: String,
    onValueChange: (String) -> Unit,
    isEnabled: Boolean,
    invalidEntries: List<String>,
) {
    OutlinedTextField(
        modifier = Modifier.fillMaxWidth(),
        value = value,
        onValueChange = onValueChange,
        enabled = isEnabled,
        minLines = 2,
        label = { Text(text = stringResource(text.groupMembersHint)) },
        isError = invalidEntries.isNotEmpty(),
        supportingText = {
            Text(
                text = when {
                    invalidEntries.isNotEmpty() -> stringResource(
                        R.string.inbox_group_members_invalid,
                        invalidEntries.joinToString(", "),
                    )

                    else -> stringResource(text.groupMembersHelp)
                },
            )
        },
    )
}

/** Members typed into the box, one per line or separated by commas or spaces. */
private fun typedMembers(input: String): List<String> =
    input.split('\n', ',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
