package com.android.messaging.nostr.net

import android.util.Log
import com.android.messaging.nostr.core.Draft
import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.Filter
import com.android.messaging.nostr.core.Kind
import com.android.messaging.nostr.core.Signer
import com.android.messaging.nostr.core.nowSeconds
import com.android.messaging.nostr.core.quoteJson
import com.android.messaging.twill.catchingFailures
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

/**
 * An open request for events on some relays. Pass it to [RelayPool.close] to end it.
 *
 * An [isInbox] request is the user's own mail: it waits for relays that are resting instead of
 * giving up on them, signs in as soon as a relay offers (NIP-42), as some relays just send nothing
 * until then, and asks [refresh] for its filters each time it's sent, so a reconnect picks up from
 * where the relay got to.
 */
internal class Subscription(
    val id: String,
    val relays: Set<String>,
    val filters: List<Filter>,
    internal val onEvent: (Event, String) -> Unit,
    /** Called per relay: true for end of stored events, false when the relay failed or refused. */
    internal val onDone: (String, Boolean) -> Unit,
    /** Called just before [onDone] when a relay says it sent everything it has (NIP-67). */
    internal val onComplete: (String) -> Unit = {},
    internal val refresh: (() -> List<Filter>)? = null,
) {
    internal val isInbox: Boolean get() = refresh != null

    /** The REQ message. Call it without holding a lock: [refresh] may read the database. */
    internal fun request(): String = buildString {
        append("[\"REQ\",").append(quoteJson(id))
        (refresh?.invoke() ?: filters).forEach { append(',').append(it.toJson()) }
        append(']')
    }
}

/** How one request to one relay ended: did it answer, and did it say that was everything? */
internal class RelayPage(
    val isAnswered: Boolean,
    val isComplete: Boolean,
)

/**
 * What a relay said about an event sent to it: accepted, or refused and why. [isRetryable] means
 * "not now" (no answer, a dropped connection, a busy relay) rather than "no".
 */
internal data class PublishResult(
    val ok: Boolean,
    val message: String,
    val isRetryable: Boolean = false,
) {
    companion object {
        val TIMED_OUT = PublishResult(false, "timed out", isRetryable = true)
        val RESTING = PublishResult(false, "relay is unavailable for now", isRetryable = true)

        /** Reads a relay's OK message by its NIP-01 prefix. A duplicate is one it already has. */
        fun of(accepted: Boolean, message: String) = PublishResult(
            ok = accepted || message.startsWith("duplicate:"),
            message = message,
            isRetryable = message.startsWith("rate-limited:") || message.startsWith("error:"),
        )
    }
}

/** What the pool reports, for logcat: relay addresses and event kinds, never content or keys. */
private object AppLog {
    fun add(text: String) {
        Log.i("TwillRelays", text)
    }
}

/**
 * All relay connections (from Struthio). Sockets exist only while something needs them and the
 * pool is active: while Twill is connected ([setActive]), or for one job ([whileConnected]), such
 * as a background sync or a reply sent from a notification.
 */
