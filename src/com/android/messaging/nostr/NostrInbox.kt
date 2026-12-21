package com.android.messaging.nostr

import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.Filter
import com.android.messaging.nostr.core.Kind
import com.android.messaging.nostr.core.nowSeconds
import com.android.messaging.nostr.net.RelayPool
import com.android.messaging.nostr.net.Subscription
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * How far one relay has been read. Kept per relay, because one that was down for a week has
 * messages the others may not.
 */
internal data class RelaySync(
    /** Everything the relay got before this moment has been fetched (our clock, seconds). */
    val syncedTo: Long,
    /** Older messages are still to be fetched, from here back; null once there are none. */
    val olderUntil: Long?,
    /** When the last far-reaching check was (see [NostrInbox]). */
    val deepCheckAt: Long,
)

/** Where [NostrInbox] keeps gift wraps and its place on each relay. */
internal interface InboxStore {
    /** Saves a gift wrap to be opened, unless it already was. */
    fun keepWrap(wrap: Event)

    fun relaySync(url: String): RelaySync?

    fun saveRelaySync(url: String, sync: RelaySync)
}

/**
 * Fetches gift wraps from the user's message relays without missing any. Wraps are only saved
 * here; opening them is separate, so an interrupted app or a signer that says no loses nothing.
 *
 * Relays cap how much they send at once, usually without saying so, so after each answer the next
 * older page is asked for until there's nothing older (or the relay says that was all, NIP-67).
 * A wrap's time is made up to two days early and an unsent one may wait days for a connection
 * ([NostrOutbox]), so each check reaches back a few days, and once a day a week and a half.
 */
