package com.android.messaging.ui.twill.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** A chat of one of Twill's protocols; [protocol] is a [TwillProtocolId.key]. */
@Serializable
internal data class TwillChatNavKey(
    val protocol: String,
    val chatId: String,
) : NavKey
