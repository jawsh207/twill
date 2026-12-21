package com.android.messaging.ui.twill

import android.content.Intent
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.messaging.R
import com.android.messaging.twill.twillEntryPoint
import com.android.messaging.ui.appsettings.common.SettingsSwitchItem

/** Which dialog the SMS on/off switch is showing. */
private enum class SmsSwitchDialog { None, ChooseOtherApp, ConfirmOff }

/**
 * "Use Twill for SMS/MMS". Turning it off takes effect right away; if Twill is still the
 * default SMS app, it also opens Android's screen to choose another one. Turning it on calls
 * [onTurnedOn], which should start onboarding (default SMS app and permissions).
 */
@Composable
internal fun TwillSmsSwitch(onTurnedOn: () -> Unit) {
    val context = LocalContext.current
    val sms = remember(context) { context.twillEntryPoint().twillSms() }
    val isEnabled by sms.isEnabled.collectAsStateWithLifecycle()
    var dialog by rememberSaveable { mutableStateOf(SmsSwitchDialog.None) }

    // Back from the default-apps screen: stop being offered as an SMS app.
    LifecycleResumeEffect(Unit) {
        sms.sync()
        onPauseOrDispose {}
    }

    SettingsSwitchItem(
        title = stringResource(R.string.twill_use_for_sms),
        summary = stringResource(
            if (isEnabled) R.string.twill_use_for_sms_on else R.string.twill_use_for_sms_off,
        ),
        checked = isEnabled,
        onCheckedChange = { checked ->
            when {
                checked -> {
                    sms.enable()
                    onTurnedOn()
                }

                sms.isDefaultSmsApp() -> dialog = SmsSwitchDialog.ChooseOtherApp
                else -> dialog = SmsSwitchDialog.ConfirmOff
            }
        },
    )

    if (dialog != SmsSwitchDialog.None) {
        val isDefaultSmsApp = dialog == SmsSwitchDialog.ChooseOtherApp
        TurnOffSmsDialog(
            isDefaultSmsApp = isDefaultSmsApp,
            onTurnOff = {
                dialog = SmsSwitchDialog.None
                sms.disable()
                if (isDefaultSmsApp) {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
            },
            onDismiss = { dialog = SmsSwitchDialog.None },
        )
    }
}

/**
 * Asks before turning SMS off. While Twill is the default SMS app, it says another app must be
 * chosen, and turning off then opens Android's screen for that.
 */
@Composable
private fun TurnOffSmsDialog(
    isDefaultSmsApp: Boolean,
    onTurnOff: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.twill_turn_off_sms)) },
        text = {
            Text(
                text = stringResource(
                    if (isDefaultSmsApp) {
                        R.string.twill_sms_choose_other_app
                    } else {
                        R.string.twill_turn_off_sms_explainer
                    },
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onTurnOff) {
                Text(
                    text = stringResource(
                        if (isDefaultSmsApp) {
                            R.string.twill_choose_sms_app
                        } else {
                            R.string.twill_turn_off
                        },
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}