internal class RelayPool(
    private val scope: CoroutineScope,
    private val signer: () -> Signer?,
) {
    private val relays = ConcurrentHashMap<String, Relay>()
    private val nextId = AtomicInteger()
    private val verified = object : LinkedHashMap<String, Boolean>(4096, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) =
            size > 8000
    }

    private val problems = HashMap<String, MutableList<String>>()

    /** Twill wants to be connected (on screen, or "always connected"). */
    @Volatile
    private var active = false

    /** Jobs connected for the moment, while Twill otherwise isn't. */
    private val holds = AtomicInteger()

    /** Nothing connects unless active or held, so a background wake-up opens no sockets. */
    private val foreground: Boolean
        get() = active || holds.get() > 0

    /** Whether the phone has a network, as Android reports it. */
    @Volatile
    var isOnline = true
        private set

    /** Android's default network; a different one means Wi-Fi and mobile data swapped. */
    private var network: Any? = null

    /** A network that just came up can't look up names yet, so failures until then say nothing. */
    @Volatile
    private var settlingUntil = 0L

    /** No retries while nothing wants the connections. */
    private val leaving: Boolean
        get() = !foreground

    private fun relay(url: String) = relays.getOrPut(url) { Relay(url) }

    fun subscribe(
        urls: Set<String>,
        filters: List<Filter>,
        onDone: (String, Boolean) -> Unit = { _, _ -> },
        onEvent: (Event, String) -> Unit,
    ): Subscription {
        val sub = Subscription("s${nextId.incrementAndGet()}", urls, filters, onEvent, onDone)
        urls.forEach { relay(it).add(sub) }
        return sub
    }

    /**
     * Listens on [url] for the user's own mail until [close]d (see [Subscription]). [refresh]
     * gives the filters each time the request is sent.
     */
    fun listen(
        url: String,
        refresh: () -> List<Filter>,
        onDone: (Boolean) -> Unit,
        onComplete: () -> Unit,
        onEvent: (Event) -> Unit,
    ): Subscription {
        val sub = Subscription(
            id = "s${nextId.incrementAndGet()}",
            relays = setOf(url),
            filters = emptyList(),
            onEvent = { event, _ -> onEvent(event) },
            onDone = { _, ok -> onDone(ok) },
            onComplete = { onComplete() },
            refresh = refresh,
        )
        relay(url).add(sub)
        return sub
    }

    /** False once [sub]'s relay has refused it; it isn't asked again by itself. */
    fun isOpen(sub: Subscription): Boolean = sub.relays.all { relays[it]?.has(sub) == true }

    /** Asks one relay once for stored events. */
    suspend fun page(
        url: String,
        filter: Filter,
        timeoutMs: Long = 8_000,
        onEvent: (Event) -> Unit,
    ): RelayPage {
        val done = CompletableDeferred<Boolean>()
        val complete = AtomicBoolean()
        val sub = Subscription(
            id = "s${nextId.incrementAndGet()}",
            relays = setOf(url),
            filters = listOf(filter),
            onEvent = { event, _ -> onEvent(event) },
            onDone = { _, ok -> done.complete(ok) },
            onComplete = { complete.set(true) },
        )
        relay(url).add(sub)
        return try {
            RelayPage(withTimeoutOrNull(timeoutMs) { done.await() } == true, complete.get())
        } finally {
            close(sub)
        }
    }

    /** Whether [url] is connected right now. */
    fun isConnected(url: String): Boolean = relays[url]?.isConnected == true

    /** Whether a sign-in on [url] is under way, so what it just sent may not be everything. */
    fun isSigningIn(url: String): Boolean = relays[url]?.isSigningIn == true

    /**
     * Android's default network came up or changed. Sockets opened on the old one can hang until
     * they time out, so they're replaced and every relay reconnects at once.
     */
    fun networkAvailable(id: Any) {
        val previous = synchronized(this) { network.also { network = id } }
        val wasOnline = isOnline
        isOnline = true
        val isFirstReport = previous == null && wasOnline
        if (isFirstReport || (previous == id && wasOnline)) return
        settlingUntil = System.currentTimeMillis() + SETTLE_MS
        AppLog.add(if (wasOnline) "network changed" else "network back")
        relays.values.forEach { it.renew(dropOld = previous != id) }
    }

    /** The default network went away. After a swap the old one goes too, which doesn't count. */
    fun networkLost(id: Any) {
        synchronized(this) { if (network != id) return }
        if (isOnline) AppLog.add("network lost")
        isOnline = false
    }

    fun close(sub: Subscription) {
        sub.relays.forEach { relays[it]?.remove(sub) }
    }

    /** Fetches stored events; returns the relays that really answered, not those that failed. */
    suspend fun query(
        urls: Set<String>,
        filters: List<Filter>,
        timeoutMs: Long = 6_000,
        onEvent: (Event, String) -> Unit,
    ): Set<String> {
        if (urls.isEmpty()) return emptySet()
        val remaining = HashSet(urls)
        val answered = HashSet<String>()
        val done = CompletableDeferred<Unit>()
        val sub = subscribe(urls, filters, onDone = { url, ok ->
            val finished = synchronized(remaining) {
                if (remaining.remove(url) && ok) answered += url
                remaining.isEmpty()
            }
            if (finished) done.complete(Unit)
        }, onEvent = onEvent)
        withTimeoutOrNull(timeoutMs) { done.await() }
        close(sub)
        return synchronized(remaining) { answered.toSet() }
    }

    /** NIP-45 counts where relays offer them; the highest wins, as relays see partial data. */
    suspend fun count(urls: Set<String>, filter: Filter, timeoutMs: Long = 5_000): Long? {
        var best: Long? = null
        val remaining = HashSet(urls)
        val done = CompletableDeferred<Unit>()
        val id = "c${nextId.incrementAndGet()}"
        val request = "[\"COUNT\",${quoteJson(id)},${filter.toJson()}]"
        urls.forEach { url ->
            relay(url).count(id, request) { value ->
                val finished = synchronized(remaining) {
                    if (value != null) best = maxOf(best ?: 0, value)
                    remaining.remove(url)
                    remaining.isEmpty()
                }
                if (finished) done.complete(Unit)
            }
        }
        withTimeoutOrNull(timeoutMs) { done.await() }
        urls.forEach { relays[it]?.endCount(id) }
        return synchronized(remaining) { best }
    }

    suspend fun publish(
        event: Event,
        urls: Set<String>,
        timeoutMs: Long = 8_000,
    ): Map<String, PublishResult> {
        if (urls.isEmpty()) return emptyMap()
        val pending = urls.associateWith { relay(it).publish(event) }
        withTimeoutOrNull(timeoutMs) { pending.values.awaitAll() }
        return pending.mapValues { (url, deferred) ->
            relays[url]?.forget(event.id)
            if (deferred.isCompleted) deferred.getCompleted() else PublishResult.TIMED_OUT
        }
    }

    /** Answers as soon as one relay accepts. The others carry on until they finish or time out. */
    suspend fun publishFirst(
        event: Event,
        urls: Set<String>,
        timeoutMs: Long = 8_000,
    ): PublishResult {
        if (urls.isEmpty()) return PublishResult(false, "")
        val pending = urls.associateWith { relay(it).publish(event) }
        val answer = CompletableDeferred<PublishResult>()
        scope.launch {
            withTimeoutOrNull(timeoutMs) {
                pending.values.map { sent ->
                    launch { if (sent.await().ok) answer.complete(PublishResult(true, "")) }
                }.joinAll()
            }
            urls.forEach { relays[it]?.forget(event.id) }
            // Worth another try when any relay might still take it.
            val results = pending.values.map {
                if (it.isCompleted) it.getCompleted() else PublishResult.TIMED_OUT
            }
            answer.complete(results.firstOrNull { it.isRetryable } ?: results.first())
        }
        return answer.await()
    }

    /** Connects relays that have work (and those that get some), or closes every socket. */
    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        AppLog.add(if (value) "connecting" else "disconnecting")
        if (foreground) {
            relays.values.forEach { it.wake() }
        } else {
            relays.values.forEach { it.disconnect() }
        }
    }

    /** Runs [block] with relays allowed to connect, even while the pool isn't active. */
    suspend fun <T> whileConnected(block: suspend () -> T): T {
        if (holds.incrementAndGet() == 1 && !active) relays.values.forEach { it.wake() }
        try {
            return block()
        } finally {
            if (holds.decrementAndGet() == 0 && !active) relays.values.forEach { it.disconnect() }
        }
    }

    /** What a relay refused or what we refused from it, for the account check. */
    fun problemsOf(url: String): List<String> =
        synchronized(problems) { problems[url]?.toList().orEmpty() }

    fun clearProblems() {
        synchronized(problems) { problems.clear() }
    }

    fun noDroppedLists(urls: Set<String>): Boolean =
        urls.none { url -> problemsOf(url).any { it.startsWith("dropped") } }

    /** Whether this relay has accepted our sign-in on the current connection. */
    fun signedIn(url: String): Boolean = relays[url]?.signedIn == true

    /** Whether this relay turned down a correct sign-in, as a misconfigured relay does. */
    fun signInRefused(url: String): Boolean = relays[url]?.signInRefused == true

    private fun note(url: String, problem: String) {
        AppLog.add("$url $problem")
        synchronized(problems) {
            val list = problems.getOrPut(url) { ArrayList() }
            if (problem !in list && list.size < MAX_PROBLEMS) list += problem
        }
    }

    /** Whether [event] from [url] is genuine; a signature is checked once per event id. */
    private fun accept(event: Event, url: String): Boolean {
        val problem = when {
            !event.hasValidId() -> "id does not match its content"
            synchronized(verified) { verified.containsKey(event.id) } -> null
            !event.hasValidSignature() -> "bad signature"
            else -> {
                synchronized(verified) { verified[event.id] = true }
                null
            }
        }
        problem?.let { note(url, "dropped kind ${event.kind}: $it") }
        return problem == null
    }

    private class Pending(
        val event: Event,
        val result: CompletableDeferred<PublishResult>,
    ) {
        var retriedAuth = false
    }

    private inner class Relay(
        val url: String,
    ) {
        private val lock = Any()
        private val subs = LinkedHashMap<String, Subscription>()
        private val pending = LinkedHashMap<String, Pending>()
        private val counts = LinkedHashMap<String, Pair<String, (Long?) -> Unit>>()
        private var socket: WebSocket? = null

        @Volatile
        private var open = false
        private var failures = 0
        private var openedAt = 0L
        private var failedUntil = 0L
        private var limitedUntil = 0L
        private val sent = HashSet<String>()

        /** Whether REQs are still going out. */
        private var pumping = false

        /** Bumped when the connection closes, so sending on the old one stops quietly. */
        private var pumpRound = 0

        /** A socket from an old network is being replaced, so its closing isn't a failure. */
        private var renewing = false

        val isConnected: Boolean get() = open
        val isSigningIn: Boolean get() = synchronized(lock) { authEventId != null }

        /** Events held until the open REQs are out, so an instant answer to them isn't missed. */
        private val afterReqs = ArrayList<String>()
        private var challenge: String? = null
        private var authEventId: String? = null

        @Volatile
        var signedIn = false

        /** Kept across reconnects, so a relay that can't take sign-ins isn't asked on each. */
        @Volatile
        var signInRefused = false
        private val waitingForAuth = LinkedHashSet<String>()
        private var idleJob: Job? = null
        private var retryJob: Job? = null

        fun add(sub: Subscription) {
            val cooling = synchronized(lock) {
                if (cooling() && !sub.isInbox) return@synchronized true
                subs[sub.id] = sub
                idleJob?.cancel()
                ensureConnected()
                pump()
                false
            }
            if (cooling) scope.launch { sub.onDone(url, false) }
        }

        private fun cooling(): Boolean =
            System.currentTimeMillis() < maxOf(failedUntil, limitedUntil)

        fun has(sub: Subscription) = synchronized(lock) { sub.id in subs }

        /** REQs go out one at a time and only so many stay open, because relays limit both. */
        private fun pump() {
            val round = synchronized(lock) {
                if (!open || pumping) return
                pumping = true
                pumpRound
            }
            scope.launch {
                while (true) {
                    // Stopping and handing over the held events happen under one lock, so an
                    // event arriving just then is either held and sent here, or sent directly.
                    var held: List<String> = emptyList()
                    val next = synchronized(lock) {
                        if (round != pumpRound) return@launch
                        nextToSend().also {
                            if (it == null) {
                                held = afterReqs.toList()
                                afterReqs.clear()
                                pumping = false
                            }
                        }
                    }
                    if (next == null) {
                        held.forEach { socket?.send(it) }
                        break
                    }
                    socket?.send(next.request())
                    delay(REQ_SPACING_MS)
                }
            }
        }

        private fun nextToSend(): Subscription? =
            if (sent.size >= MAX_OPEN_SUBS) {
                null
            } else {
                subs.values.firstOrNull { it.id !in sent }?.also { sent += it.id }
            }

        fun remove(sub: Subscription) {
            val wasOpen = synchronized(lock) {
                subs.remove(sub.id)
                val wasSent = sent.remove(sub.id)
                pump()
                scheduleIdleClose()
                wasSent && open
            }
            if (wasOpen) write("[\"CLOSE\",${quoteJson(sub.id)}]")
        }

        fun count(id: String, request: String, onResult: (Long?) -> Unit) {
            val send = synchronized(lock) {
                counts[id] = request to onResult
                idleJob?.cancel()
                ensureConnected()
                open
            }
            if (send) write(request)
        }

        fun endCount(id: String) {
            synchronized(lock) {
                counts.remove(id)
                scheduleIdleClose()
            }
        }

        fun publish(event: Event): CompletableDeferred<PublishResult> {
            val deferred = CompletableDeferred<PublishResult>()
            val send = synchronized(lock) {
                if (cooling()) {
                    deferred.complete(PublishResult.RESTING)
                    return deferred
                }
                pending[event.id] = Pending(event, deferred)
                idleJob?.cancel()
                ensureConnected()
                if (open && pumping) {
                    afterReqs += "[\"EVENT\",${event.toJson()}]"
                    false
                } else {
                    open
                }
            }
            if (send) write("[\"EVENT\",${event.toJson()}]")
            return deferred
        }

        fun forget(id: String) {
            synchronized(lock) {
                pending.remove(id)
                scheduleIdleClose()
            }
        }

        private fun write(text: String) {
            scope.launch { socket?.send(text) }
        }

        private fun ensureConnected() {
            if (socket != null || !foreground || !isOnline) return
            val rest = maxOf(failedUntil, limitedUntil) - System.currentTimeMillis()
            if (rest > 0) {
                if (retryJob?.isActive != true) retryLater(rest)
                return
            }
            val ws = WebSocket(url, onOpen = ::opened, onText = ::message, onClosed = ::closed)
            socket = ws
            ws.connect()
        }

        /** Tries again after [delayMs], if anything still wants this relay. */
        private fun retryLater(delayMs: Long) {
            retryJob?.cancel()
            retryJob = scope.launch {
                delay(delayMs)
                synchronized(lock) {
                    retryJob = null
                    if (subs.isNotEmpty() || pending.isNotEmpty()) ensureConnected()
                }
            }
        }

        private fun scheduleIdleClose() {
            if (subs.isNotEmpty() || pending.isNotEmpty() || counts.isNotEmpty()) return
            idleJob?.cancel()
            idleJob = scope.launch {
                delay(IDLE_CLOSE_MS)
                val ws = synchronized(lock) {
                    if (subs.isEmpty() && pending.isEmpty() && counts.isEmpty()) socket else null
                }
                ws?.close()
            }
        }

        private fun opened() {
            AppLog.add("$url connected")
            synchronized(problems) { problems[url]?.removeAll { it.startsWith("connection:") } }
            val requests = synchronized(lock) {
                open = true
                openedAt = System.currentTimeMillis()
                sent.clear()
                afterReqs.clear()
                // Subscriptions go out before queued events: a wallet answers at once and its
                // answers aren't stored, so a request sent ahead of the listener loses its answer.
                afterReqs += pending.values.map { "[\"EVENT\",${it.event.toJson()}]" }
                pump()
                counts.values.map { it.first }
            }
            requests.forEach { socket?.send(it) }
        }

        private fun closed(error: Throwable?) {
            val closing = synchronized(lock) { takeClosing(error) }
            if (!leaving && !closing.isOurs) {
                error?.let { note(url, "connection: ${it.message ?: it.javaClass.simpleName}") }
            }
            closing.failed.forEach {
                val message = error?.message ?: "connection closed"
                it.result.complete(PublishResult(false, message, isRetryable = true))
            }
            // An inbox must know it stopped listening, even for a moment.
            closing.current
                .filter { it.isInbox || !closing.isOurs }
                .forEach { it.onDone(url, false) }
            closing.waiting.forEach { it(null) }
        }

        /** What a dropped connection leaves to tell: who was waiting, and whether it was us. */
        private inner class Closing(
            /** Losing or swapping the phone's network says nothing about the relay. */
            val isOurs: Boolean,
            val failed: List<Pending>,
            val current: List<Subscription>,
            val waiting: List<(Long?) -> Unit>,
        )

        /** Under [lock]: resets the connection, plans the reconnect, and says what was lost. */
        private fun takeClosing(error: Throwable?): Closing {
            val now = System.currentTimeMillis()
            val isOurs = renewing || !isOnline || now < settlingUntil
            renewing = false
            val waiting = counts.values.map { it.second }
            counts.clear()
            // Only a connection that lasted counts as healthy. A relay that accepts and then
            // drops us must back off, or every subscription gets resent every few seconds.
            val lasted = open && now - openedAt > STABLE_MS
            resetConnection()
            val current = subs.values.toList()
            // If ours, unsent events are kept: sent again once connected, if their senders are
            // still waiting.
            val failed = if (isOurs) {
                emptyList()
            } else {
                pending.values.toList().also { pending.clear() }
            }
            if (lasted || isOurs) failures = 0 else failures++
            val wait = if (isOurs) SETTLE_MS else backOff(error, lasted, now)
            if ((subs.isNotEmpty() || pending.isNotEmpty()) && foreground) {
                retryLater(maxOf(wait, limitedUntil - now))
            }
            return Closing(isOurs, failed, current, waiting)
        }

        private fun resetConnection() {
            open = false
            socket = null
            signedIn = false
            sent.clear()
            afterReqs.clear()
            pumping = false
            pumpRound++
            challenge = null
            authEventId = null
            waitingForAuth.clear()
        }

        /** How long to leave the relay alone after a failure, in milliseconds. */
        private fun backOff(error: Throwable?, lasted: Boolean, now: Long): Long {
            val wait = minOf(MAX_BACKOFF_S, 2L shl minOf(failures, 8)) * 1000 +
                (0L until 1000L).random()
            if (!lasted && failures >= 2) failedUntil = now + wait
            // A relay turning us away, as members-only relays do, won't change its mind soon.
            val message = error?.message.orEmpty()
            if (message.startsWith("handshake refused: HTTP/1.1 4") && " 429" !in message) {
                failedUntil = now + REFUSED_MS
                limitedUntil = now + REFUSED_MS
            }
            return wait
        }

        /** After a network change: forget past failures and replace a socket from the old one. */
        fun renew(dropOld: Boolean) {
            val old = synchronized(lock) {
                failures = 0
                failedUntil = limitedUntil
                retryJob?.cancel()
                val current = socket
                if (current != null && dropOld) {
                    renewing = true
                    current
                } else {
                    if (subs.isNotEmpty() || pending.isNotEmpty()) ensureConnected()
                    null
                }
            }
            old?.close()
        }

        fun disconnect() {
            val ws = synchronized(lock) {
                retryJob?.cancel()
                socket
            }
            ws?.close()
        }

        fun wake() {
            synchronized(lock) {
                // Coming back often means a new network, so past connection failures say little.
                failures = 0
                failedUntil = 0
                if (subs.isNotEmpty()) ensureConnected()
            }
        }

        private fun message(text: String) {
            // Anything that isn't a JSON array isn't a relay message.
            val msg = catchingFailures { JSONArray(text) }.getOrNull() ?: return
            when (msg.optString(0)) {
                "EVENT" -> onEvent(msg)
                "COUNT" -> synchronized(lock) { counts.remove(msg.optString(1)) }
                    ?.second
                    ?.invoke(msg.optJSONObject(2)?.optLong("count"))
                "EOSE" -> synchronized(lock) { subs[msg.optString(1)] }?.let { sub ->
                    if (saysComplete(msg.optJSONArray(2))) sub.onComplete(url)
                    sub.onDone(url, true)
                }
                // ["OK", <event id>, <accepted>, <message>]
                "OK" -> ok(msg.optString(1), msg.optBoolean(2), msg.optString(OK_MESSAGE_AT))
                "CLOSED" -> onClosed(id = msg.optString(1), reason = msg.optString(2))
                "AUTH" -> {
                    val hasInbox = synchronized(lock) {
                        challenge = msg.optString(1)
                        subs.values.any { it.isInbox }
                    }
                    // Our inbox request names us anyway, so signing in tells the relay nothing new.
                    if (hasInbox && signer() != null && !signInRefused) authenticate()
                }
            }
        }

        /** ["EVENT", <subscription>, <event>]: passed on if it's genuine and still wanted. */
        private fun onEvent(msg: JSONArray) {
            val sub = synchronized(lock) { subs[msg.optString(1)] } ?: return
            val raw = msg.optJSONObject(2) ?: return
            val event = Event.parse(raw)
            if (event == null) {
                note(url, "dropped kind ${raw.optInt("kind", -1)}: could not be parsed")
            } else if (accept(event, url)) {
                sub.onEvent(event, url)
            }
        }

        /** ["CLOSED", <subscription>, <reason>]: the relay ended a count or a request. */
        private fun onClosed(id: String, reason: String) {
            val count = synchronized(lock) { counts.remove(id) }
            val sub = if (count == null) synchronized(lock) { subs[id] } else null
            when {
                count != null -> count.second(null)
                sub == null -> Unit
                // Damus puts "ERROR: " before it.
                "auth-required" in reason && signer() != null && !signInRefused -> {
                    AppLog.add("$url asked for sign-in: $reason")
                    synchronized(lock) { waitingForAuth += id }
                    authenticate()
                }
                else -> {
                    note(url, "closed: $reason")
                    // A refused request is not resent on the next reconnect.
                    synchronized(lock) {
                        subs.remove(id)
                        sent.remove(id)
                        if (reason.startsWith("rate-limited")) {
                            limitedUntil = System.currentTimeMillis() + RATE_LIMIT_PAUSE_MS
                        }
                        pump()
                    }
                    sub.onDone(url, false)
                }
            }
        }

        /** NIP-67: unless it also says there's more, "finish" means that was everything. */
        private fun saysComplete(hints: JSONArray?): Boolean {
            val words = List(hints?.length() ?: 0) { hints?.optString(it) }
            return "finish" in words && "more" !in words && "auth" !in words
        }

        private fun ok(id: String, accepted: Boolean, message: String) {
            val isAuth = synchronized(lock) { id == authEventId }
            if (!isAuth) {
                publishAnswered(id, accepted, message)
            } else if (accepted) {
                AppLog.add("$url signed in")
                signedIn = true
                signInRefused = false
                replayAfterAuth()
            } else {
                signInRefused = true
                failAuth(message)
            }
        }

        /** The relay's answer to one of our events: retried once after signing in if asked. */
        private fun publishAnswered(id: String, accepted: Boolean, message: String) {
            val item = synchronized(lock) { pending[id] } ?: return
            val mayRetry = !item.retriedAuth && signer() != null && !signInRefused
            if (!accepted && "auth-required" in message && mayRetry) {
                item.retriedAuth = true
                authenticate()
                return
            }
            synchronized(lock) { pending.remove(id) }
            if (!accepted) AppLog.add("$url refused kind ${item.event.kind}: $message")
            item.result.complete(PublishResult.of(accepted, message))
        }

        /** Signed in: ask again for everything that was refused, and for the inbox. */
        private fun replayAfterAuth() {
            val again: List<Subscription>
            val posts: List<String>
            synchronized(lock) {
                authEventId = null
                again = subs.values.filter { it.id in waitingForAuth || isSentInbox(it) }
                waitingForAuth.clear()
                posts = pending.values.filter { it.retriedAuth }
                    .map { "[\"EVENT\",${it.event.toJson()}]" }
            }
            again.forEach { socket?.send(it.request()) }
            posts.forEach { socket?.send(it) }
        }

        private fun isSentInbox(sub: Subscription) = sub.isInbox && sub.id in sent

        private fun failAuth(message: String, isRetryable: Boolean = false) {
            note(url, "sign-in failed: $message")
            val affected: List<Subscription>
            val failed: List<Pending>
            val again: List<Subscription>
            synchronized(lock) {
                authEventId = null
                affected = waitingForAuth.mapNotNull { subs[it] }
                // Refused requests aren't resent on the next reconnect, as with any other refusal.
                waitingForAuth.forEach {
                    subs.remove(it)
                    sent.remove(it)
                }
                waitingForAuth.clear()
                failed = pending.values.filter { it.retriedAuth }
                failed.forEach { pending.remove(it.event.id) }
                again = subs.values.filter(::isSentInbox)
                pump()
            }
            affected.forEach { it.onDone(url, false) }
            failed.forEach { it.result.complete(PublishResult(false, message, isRetryable)) }
            // An inbox answered while we were signing in was waiting to hear how that went.
            again.forEach { socket?.send(it.request()) }
        }

        /**
         * NIP-42, only when a relay demands it or carries our inbox, so the user's key isn't shown
         * to every relay.
         */
        private fun authenticate() {
            val token = synchronized(lock) {
                if (authEventId != null) return
                authEventId = "pending"
                challenge
            }
            val who = signer()
            if (token == null || who == null) {
                failAuth("auth-required: no challenge")
                return
            }
            scope.launch {
                catchingFailures {
                    val auth = who.sign(
                        Draft(
                            pubkey = who.pubkey,
                            createdAt = nowSeconds(),
                            kind = Kind.AUTH,
                            tags = listOf(listOf("relay", url), listOf("challenge", token)),
                            content = "",
                        ),
                        background = true,
                    )
                    synchronized(lock) { authEventId = auth.id }
                    socket?.send("[\"AUTH\",${auth.toJson()}]")
                }.onFailure { e ->
                    // The signer app may allow it later.
                    failAuth("auth-required: ${e.message}", isRetryable = true)
                }
            }
        }
    }

    private companion object {
        const val IDLE_CLOSE_MS = 45_000L
        const val SETTLE_MS = 4_000L
        const val MAX_BACKOFF_S = 300L
        const val STABLE_MS = 30_000L
        const val RATE_LIMIT_PAUSE_MS = 300_000L
        const val REFUSED_MS = 30 * 60 * 1000L
        const val MAX_OPEN_SUBS = 12
        const val MAX_PROBLEMS = 6
        const val OK_MESSAGE_AT = 3
        const val REQ_SPACING_MS = 120L
    }
}
