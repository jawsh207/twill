package com.android.messaging.nostr

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import com.android.messaging.R
import com.android.messaging.di.core.ApplicationCoroutineScope
import com.android.messaging.nostr.core.Draft
import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.Filter
import com.android.messaging.nostr.core.GiftWrap
import com.android.messaging.nostr.core.Hex
import com.android.messaging.nostr.core.Kind
import com.android.messaging.nostr.core.Nip19
import com.android.messaging.nostr.core.OpenedWrap
import com.android.messaging.nostr.core.PrivateFile
import com.android.messaging.nostr.core.PrivateMessage
import com.android.messaging.nostr.core.PrivateMessages
import com.android.messaging.nostr.core.Signer
import com.android.messaging.nostr.core.normalizeRelay
import com.android.messaging.nostr.core.nowSeconds
import com.android.messaging.nostr.net.RelayPool
import com.android.messaging.twill.TwillAppVisibility
import com.android.messaging.twill.TwillError
import com.android.messaging.twill.TwillNotificationMessage
import com.android.messaging.twill.TwillNotifications
import com.android.messaging.twill.TwillProtocolId
import com.android.messaging.twill.catchingFailures
import com.android.messaging.util.LogUtil
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Sends and receives NIP-17 private messages (NIP-44 encryption inside NIP-59 gift wraps):
 * one-to-one and group chats, text (kind 14) and encrypted files (kind 15).
 *
 * Relays are only contacted while signed in, and then only while Twill is on screen or when
 * background delivery is on (see [setKeepConnectedInBackground]).
 */
