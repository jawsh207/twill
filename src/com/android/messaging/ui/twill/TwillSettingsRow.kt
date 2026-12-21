package com.android.messaging.ui.twill

import androidx.compose.runtime.Composable

/** A row Twill adds to upstream's SMS Settings list, in [group]. */
internal class TwillSettingsRow(
    val key: String,
    val contentType: Any? = null,
    val group: Group = Group.Top,
    val content: @Composable () -> Unit,
) {
    enum class Group {
        /** First, with the default SMS app row ("Use Twill for SMS/MMS"). */
        Top,

        /** Under "Conversations" (Archived, Blocked contacts). */
        Conversations,
    }
}
