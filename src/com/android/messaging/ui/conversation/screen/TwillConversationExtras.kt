package com.android.messaging.ui.conversation.screen

import androidx.activity.compose.LocalActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SimCard
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.messaging.R
import com.android.messaging.data.conversation.model.ConversationId
import com.android.messaging.data.conversation.model.draft.ConversationDraft
import com.android.messaging.data.scheduled.ScheduledMessage
import com.android.messaging.twill.SmsMessageSearch
import com.android.messaging.twill.TwillSmsBubble
import com.android.messaging.ui.conversation.composer.ui.DelayedSendUi
import com.android.messaging.ui.conversation.composer.ui.LocalDelayedSendUi
import com.android.messaging.ui.conversation.composer.ui.LocalSendLongPressActions
import com.android.messaging.ui.conversation.composer.ui.SendLongPressAction
import com.android.messaging.ui.conversation.metadata.model.ConversationMetadataUiState
import com.android.messaging.ui.conversation.metadata.ui.LocalConversationBubbleAction
import com.android.messaging.ui.conversation.scheduled.LocalConversationTopBarExtraActions
import com.android.messaging.ui.conversation.scheduled.LocalScheduledMessagesController
import com.android.messaging.ui.conversation.scheduled.ScheduleMessageDialog
import com.android.messaging.ui.conversation.scheduled.ScheduledMessagesController
import com.android.messaging.ui.conversation.scheduled.ScheduledMessagesListDialog
import com.android.messaging.ui.conversation.scheduled.ScheduledMessagesTopBarAction
import com.android.messaging.ui.conversation.scheduled.rememberScheduledMessagesFor
import com.android.messaging.ui.conversation.screen.model.ConversationScreenScaffoldUiState
import com.android.messaging.ui.twill.search.LocalTwillSearch
import com.android.messaging.ui.twill.search.TwillConversationSearch
import com.android.messaging.ui.twill.search.TwillPendingSearch
import com.android.messaging.ui.twill.search.TwillSearchAction
import com.android.messaging.ui.twill.search.rememberTwillConversationSearch
import com.android.messaging.util.UiUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What Twill adds to an SMS conversation's screen around upstream's scaffold ([content]):
 * the send button's long-press menu (schedule, switch SIM), the delayed-send countdown, the
 * scheduled messages and their dialogs, search in the conversation, and the menu's Bubble item.
 * Scheduling and search need the app's real route (which provides the scheduler); previews
 * and tests keep upstream behaviour.
 */
@Composable
internal fun TwillConversationExtras(
    conversationId: ConversationId?,
    uiState: ConversationScreenScaffoldUiState,
    screenModel: ConversationScreenModel,
    isSimSelectorAvailable: Boolean,
    showSimSelectorSheet: () -> Unit,
    content: @Composable (search: TwillConversationSearch) -> Unit,
) {
    val controller = LocalScheduledMessagesController.current
    var isScheduleDialogVisible by rememberSaveable { mutableStateOf(false) }
    var isScheduledListVisible by rememberSaveable { mutableStateOf(false) }
    val scheduledHere = if (controller != null && conversationId != null) {
        rememberScheduledMessagesFor(controller = controller, conversationId = conversationId)
    } else {
        emptyList()
    }
    val longPressActions = rememberSendLongPressActions(
        canSchedule = controller != null && conversationId != null &&
            uiState.composer.isMessageFieldEnabled,
        isSimSelectorAvailable = isSimSelectorAvailable,
        showSimSelectorSheet = showSimSelectorSheet,
        onSchedule = { isScheduleDialogVisible = true },
    )
    val search = rememberTwillConversationSearch(
        key = conversationId,
        pendingKey = conversationId?.let { TwillPendingSearch.smsKey(it.value) },
    ) { query ->
        conversationId?.let { SmsMessageSearch.search(it.value, query) }.orEmpty()
    }
    val topBarExtraActions: (@Composable () -> Unit)? = if (controller != null) {
        {
            TwillSearchAction(onClick = search::open)
            ScheduledMessagesTopBarAction(
                count = scheduledHere.size,
                onClick = { isScheduledListVisible = true },
            )
        }
    } else {
        null
    }

    CompositionLocalProvider(
        LocalConversationBubbleAction provides rememberBubbleAction(conversationId, uiState),
        LocalSendLongPressActions provides longPressActions.takeIf { controller != null },
        LocalDelayedSendUi provides rememberDelayedSendUi(conversationId, screenModel),
        LocalConversationTopBarExtraActions provides topBarExtraActions,
        LocalTwillSearch provides search.takeIf { it.isActive },
    ) {
        content(search)
    }

    if (controller != null && conversationId != null) {
        ScheduledDialogs(
            conversationId = conversationId,
            controller = controller,
            scheduledHere = scheduledHere,
            isListVisible = isScheduledListVisible,
            onListClosed = { isScheduledListVisible = false },
            isScheduleVisible = isScheduleDialogVisible,
            onScheduleClosed = { isScheduleDialogVisible = false },
            uiState = uiState,
            screenModel = screenModel,
        )
    }
}

