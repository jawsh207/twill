package com.android.messaging.ui.twill.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.messaging.R
import com.android.messaging.twill.TwillMember
import com.android.messaging.twill.TwillProtocolId
import com.android.messaging.twill.TwillProtocolText
import com.android.messaging.ui.nostr.NostrForegroundHost
import com.android.messaging.ui.twill.TwillAvatarImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Which new-conversation dialog is open, and for which protocol's tab. */
private sealed interface NewChatDialog {
    data object None : NewChatDialog

    data class Chat(
        val section: TwillInboxSection,
    ) : NewChatDialog

    data class Group(
        val section: TwillInboxSection,
    ) : NewChatDialog
}

/**
 * The inbox's new-chat picker and new chat / group dialogs, shown once for the whole inbox
 * (the bottom bar's pages each build their own sections).
 */
@Composable
internal fun TwillInboxDialogs(
    inbox: TwillInbox,
    state: TwillInboxUiState,
) {
    var dialog by remember { mutableStateOf<NewChatDialog>(NewChatDialog.None) }

    // The new-message button (with SMS off, or long pressed): choose where to start the chat.
    if (inbox.isNewChatPickerVisible.value) {
        NewChatPickerFor(inbox, state, onPick = { dialog = it })
    }

    if (state.sections.any { it.protocol == TwillProtocolId.Nostr }) NostrForegroundHost()

    NewChatDialogFor(inbox, dialog, onClose = { dialog = NewChatDialog.None })
}

/** [NewChatPicker] for the inbox: picking a service opens its new chat or group dialog. */
@Composable
private fun NewChatPickerFor(
    inbox: TwillInbox,
    state: TwillInboxUiState,
    onPick: (NewChatDialog) -> Unit,
) {
    NewChatPicker(
        isSmsEnabled = state.isSmsEnabled,
        sections = state.sections,
        initialService = state.sections.firstOrNull {
            it.protocol == inbox.pickerService.value
        },
        onOpenQr = {
            inbox.isNewChatPickerVisible.value = false
            inbox.pickerService.value = null
            inbox.onOpenDeltaChatQr()
        },
        onNewSms = {
            inbox.isNewChatPickerVisible.value = false
            inbox.onNewSms()
        },
        onPick = { section, isGroup ->
            inbox.isNewChatPickerVisible.value = false
            inbox.pickerService.value = null
            onPick(if (isGroup) NewChatDialog.Group(section) else NewChatDialog.Chat(section))
        },
        onOpenSettings = {
            inbox.isNewChatPickerVisible.value = false
            inbox.onOpenSettings()
        },
        onDismiss = {
            inbox.isNewChatPickerVisible.value = false
            inbox.pickerService.value = null
        },
    )
}

/** The new chat or group dialog that [current] stands for, if any. */
@Composable
private fun NewChatDialogFor(inbox: TwillInbox, current: NewChatDialog, onClose: () -> Unit) {
    val controller = inbox.controller
    when (current) {
        NewChatDialog.None -> Unit

        is NewChatDialog.Chat -> NewChatDialogContent(
            protocol = current.section.protocol,
            text = current.section.text,
            suggestions = { query ->
                controller.contactSuggestions(current.section.protocol, query)
            },
            onOpened = { controller.onNewChatOpened(current.section.protocol) },
            searchFurther = { query ->
                controller.searchContacts(current.section.protocol, query)
            },
            startChat = { input -> controller.startChat(current.section.protocol, input) },
            onStarted = { chatId ->
                onClose()
                inbox.onOpenChat(current.section.protocol, chatId)
            },
            onDismiss = onClose,
        )

        is NewChatDialog.Group -> NewGroupDialogContent(
            protocol = current.section.protocol,
            text = current.section.text,
            loadContacts = { controller.knownContacts(current.section.protocol) },
            createGroup = { name, ids, typed ->
                controller.createGroup(current.section.protocol, name, ids, typed)
            },
            onCreated = { chatId ->
                onClose()
                inbox.onOpenChat(current.section.protocol, chatId)
            },
            onDismiss = onClose,
        )
    }
}

