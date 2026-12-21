package com.android.messaging.twill

import android.content.Context
import androidx.annotation.StringRes
import kotlinx.coroutines.flow.StateFlow

/**
 * A Lightning wallet Twill can pay with (Nostr Wallet Connect, set up in Nostr settings).
 * Any chat's invoice cards use it, not only Nostr chats.
 */
internal interface TwillWallet {
    val isConnected: StateFlow<Boolean>

    /** Invoices paid from Twill (lowercase, without "lightning:"). */
    val paidInvoices: StateFlow<Set<String>>

    /** Pays [invoice]; throws [TwillActionError] when it can't. */
    suspend fun pay(invoice: String)
}

/**
 * A failure to show the user: [messageRes], with [arg] (a name, host or the wallet's own
 * words) filled in when the message has a placeholder, and what caused it.
 */
internal class TwillActionError(
    @StringRes val messageRes: Int,
    val arg: String? = null,
    cause: Throwable? = null,
) : Exception(cause)

/** The message to show for [this] failure. */
internal fun TwillActionError.text(context: Context): String =
    arg?.let { context.getString(messageRes, it) } ?: context.getString(messageRes)