@Singleton
internal class NostrMessenger @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val accountStore: NostrAccountStore,
    private val signerProvider: NostrSignerProvider,
    private val store: NostrMessageStore,
    private val media: NostrMedia,
    private val visibility: TwillAppVisibility,
    @param:ApplicationCoroutineScope private val appScope: CoroutineScope,
) {
    private val pool: RelayPool by lazy {
        RelayPool(CoroutineScope(Dispatchers.IO + SupervisorJob()), signerProvider::signer)
    }

    private val relayLists: NostrRelayLists by lazy {
        NostrRelayLists(pool, store, lookupRelays = ::lookupRelays)
    }

    private val ownRelayList: NostrOwnRelayList by lazy {
        NostrOwnRelayList(pool, relayLists, store, lookupRelays = ::lookupRelays)
    }

    private val inbox: NostrInbox by lazy {
        NostrInbox(pool, store.delivery, scope = appScope, onKept = ::openKeptWraps)
    }

    private val outbox: NostrOutbox by lazy {
        NostrOutbox(pool, store.delivery, relaysOf = ::relaysFor, onDelivery = ::onDelivery)
    }

    private val openMutex = Mutex()

    /** Set when there are gift wraps to open, so any number arriving start one round. */
    private val isOpeningQueued = AtomicBoolean()

    /** Gift wraps that couldn't be opened or stored this time. They're tried again later. */
    private val refusedWraps = ConcurrentHashMap.newKeySet<String>()

    private val profiles = NostrProfiles(store, appScope, fetchNewest = ::fetchNewestMetadata)
    private val attachments = NostrAttachmentSender(
        store = store,
        media = media,
        mediaServer = { accountStore.mediaServer.value },
        onError = { _errors.tryEmit(it) },
    )

    /** Profiles whose fetch is running, so the settings page can show progress. */
    val refreshingProfiles: StateFlow<Set<String>> = profiles.refreshing

    private val downloadsInFlight = ConcurrentHashMap.newKeySet<String>()

    private val keepConnectedInBackground = MutableStateFlow(false)
    private var isInstalled = false

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _errors = MutableSharedFlow<TwillError>(extraBufferCapacity = 8)

    /** Problems worth telling the user about, such as a failed upload. */
    val errors: SharedFlow<TwillError> = _errors.asSharedFlow()

    /** Message ids whose attachments are downloading. */
    val downloading = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Starts watching the account and app visibility (see [TwillAppVisibility]). Safe to call
     * more than once. Background delivery is run by the shared
     * [com.android.messaging.twill.TwillRuntime].
     */
    fun install() {
        val startedAt = nowSeconds()
        synchronized(this) {
            if (isInstalled) return
            isInstalled = true
        }
        // Disappearing messages that came due while Twill wasn't running.
        appScope.launch(Dispatchers.IO) {
            store.deleteExpired()
            store.failInterrupted(beforeSeconds = startedAt)
        }
        watchNetwork()

        appScope.launch {
            combine(
                accountStore.account,
                accountStore.relays,
                visibility.isRecentlyVisible,
                keepConnectedInBackground,
            ) { account, relays, visible, keepInBackground ->
                ConnectionPlan(
                    account = account,
                    relays = relays,
                    shouldConnect = account != null && (visible || keepInBackground),
                )
            }
                .distinctUntilChanged()
                .collectLatest { plan -> applyPlan(plan) }
        }

        appScope.launch {
            accountStore.account.collect { account ->
                if (account == null) {
                    withContext(Dispatchers.IO) { store.clearAll() }
                    relayLists.forgetAll()
                    refusedWraps.clear()
                    profiles.forgetFailures()
                } else {
                    withContext(Dispatchers.IO) {
                        // Messages older than the sign-in (the first sync fetches them all) are
                        // not news: they're already read and don't raise notifications.
                        if (store.readState(NostrMessageStore.STATE_NOTIFY_SINCE) == null) {
                            val now = nowSeconds().toString()
                            store.writeState(NostrMessageStore.STATE_NOTIFY_SINCE, now)
                            store.writeState(NostrMessageStore.STATE_SIGNED_IN_AT, now)
                        }
                    }
                    refreshProfile(account.pubKeyHex)
                }
            }
        }
    }

    fun launchInAppScope(block: suspend CoroutineScope.() -> Unit): Job =
        appScope.launch(Dispatchers.IO, block = block)

    fun setKeepConnectedInBackground(enabled: Boolean) {
        keepConnectedInBackground.value = enabled
    }

    /**
     * Turns what the user typed into a hex public key: an npub, nprofile, hex key or a
     * NIP-05 address (name@domain, looked up over HTTPS). Returns null if it can't.
     */
    suspend fun resolveIdentifier(input: String): String? = withContext(Dispatchers.IO) {
        val cleaned = input.trim().removePrefix("nostr:")
        val pubKey = catchingFailures {
            Nip19.publicKey(cleaned) ?: Nip05.owner(cleaned)
        }.getOrElse {
            null
        }
        pubKey?.takeIf { it.length == PUBKEY_HEX_LENGTH }
    }

    /**
     * Connects briefly, sends what's waiting, collects anything new and disconnects again. Used by
     * the periodic background check. Returns once everything is fetched, or after a timeout.
     */
    suspend fun syncOnce(timeoutMillis: Long = ONE_SHOT_SYNC_TIMEOUT_MILLIS) {
        val account = accountStore.account.value ?: return
        val relays = normalizedRelays(accountStore.relays.value)
        if (relays.isEmpty()) return

        val me = account.pubKeyHex
        pool.whileConnected {
            refusedWraps.clear()
            // Whatever was fetched is kept, so running out of time only means carrying on later.
            withTimeoutOrNull(timeoutMillis) {
                coroutineScope {
                    launch { outbox.flushAll() }
                    inbox.syncOnce(me, relays)
                }
            }
            withTimeoutOrNull(timeoutMillis) { openWraps(me) }
            // Let profile lookups started by new messages finish before hanging up.
            withTimeoutOrNull(FETCH_TIMEOUT_MILLIS * 2) {
                refreshingProfiles.first { it.isEmpty() }
            }
        }
    }

    /**
     * Sends [text] to everyone in [chatKey], as an answer to [replyTo] if given. The message
     * shows immediately as sending, and stays so until a relay takes it (see [NostrOutbox]).
     */
    fun send(chatKey: String, text: String, replyTo: String? = null) {
        appScope.launch(Dispatchers.IO) {
            sendText(chatKey = chatKey, text = text, replyTo = replyTo)
        }
    }

    /**
     * Reacts to [messageId] with [emoji] (NIP-25), sealed and gift-wrapped like the messages
     * themselves, so only the chat's members see it. Shows at once, and waits for a connection
     * if there's none; it isn't taken back if the relays refuse it.
     */
    fun react(chatKey: String, messageId: String, emoji: String) {
        // Tapping someone's custom emoji: only they have its picture, so it can't be sent on.
        if (PrivateMessages.isCustomEmoji(emoji)) return
        appScope.launch(Dispatchers.IO) {
            val signer = signerProvider.signer() ?: return@launch
            val target = store.message(messageId) ?: return@launch
            val members = NostrChatKey.members(chatKey)
            val rumor = PrivateMessages.reaction(
                author = signer.pubkey,
                members = members,
                target = messageId,
                isFile = target.attachment != null,
                emoji = emoji,
            )
            store.insertReaction(
                chatKey,
                NostrReaction(
                    id = rumor.id,
                    target = messageId,
                    sender = signer.pubkey,
                    emoji = emoji,
                    createdAtSeconds = rumor.createdAt,
                    isOutgoing = true,
                ),
            )
            catchingFailures {
                outbox.send(rumor, members, signer, expiryFor(chatKey))
            }.getOrElse { exception ->
                LogUtil.w(TAG, "Could not send reaction: ${exception.javaClass.simpleName}")
            }
        }
    }

    /**
     * Sends [text] typed in a notification and returns once the relays answered, connecting
     * for the moment if Twill isn't connected.
     */
    suspend fun sendNow(chatKey: String, text: String) = withContext(Dispatchers.IO) {
        pool.whileConnected { sendText(chatKey = chatKey, text = text) }
    }

    /** Encrypts, uploads and sends the file at [uri] to everyone in [chatKey]. */
    fun sendFile(chatKey: String, uri: Uri) {
        appScope.launch(Dispatchers.IO) { sendAttachment(chatKey = chatKey, uri = uri) }
    }

    /**
     * Sends a failed message again: the very same one when it was already written, so anyone who
     * did get it doesn't see it twice. A file that never finished uploading starts over.
     */
    fun retry(message: NostrMessage) {
        appScope.launch(Dispatchers.IO) {
            val rumor = store.rumorJson(message.id)?.let(Event::parseRumor)
            val signer = signerProvider.signer() ?: return@launch
            // They may have set up their app since.
            NostrChatKey.members(message.chatKey).forEach(relayLists::lookAgain)
            if (rumor != null && rumor.id == message.id) {
                store.updateStatus(message.id, NostrMessage.Status.Sending)
                deliver(message.chatKey, rumor, signer, message.expiresAtSeconds)
                return@launch
            }
            val local = message.attachment?.localPath?.let(::File)?.takeIf { it.exists() }
            when {
                message.attachment == null -> {
                    store.deleteMessage(message.id)
                    sendText(
                        chatKey = message.chatKey,
                        text = message.content,
                        replyTo = message.replyTo,
                    )
                }

                local != null -> {
                    // Keep the local copy: deleteMessage would remove it.
                    val copy = File(local.parentFile, "retry-" + System.nanoTime())
                    local.copyTo(copy)
                    store.deleteMessage(message.id)
                    sendAttachment(chatKey = message.chatKey, uri = Uri.fromFile(copy))
                    copy.delete()
                }
            }
        }
    }

    /** Downloads and decrypts a received attachment. */
    fun download(message: NostrMessage) {
        val attachment = message.attachment ?: return
        if (attachment.isDownloaded || !downloadsInFlight.add(message.id)) return
        downloading.value = downloadsInFlight.toSet()

        appScope.launch(Dispatchers.IO) {
            try {
                catchingFailures {
                    val file = media.download(message.id, attachment)
                    store.setAttachmentLocalPath(message.id, file.absolutePath)
                }.onFailure { exception ->
                    LogUtil.w(TAG, "Download failed: ${exception.javaClass.simpleName}")
                    _errors.tryEmit(TwillError.DownloadFailed)
                }
            } finally {
                downloadsInFlight.remove(message.id)
                downloading.value = downloadsInFlight.toSet()
            }
        }
    }

    /** Names a group. Sent to the other members with the next message. */
    fun renameGroup(chatKey: String, name: String) {
        appScope.launch(Dispatchers.IO) {
            store.setGroupName(
                chatKey = chatKey,
                name = name.trim(),
                atSeconds = nowSeconds(),
                isPendingSend = true,
            )
        }
    }

    /**
     * Fetches [pubKey]'s profile if it's missing or more than a day old (or always, with
     * [force]); see [NostrProfiles.refresh].
     */
    fun refreshProfile(pubKey: String, force: Boolean = false) = profiles.refresh(pubKey, force)

    /**
     * Asks the user's relays, plus the person's own DM relays when known, for their kind 0
     * profile and returns the newest valid one's content. Null if no relay had one.
     */
    private suspend fun fetchNewestMetadata(pubKey: String): JSONObject? {
        val relays = (
            normalizedRelays(accountStore.relays.value) +
                relayLists.known(pubKey)
            ).distinct()
        if (relays.isEmpty()) return null

        val filter = Filter(kinds = listOf(Kind.METADATA), authors = listOf(pubKey))
        val newest = fetchAll(relays, filter)
            .filter { it.kind == Kind.METADATA && it.pubkey == pubKey }
            .maxByOrNull { it.createdAt }
        return newest?.let { runCatching { JSONObject(it.content) }.getOrNull() ?: JSONObject() }
    }

    /**
     * Collects every event matching [filter] from [relays] until each relay has finished
     * (EOSE, closed or unreachable) or the timeout passes.
     */
    suspend fun fetchAll(
        relays: List<String>,
        filter: Filter,
        timeoutMillis: Long = FETCH_TIMEOUT_MILLIS,
    ): List<Event> = withContext(Dispatchers.IO) {
        val events = Collections.synchronizedList(mutableListOf<Event>())
        pool.whileConnected {
            pool.query(relays.toSet(), listOf(filter), timeoutMillis) { event, _ ->
                events.add(event)
            }
        }
        synchronized(events) { events.toList() }
    }

    /**
     * Publishes [request] to [relays] and waits for the first event matching [response]
     * (a Nostr Wallet Connect reply, say). Null if no relay took the request, or no answer
     * came within [timeoutMillis]. Connects for the moment if Twill isn't connected.
     */
    suspend fun request(
        relays: List<String>,
        request: Event,
        response: Filter,
        timeoutMillis: Long,
    ): Event? = withContext(Dispatchers.IO) {
        pool.whileConnected {
            val answer = CompletableDeferred<Event>()
            val sub = pool.subscribe(relays.toSet(), listOf(response)) { event, _ ->
                answer.complete(event)
            }
            try {
                val sent = pool.publishFirst(request, relays.toSet())
                LogUtil.i(
                    TAG,
                    "Request kind ${request.kind} to ${relays.size} relays: " +
                        if (sent.ok) "accepted" else "refused (${sent.message})",
                )
                if (!sent.ok) return@whileConnected null
                withTimeoutOrNull(timeoutMillis) { answer.await() }
            } finally {
                pool.close(sub)
            }
        }
    }

    /**
     * Deletes one of our messages for everyone (NIP-17): a kind 5 deletion, sealed and
     * gift-wrapped to the chat like a message, asks the others' apps to remove it. It goes
     * from this phone at once; apps that ignore deletions keep their copy.
     */
    fun deleteForEveryone(chatKey: String, messageId: String) {
        appScope.launch(Dispatchers.IO) {
            val signer = signerProvider.signer() ?: return@launch
            val target = store.message(messageId)?.takeIf { it.isOutgoing } ?: return@launch
            val members = NostrChatKey.members(chatKey)
            val rumor = PrivateMessages.deletion(
                author = signer.pubkey,
                members = members,
                target = messageId,
                isFile = target.attachment != null,
            )
            store.deleteForGood(messageId)
            catchingFailures {
                outbox.send(rumor, members, signer, expiresAt = null)
            }.getOrElse { exception ->
                LogUtil.w(TAG, "Could not send deletion: ${exception.javaClass.simpleName}")
            }
        }
    }

    /** How long new messages in [chatKey] last, in seconds; 0 when they don't disappear. */
    fun disappearAfter(chatKey: String): Flow<Long> = store.disappearAfter(chatKey)

    fun setDisappearAfter(chatKey: String, seconds: Long) {
        appScope.launch(Dispatchers.IO) { store.setDisappearAfter(chatKey, seconds) }
    }

    /** When a message sent now in [chatKey] should disappear, or null if it shouldn't. */
    private fun expiryFor(chatKey: String): Long? =
        store.disappearAfterNow(chatKey).takeIf { it > 0 }?.let { nowSeconds() + it }

    private suspend fun sendText(chatKey: String, text: String, replyTo: String? = null) {
        val signer = signerProvider.signer() ?: return
        val members = NostrChatKey.members(chatKey)
        val subject = if (NostrChatKey.isGroup(chatKey)) {
            store.pendingGroupSubject(chatKey)
        } else {
            null
        }

        // The same words twice in one second would be the same message, and the second would
        // vanish everywhere, so it's dated a moment later.
        val rumor = generateSequence(nowSeconds()) { it + 1 }.map { createdAt ->
            PrivateMessages.text(signer.pubkey, members, text, replyTo, subject, createdAt)
        }.first { store.message(it.id) == null }

        val expiresAt = expiryFor(chatKey)
        store.insertMessage(
            NostrMessage(
                id = rumor.id,
                chatKey = chatKey,
                senderPubKey = signer.pubkey,
                content = text,
                createdAtSeconds = rumor.createdAt,
                isOutgoing = true,
                isRead = true,
                status = NostrMessage.Status.Sending,
                replyTo = replyTo,
                expiresAtSeconds = expiresAt,
            ),
            rumorJson = rumor.toJson(),
        )
        if (expiresAt != null) store.deleteExpired()
        // The message carries the name from here on, however long it takes to go out.
        if (deliver(chatKey, rumor, signer, expiresAt) && subject != null) {
            store.clearPendingGroupSubject(chatKey)
        }
        members.forEach(::refreshProfile)
        store.people.addPeople(members, NostrPeopleSource.CHAT)
    }

    private suspend fun sendAttachment(chatKey: String, uri: Uri) {
        val signer = signerProvider.signer() ?: return
        val (rumor, expiresAt) = attachments.upload(chatKey, uri, signer) { expiryFor(chatKey) }
            ?: return
        deliver(chatKey, rumor, signer, expiresAt)
    }

    /** Seals and sends [rumor]. False if it couldn't be sealed, when nothing went out. */
    private suspend fun deliver(
        chatKey: String,
        rumor: Draft,
        signer: Signer,
        expiresAt: Long?,
    ): Boolean = catchingFailures {
        outbox.send(rumor, NostrChatKey.members(chatKey), signer, expiresAt)
        true
    }.getOrElse { exception ->
        LogUtil.w(TAG, "Could not seal message: ${exception.javaClass.simpleName}")
        store.updateStatus(rumor.id, NostrMessage.Status.Failed)
        false
    }

    /** The relays asked for other people's lists, and where ours is published. */
    private fun lookupRelays(): List<String> =
        normalizedRelays(accountStore.relays.value + accountStore.searchRelayUrls.value)

    /** Where [pubKey]'s copy goes; our own goes to our message relays. */
    private suspend fun relaysFor(pubKey: String): MessageRelays =
        if (pubKey == accountStore.account.value?.pubKeyHex) {
            MessageRelays.Listed(normalizedRelays(accountStore.relays.value))
        } else {
            relayLists.messageRelaysOf(pubKey)
        }

    /**
     * A round of sending [rumorId] ended. It's sent once anyone has it, and failed once nobody
     * has it and nothing is left to try; until then it keeps showing as sending. Reactions and
     * deletions go through here too but have no message of their own to update.
     */
    private fun onDelivery(rumorId: String, delivery: Delivery) {
        val message = store.message(rumorId) ?: return
        val isSent = delivery.taken > 0 || message.status == NostrMessage.Status.Sent
        if (isSent) {
            store.updateStatus(rumorId, NostrMessage.Status.Sent)
        } else if (delivery.isFailed) {
            store.updateStatus(rumorId, NostrMessage.Status.Failed)
        }
        val isMissed = delivery.unreachable + delivery.refused > 0
        if (isSent && isMissed) {
            _errors.tryEmit(TwillError.NotEveryoneReached)
        } else if (delivery.isFailed && delivery.unreachable > 0) {
            _errors.tryEmit(TwillError.NoMessageRelays)
        }
    }

    /** Looks up where [chatKey]'s people receive messages, so the first one goes out faster. */
    fun prepareChat(chatKey: String) {
        if (accountStore.account.value == null) return
        appScope.launch(Dispatchers.IO) {
            NostrChatKey.members(chatKey).forEach { launch { relaysFor(it) } }
        }
    }

    /** Reconnects at once when the phone's network comes back or changes, and sends what waited. */
    private fun watchNetwork() {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                pool.networkAvailable(network)
                launchInAppScope { if (accountStore.account.value != null) outbox.flushAll() }
            }

            override fun onLost(network: Network) = pool.networkLost(network)
        }
        runCatching {
            context.getSystemService(ConnectivityManager::class.java)
                ?.registerDefaultNetworkCallback(callback)
        }.onFailure { LogUtil.w(TAG, "Can't watch the network: ${it.javaClass.simpleName}") }
    }

    private suspend fun applyPlan(plan: ConnectionPlan) {
        withContext(Dispatchers.IO) { inbox.stop() }
        val relays = normalizedRelays(plan.relays)
        if (!plan.shouldConnect || plan.account == null || relays.isEmpty()) {
            pool.setActive(false)
            _isConnected.value = false
            return
        }

        val me = plan.account.pubKeyHex
        pool.setActive(true)
        _isConnected.value = true
        withContext(Dispatchers.IO) {
            inbox.listen(me, relays)
            // Amber may have been given permission since the last time.
            refusedWraps.clear()
            store.delivery.dropWrapsKeptFor(KEEP_REFUSED_SECONDS)
            openKeptWraps()
            while (true) {
                outbox.flushAll()
                syncOwnRelayList(relays)
                delay(UPKEEP_INTERVAL_MILLIS)
                inbox.tick()
            }
        }
    }

    /**
     * Keeps our message relays and the published list in step (see [NostrOwnRelayList]). Taking
     * over another app's list changes the settings, which reconnects with the new relays.
     */
    private suspend fun syncOwnRelayList(relays: List<String>) {
        if (!pool.isOnline || !ownRelayList.isDue(relays)) return
        // Several relays added or removed in a row are published once, as the last of them.
        delay(EDIT_SETTLE_MILLIS)
        catchingFailures {
            val signer = signerProvider.signer() ?: return
            ownRelayList.sync(relays, signer)?.let { accountStore.replaceRelays(it) }
        }.getOrElse { exception ->
            LogUtil.w(TAG, "Could not publish DM relay list: ${exception.javaClass.simpleName}")
        }
    }

    /** Opens the gift wraps waiting in the store, off the socket thread. */
    private fun openKeptWraps() {
        if (!isOpeningQueued.compareAndSet(false, true)) return
        launchInAppScope {
            accountStore.account.value?.let { openWraps(it.pubKeyHex) }
                ?: isOpeningQueued.set(false)
        }
    }

    /** One at a time, until none are left but those the signer app refused. */
    private suspend fun openWraps(me: String) = openMutex.withLock {
        while (true) {
            // Cleared first: a wrap arriving from here on starts another round.
            isOpeningQueued.set(false)
            val ids = store.delivery.keptWrapIds().filter { it !in refusedWraps }
            if (ids.isEmpty()) break
            ids.forEach { openWrap(it, me) }
        }
    }

    private suspend fun openWrap(id: String, me: String) {
        val wrap = store.delivery.keptWrap(id)
        val opened = wrap?.let { kept ->
            signerProvider.signer()?.let { GiftWrap.open(kept, it) }
                ?: OpenedWrap.SignerUnavailable
        }
        val isDone = when (opened) {
            // Unreadable, or gone since the list was made: either way there's nothing to open.
            null -> true
            OpenedWrap.SignerUnavailable -> false
            else -> keepOpened(opened, me)
        }
        // Only finished once stored, so a message is never forgotten before it's kept.
        if (isDone) store.delivery.finishWrap(id) else refusedWraps += id
    }

    /** Stores what [opened] holds. False if that failed (the phone is full, say), to retry. */
    private suspend fun keepOpened(opened: OpenedWrap, me: String): Boolean = catchingFailures {
        when (opened) {
            is OpenedWrap.Message -> receive(opened, me)
            is OpenedWrap.Invalid -> LogUtil.w(TAG, "Dropped a gift wrap: ${opened.reason}")
            OpenedWrap.SignerUnavailable -> Unit
        }
    }.onFailure { exception ->
        LogUtil.w(TAG, "Could not store message: ${exception.javaClass.simpleName}")
    }.isSuccess

    private suspend fun receive(opened: OpenedWrap.Message, me: String) {
        // NIP-40: a disappearing message whose time has already passed.
        if (opened.expiresAt != null && opened.expiresAt <= nowSeconds()) return

        val message = PrivateMessages.read(opened.rumor) ?: return
        val chatKey = NostrChatKey.forParticipants(participants = message.people, me = me)
        when (message) {
            is PrivateMessage.Chat -> receiveChat(message, chatKey, me, opened.expiresAt)
            is PrivateMessage.Reaction -> receiveReaction(message, chatKey, me)

            // NIP-17: only the author's own messages and reactions, in this chat.
            is PrivateMessage.Deletion -> {
                store.deleteFromSender(chatKey, message.targets, sender = message.author)
            }
        }
    }

    private fun receiveReaction(reaction: PrivateMessage.Reaction, chatKey: String, me: String) {
        store.insertReaction(
            chatKey,
            NostrReaction(
                id = reaction.id,
                target = reaction.target,
                sender = reaction.author,
                emoji = reaction.emoji,
                createdAtSeconds = reaction.createdAt,
                isOutgoing = reaction.author == me,
            ),
        )
    }

    private suspend fun receiveChat(
        received: PrivateMessage.Chat,
        chatKey: String,
        me: String,
        expiresAt: Long?,
    ) {
        val isOutgoing = received.author == me
        val isNew = received.createdAt >= notifySinceSeconds()
        // Notes to self written in another client count as news; Twill's own sends are
        // already stored by the time their echo arrives, so they never get here as new.
        val isFromOtherDevice = isOutgoing && chatKey == me

        // A subject tag names (or renames) the chat.
        if (received.subject != null) {
            store.setGroupName(chatKey, received.subject, atSeconds = received.createdAt)
        }

        val attachment = received.file?.toAttachment()
        val message = NostrMessage(
            id = received.id,
            chatKey = chatKey,
            senderPubKey = received.author,
            content = received.text,
            createdAtSeconds = received.createdAt,
            isOutgoing = isOutgoing,
            isRead = (isOutgoing && !(isFromOtherDevice && isNew)) ||
                received.createdAt < signedInAtSeconds(),
            status = NostrMessage.Status.Sent,
            attachment = attachment,
            expiresAtSeconds = expiresAt,
            replyTo = received.replyTo,
        )
        if (store.insertMessage(message)) {
            if (expiresAt != null) store.deleteExpired()
            if ((!isOutgoing || isFromOtherDevice) && isNew) notify(message)
            if (attachment != null && !isOutgoing && accountStore.autoDownloadMedia.value) {
                download(message)
            }
        }
        refreshProfile(received.author)
        NostrChatKey.members(chatKey).forEach(::refreshProfile)
        store.people.addPeople(NostrChatKey.members(chatKey), NostrPeopleSource.CHAT)
    }

    private fun notifySinceSeconds(): Long =
        store.readState(NostrMessageStore.STATE_NOTIFY_SINCE)?.toLongOrNull() ?: Long.MAX_VALUE

    private fun signedInAtSeconds(): Long =
        store.readState(NostrMessageStore.STATE_SIGNED_IN_AT)?.toLongOrNull() ?: 0L

    /** Posts a notification for [message] unless its chat is open on screen. */
    private suspend fun notify(message: NostrMessage) {
        // Uses the real on-screen state, not the delayed one that keeps relays connected.
        if (visibility.isViewing(TwillProtocolId.Nostr, message.chatKey)) return
        val attachment = message.attachment
        val sender = message.senderPubKey
        val picture = if (accountStore.loadProfilePictures.value) {
            store.profile(sender).first()?.picture?.let { url ->
                runCatching { media.loadAvatar(url) }.getOrNull()
            }
        } else {
            null
        }
        TwillNotifications.showMessage(
            context = context,
            protocol = TwillProtocolId.Nostr,
            icon = R.drawable.ic_notification_nostr,
            chatId = message.chatKey,
            title = chatTitle(message.chatKey),
            isGroup = NostrChatKey.isGroup(message.chatKey),
            chatPicture = null,
            message = TwillNotificationMessage(
                id = message.id,
                senderKey = sender,
                senderName = nameOf(sender),
                senderPicture = picture,
                text = when {
                    attachment?.isImage == true -> context.getString(R.string.nostr_photo)
                    attachment != null -> context.getString(R.string.nostr_file)
                    else -> message.content
                },
                timeMillis = message.createdAtSeconds * 1000,
            ),
        )
    }

    private suspend fun nameOf(pubKey: String): String =
        store.profile(pubKey).first()?.name ?: NostrSignerProvider.shortNpub(pubKey)

    private suspend fun chatTitle(chatKey: String): String {
        if (!NostrChatKey.isGroup(chatKey)) return nameOf(chatKey)
        store.group(chatKey).first().name?.let { return it }
        return NostrChatKey.members(chatKey).take(TITLE_NAMES).map { nameOf(it) }.joinToString(", ")
    }

    fun normalizedRelays(urls: List<String>): List<String> =
        urls.mapNotNull(::normalizeRelay).distinct()

    private companion object {
        const val TAG = "NostrMessenger"
        const val PUBKEY_HEX_LENGTH = 64

        /** A group without a name is called after this many of its people. */
        const val TITLE_NAMES = 3
        const val FETCH_TIMEOUT_MILLIS = 8_000L
        const val ONE_SHOT_SYNC_TIMEOUT_MILLIS = 25_000L

        /** How often, while connected, to try unsent messages and note that relays are read. */
        const val UPKEEP_INTERVAL_MILLIS = 2 * 60 * 1000L

        const val EDIT_SETTLE_MILLIS = 3_000L

        /** How long to keep messages the signer app won't open. */
        const val KEEP_REFUSED_SECONDS = 60 * 24 * 60 * 60L
    }
}

/** Whether to be connected, as who and to which relays: compared to skip needless reconnects. */
private data class ConnectionPlan(
    val account: NostrAccount?,
    val relays: List<String>,
    val shouldConnect: Boolean,
)

/** A received file message's file, before it is downloaded. */
private fun PrivateFile.toAttachment() = NostrAttachment(
    url = url,
    mimeType = mimeType,
    keyHex = keyHex,
    nonceHex = nonceHex,
    algorithm = PrivateMessages.FILE_ALGORITHM,
    encryptedHash = encryptedHash,
    size = size,
    width = width,
    height = height,
    fileName = null,
    localPath = null,
)