/** The scheduled messages list and the Schedule dialog, when open. */
@Composable
private fun ScheduledDialogs(
    conversationId: ConversationId,
    controller: ScheduledMessagesController,
    scheduledHere: List<ScheduledMessage>,
    isListVisible: Boolean,
    onListClosed: () -> Unit,
    isScheduleVisible: Boolean,
    onScheduleClosed: () -> Unit,
    uiState: ConversationScreenScaffoldUiState,
    screenModel: ConversationScreenModel,
) {
    // Close the list once the last scheduled message is cancelled or sent.
    LaunchedEffect(scheduledHere.size) {
        if (scheduledHere.isEmpty()) onListClosed()
    }
    if (isListVisible && scheduledHere.isNotEmpty()) {
        ScheduledMessagesListDialog(
            messages = scheduledHere,
            onCancel = controller::cancel,
            onDismiss = onListClosed,
        )
    }
    if (isScheduleVisible) {
        TwillScheduleDialog(
            conversationId = conversationId,
            controller = controller,
            uiState = uiState,
            screenModel = screenModel,
            onDone = onScheduleClosed,
        )
    }
}

/** The send button's long-press options: schedule the message, and switch SIM. */
@Composable
private fun rememberSendLongPressActions(
    canSchedule: Boolean,
    isSimSelectorAvailable: Boolean,
    showSimSelectorSheet: () -> Unit,
    onSchedule: () -> Unit,
): List<SendLongPressAction> {
    val scheduleLabel = stringResource(R.string.schedule_message_menu)
    val switchSimLabel = stringResource(R.string.conversation_switch_sims)
    return remember(
        canSchedule,
        isSimSelectorAvailable,
        showSimSelectorSheet,
        scheduleLabel,
        switchSimLabel,
    ) {
        buildList {
            if (canSchedule) {
                add(SendLongPressAction(scheduleLabel, Icons.Rounded.Schedule, onSchedule))
            }
            if (isSimSelectorAvailable) {
                add(
                    SendLongPressAction(
                        label = switchSimLabel,
                        icon = Icons.Rounded.SimCard,
                        onClick = showSimSelectorSheet,
                    ),
                )
            }
        }
    }
}

/** The countdown on the send button while a delayed message waits, with its undo. */
@Composable
private fun rememberDelayedSendUi(
    conversationId: ConversationId?,
    screenModel: ConversationScreenModel,
): DelayedSendUi? {
    val delayedSendState by screenModel.delayedSend.collectAsStateWithLifecycle()
    return delayedSendState
        ?.takeIf { state -> state.conversationId == conversationId }
        ?.let { state ->
            DelayedSendUi(
                startedAtElapsedMillis = state.startedAtElapsedMillis,
                durationMillis = state.durationMillis,
                onCancel = screenModel::onUndoDelayedSendClick,
            )
        }
}

/** The menu's Bubble item: floats this conversation. Not offered inside a bubble. */
@Composable
private fun rememberBubbleAction(
    conversationId: ConversationId?,
    uiState: ConversationScreenScaffoldUiState,
): (() -> Unit)? {
    val context = LocalContext.current
    val isInBubble = LocalActivity.current?.isLaunchedFromBubble == true
    val scope = rememberCoroutineScope()
    val target = uiState.metadata as? ConversationMetadataUiState.Present
    if (conversationId == null || target == null || isInBubble) return null
    return {
        scope.launch {
            val single = target.avatar as? ConversationMetadataUiState.Avatar.Single
            val result = withContext(Dispatchers.IO) {
                TwillSmsBubble.open(
                    context = context.applicationContext,
                    conversationId = conversationId.value,
                    title = target.title,
                    isGroup = target.participantCount > 1,
                    photoUri = single?.photoUri,
                    destination = single?.normalizedDestination,
                )
            }
            showBubbleResult(context, result)
        }
    }
}

/** Schedules what's in the message box, then empties it. */
@Composable
private fun TwillScheduleDialog(
    conversationId: ConversationId,
    controller: ScheduledMessagesController,
    uiState: ConversationScreenScaffoldUiState,
    screenModel: ConversationScreenModel,
    onDone: () -> Unit,
) {
    val composer = uiState.composer
    ScheduleMessageDialog(
        conversationId = conversationId,
        controller = controller,
        messageText = composer.messageText,
        subjectText = composer.subjectText,
        selfParticipantId = composer.selfParticipantId,
        hasAttachments = composer.attachments.isNotEmpty() ||
            composer.pendingAttachmentCount > 0,
        onScheduled = {
            onDone()
            // The message now lives in the schedule, so empty the composer.
            screenModel.onSeedDraft(
                conversationId = conversationId,
                draft = ConversationDraft(selfParticipantId = composer.selfParticipantId),
            )
            UiUtils.showToastAtBottom(R.string.schedule_message_scheduled_toast)
        },
        onDismiss = onDone,
    )
}
