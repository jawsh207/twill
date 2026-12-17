package com.android.messaging.nostr

import com.android.messaging.nostr.core.Draft
import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.Keys
import com.android.messaging.nostr.core.Kind
import com.android.messaging.nostr.core.LocalSigner
import com.android.messaging.nostr.core.Tags
import com.android.messaging.nostr.core.nowSeconds
import com.android.messaging.nostr.net.RelayPool
import java.net.ServerSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After

/** A signed-in user with a relay pool and relays on this computer, cleaned up after each test. */
internal abstract class RelayTestBase {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    protected val me = LocalSigner(Keys.generate())
    protected val store = MemoryStore()
    private val relays = ArrayList<FakeRelay>()

    protected fun newPool() = RelayPool(scope) { me }.apply { setActive(true) }

    protected fun relay(
        cap: Int = Int.MAX_VALUE,
        needsAuth: Boolean = false,
        hints: Boolean = false,
    ) = FakeRelay(cap, needsAuth, hints).also { relays += it }

    /** The address of a relay that isn't there. */
    protected fun deadRelay() = "ws://127.0.0.1:${ServerSocket(0).use { it.localPort }}"

    @After
    fun tearDown() {
        relays.forEach { it.close() }
        scope.cancel()
    }

    /** A gift wrap for us made [age] seconds ago. The content doesn't matter until it's opened. */
    protected fun wrap(age: Long): Event {
        val key = LocalSigner(Keys.generate())
        val tags = listOf(listOf("p", me.pubkey))
        return key.signNow(Draft(key.pubkey, nowSeconds() - age, Kind.GIFT_WRAP, tags, "x"))
    }

    protected fun list(
        who: LocalSigner,
        kind: Int,
        tags: Tags,
        at: Long = nowSeconds(),
    ) = who.signNow(Draft(who.pubkey, at, kind, tags, ""))

    protected suspend fun eventually(millis: Long = 10_000, check: () -> Boolean) =
        withTimeoutOrNull(millis) {
            while (!check()) delay(20)
            true
        } ?: false
}
