package com.android.messaging.ui.conversationlist.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.android.messaging.R
import com.android.messaging.data.conversation.model.ConversationId
import com.android.messaging.ui.appsettings.navigation.SettingsNavKey
import com.android.messaging.ui.blockedparticipants.navigation.BlockedParticipantsNavKey
import com.android.messaging.ui.common.components.LocalIsListDetailPane
import com.android.messaging.ui.common.components.consumeOppositePaneInsets
import com.android.messaging.ui.contact.navigation.navigateToAddContact
import com.android.messaging.ui.conversation.navigation.ConversationNavKey
import com.android.messaging.ui.conversation.navigation.ConversationNavigator
import com.android.messaging.ui.conversation.navigation.conversationListPaneMetadata
import com.android.messaging.ui.conversation.navigation.rememberConversationNavigator
import com.android.messaging.ui.conversationlist.archived.ArchivedConversationListScreen
import com.android.messaging.ui.conversationlist.archived.ArchivedConversationListViewModel
import com.android.messaging.ui.conversationlist.archived.rememberArchivedConversationListEffectHandler
import com.android.messaging.ui.conversationlist.chats.ConversationListNavigationCallbacks
import com.android.messaging.ui.conversationlist.chats.ConversationListScreen
import com.android.messaging.ui.conversationlist.chats.ConversationListViewModel
import com.android.messaging.ui.conversationlist.chats.rememberConversationListEffectHandler
import com.android.messaging.ui.deltachat.qr.DeltaChatQrNavKey
import com.android.messaging.ui.navigation.LocalNavigator
import com.android.messaging.ui.navigation.Navigator
import com.android.messaging.ui.navigation.paneTitleMetadata
import com.android.messaging.ui.twill.inbox.LocalTwillInbox
import com.android.messaging.ui.twill.inbox.TwillInbox
import com.android.messaging.ui.twill.inbox.TwillInboxViewModel
import com.android.messaging.ui.twill.navigation.TwillChatNavKey

internal fun EntryProviderScope<NavKey>.conversationListEntries() {
    entry<ConversationListNavKey>(
        metadata = conversationListPaneMetadata() + paneTitleMetadata(R.string.app_name),
        content = conversationListRouteContent(),
    )
    entry<ArchivedConversationListNavKey>(
        metadata = conversationListPaneMetadata() +
            paneTitleMetadata(R.string.archived_activity_title),
        content = archivedConversationListRouteContent(),
    )
}

private fun conversationListRouteContent(): @Composable (ConversationListNavKey) -> Unit {
    return {
        val navigator = rememberConversationNavigator()
        val appNavigator = LocalNavigator.current
        val effectHandler = rememberConversationListEffectHandler(
            onNavigateToAddContact = { request ->
                appNavigator.navigateToAddContact(request = request)
            },
        )

        // Twill: SMS + protocol sections in the list.
        val inbox = rememberTwillInbox(navigator, appNavigator)

        val navigation = remember(navigator, appNavigator, inbox) {
            ConversationListNavigationCallbacks(
                onNavigateToConversation = { conversationId ->
                    navigator.navigateToConversation(conversationId = conversationId)
                },
                // Twill: SMS as upstream; with SMS off, a service picker; with the bottom bar,
                // the selected tab's service.
                onNavigateToNewChat = { inbox.startChat(inbox.controller.uiState.value) },
                onNavigateToConversationSettings = { conversationId ->
                    navigator.navigateToConversationSettings(conversationId = conversationId)
                },
                onCloseConversation = { conversationId ->
                    appNavigator.closeConversation(conversationId = conversationId)
                },
                onNavigateToArchivedConversations = {
                    appNavigator.push(destination = ArchivedConversationListNavKey)
                },
                onNavigateToBlockedParticipants = {
                    appNavigator.push(destination = BlockedParticipantsNavKey)
                },
                onNavigateToSettings = {
                    appNavigator.push(destination = SettingsNavKey)
                },
            )
        }

        CompositionLocalProvider(LocalTwillInbox provides inbox) {
            ConversationListScreen(
                screenModel = hiltViewModel<ConversationListViewModel>(),
                effectHandler = effectHandler,
                navigation = navigation,
                openedConversationId = openedConversationId(navigator = appNavigator),
                modifier = Modifier
                    .fillMaxSize()
                    .consumeOppositePaneInsets(),
            )
        }
    }
}

/** Twill: the inbox's sections, search and new-chat actions for the conversation list. */
@Composable
private fun rememberTwillInbox(
    navigator: ConversationNavigator,
    appNavigator: Navigator,
): TwillInbox {
    val inboxViewModel = hiltViewModel<TwillInboxViewModel>()
    val inbox = remember(inboxViewModel, appNavigator, navigator) {
        TwillInbox(
            controller = inboxViewModel,
            onOpenChat = { protocol, chatId ->
                appNavigator.push(TwillChatNavKey(protocol = protocol.key, chatId = chatId))
            },
            onOpenSettings = { appNavigator.push(destination = SettingsNavKey) },
            onNewSms = { navigator.navigateToNewChat() },
            onOpenSms = { id ->
                navigator.navigateToConversation(conversationId = ConversationId(id))
            },
            onOpenDeltaChatQr = { appNavigator.push(DeltaChatQrNavKey()) },
        )
    }
    LaunchedEffect(inbox) { inbox.search.run() }
    return inbox
}

@Composable
private fun openedConversationId(navigator: Navigator): ConversationId? {
    if (!LocalIsListDetailPane.current) {
        return null
    }

    return navigator.backStack
        .filterIsInstance<ConversationNavKey>()
        .lastOrNull()
        ?.conversationId
}

private fun archivedConversationListRouteContent():
    @Composable (ArchivedConversationListNavKey) -> Unit {
    return {
        val conversationNavigator = rememberConversationNavigator()
        val navigator = LocalNavigator.current
        val effectHandler = rememberArchivedConversationListEffectHandler(
            onNavigateToAddContact = { request ->
                navigator.navigateToAddContact(request = request)
            },
        )

        ArchivedConversationListScreen(
            screenModel = hiltViewModel<ArchivedConversationListViewModel>(),
            effectHandler = effectHandler,
            onNavigateBack = navigator::back,
            onNavigateToConversation = { conversationId ->
                conversationNavigator.navigateToConversation(conversationId = conversationId)
            },
            onNavigateToConversationSettings = { conversationId ->
                conversationNavigator.navigateToConversationSettings(
                    conversationId = conversationId,
                )
            },
            onCloseConversation = { conversationId ->
                navigator.closeConversation(conversationId = conversationId)
            },
            onCloseArchivedList = {
                navigator.removeDestination(destination = ArchivedConversationListNavKey)
            },
            modifier = Modifier
                .fillMaxSize()
                .consumeOppositePaneInsets(),
        )
    }
}
