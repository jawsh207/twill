package com.android.messaging.ui.nostr.settings

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PersistableBundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.android.messaging.R
import com.android.messaging.nostr.NostrProfile
import com.android.messaging.nostr.NostrSignerProvider
import com.android.messaging.twill.TwillAvatar
import com.android.messaging.twill.TwillDeliveryMode
import com.android.messaging.twill.TwillProtocolId
import com.android.messaging.ui.appsettings.common.SettingsCategoryHeader
import com.android.messaging.ui.appsettings.common.SettingsGroupTitle
import com.android.messaging.ui.appsettings.common.SettingsLazyColumn
import com.android.messaging.ui.appsettings.common.SettingsTopAppBar
import com.android.messaging.ui.twill.TwillAvatarImage
import com.android.messaging.util.UiUtils
import kotlinx.coroutines.launch

/** Which Nostr settings dialog is open. */
internal enum class NostrSettingsDialog {
    None,
    PrivateKey,
    SignOut,
    AddRelay,
    AddSearchRelay,
    MediaServer,
    ConnectWallet,
    DisconnectWallet,
}

/**
 * Nostr settings: signing in (Amber or a key), profile, wallet, message and search relays,
 * media server and how messages arrive.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NostrSettingsScreen(
    uiState: NostrSettingsUiState,
    viewModel: NostrSettingsViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val context = LocalContext.current
    var dialog by rememberSaveable { mutableStateOf(NostrSettingsDialog.None) }
    val onDialog: (NostrSettingsDialog) -> Unit = { dialog = it }

    val signInWithAmber = rememberExternalSignerSignIn(viewModel)
    val notifications = rememberNostrNotifications(isSignedIn = uiState.account != null)

    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            SettingsTopAppBar(
                title = stringResource(R.string.nostr_settings_title),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        SettingsLazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item(key = "account_header", contentType = SettingsGroupTitle) {
                SettingsCategoryHeader(title = stringResource(R.string.nostr_account_header))
            }
            when (val account = uiState.account) {
                null -> signedOutItems(
                    uiState = uiState,
                    onSignInAmber = signInWithAmber,
                    onDialog = onDialog,
                )

                else -> {
                    signedInItems(
                        account = account,
                        uiState = uiState,
                        notificationsAllowed = notifications.isAllowed,
                        onRefreshProfile = viewModel::refreshOwnProfile,
                        onCopyNpub = { pubKeyHex -> copyNpub(context, pubKeyHex) },
                        onRequestNotifications = {
                            notifications.request(openSettingsOnDenial = true)
                        },
                        onDialog = onDialog,
                    )
                    walletItems(uiState, onRefreshWallet = viewModel::refreshWallet, onDialog)
                }
            }
            deliveryItems(uiState, onSelect = viewModel::setDeliveryMode)
            mediaItems(uiState, viewModel, onDialog)
            relayItems(uiState, viewModel, onDialog)
        }
    }

    NostrSettingsDialogHost(
        dialog = dialog,
        uiState = uiState,
        viewModel = viewModel,
        onClose = { dialog = NostrSettingsDialog.None },
    )
}

/** Signing in with Amber: opens it, and says so if it didn't sign in. */
@Composable
private fun rememberExternalSignerSignIn(viewModel: NostrSettingsViewModel): () -> Unit {
    val signerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (!viewModel.onExternalSignerResult(result.data, result.resultCode)) {
            UiUtils.showToastAtBottom(R.string.nostr_sign_in_failed)
        }
    }
    return { signerLauncher.launch(viewModel.externalSignerLoginIntent()) }
}

/** Copies the user's npub, to share it. */
private fun copyNpub(context: Context, pubKeyHex: String) {
    copyToClipboard(
        context = context,
        text = NostrSignerProvider.npubOf(pubKeyHex),
        isSensitive = false,
    )
    UiUtils.showToastAtBottom(R.string.nostr_npub_copied)
}

/** Whether Twill may post notifications ([isAllowed]), and a way to ask for them. */
internal class NostrNotifications(
    val isAllowed: Boolean,
    private val onRequest: (openSettingsOnDenial: Boolean) -> Unit,
) {
    /** Asks for the permission; if it's refused (or was), opens the settings when asked to. */
    fun request(openSettingsOnDenial: Boolean) = onRequest(openSettingsOnDenial)
}

/**
 * Notifications for the Nostr settings page: checked again on every return to it, and asked
 * for once right after signing in there.
 */
