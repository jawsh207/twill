package com.android.messaging.ui.deltachat.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.android.messaging.R
import com.android.messaging.twill.TwillDeliveryMode
import com.android.messaging.ui.appsettings.common.SettingsCategoryHeader
import com.android.messaging.ui.appsettings.common.SettingsClickableItem
import com.android.messaging.ui.appsettings.common.SettingsGroupBreak
import com.android.messaging.ui.appsettings.common.SettingsGroupTitle
import com.android.messaging.ui.appsettings.common.SettingsSwitchItem

/** Which Delta Chat settings dialog is open. */
internal enum class DeltaChatDialog { None, NewProfile, Code, Email, Name, Remove }

internal const val DEFAULT_CHATMAIL_SERVER = "nine.testrun.org"

/** Before there's a profile: setup progress or error, and the three ways to set one up. */
internal fun LazyListScope.setupItems(
    uiState: DeltaChatSettingsUiState,
    onDialog: (DeltaChatDialog) -> Unit,
) {
    item(key = "off_note", contentType = SettingsGroupTitle) {
        NoteItem(text = stringResource(R.string.deltachat_off_summary))
    }
    if (uiState.isWorking) {
        item(key = "progress") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(text = stringResource(R.string.deltachat_setting_up))
                val progress = uiState.progress
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress / 1000f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
    uiState.error?.let { message ->
        item(key = "error") {
            ListItem(
                headlineContent = {
                    Text(
                        text = stringResource(R.string.deltachat_setup_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                },
                supportingContent = { Text(text = message) },
            )
        }
    }
    item(key = "new_profile") {
        SettingsClickableItem(
            title = stringResource(R.string.deltachat_new_profile),
            summary = stringResource(R.string.deltachat_new_profile_summary),
            enabled = !uiState.isWorking,
            onClick = { onDialog(DeltaChatDialog.NewProfile) },
        )
    }
    item(key = "use_code") {
        SettingsClickableItem(
            title = stringResource(R.string.deltachat_use_code),
            summary = stringResource(R.string.deltachat_use_code_summary),
            enabled = !uiState.isWorking,
            onClick = { onDialog(DeltaChatDialog.Code) },
        )
    }
    item(key = "use_email") {
        SettingsClickableItem(
            title = stringResource(R.string.deltachat_use_email),
            summary = stringResource(R.string.deltachat_use_email_summary),
            enabled = !uiState.isWorking,
            onClick = { onDialog(DeltaChatDialog.Email) },
        )
    }
}

/** The profile: name, address (tap to copy), notifications if off, and removing it. */
internal fun LazyListScope.profileItems(
    uiState: DeltaChatSettingsUiState,
    notificationsAllowed: Boolean,
    onCopyAddress: () -> Unit,
    onFixNotifications: () -> Unit,
    onDialog: (DeltaChatDialog) -> Unit,
) {
    item(key = "name") {
        SettingsClickableItem(
            title = stringResource(R.string.deltachat_display_name),
            summary = uiState.profile.displayName.ifBlank {
                stringResource(R.string.deltachat_display_name_unset)
            },
            onClick = { onDialog(DeltaChatDialog.Name) },
        )
    }
    item(key = "address") {
        SettingsClickableItem(
            title = stringResource(R.string.deltachat_address),
            summary = uiState.profile.address,
            onClick = onCopyAddress,
        )
    }
    if (!notificationsAllowed) {
        item(key = "notifications_off") {
            SettingsClickableItem(
                title = stringResource(R.string.nostr_notifications_off),
                summary = stringResource(R.string.deltachat_notifications_off_summary),
                onClick = onFixNotifications,
            )
        }
    }
    item(key = "remove") {
        SettingsClickableItem(
            title = stringResource(R.string.deltachat_remove_profile),
            onClick = { onDialog(DeltaChatDialog.Remove) },
        )
    }
}

/** Inviting people: QR code and invite link, together. */
internal fun LazyListScope.inviteItems(
    onOpenQr: () -> Unit,
    onShareInvite: () -> Unit,
    onCopyInvite: () -> Unit,
) {
    item(key = "invite_divider", contentType = SettingsGroupBreak) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    item(key = "invite_header", contentType = SettingsGroupTitle) {
        SettingsCategoryHeader(title = stringResource(R.string.deltachat_invite_header))
    }
    item(key = "qr") {
        SettingsClickableItem(
            title = stringResource(R.string.deltachat_qr_title),
            summary = stringResource(R.string.deltachat_qr_settings_summary),
            onClick = onOpenQr,
        )
    }
    item(key = "invite") {
        SettingsClickableItem(
            title = stringResource(R.string.deltachat_share_invite),
            summary = stringResource(R.string.deltachat_share_invite_summary),
            onClick = onShareInvite,
        )
    }
    item(key = "copy_invite") {
        SettingsClickableItem(
            title = stringResource(R.string.deltachat_copy_invite),
            onClick = onCopyInvite,
        )
    }
}

/** How messages arrive, and read receipts. */
internal fun LazyListScope.deliveryAndPrivacyItems(
    uiState: DeltaChatSettingsUiState,
    viewModel: DeltaChatSettingsViewModel,
) {
    item(key = "delivery_divider", contentType = SettingsGroupBreak) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    item(key = "delivery_header", contentType = SettingsGroupTitle) {
        SettingsCategoryHeader(title = stringResource(R.string.nostr_delivery_header))
    }
    items(items = TwillDeliveryMode.entries, key = { "delivery:" + it.key }) { mode ->
        DeliveryModeRow(
            mode = mode,
            isSelected = uiState.deliveryMode == mode,
            onSelect = { viewModel.setDeliveryMode(mode) },
        )
    }

    item(key = "privacy_divider", contentType = SettingsGroupBreak) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    item(key = "privacy_header", contentType = SettingsGroupTitle) {
        SettingsCategoryHeader(title = stringResource(R.string.deltachat_privacy_header))
    }
    item(key = "read_receipts") {
        SettingsSwitchItem(
            title = stringResource(R.string.deltachat_read_receipts),
            summary = stringResource(R.string.deltachat_read_receipts_summary),
            checked = uiState.profile.readReceipts,
            onCheckedChange = viewModel::setReadReceipts,
        )
    }
}

/** The open [dialog], if any; [onClose] closes it. */
@Composable
internal fun DeltaChatDialogHost(
    dialog: DeltaChatDialog,
    uiState: DeltaChatSettingsUiState,
    viewModel: DeltaChatSettingsViewModel,
    onClose: () -> Unit,
) {
    when (dialog) {
        DeltaChatDialog.None -> Unit

        DeltaChatDialog.NewProfile,
        DeltaChatDialog.Code,
        DeltaChatDialog.Email,
        -> SetupDialog(dialog, viewModel, onClose)

        DeltaChatDialog.Name -> FormDialog(
            title = stringResource(R.string.deltachat_display_name),
            explainer = stringResource(R.string.deltachat_display_name_explainer),
            fields = listOf(
                FormField(
                    stringResource(R.string.deltachat_display_name),
                    initial = uiState.profile.displayName,
                ),
            ),
            confirm = stringResource(R.string.nostr_save),
            onConfirm = { values ->
                viewModel.setDisplayName(values[0])
                onClose()
            },
            onDismiss = onClose,
        )

        DeltaChatDialog.Remove -> AlertDialog(
            onDismissRequest = onClose,
            title = { Text(text = stringResource(R.string.deltachat_remove_profile)) },
            text = { Text(text = stringResource(R.string.deltachat_remove_warning)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.removeProfile()
                        onClose()
                    },
                ) {
                    Text(text = stringResource(R.string.deltachat_remove))
                }
            },
            dismissButton = {
                TextButton(onClick = onClose) {
                    Text(text = stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

/** One of the three ways to set up a profile: a new one, a code, or an email account. */
@Composable
private fun SetupDialog(
    dialog: DeltaChatDialog,
    viewModel: DeltaChatSettingsViewModel,
    onClose: () -> Unit,
) {
    when (dialog) {
        DeltaChatDialog.NewProfile -> FormDialog(
            title = stringResource(R.string.deltachat_new_profile),
            explainer = stringResource(R.string.deltachat_new_profile_explainer),
            fields = listOf(
                FormField(stringResource(R.string.deltachat_display_name)),
                FormField(
                    stringResource(R.string.deltachat_server),
                    initial = DEFAULT_CHATMAIL_SERVER,
                    keyboard = KeyboardType.Uri,
                ),
            ),
            confirm = stringResource(R.string.deltachat_create),
            onConfirm = { values ->
                viewModel.createProfile(values[0], values[1].ifBlank { DEFAULT_CHATMAIL_SERVER })
                onClose()
            },
            onDismiss = onClose,
        )

        DeltaChatDialog.Code -> FormDialog(
            title = stringResource(R.string.deltachat_use_code),
            explainer = stringResource(R.string.deltachat_use_code_explainer),
            fields = listOf(
                FormField(stringResource(R.string.deltachat_display_name)),
                FormField(stringResource(R.string.deltachat_code), keyboard = KeyboardType.Uri),
            ),
            confirm = stringResource(R.string.deltachat_continue),
            requiredFields = setOf(1),
            onConfirm = { values ->
                viewModel.useCode(values[0], values[1])
                onClose()
            },
            onDismiss = onClose,
        )

        DeltaChatDialog.Email -> FormDialog(
            title = stringResource(R.string.deltachat_use_email),
            explainer = stringResource(R.string.deltachat_use_email_explainer),
            fields = listOf(
                FormField(stringResource(R.string.deltachat_display_name)),
                FormField(stringResource(R.string.deltachat_email), keyboard = KeyboardType.Email),
                FormField(
                    stringResource(R.string.deltachat_password),
                    keyboard = KeyboardType.Password,
                    isSecret = true,
                ),
            ),
            confirm = stringResource(R.string.deltachat_continue),
            requiredFields = setOf(1, 2),
            onConfirm = { values ->
                viewModel.useEmail(values[0], values[1], values[2])
                onClose()
            },
            onDismiss = onClose,
        )

        else -> Unit
    }
}
