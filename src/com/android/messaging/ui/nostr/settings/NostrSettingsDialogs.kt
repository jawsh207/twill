package com.android.messaging.ui.nostr.settings

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.android.messaging.R
import com.android.messaging.twill.TwillActionError
import com.android.messaging.twill.catchingFailures
import com.android.messaging.twill.text
import kotlinx.coroutines.launch

/** Shows the nsec for backing up, masked like a password. */
@Composable
internal fun PrivateKeyDialog(
    onSignIn: (String) -> Boolean,
    onCreateNew: () -> Unit,
    onDismiss: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    var isInvalid by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.nostr_sign_in_key)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text = stringResource(R.string.nostr_private_key_explainer))
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = input,
                    onValueChange = {
                        input = it
                        isInvalid = false
                    },
                    singleLine = true,
                    label = { Text(text = stringResource(R.string.nostr_private_key_hint)) },
                    isError = isInvalid,
                    supportingText = if (isInvalid) {
                        { Text(text = stringResource(R.string.nostr_private_key_invalid)) }
                    } else {
                        null
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                TextButton(onClick = onCreateNew) {
                    Text(text = stringResource(R.string.nostr_create_new_key))
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = input.isNotBlank(),
                onClick = { isInvalid = !onSignIn(input) },
            ) {
                Text(text = stringResource(R.string.nostr_sign_in))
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
 * Confirms signing out. With a key kept in Twill, it warns the key is gone unless backed up
 * and offers to copy it first.
 */
@Composable
internal fun SignOutDialog(
    isLocalKey: Boolean,
    onCopyKey: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.nostr_sign_out)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(
                        when {
                            isLocalKey -> R.string.nostr_sign_out_local_warning
                            else -> R.string.nostr_sign_out_amber_note
                        },
                    ),
                )
                if (isLocalKey) {
                    TextButton(onClick = onCopyKey) {
                        Text(text = stringResource(R.string.nostr_copy_nsec))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(R.string.nostr_sign_out))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}

/** Changes the Blossom server that encrypted pictures and files are uploaded to. */
@Composable
internal fun MediaServerDialog(
    current: String,
    onSave: (String) -> Boolean,
    onDismiss: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf(current) }
    var isInvalid by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.nostr_media_server)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text = stringResource(R.string.nostr_media_server_explainer))
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = input,
                    onValueChange = {
                        input = it
                        isInvalid = false
                    },
                    singleLine = true,
                    placeholder = { Text(text = "https://blossom.example.com") },
                    isError = isInvalid,
                    supportingText = if (isInvalid) {
                        { Text(text = stringResource(R.string.nostr_media_server_invalid)) }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = input.isNotBlank(),
                onClick = { isInvalid = !onSave(input) },
            ) {
                Text(text = stringResource(R.string.nostr_save))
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
 * Pasting a Nostr Wallet Connect link. Twill asks the wallet about itself before saving, so a
 * wrong or offline link is caught here.
 */
@Composable
internal fun ConnectWalletDialog(
    onConnect: suspend (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var isConnecting by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!isConnecting) onDismiss() },
        title = { Text(text = stringResource(R.string.nostr_wallet_connect)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text = stringResource(R.string.nostr_wallet_connect_explanation))
                WalletLinkField(
                    input = input,
                    onInputChange = {
                        input = it
                        error = null
                    },
                    error = error,
                    isConnecting = isConnecting,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = input.isNotBlank() && !isConnecting,
                onClick = {
                    isConnecting = true
                    scope.launch {
                        try {
                            catchingFailures {
                                onConnect(input)
                                onDismiss()
                            }.onFailure { failure ->
                                error = if (failure is TwillActionError) {
                                    failure.text(context)
                                } else {
                                    context.getString(
                                        R.string.nostr_wallet_error,
                                        failure.message ?: failure.javaClass.simpleName,
                                    )
                                }
                            }
                        } finally {
                            isConnecting = false
                        }
                    }
                },
            ) { Text(text = stringResource(R.string.nostr_wallet_connect_button)) }
        },
        dismissButton = {
            TextButton(enabled = !isConnecting, onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}

/** Adds a relay address to the message or search relay list. */
@Composable
internal fun AddRelayDialog(
    title: String,
    onAdd: (String) -> Boolean,
    onDismiss: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    var isInvalid by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title) },
        text = {
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = input,
                onValueChange = {
                    input = it
                    isInvalid = false
                },
                singleLine = true,
                placeholder = { Text(text = "wss://relay.example.com") },
                isError = isInvalid,
                supportingText = if (isInvalid) {
                    { Text(text = stringResource(R.string.nostr_relay_invalid)) }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
        },
        confirmButton = {
            TextButton(
                enabled = input.isNotBlank(),
                onClick = { isInvalid = !onAdd(input) },
            ) {
                Text(text = stringResource(R.string.nostr_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}

/** Where the wallet link is pasted, with a Paste button (a spinner while connecting). */
@Composable
private fun WalletLinkField(
    input: String,
    onInputChange: (String) -> Unit,
    error: String?,
    isConnecting: Boolean,
) {
    val context = LocalContext.current
    OutlinedTextField(
        modifier = Modifier.fillMaxWidth(),
        value = input,
        onValueChange = onInputChange,
        enabled = !isConnecting,
        placeholder = { Text(text = "nostr+walletconnect://…") },
        isError = error != null,
        supportingText = error?.let { { Text(text = it) } },
        maxLines = 4,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        trailingIcon = if (isConnecting) {
            { CircularProgressIndicator(modifier = Modifier.size(20.dp)) }
        } else {
            {
                IconButton(
                    onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.primaryClip
                            ?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)
                            ?.coerceToText(context)
                            ?.let { onInputChange(it.toString().trim()) }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentPaste,
                        contentDescription = stringResource(R.string.nostr_paste),
                    )
                }
            }
        },
    )
}

/** Asks before forgetting the wallet link. */
@Composable
internal fun DisconnectWalletDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.nostr_wallet_disconnect_title)) },
        text = { Text(text = stringResource(R.string.nostr_wallet_disconnect_text)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(R.string.nostr_wallet_disconnect))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}
