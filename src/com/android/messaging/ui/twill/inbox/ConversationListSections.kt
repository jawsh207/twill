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

/** The collapsible SMS header, when another service is on and SMS isn't off. */
internal fun LazyListScope.smsSectionHeader(sections: ConversationListSections?) {
    val smsHeader = sections?.smsHeader
    if (sections != null && !sections.isSmsHidden && smsHeader != null) {
        item(key = "twill_sms_header", contentType = "twill_section_header") {
            smsHeader()
        }
    }
}

/** The SMS conversations to show: none while the SMS section is collapsed or SMS is off. */
internal fun <T> ConversationListSections?.visibleSmsItems(items: List<T>): List<T> =
    if (this?.isSmsCollapsed == true || this?.isSmsHidden == true) emptyList() else items