@Composable
private fun rememberNostrNotifications(isSignedIn: Boolean): NostrNotifications {
    val context = LocalContext.current
    var notificationsAllowed by remember { mutableStateOf(areNotificationsAllowed(context)) }
    LifecycleResumeEffect(Unit) {
        notificationsAllowed = areNotificationsAllowed(context)
        onPauseOrDispose {}
    }
    var openSettingsIfDenied by remember { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationsAllowed = areNotificationsAllowed(context)
        if (!granted && openSettingsIfDenied) openNotificationSettings(context)
    }
    fun requestNotifications(openSettingsOnDenial: Boolean) {
        openSettingsIfDenied = openSettingsOnDenial
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            // Permission granted but notifications switched off in system settings.
            if (openSettingsOnDenial) openNotificationSettings(context)
        } else {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Ask once, right after signing in on this screen.
    var wasSignedOut by remember { mutableStateOf(!isSignedIn) }
    LaunchedEffect(isSignedIn) {
        if (!isSignedIn) {
            wasSignedOut = true
        } else if (wasSignedOut) {
            wasSignedOut = false
            if (!areNotificationsAllowed(context)) {
                requestNotifications(openSettingsOnDenial = false)
            }
        }
    }
    return NostrNotifications(notificationsAllowed, ::requestNotifications)
}

/** Names one relay list (message or search) within the Relays section. */
@Composable
internal fun RelayListLabel(text: String) {
    Text(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The signed-in account: picture, name and npub, with a button to copy the npub. */
@Composable
internal fun OwnProfileRow(
    pubKeyHex: String,
    profile: NostrProfile?,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onCopyNpub: () -> Unit,
) {
    val shortNpub = NostrSignerProvider.shortNpub(pubKeyHex)
    val name = profile?.name
    ListItem(
        modifier = Modifier.clickable(onClick = onCopyNpub),
        leadingContent = {
            TwillAvatarImage(
                avatar = TwillAvatar(name = name ?: shortNpub, ref = profile?.picture),
                protocol = TwillProtocolId.Nostr,
            )
        },
        overlineContent = { Text(text = stringResource(R.string.nostr_signed_in_as)) },
        headlineContent = {
            Text(text = name ?: shortNpub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = {
            Column {
                val nip05 = profile?.nip05
                if (nip05 != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = nip05.removePrefix("_@"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (profile.isNip05Verified) {
                            Icon(
                                imageVector = Icons.Rounded.Verified,
                                contentDescription = stringResource(R.string.nostr_nip05_verified),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                        } else {
                            Text(text = " · " + stringResource(R.string.nostr_nip05_not_verified))
                        }
                    }
                }
                if (name != null) Text(text = shortNpub)
                if (profile == null && !isRefreshing) {
                    Text(text = stringResource(R.string.nostr_profile_not_found))
                }
            }
        },
        trailingContent = {
            if (isRefreshing) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.nostr_refresh_profile),
                    )
                }
            }
        },
    )
}

/** Whether Twill may post notifications at all. */
private fun areNotificationsAllowed(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED &&
        context.getSystemService(NotificationManager::class.java)
            ?.areNotificationsEnabled() != false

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

/** One choice of how messages arrive (always connected, or checking now and then). */
@Composable
internal fun DeliveryModeRow(
    mode: TwillDeliveryMode,
    isSelected: Boolean,
    onSelect: () -> Unit,
) {
    val (title, summary) = when (mode) {
        TwillDeliveryMode.WhileOpen -> {
            R.string.nostr_delivery_while_open to R.string.nostr_delivery_while_open_summary
        }

        TwillDeliveryMode.Periodic -> {
            R.string.nostr_delivery_periodic to R.string.nostr_delivery_periodic_summary
        }

        TwillDeliveryMode.AlwaysConnected -> {
            R.string.nostr_delivery_always to R.string.nostr_delivery_always_summary
        }
    }
    ListItem(
        modifier = Modifier.selectable(
            selected = isSelected,
            role = Role.RadioButton,
            onClick = onSelect,
        ),
        leadingContent = { RadioButton(selected = isSelected, onClick = null) },
        headlineContent = { Text(text = stringResource(title)) },
        supportingContent = { Text(text = stringResource(summary)) },
    )
}

/** Copies [text]; a private key is marked sensitive so clipboard previews hide it. */
internal fun copyToClipboard(
    context: Context,
    text: String,
    isSensitive: Boolean,
) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText("nostr", text)
    if (isSensitive) {
        // Hides the key from clipboard previews.
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
}