/**
 * Where to start a new chat: SMS/MMS (when on) and each set-up service. Picking a service
 * then asks what kind of chat to start (one-to-one or group).
 */
@Composable
private fun NewChatPicker(
    isSmsEnabled: Boolean,
    sections: List<TwillInboxSection>,
    /** Opens straight on this service's chat or group choice (Start chat on its tab). */
    initialService: TwillInboxSection?,
    onOpenQr: () -> Unit,
    onNewSms: () -> Unit,
    onPick: (TwillInboxSection, isGroup: Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    var picked by remember { mutableStateOf(initialService) }
    val service = picked

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = when (service) {
                    null -> stringResource(R.string.inbox_new_chat)
                    else -> stringResource(
                        R.string.inbox_new_conversation,
                        stringResource(service.text.sectionTitle),
                    )
                },
            )
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (service != null) {
                    ServiceChoices(service, onPick, onOpenQr)
                } else {
                    ServiceList(isSmsEnabled, sections, onNewSms, onPick = { picked = it })
                }
            }
        },
        confirmButton = {
            if (service == null && sections.isEmpty()) {
                TextButton(onClick = onOpenSettings) {
                    Text(text = stringResource(R.string.twill_open_settings))
                }
            }
        },
        dismissButton = {
            if (service != null) {
                TextButton(onClick = { picked = null }) {
                    Text(text = stringResource(R.string.back))
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(android.R.string.cancel))
                }
            }
        },
    )
}

/** For a picked [service]: a one-to-one chat or a group (and Delta Chat's QR code). */
@Composable
private fun ServiceChoices(
    service: TwillInboxSection,
    onPick: (TwillInboxSection, isGroup: Boolean) -> Unit,
    onOpenQr: () -> Unit,
) {
    PickerRow(
        icon = rememberVectorPainter(Icons.Rounded.Person),
        label = stringResource(R.string.inbox_new_chat),
        onClick = { onPick(service, false) },
    )
    PickerRow(
        icon = rememberVectorPainter(Icons.Rounded.Group),
        label = stringResource(R.string.inbox_new_group),
        onClick = { onPick(service, true) },
    )
    // Delta Chat: show your QR code or scan someone else's.
    if (service.protocol == TwillProtocolId.DeltaChat) {
        PickerRow(
            icon = rememberVectorPainter(Icons.Rounded.QrCode2),
            label = stringResource(R.string.deltachat_qr_title),
            onClick = onOpenQr,
        )
    }
}

/** SMS (when on) and each set-up service, with its notification icon. */
@Composable
private fun ServiceList(
    isSmsEnabled: Boolean,
    sections: List<TwillInboxSection>,
    onNewSms: () -> Unit,
    onPick: (TwillInboxSection) -> Unit,
) {
    if (sections.isEmpty()) {
        Text(text = stringResource(R.string.twill_setup_hint))
    }
    if (isSmsEnabled) {
        PickerRow(
            icon = painterResource(id = R.drawable.ic_notification_sms),
            label = stringResource(R.string.inbox_new_sms),
            onClick = onNewSms,
        )
    }
    // Each service with its notification icon.
    sections.forEach { section ->
        PickerRow(
            icon = painterResource(id = section.text.notificationIcon),
            label = stringResource(
                R.string.inbox_picker_service,
                stringResource(section.text.sectionTitle),
            ),
            onClick = { onPick(section) },
        )
    }
}

