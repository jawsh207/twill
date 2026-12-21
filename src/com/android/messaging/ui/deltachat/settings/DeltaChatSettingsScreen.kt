package com.android.messaging.ui.deltachat.settings

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.messaging.R
import com.android.messaging.twill.TwillDeliveryMode
import com.android.messaging.ui.appsettings.common.SettingsCategoryHeader
import com.android.messaging.ui.appsettings.common.SettingsGroupTitle
import com.android.messaging.ui.appsettings.common.SettingsLazyColumn
import com.android.messaging.ui.appsettings.common.SettingsTopAppBar
import com.android.messaging.util.UiUtils
import kotlinx.coroutines.launch

/** Which Delta Chat settings dialog is open. */
internal enum class DeltaChatDialog { None, NewProfile, Code, Email, Name, Remove }

/**
 * Delta Chat settings: creating or adding a profile, name, read receipts, inviting
 * people and how messages arrive.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeltaChatSettingsScreen(
    viewModel: DeltaChatSettingsViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenQr: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialog by rememberSaveable { mutableStateOf(DeltaChatDialog.None) }
    val onDialog: (DeltaChatDialog) -> Unit = { dialog = it }
    val notifications = rememberDeltaChatNotifications(isConfigured = uiState.isConfigured)

    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            SettingsTopAppBar(
                title = stringResource(R.string.deltachat_settings_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        SettingsLazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = contentPadding) {
            item(key = "profile_header", contentType = SettingsGroupTitle) {
                SettingsCategoryHeader(title = stringResource(R.string.deltachat_profile_header))
            }
            when {
                !uiState.isAvailable -> item(
                    key = "unavailable",
                    contentType = SettingsGroupTitle,
                ) {
                    NoteItem(text = stringResource(R.string.deltachat_unavailable))
                }

                !uiState.isConfigured -> setupItems(uiState, onDialog)

                else -> {
                    profileItems(
                        uiState = uiState,
                        notificationsAllowed = notifications.isAllowed,
                        onCopyAddress = {
                            copy(context, uiState.profile.address)
                            UiUtils.showToastAtBottom(R.string.deltachat_copied)
                        },
                        onFixNotifications = notifications.fix,
                        onDialog = onDialog,
                    )
                    inviteItems(
                        onOpenQr = onOpenQr,
                        onShareInvite = { scope.launch { passInvite(context, viewModel, true) } },
                        onCopyInvite = { scope.launch { passInvite(context, viewModel, false) } },
                    )
                    deliveryAndPrivacyItems(uiState, viewModel)
                }
            }
        }
    }

    DeltaChatDialogHost(
        dialog = dialog,
        uiState = uiState,
        viewModel = viewModel,
        onClose = { dialog = DeltaChatDialog.None },
    )
}

/** Shares the invite link ([share]) or copies it. */
private suspend fun passInvite(
    context: Context,
    viewModel: DeltaChatSettingsViewModel,
    share: Boolean,
) {
    val link = viewModel.inviteLink() ?: return
    if (share) {
        shareText(context, link)
    } else {
        copy(context, link)
        UiUtils.showToastAtBottom(R.string.deltachat_copied)
    }
}

/** Whether Twill may post notifications ([isAllowed]), and a way to turn them on. */
private class DeltaChatNotifications(
    val isAllowed: Boolean,
    val fix: () -> Unit,
)

/**
 * Notifications for this page: Twill only gets the permission automatically as the default
 * SMS app, so it's asked for once a profile is set up, and checked on every return.
 */
@Composable
private fun rememberDeltaChatNotifications(isConfigured: Boolean): DeltaChatNotifications {
    val context = LocalContext.current
    var notificationsAllowed by remember { mutableStateOf(areNotificationsAllowed(context)) }
    LifecycleResumeEffect(Unit) {
        notificationsAllowed = areNotificationsAllowed(context)
        onPauseOrDispose {}
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { notificationsAllowed = areNotificationsAllowed(context) }
    var wasConfigured by remember { mutableStateOf(isConfigured) }
    LaunchedEffect(isConfigured) {
        if (isConfigured && !wasConfigured && !areNotificationsAllowed(context)) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        wasConfigured = isConfigured
    }
    return DeltaChatNotifications(notificationsAllowed) {
        val isGranted = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        // Granted but switched off in Android's settings: only the settings can turn them on.
        if (isGranted) {
            openNotificationSettings(context)
        } else {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** A short explanatory note between settings. */
@Composable
internal fun NoteItem(text: String) {
    ListItem(
        headlineContent = {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

/** One choice of how messages arrive (always connected, or checking now and then). */
@Composable
internal fun DeliveryModeRow(
    mode: TwillDeliveryMode,
    isSelected: Boolean,
    onSelect: () -> Unit,
) {
    val (title, summary) = when (mode) {
        TwillDeliveryMode.WhileOpen ->
            R.string.nostr_delivery_while_open to R.string.nostr_delivery_while_open_summary
        TwillDeliveryMode.Periodic ->
            R.string.nostr_delivery_periodic to R.string.nostr_delivery_periodic_summary
        TwillDeliveryMode.AlwaysConnected ->
            R.string.nostr_delivery_always to R.string.nostr_delivery_always_summary
    }
    ListItem(
        modifier = Modifier.selectable(
            selected = isSelected,
            role = Role.RadioButton,
            onClick = onSelect
        ),
        leadingContent = { RadioButton(selected = isSelected, onClick = null) },
        headlineContent = { Text(text = stringResource(title)) },
        supportingContent = { Text(text = stringResource(summary)) },
    )
}

/** One text field in a [FormDialog]. */
internal class FormField(
    val label: String,
    val initial: String = "",
    val keyboard: KeyboardType = KeyboardType.Text,
    val isSecret: Boolean = false,
)

/** A dialog with a few text fields and a confirm button, for profile details. */
@Composable
internal fun FormDialog(
    title: String,
    explainer: String,
    fields: List<FormField>,
    confirm: String,
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit,
    requiredFields: Set<Int> = emptySet(),
) {
    var values by rememberSaveable { mutableStateOf(fields.map { it.initial }) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text = explainer)
                fields.forEachIndexed { index, field ->
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth(),
                        value = values[index],
                        onValueChange = { input ->
                            values = values.toMutableList().also { it[index] = input }
                        },
                        singleLine = true,
                        label = { Text(text = field.label) },
                        visualTransformation = if (field.isSecret) {
                            PasswordVisualTransformation()
                        } else {
                            VisualTransformation.None
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = field.keyboard),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = requiredFields.all { values[it].isNotBlank() },
                onClick = { onConfirm(values.map { it.trim() }) },
            ) {
                Text(text = confirm)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}

/** Whether Twill may post notifications at all. */
private fun areNotificationsAllowed(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED &&
        context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() !=
        false

/** Opens Android's notification settings for Twill. */
private fun openNotificationSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** Copies [text] to the clipboard. */
private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("deltachat", text))
}

/** Opens Android's share sheet for [text]. */
private fun shareText(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(
        Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}
