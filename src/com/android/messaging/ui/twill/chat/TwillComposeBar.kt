package com.android.messaging.ui.twill.chat

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.messaging.R
import com.android.messaging.domain.conversation.usecase.draft.model.ConversationDraftSendProtocol
import com.android.messaging.ui.conversation.composer.model.ComposerAttachmentUiModel
import com.android.messaging.ui.conversation.composer.ui.ConversationAttachmentPreview
import com.android.messaging.ui.conversation.composer.ui.ConversationComposeAttachmentItems
import com.android.messaging.ui.conversation.composer.ui.ConversationComposeBar
import java.io.File
import kotlinx.collections.immutable.persistentListOf

/**
 * The SMS compose bar, for Nostr and Delta Chat chats: the same field, ⊕ attachment menu and
 * round button. Where the protocol has voice messages (Delta Chat), the button is a mic while
 * the field is empty, used as in SMS (hold to record, slide up to lock, slide away to cancel);
 * a finished recording is attached above the field, as in SMS, and goes out with Send.
 * Elsewhere (Nostr) it is always the send button.
 */
@Composable
internal fun TwillComposeBar(
    text: String,
    textRevision: Int,
    isEnabled: Boolean,
    canSendVoice: Boolean,
    onTextChange: (text: String, revision: Int) -> Unit,
    /**
     * Sends the text, with the recorded voice message when there is one. [onSent] runs once
     * it has really gone (not if a held send is undone), and clears the attached recording.
     */
    onSend: (voice: File?, onSent: () -> Unit) -> Unit,
    onPickPhoto: () -> Unit,
    onPickFile: () -> Unit,
) {
    val recorder = rememberVoiceRecorder()
    val recording by recorder.state.collectAsStateWithLifecycle()
    val attached = rememberVoiceAttachment(recorder)
    var voice by attached.voice
    var isVoiceHandedOff by attached.isHandedOff

    val startRecording = rememberStartRecording(recorder)
    val finishRecording = {
        val duration = recording.durationMillis
        recorder.finish()?.let { file ->
            voice?.first?.delete()
            voice = file to duration
        }
    }

    Column {
        voice?.let { (file, duration) ->
            VoicePreview(file, duration) {
                file.delete()
                voice = null
            }
        }
        ConversationComposeBar(
            audioRecording = recording,
            messageText = text,
            messageTextRevision = textRevision,
            subjectText = "",
            sendProtocol = ConversationDraftSendProtocol.SMS,
            segmentCounter = null,
            isMessageFieldEnabled = isEnabled,
            isAttachmentActionEnabled = isEnabled,
            isRecordActionEnabled = isEnabled && canSendVoice,
            isSendActionEnabled = isEnabled && (text.isNotBlank() || voice != null),
            shouldShowRecordAction = canSendVoice && isEnabled && text.isBlank() && voice == null,
            onContactAttachClick = {},
            onMediaPickerClick = onPickPhoto,
            onLockedAudioRecordingStartRequest = { startRecording(true) },
            onMessageTextChange = onTextChange,
            onAudioRecordingStartRequest = { startRecording(false) },
            onAudioRecordingFinish = { finishRecording() },
            onAudioRecordingLock = recorder::lock,
            onAudioRecordingCancel = recorder::cancel,
            onSendClick = {
                val attached = voice?.first
                isVoiceHandedOff = attached != null
                onSend(attached) {
                    voice = null
                    isVoiceHandedOff = false
                }
            },
            onSendActionLongClick = {},
            onSubjectChipClick = {},
            onSubjectChipClear = {},
            // No contact cards here; files and (where the service takes them) voice messages.
            attachmentItems = ConversationComposeAttachmentItems(canSendVoice, false, true),
            onFileAttachClick = onPickFile,
        )
    }
}

/** The voice recorder for this message box. */
@Composable
private fun rememberVoiceRecorder(): TwillVoiceRecorder {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(context) { TwillVoiceRecorder(context.applicationContext, scope) }
}

/**
 * The recording attached to the message (as in SMS, a finished recording is attached, not
 * sent: Send sends it) with its length, and whether a held send has taken it over.
 */
private class VoiceAttachment(
    val voice: MutableState<Pair<File, Long>?>,
    val isHandedOff: MutableState<Boolean>,
)

/**
 * The attached recording; leaving deletes it, unless a send held for undo has it, and stops
 * any recording.
 */
@Composable
private fun rememberVoiceAttachment(recorder: TwillVoiceRecorder): VoiceAttachment {
    val attachment = remember {
        VoiceAttachment(mutableStateOf(null), mutableStateOf(false))
    }
    DisposableEffect(recorder) {
        onDispose {
            recorder.cancel()
            if (!attachment.isHandedOff.value) attachment.voice.value?.first?.delete()
        }
    }
    return attachment
}

/**
 * Starts recording, locked (hands free) or while held; asks for the microphone first if
 * needed, and says so if recording couldn't start.
 */
@Composable
private fun rememberStartRecording(recorder: TwillVoiceRecorder): (isLocked: Boolean) -> Unit {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            Toast.makeText(context, R.string.twill_voice_needs_mic, Toast.LENGTH_SHORT).show()
        }
    }
    val hasMic = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }
    return { locked ->
        when {
            !hasMic() -> permission.launch(Manifest.permission.RECORD_AUDIO)
            !recorder.start(isLocked = locked) ->
                Toast.makeText(context, R.string.twill_voice_failed, Toast.LENGTH_SHORT).show()
        }
    }
}

/** The attached recording, as SMS shows one, with its remove button. */
@Composable
private fun VoicePreview(file: File, durationMillis: Long, onRemove: () -> Unit) {
    ConversationAttachmentPreview(
        attachments = persistentListOf(
            ComposerAttachmentUiModel.Resolved.Audio(
                key = file.path,
                contentType = "audio/mp4",
                contentUri = Uri.fromFile(file).toString(),
                durationMillis = durationMillis,
            ),
        ),
        onPendingAttachmentRemove = {},
        onResolvedAttachmentClick = {},
        onResolvedAttachmentRemove = { onRemove() },
    )
}