/** One choice in [NewChatPicker]; icons use the text colour, like the SMS one. */
@Composable
private fun PickerRow(
    icon: Painter,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(painter = icon, contentDescription = null)
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Starting a chat: type a name, npub, NIP-05 or email address, with suggestions as you type. */
@Composable
private fun NewChatDialogContent(
    protocol: TwillProtocolId,
    text: TwillProtocolText,
    suggestions: (String) -> Flow<List<TwillMember>>,
    onOpened: () -> Unit,
    searchFurther: suspend (String) -> Unit,
    startChat: suspend (String) -> String?,
    onStarted: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    var isInvalid by rememberSaveable { mutableStateOf(false) }
    var isLooking by remember { mutableStateOf(false) }
    val (matches, isSearching) = rememberMatches(input, suggestions, searchFurther)

    LaunchedEffect(Unit) { onOpened() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(text.newChatTitle)) },
        text = {
            Column {
                NewChatField(
                    text = text,
                    input = input,
                    onInputChange = {
                        input = it
                        isInvalid = false
                    },
                    isLooking = isLooking,
                    isBusy = isLooking || isSearching,
                    isInvalid = isInvalid,
                )
                if (matches.isNotEmpty() && !isLooking) {
                    SuggestionList(matches, protocol, onPick = { onStarted(it.id) })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = input.isNotBlank() && !isLooking,
                onClick = {
                    isLooking = true
                    scope.launch {
                        val chatId = startChat(input.trim())
                        isLooking = false
                        if (chatId == null) isInvalid = true else onStarted(chatId)
                    }
                },
            ) {
                Text(text = stringResource(R.string.inbox_start_chat))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}

/**
 * People matching [input] as it's typed: those on the phone at once, and a moment later a
 * search server's too (if allowed). The second value says the server search is running.
 */
@Composable
private fun rememberMatches(
    input: String,
    suggestions: (String) -> Flow<List<TwillMember>>,
    searchFurther: suspend (String) -> Unit,
): Pair<List<TwillMember>, Boolean> {
    var isSearching by remember { mutableStateOf(false) }
    var matches by remember { mutableStateOf<List<TwillMember>>(emptyList()) }
    LaunchedEffect(input) {
        val query = input.trim()
        if (query.isEmpty()) {
            matches = emptyList()
            return@LaunchedEffect
        }
        delay(SUGGESTION_DELAY_MILLIS)
        launch {
            delay(SEARCH_FURTHER_DELAY_MILLIS)
            isSearching = true
            try {
                searchFurther(query)
            } finally {
                isSearching = false
            }
        }
        suggestions(query).collect { matches = it }
    }
    return matches to isSearching
}

/** The new-chat box: a name, key or address, with a spinner while [isBusy]. */
@Composable
private fun NewChatField(
    text: TwillProtocolText,
    input: String,
    onInputChange: (String) -> Unit,
    isLooking: Boolean,
    isBusy: Boolean,
    isInvalid: Boolean,
) {
    OutlinedTextField(
        modifier = Modifier.fillMaxWidth(),
        value = input,
        onValueChange = onInputChange,
        singleLine = true,
        enabled = !isLooking,
        label = { Text(text = stringResource(text.newChatHint)) },
        isError = isInvalid,
        supportingText = if (isInvalid) {
            { Text(text = stringResource(text.newChatInvalid)) }
        } else {
            null
        },
        trailingIcon = if (isBusy) {
            {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            }
        } else {
            null
        },
    )
}

/** The people suggested under the new-chat box. */
@Composable
private fun SuggestionList(
    matches: List<TwillMember>,
    protocol: TwillProtocolId,
    onPick: (TwillMember) -> Unit,
) {
    Column(
        modifier = Modifier
            .padding(top = 8.dp)
            .heightIn(max = 320.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        matches.forEach { member ->
            SuggestionRow(member = member, protocol = protocol, onClick = { onPick(member) })
        }
    }
}

/** One person suggested in the new-chat box: picture, name, and checked address or key. */
@Composable
private fun SuggestionRow(member: TwillMember, protocol: TwillProtocolId, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TwillAvatarImage(avatar = member.avatar, protocol = protocol, size = 36.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = member.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            member.detail?.let { detail ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (member.isVerified) {
                        Icon(
                            imageVector = Icons.Rounded.Verified,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .size(14.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private const val SUGGESTION_DELAY_MILLIS = 120L
private const val SEARCH_FURTHER_DELAY_MILLIS = 600L
