package com.android.messaging.ui.conversation.composer.ui

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.vector.ImageVector

/** One option in the menu shown when the send button is long-pressed. */
@Immutable
internal data class SendLongPressAction(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

/**
 * Twill's long-press options for the send button (schedule message, switch SIM). When null, the
 * send button keeps upstream behaviour (long press opens the SIM selector). With one option the
 * long press runs it directly; with several, a small menu is shown.
 */
internal val LocalSendLongPressActions =
    staticCompositionLocalOf<List<SendLongPressAction>?> { null }

/**
 * A message held by "Delay sending". While set, the send button shows a countdown ring and an
 * X; tapping it calls [onCancel].
 */
@Immutable
internal data class DelayedSendUi(
    val startedAtElapsedMillis: Long,
    val durationMillis: Long,
    val onCancel: () -> Unit,
)

internal val LocalDelayedSendUi = compositionLocalOf<DelayedSendUi?> { null }

/** The send button's long-press menu: Twill's [actions], such as scheduling the message. */
@Composable
internal fun SendLongPressMenu(
    actions: List<SendLongPressAction>,
    expanded: Boolean,
    onDismiss: () -> Unit,
) {
    DropdownMenu(
        containerColor = MaterialTheme.colorScheme.surfaceBright,
        expanded = expanded && actions.isNotEmpty(),
        onDismissRequest = onDismiss,
    ) {
        actions.forEach { action ->
            DropdownMenuItem(
                text = { Text(text = action.label) },
                leadingIcon = {
                    Icon(
                        imageVector = action.icon,
                        contentDescription = null,
                    )
                },
                onClick = {
                    onDismiss()
                    action.onClick()
                },
            )
        }
    }
}
