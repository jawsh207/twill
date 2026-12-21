package com.android.messaging.ui.twill.inbox

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.messaging.ui.conversationlist.model.ConversationListContentUiState
import com.android.messaging.ui.twill.search.TwillInboxSearchResults

/** What upstream's conversation list needs from Twill's inbox: bottom bar tabs and search. */
internal class TwillInboxListState(
    val inbox: TwillInbox,
    val state: TwillInboxUiState,
    /** The bottom bar's selected tab; null without the bottom bar. */
    val tab: TwillInboxTab?,
    val isBottomBarShown: Boolean,
) {
    /** While searching, the results take the list's place. */
    val isSearching: Boolean get() = inbox.search.isActive

    /** How high the bottom bar is, for the floating buttons to sit above it; null when hidden. */
    fun bottomBarHeight(contentPadding: PaddingValues): Dp? =
        if (isBottomBarShown) contentPadding.calculateBottomPadding() else null
}

/**
 * Twill's inbox state for the conversation list (null without Twill's inbox), with its dialogs
 * and Back: on another tab, Back goes to the first one (SMS) before leaving the app.
 */
@Composable
internal fun rememberTwillInboxListState(isSelectionMode: Boolean): TwillInboxListState? {
    val inbox = LocalTwillInbox.current ?: return null
    val state = inbox.controller.uiState.collectAsStateWithLifecycle().value
    val tab = inbox.currentTab(state)
    val isBottomBarShown = tab != null && !isSelectionMode && !inbox.search.isActive
    TwillInboxDialogs(inbox, state)
    val firstTab = state.tabs.firstOrNull()
    BackHandler(enabled = isBottomBarShown && tab != firstTab) {
        if (firstTab != null) inbox.selectedTab.value = firstTab
    }
    return TwillInboxListState(inbox, state, tab, isBottomBarShown)
}

/** The bottom bar, when shown, with each tab's unread count; [onSelected] after a tab change. */
@Composable
internal fun TwillInboxListBottomBar(
    twill: TwillInboxListState,
    smsContent: ConversationListContentUiState,
    onSelected: () -> Unit,
) {
    val selected = twill.tab?.takeIf { twill.isBottomBarShown } ?: return
    val smsUnread = (smsContent as? ConversationListContentUiState.Items)
        ?.items?.count { it.isUnread } ?: 0
    TwillInboxBottomBar(
        tabs = twill.state.tabs,
        selected = selected,
        unreadCount = { tab ->
            when (tab) {
                TwillInboxTab.Sms -> smsUnread
                is TwillInboxTab.Service ->
                    twill.state.sections
                        .firstOrNull { it.protocol == tab.protocol }
                        ?.chats?.count { it.unreadCount > 0 } ?: 0
            }
        },
        onSelect = { tab ->
            twill.inbox.selectedTab.value = tab
            onSelected()
        },
    )
}

/**
 * The conversation list as Twill shows it: search results while searching; with the bottom
 * bar, one [page] per tab that a swipe changes; otherwise upstream's list as it is. [page]
 * gets the list state to use, whether it's the SMS list, and the tab (null without tabs).
 */
@Composable
internal fun TwillInboxListPages(
    twill: TwillInboxListState?,
    isSelectionMode: Boolean,
    listState: LazyListState,
    contentPadding: PaddingValues,
    page: @Composable (LazyListState, Boolean, TwillInboxTab?) -> Unit,
) {
    val tab = twill?.tab
    when {
        twill != null && twill.isSearching -> TwillInboxSearchResults(
            search = twill.inbox.search,
            onOpen = twill.inbox::openSearchResult,
            contentPadding = contentPadding,
        )

        twill == null || tab == null -> page(listState, true, null)
        else -> TwillInboxPager(
            tabs = twill.state.tabs,
            selected = tab,
            isSwipeEnabled = !isSelectionMode,
            onSelected = { selected -> twill.inbox.selectedTab.value = selected },
        ) { pageTab ->
            val isSms = pageTab == TwillInboxTab.Sms
            page(if (isSms) listState else rememberLazyListState(), isSms, pageTab)
        }
    }
}
