package com.android.messaging.nostr

import com.android.messaging.nostr.core.Draft
import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.Kind
import com.android.messaging.nostr.core.Signer
import com.android.messaging.nostr.core.normalizeRelay
import com.android.messaging.nostr.core.nowSeconds
import com.android.messaging.nostr.core.values
import com.android.messaging.nostr.net.RelayPool

/**
 * Keeps Twill's message relays and the user's published list (NIP-17, kind 10050) the same. All
 * of the user's apps share that one list and each new one replaces the last, so a list from
 * another app is taken over, and Twill publishes its own only when the user changed it here or
 * when it's certain there's none.
 */
internal class NostrOwnRelayList(
    private val pool: RelayPool,
    private val lists: NostrRelayLists,
    private val store: StateStore,
    private val lookupRelays: () -> List<String>,
    private val normalize: (String) -> String? = ::normalizeRelay,
    private val now: () -> Long = ::nowSeconds,
) {
    /** Whether there's something to check: a change made here, or an hour since the last look. */
    fun isDue(relays: List<String>): Boolean {
        val checkedAt = store.readState(STATE_CHECKED_AT)?.toLongOrNull() ?: 0L
        return isChangedHere(relays) || now() - checkedAt > CHECK_EVERY_SECONDS
    }

    /**
     * Compares [relays], the ones Twill uses, with the published list. Returns the relays to use
     * instead when another app changed them, or null to carry on. Throws if the signer won't
     * sign; nothing is noted then, so it's tried again.
     */
    suspend fun sync(relays: List<String>, signer: Signer): List<String>? {
        val found = lists.find(signer.pubkey)
        val theirs = found.newest
        val theirRelays = theirs?.let(lists::relaysIn).orEmpty()
        // Settled unless publishing was needed and failed: then nothing is noted, to try again.
        var isSettled = true
        val takeOver = when {
            isChangedHere(relays) -> {
                isSettled = publish(relays, found, signer)
                null
            }

            theirs != null && theirRelays.isNotEmpty() -> newerThanOurs(theirs, theirRelays, relays)

            // Only relays Twill can't use, on Tor say. Not ours to replace.
            theirs != null && theirs.tags.values("relay").isNotEmpty() -> null

            else -> {
                isSettled = found.isCertain && publish(relays, found, signer)
                null
            }
        }
        if (isSettled) store.writeState(STATE_CHECKED_AT, now().toString())
        return takeOver
    }

    /** [theirRelays] when [list] was published after ours and differs, noting which list counts. */
    private fun newerThanOurs(
        list: Event,
        theirRelays: List<String>,
        ours: List<String>,
    ): List<String>? {
        val isTaken = list.createdAt >= publishedAt() && theirRelays.toSet() != ours.toSet()
        // Noted even when nothing changes, so a later edit in Twill is recognised as one.
        note(if (isTaken) theirRelays else ours, maxOf(publishedAt(), list.createdAt))
        return theirRelays.takeIf { isTaken }
    }

    /** NIP-17 asks for the list to be spread to as many relays as viable, so others find it. */
    private suspend fun publish(
        relays: List<String>,
        found: NostrRelayLists.Found,
        signer: Signer,
    ): Boolean {
        val at = maxOf(now(), (found.newest?.createdAt ?: 0) + 1, publishedAt() + 1)
        val targets = relays + lookupRelays() + found.writeRelays
        val tags = relays.map { listOf("relay", it) }
        val draft = Draft(signer.pubkey, at, Kind.DM_RELAYS, tags, content = "")
        val list = signer.sign(draft, background = true)
        val results = pool.whileConnected {
            pool.publish(list, targets.mapNotNull(normalize).toSet())
        }
        return results.values.any { it.ok }.also { if (it) note(relays, at) }
    }

    /** The user edited the relays in Twill since the list was last published or taken over. */
    private fun isChangedHere(relays: List<String>): Boolean {
        val published = store.readState(STATE_PUBLISHED) ?: return false
        return published != relays.joinToString(",")
    }

    private fun publishedAt() = store.readState(STATE_PUBLISHED_AT)?.toLongOrNull() ?: 0L

    private fun note(relays: List<String>, at: Long) {
        store.writeState(STATE_PUBLISHED, relays.joinToString(","))
        store.writeState(STATE_PUBLISHED_AT, at.toString())
    }

    private companion object {
        const val STATE_PUBLISHED = "published_dm_relays"
        const val STATE_PUBLISHED_AT = "published_dm_relays_at"
        const val STATE_CHECKED_AT = "dm_relays_checked_at"
        const val CHECK_EVERY_SECONDS = 60 * 60L
    }
}
