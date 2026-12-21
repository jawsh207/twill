package com.android.messaging.ui.nostr.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.android.messaging.R
import com.android.messaging.nostr.NostrAccount
import com.android.messaging.twill.TwillDeliveryMode
import com.android.messaging.twill.TwillInvoices
import com.android.messaging.ui.appsettings.common.SettingsCategoryHeader
import com.android.messaging.ui.appsettings.common.SettingsClickableItem
import com.android.messaging.ui.appsettings.common.SettingsGroupBreak
import com.android.messaging.ui.appsettings.common.SettingsGroupTitle
import com.android.messaging.ui.appsettings.common.SettingsSwitchItem
import com.android.messaging.util.UiUtils

/** The Account section while signed out: sign in with Amber or a key. */
internal fun LazyListScope.signedOutItems(
    uiState: NostrSettingsUiState,
    onSignInAmber: () -> Unit,
    onDialog: (NostrSettingsDialog) -> Unit,
) {
    item(key = "signed_out_note", contentType = SettingsGroupTitle) {
        ListItem(
            headlineContent = {
                Text(
                    text = stringResource(R.string.nostr_signed_out_summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
    }
    item(key = "sign_in_amber") {
        SettingsClickableItem(
            title = stringResource(R.string.nostr_sign_in_amber),
            summary = stringResource(
                when {
                    uiState.isExternalSignerInstalled -> {
                        R.string.nostr_sign_in_amber_summary
                    }

                    else -> R.string.nostr_sign_in_amber_missing
                },
            ),
            enabled = uiState.isExternalSignerInstalled,
            onClick = onSignInAmber,
        )
    }
    item(key = "sign_in_key") {
        SettingsClickableItem(
            title = stringResource(R.string.nostr_sign_in_key),
            summary = stringResource(R.string.nostr_sign_in_key_summary),
            onClick = { onDialog(NostrSettingsDialog.PrivateKey) },
        )
    }
}

/** The Account section while signed in: who, notifications, how, and signing out. */
internal fun LazyListScope.signedInItems(
    account: NostrAccount,
    uiState: NostrSettingsUiState,
    notificationsAllowed: Boolean,
    onRefreshProfile: () -> Unit,
    onCopyNpub: (pubKeyHex: String) -> Unit,
    onRequestNotifications: () -> Unit,
    onDialog: (NostrSettingsDialog) -> Unit,
) {
    item(key = "signed_in_as") {
        OwnProfileRow(
            pubKeyHex = account.pubKeyHex,
            profile = uiState.ownProfile,
            isRefreshing = uiState.isRefreshingProfile,
            onRefresh = onRefreshProfile,
            onCopyNpub = { onCopyNpub(account.pubKeyHex) },
        )
    }
    if (!notificationsAllowed) {
        item(key = "notifications_off") {
            SettingsClickableItem(
                title = stringResource(R.string.nostr_notifications_off),
                summary = stringResource(R.string.nostr_notifications_off_summary),
                onClick = onRequestNotifications,
            )
        }
    }
    item(key = "sign_in_method") {
        SettingsClickableItem(
            title = stringResource(R.string.nostr_sign_in_method),
            summary = stringResource(
                when (account) {
                    is NostrAccount.ExternalSigner -> R.string.nostr_method_amber
                    is NostrAccount.LocalKey -> R.string.nostr_method_local
                },
            ),
            enabled = false,
            onClick = {},
        )
    }
    item(key = "sign_out") {
        SettingsClickableItem(
            title = stringResource(R.string.nostr_sign_out),
            onClick = { onDialog(NostrSettingsDialog.SignOut) },
        )
    }
}

/** The Wallet section (Nostr Wallet Connect), which pays invoice cards and zaps. */
internal fun LazyListScope.walletItems(
    uiState: NostrSettingsUiState,
    onRefreshWallet: () -> Unit,
    onDialog: (NostrSettingsDialog) -> Unit,
) {
    item(key = "wallet_divider", contentType = SettingsGroupBreak) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    item(key = "wallet_header", contentType = SettingsGroupTitle) {
        SettingsCategoryHeader(title = stringResource(R.string.nostr_wallet_header))
    }
    if (uiState.hasWallet) {
        item(key = "wallet_connected") {
            val info = uiState.walletInfo
            SettingsClickableItem(
                title = info?.alias ?: stringResource(R.string.nostr_wallet_connected),
                summary = info?.balanceMsats?.let {
                    stringResource(
                        R.string.nostr_wallet_balance,
                        TwillInvoices.formatSats(it),
                    )
                } ?: stringResource(R.string.nostr_wallet_connected_summary),
                onClick = onRefreshWallet,
            )
        }
        item(key = "wallet_disconnect") {
            SettingsClickableItem(
                title = stringResource(R.string.nostr_wallet_disconnect),
                onClick = { onDialog(NostrSettingsDialog.DisconnectWallet) },
            )
        }
    } else {
        item(key = "wallet_connect") {
            SettingsClickableItem(
                title = stringResource(R.string.nostr_wallet_connect),
                summary = stringResource(R.string.nostr_wallet_connect_summary),
                onClick = { onDialog(NostrSettingsDialog.ConnectWallet) },
            )
        }
    }
}

/** How messages arrive. */
internal fun LazyListScope.deliveryItems(
    uiState: NostrSettingsUiState,
    onSelect: (TwillDeliveryMode) -> Unit,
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
            onSelect = { onSelect(mode) },
        )
    }
}

/** Pictures, downloads and the media server. */
internal fun LazyListScope.mediaItems(
    uiState: NostrSettingsUiState,
    viewModel: NostrSettingsViewModel,
    onDialog: (NostrSettingsDialog) -> Unit,
) {
    item(key = "media_divider", contentType = SettingsGroupBreak) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    item(key = "media_header", contentType = SettingsGroupTitle) {
        SettingsCategoryHeader(title = stringResource(R.string.nostr_media_header))
    }
    item(key = "load_pictures") {
        SettingsSwitchItem(
            title = stringResource(R.string.nostr_load_pictures),
            summary = stringResource(R.string.nostr_load_pictures_summary),
            checked = uiState.loadProfilePictures,
            onCheckedChange = viewModel::setLoadProfilePictures,
        )
    }
    item(key = "auto_download") {
        SettingsSwitchItem(
            title = stringResource(R.string.nostr_auto_download),
            summary = stringResource(R.string.nostr_auto_download_summary),
            checked = uiState.autoDownloadMedia,
            onCheckedChange = viewModel::setAutoDownloadMedia,
        )
    }
    item(key = "media_server") {
        SettingsClickableItem(
            title = stringResource(R.string.nostr_media_server),
            summary =
                uiState.mediaServer + "\n" +
                    stringResource(R.string.nostr_media_server_summary),
            onClick = { onDialog(NostrSettingsDialog.MediaServer) },
        )
    }
}

/** The only relays Twill uses: message relays and search relays. */
internal fun LazyListScope.relayItems(
    uiState: NostrSettingsUiState,
    viewModel: NostrSettingsViewModel,
    onDialog: (NostrSettingsDialog) -> Unit,
) {
    item(key = "relays_divider", contentType = SettingsGroupBreak) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    // The only relays Twill uses: message relays and search relays.
    item(key = "relays_header", contentType = SettingsGroupTitle) {
        SettingsCategoryHeader(title = stringResource(R.string.nostr_relays_section))
    }
    item(key = "message_relays_label", contentType = SettingsGroupTitle) {
        RelayListLabel(text = stringResource(R.string.nostr_relays_header))
    }
    items(items = uiState.relays, key = { "relay:$it" }) { relay ->
        RelayRow(relay, onRemove = { viewModel.removeRelay(relay) })
    }
    item(key = "add_relay") {
        SettingsClickableItem(
            title = stringResource(R.string.nostr_add_relay),
            summary = stringResource(R.string.nostr_relays_summary),
            onClick = { onDialog(NostrSettingsDialog.AddRelay) },
        )
    }
    item(key = "search_relays_label", contentType = SettingsGroupTitle) {
        RelayListLabel(text = stringResource(R.string.nostr_search_relays_header))
    }
    items(items = uiState.searchRelayUrls, key = { "search_relay:$it" }) { relay ->
        RelayRow(relay, onRemove = { viewModel.removeSearchRelay(relay) })
    }
    item(key = "add_search_relay") {
        SettingsClickableItem(
            title = stringResource(R.string.nostr_add_search_relay),
            summary = stringResource(R.string.nostr_search_relays_list_summary),
            onClick = { onDialog(NostrSettingsDialog.AddSearchRelay) },
        )
    }
    item(key = "search_relays") {
        SettingsSwitchItem(
            title = stringResource(R.string.nostr_search_relays),
            summary = stringResource(R.string.nostr_search_relays_summary),
            checked = uiState.searchRelays,
            onCheckedChange = viewModel::setSearchRelays,
        )
    }
}

/** The open [dialog], if any; [onClose] closes it. */
@Composable
internal fun NostrSettingsDialogHost(
    dialog: NostrSettingsDialog,
    uiState: NostrSettingsUiState,
    viewModel: NostrSettingsViewModel,
    onClose: () -> Unit,
) {
    when (dialog) {
        NostrSettingsDialog.None -> Unit

        NostrSettingsDialog.PrivateKey,
        NostrSettingsDialog.SignOut,
        -> AccountDialog(dialog, uiState, viewModel, onClose)

        NostrSettingsDialog.MediaServer -> MediaServerDialog(
            current = uiState.mediaServer,
            onSave = { input ->
                if (viewModel.setMediaServer(input)) {
                    onClose()
                    true
                } else {
                    false
                }
            },
            onDismiss = onClose,
        )

        NostrSettingsDialog.AddRelay, NostrSettingsDialog.AddSearchRelay -> {
            val isSearch = dialog == NostrSettingsDialog.AddSearchRelay
            AddRelayDialog(
                title = stringResource(
                    if (isSearch) R.string.nostr_add_search_relay else R.string.nostr_add_relay,
                ),
                onAdd = { input ->
                    if (viewModel.addRelay(input, isSearch)) {
                        onClose()
                        true
                    } else {
                        false
                    }
                },
                onDismiss = onClose,
            )
        }

        NostrSettingsDialog.ConnectWallet -> ConnectWalletDialog(
            onConnect = viewModel::connectWallet,
            onDismiss = onClose,
        )

        NostrSettingsDialog.DisconnectWallet -> DisconnectWalletDialog(
            onConfirm = {
                viewModel.disconnectWallet()
                onClose()
            },
            onDismiss = onClose,
        )
    }
}

/** One relay in a list, with its remove button. */
@Composable
private fun RelayRow(relay: String, onRemove: () -> Unit) {
    ListItem(
        headlineContent = { Text(text = relay) },
        trailingContent = {
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.nostr_remove_relay),
                )
            }
        },
    )
}

/** Signing in with a key, or signing out (offering to copy a key kept on this phone). */
@Composable
private fun AccountDialog(
    dialog: NostrSettingsDialog,
    uiState: NostrSettingsUiState,
    viewModel: NostrSettingsViewModel,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    when (dialog) {
        NostrSettingsDialog.PrivateKey -> PrivateKeyDialog(
            onSignIn = { input ->
                if (viewModel.signInWithPrivateKey(input)) {
                    onClose()
                    true
                } else {
                    false
                }
            },
            onCreateNew = {
                viewModel.createNewKey()
                onClose()
            },
            onDismiss = onClose,
        )

        NostrSettingsDialog.SignOut -> SignOutDialog(
            isLocalKey = uiState.account is NostrAccount.LocalKey,
            onCopyKey = {
                viewModel.exportLocalNsec()?.let { nsec ->
                    copyToClipboard(context = context, text = nsec, isSensitive = true)
                    UiUtils.showToastAtBottom(R.string.nostr_nsec_copied)
                }
            },
            onConfirm = {
                viewModel.signOut()
                onClose()
            },
            onDismiss = onClose,
        )

        else -> Unit
    }
}
