package com.android.messaging.ui.twill.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.android.messaging.twill.TwillMessage
import com.android.messaging.twill.TwillProtocolId

/**
 * What the chat screen is showing besides the messages: the message box's text, the reply
 * being written, and which dialog or sheet is open. Kept across rotation where the user typed
 * or opened something; [rememberTwillChatState] makes it.
 */
internal class TwillChatState(
    draft: MutableState<String>,
    draftRevision: MutableState<Int>,
    replyToId: MutableState<String?>,
    isInfoDialogVisible: MutableState<Boolean>,
    isZapSheetVisible: MutableState<Boolean>,
    isScheduleDialogVisible: MutableState<Boolean>,
    isScheduledListVisible: MutableState<Boolean>,
    isTimerDialogVisible: MutableState<Boolean>,
) {
    var draft by draft

    /** The SMS compose bar only takes our text when this moves (see MessageComposeTextSync). */
    var draftRevision by draftRevision

    /** Replies and reactions (long-press a message), as in Zino. */
    var replyToId by replyToId
    var isInfoDialogVisible by isInfoDialogVisible
    var isZapSheetVisible by isZapSheetVisible
    var isScheduleDialogVisible by isScheduleDialogVisible
    var isScheduledListVisible by isScheduledListVisible
    var isTimerDialogVisible by isTimerDialogVisible

    /** The picture open full screen. */
    var viewerPath by mutableStateOf<String?>(null)

    /** The message whose file is being saved, while the user picks where. */
    var pendingSave by mutableStateOf<TwillMessage?>(null)

    /** The message long-pressed: its actions show. */
    var acting by mutableStateOf<TwillMessage?>(null)

    /** The message getting a reaction from the full emoji list. */
    var picking by mutableStateOf<TwillMessage?>(null)

    /** The message being deleted: asks for me or for everyone. */
    var deleting by mutableStateOf<TwillMessage?>(null)

    /** Empties the message box (sent or scheduled), and forgets the reply. */
    fun clearDraft() {
        draft = ""
        draftRevision++
        replyToId = null
    }
}

/** The chat screen's [TwillChatState]; the reply being written belongs to this chat. */
@Composable
internal fun rememberTwillChatState(protocol: TwillProtocolId, chatId: String): TwillChatState {
    val draft = rememberSaveable { mutableStateOf("") }
    val draftRevision = rememberSaveable { mutableIntStateOf(0) }
    val replyToId = rememberSaveable(protocol, chatId) { mutableStateOf<String?>(null) }
    val isInfoDialogVisible = rememberSaveable { mutableStateOf(false) }
    val isZapSheetVisible = rememberSaveable { mutableStateOf(false) }
    val isScheduleDialogVisible = rememberSaveable { mutableStateOf(false) }
    val isScheduledListVisible = rememberSaveable { mutableStateOf(false) }
    val isTimerDialogVisible = rememberSaveable { mutableStateOf(false) }
    return remember(replyToId) {
        TwillChatState(
            draft = draft,
            draftRevision = draftRevision,
            replyToId = replyToId,
            isInfoDialogVisible = isInfoDialogVisible,
            isZapSheetVisible = isZapSheetVisible,
            isScheduleDialogVisible = isScheduleDialogVisible,
            isScheduledListVisible = isScheduledListVisible,
            isTimerDialogVisible = isTimerDialogVisible,
        )
    }
}
