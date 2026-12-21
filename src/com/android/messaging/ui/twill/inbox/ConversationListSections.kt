package com.android.messaging.ui.twill.inbox

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable

/**
 * Twill's protocol sections for the conversation list. When any protocol is set up, the list
 * shows a collapsible "SMS" section (upstream rows) and one collapsible section per protocol.
 */
internal class ConversationListSections(
    val isSmsCollapsed: Boolean,
    /** SMS is off: no SMS header or rows, whatever the SMS list contains. */
    val isSmsHidden: Boolean,
    /** Null when the bottom bar shows SMS on its own tab (no header). */
    val smsHeader: (@Composable () -> Unit)?,
    val trailingItems: LazyListScope.() -> Unit,
    /** The bottom bar's SMS tab: upstream's list as is, including its empty state. */
    val isSmsOnly: Boolean = false,
)