internal class NostrInbox(
    private val pool: RelayPool,
    private val store: InboxStore,
    private val scope: CoroutineScope,
    private val onKept: () -> Unit,
    private val now: () -> Long = ::nowSeconds,
    private val pageSize: Int = PAGE_SIZE,
) {
    private val listeners = ConcurrentHashMap<String, Listener>()

    /** Fetches what's new on [relays] for [me], then keeps listening until [stop]. */
    fun listen(me: String, relays: Collection<String>) {
        stop()
        relays.forEach { url -> listeners[url] = Listener(url, me).also { it.start() } }
    }

    fun stop() {
        tick()
        listeners.values.forEach { it.stop() }
        listeners.clear()
    }

    /**
     * Run now and then while listening: notes that relays listened to are up to date, and asks
     * again at any that ended the request.
     */
    fun tick() = listeners.values.forEach { it.tick() }

    /** Fetches what's new on [relays] once, without listening on. */
    suspend fun syncOnce(me: String, relays: Collection<String>) = coroutineScope {
        relays.map { url -> async { syncOnce(me, url) } }.awaitAll()
    }

    private suspend fun syncOnce(me: String, url: String) {
        val check = Check(url, me)
        val page = pool.page(url, check.filter(), onEvent = check::received)
        if (page.isAnswered) check.finish(page.isComplete)
    }

    private fun keep(wrap: Event) {
        store.keepWrap(wrap)
        onKept()
    }

    /** One look at a relay: the first answer, then the pages needed to complete it. */
    private inner class Check(
        private val url: String,
        private val me: String,
    ) {
        private val startedAt = now()
        private val before = store.relaySync(url)
        private val isDeep = before == null || startedAt - before.deepCheckAt > DEEP_CHECK_EVERY
        private val since = before?.let {
            minOf(it.syncedTo, startedAt) - if (isDeep) DEEP_REACH else REACH
        }

        @Volatile
        private var oldest: Long? = null

        fun filter() = filter(since, until = null)

        private fun filter(since: Long?, until: Long?) = Filter(
            kinds = listOf(Kind.GIFT_WRAP),
            tags = mapOf("p" to listOf(me)),
            since = since,
            until = until,
            // With a limit, relays must send the newest first, which paging relies on (NIP-01).
            limit = pageSize,
        )

        fun received(wrap: Event) {
            oldest = minOf(oldest ?: wrap.createdAt, wrap.createdAt)
            keep(wrap)
        }

        /** True once everything new is here. Then carries on with older history, if any is left. */
        suspend fun finish(isComplete: Boolean, onNewest: () -> Unit = {}) {
            if (!finishNewest(isComplete)) return
            onNewest()
            val older = store.relaySync(url)?.olderUntil ?: return
            // Saved page by page, so closing the app partway through doesn't start it over.
            val isDone = readBack(since = null, from = older) { reached ->
                update { it.copy(olderUntil = reached) }
            }
            if (isDone) update { it.copy(olderUntil = null) }
        }

        /** Notes how far the new messages got. False while some of them are still missing. */
        private suspend fun finishNewest(isComplete: Boolean): Boolean {
            val from = oldest
            // Some relays send nothing until signed in to, so an empty first answer proves
            // nothing: the relay is asked for everything again next time.
            val isDone = if (before == null) {
                from != null
            } else {
                from == null || isComplete || readBack(since, from)
            }
            when {
                !isDone -> Unit
                before == null -> store.saveRelaySync(
                    url,
                    RelaySync(startedAt, from?.takeUnless { isComplete }, startedAt),
                )
                else -> update {
                    it.copy(
                        syncedTo = startedAt,
                        deepCheckAt = if (isDeep) startedAt else it.deepCheckAt,
                    )
                }
            }
            return isDone
        }

        /** Asks for older pages until there are none. False when the relay stopped answering. */
        private suspend fun readBack(
            since: Long?,
            from: Long,
            onPage: (Long) -> Unit = {},
        ): Boolean {
            var until = from
            var pages = 0
            var isDone: Boolean? = null
            while (isDone == null && pages < MAX_PAGES) {
                pages++
                var reached = until
                val page = pool.page(url, filter(since, until)) { wrap ->
                    reached = minOf(reached, wrap.createdAt)
                    keep(wrap)
                }
                isDone = when {
                    !page.isAnswered -> false
                    page.isComplete || reached >= until -> true
                    else -> null
                }
                if (isDone == null) {
                    until = reached
                    onPage(until)
                    delay(PAGE_SPACING_MS)
                }
            }
            return isDone ?: false
        }

        private fun update(change: (RelaySync) -> RelaySync) = synchronized(store) {
            store.relaySync(url)?.let { store.saveRelaySync(url, change(it)) }
        }
    }

    /** Listens on one relay, completing each answer it gives after connecting. */
    private inner class Listener(
        private val url: String,
        private val me: String,
    ) {
        @Volatile
        private var check = Check(url, me)

        /** Nothing from this relay is missing, as long as it stays connected. */
        @Volatile
        private var isUpToDate = false

        @Volatile
        private var isComplete = false
        private var finishing: Job? = null
        private var sub: Subscription? = null

        fun start() {
            sub = pool.listen(
                url = url,
                refresh = {
                    // Asked again after every reconnect, from where this relay got to by then.
                    isComplete = false
                    check = Check(url, me)
                    listOf(check.filter())
                },
                onDone = ::answered,
                onComplete = { isComplete = true },
                onEvent = { check.received(it) },
            )
        }

        private fun answered(ok: Boolean) {
            finishing?.cancel()
            if (!ok) {
                isUpToDate = false
                return
            }
            // The inbox is asked for again after a sign-in, and that answer is the one to trust.
            if (pool.isSigningIn(url)) return
            val answeredCheck = check
            val wasComplete = isComplete
            finishing = scope.launch {
                answeredCheck.finish(wasComplete) { isUpToDate = true }
            }
        }

        fun tick() {
            if (isUpToDate && pool.isConnected(url)) {
                synchronized(store) {
                    store.relaySync(url)?.let {
                        store.saveRelaySync(url, it.copy(syncedTo = now() - LIVE_MARGIN))
                    }
                }
            }
            if (sub?.let(pool::isOpen) == false) start()
        }

        fun stop() {
            finishing?.cancel()
            sub?.let(pool::close)
        }
    }

    private companion object {
        const val DAY = 24 * 60 * 60L
        const val REACH = 3 * DAY
        const val DEEP_REACH = 10 * DAY
        const val DEEP_CHECK_EVERY = DAY

        /** A dead connection can go unnoticed this long. */
        const val LIVE_MARGIN = 5 * 60L
        const val PAGE_SIZE = 500
        const val MAX_PAGES = 200
        const val PAGE_SPACING_MS = 150L
    }
}
