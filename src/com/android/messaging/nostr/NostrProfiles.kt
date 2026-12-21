package com.android.messaging.nostr

import com.android.messaging.nostr.core.Hex
import com.android.messaging.nostr.net.Http
import com.android.messaging.twill.catchingFailures
import com.android.messaging.util.LogUtil
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Keeps people's profiles (kind 0: name, picture, NIP-05) fresh for [NostrMessenger]. A
 * failed lookup is retried after a few minutes rather than remembered as "no profile".
 */
internal class NostrProfiles(
    private val store: NostrMessageStore,
    private val scope: CoroutineScope,
    /** The newest profile content for a key; null when no relay had one. */
    private val fetchNewest: suspend (pubKey: String) -> JSONObject?,
) {
    private val requests = ConcurrentHashMap.newKeySet<String>()
    private val failures = ConcurrentHashMap<String, Long>()

    /** Keys whose profile is being fetched right now. */
    val refreshing = MutableStateFlow<Set<String>>(emptySet())

    /** Forgets failed lookups, as on signing out. */
    fun forgetFailures() = failures.clear()

    /**
     * Fetches [pubKey]'s profile (name, picture, NIP-05) if it's missing or more than a day
     * old (or always, with [force]), and checks the NIP-05 address really belongs to them.
     * A failed lookup is retried after a few minutes rather than cached.
     */
    fun refresh(pubKey: String, force: Boolean = false) {
        if (pubKey.length != PUBKEY_HEX_LENGTH) return
        if (!requests.add(pubKey)) return
        refreshing.value = requests.toSet()
        scope.launch(Dispatchers.IO) {
            try {
                catchingFailures {
                    if (!force && !isStale(pubKey)) return@launch
                    val metadata = fetchNewest(pubKey)
                    if (metadata == null) {
                        failures[pubKey] = System.currentTimeMillis()
                        return@launch
                    }
                    failures.remove(pubKey)
                    val nip05 = metadata.optCleanString("nip05")
                    store.upsertProfile(
                        NostrProfile(
                            pubKey = pubKey,
                            name = metadata.optCleanString("display_name")
                                ?: metadata.optCleanString("displayName")
                                ?: metadata.optCleanString("name"),
                            picture = metadata.optCleanString("picture")
                                ?.takeIf { it.startsWith("https://", ignoreCase = true) },
                            nip05 = nip05,
                            isNip05Verified = nip05 != null && Nip05.verify(nip05, pubKey),
                        ),
                    )
                }.onFailure { exception ->
                    failures[pubKey] = System.currentTimeMillis()
                    LogUtil.w(TAG, "Profile fetch failed: ${exception.javaClass.simpleName}")
                }
            } finally {
                requests.remove(pubKey)
                refreshing.value = requests.toSet()
            }
        }
    }

    private fun isStale(pubKey: String): Boolean {
        val now = System.currentTimeMillis()
        val failedAt = failures[pubKey]
        val failedRecently = failedAt != null && now - failedAt < PROFILE_RETRY_MILLIS
        return !failedRecently &&
            store.profileUpdatedAt(pubKey).let { it == null || now - it >= PROFILE_MAX_AGE_MILLIS }
    }

    private fun JSONObject.optCleanString(key: String): String? =
        (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

    private companion object {
        const val TAG = "NostrProfiles"
        const val PUBKEY_HEX_LENGTH = 64
        const val PROFILE_RETRY_MILLIS = 10 * 60 * 1000L
        const val PROFILE_MAX_AGE_MILLIS = 24 * 60 * 60 * 1000L
    }
}

/** NIP-05: whether a name@domain address belongs to a key, according to the domain. */
internal object Nip05 {
    private const val TIMEOUT_MILLIS = 8_000L

    /**
     * Checks that [address] (name@domain) lists [pubKey], by fetching
     * https://domain/.well-known/nostr.json?name=name (NIP-05).
     */
    suspend fun verify(address: String, pubKey: String): Boolean =
        withContext(Dispatchers.IO) {
            withTimeoutOrNull(TIMEOUT_MILLIS) {
                owner(address).equals(pubKey, ignoreCase = true)
            } ?: false
        }

    /** Who a NIP-05 address (name@domain, or just domain) belongs to, according to its domain. */
    private fun owner(address: String): String? {
        val trimmed = address.trim().lowercase()
        val at = trimmed.lastIndexOf('@')
        val name = if (at > 0) trimmed.substring(0, at) else "_"
        val domain = if (at >= 0) trimmed.substring(at + 1) else trimmed
        if (domain.isBlank() || '.' !in domain || domain.any { it in "/?#@ " }) return null
        return runCatching {
            val url = "https://$domain/.well-known/nostr.json?name=" +
                URLEncoder.encode(name, "UTF-8")
            // NIP-05: clients must not follow redirects.
            val names = Http.json(url, followRedirects = false).getJSONObject("names")
            names.keys().asSequence()
                .firstOrNull { it.equals(name, ignoreCase = true) }
                ?.let { names.optString(it) }
                ?.lowercase()
                ?.takeIf(Hex::isKey)
        }.getOrNull()
    }
}
