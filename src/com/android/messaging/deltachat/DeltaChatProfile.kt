package com.android.messaging.deltachat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The user's Delta Chat profile, for Delta Chat Settings: creating it (on a chatmail server,
 * from a code or with an email account), its settings, invite links, and removing it.
 * [onChanged] runs after a setup or a changed setting, [onRemoved] once it's gone.
 */
internal class DeltaChatProfile(
    private val rpc: DeltaChatRpc,
    private val accountStore: DeltaChatAccountStore,
    /** How far a setup has got, in per mille; null when none is running. */
    private val configureProgress: MutableStateFlow<Int?>,
    private val account: () -> Int,
    private val onChanged: () -> Unit,
    private val onRemoved: () -> Unit,
) {
    private val setupMutex = Mutex()

    /** Creates the core account Twill uses, or returns the existing one. */
    private suspend fun ensureAccount(): Int {
        accountStore.accountId.value?.let { return it }
        val existing = rpc.callArray("get_all_account_ids").ints().firstOrNull()
        val created = existing ?: rpc.callInt("add_account")
        accountStore.setAccountId(created)
        return created
    }

    /** Signs up for a new address on the chatmail server [server] (e.g. nine.testrun.org). */
    suspend fun createProfile(displayName: String, server: String) =
        setup(displayName) { account ->
            val host = server.trim().removePrefix("https://").trimEnd('/')
            rpc.call("add_transport_from_qr", account, "dcaccount:$host")
        }

    /** Uses a dcaccount: or dclogin: code (from a chatmail server's page or another app). */
    suspend fun setupFromCode(displayName: String, code: String) =
        setup(displayName) { account -> rpc.call("add_transport_from_qr", account, code.trim()) }

    /** Uses an existing email account; servers are found automatically. */
    suspend fun setupWithEmail(displayName: String, address: String, password: String) =
        setup(displayName) { account ->
            rpc.call(
                "add_or_update_transport",
                account,
                mapOf("addr" to address.trim(), "password" to password),
            )
        }

    private suspend fun setup(displayName: String, configure: suspend (Int) -> Unit) =
        withContext(Dispatchers.IO) {
            setupMutex.withLock {
                rpc.start()
                val account = ensureAccount()
                if (displayName.isNotBlank()) {
                    rpc.call("set_config", account, "displayname", displayName.trim())
                }
                configureProgress.value = 0
                try {
                    configure(account)
                } finally {
                    configureProgress.value = null
                }
                accountStore.setConfigured(true)
                onChanged()
            }
        }

    /**
     * The profile's email address: its first transport's. The core dropped the
     * "configured_addr" setting in 2.66; transports replaced it.
     */
    suspend fun address(): String? = withContext(Dispatchers.IO) {
        runCatching {
            rpc.callArray("list_transports", account()).optJSONObject(0)?.optString("addr")
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** A core setting of the profile ("displayname", "mdns_enabled"...). */
    suspend fun getConfig(key: String): String? = withContext(Dispatchers.IO) {
        runCatching { rpc.call("get_config", account(), key) as? String }.getOrNull()
    }

    /** Changes a core setting of the profile; null clears it. */
    suspend fun setConfig(key: String, value: String?) = withContext(Dispatchers.IO) {
        runCatching { rpc.call("set_config", account(), key, value) }
        onChanged()
    }

    /**
     * The user's invite link, which others open or paste to start an encrypted chat; with
     * [groupChatId], that group's invite link, which lets others join it.
     */
    suspend fun inviteLink(groupChatId: Int? = null): String? = withContext(Dispatchers.IO) {
        runCatching {
            rpc.call("get_chat_securejoin_qr_code", account(), groupChatId) as? String
        }.getOrNull()
    }

    /** Deletes the profile, its keys and all Delta Chat messages from this phone. */
    suspend fun removeProfile() = withContext(Dispatchers.IO) {
        val account = accountStore.accountId.value
        accountStore.setConfigured(false)
        if (account != null) {
            runCatching { rpc.call("stop_io", account) }
            runCatching { rpc.call("remove_account", account) }
        }
        accountStore.setAccountId(null)
        rpc.stop()
        onRemoved()
    }
}
