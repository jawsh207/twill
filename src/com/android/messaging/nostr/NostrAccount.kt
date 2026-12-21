package com.android.messaging.nostr

import androidx.compose.runtime.Immutable

/** How the user is signed in to Nostr. Twill never sees the key when Amber is used. */
@Immutable
internal sealed interface NostrAccount {
    /** Hex public key. */
    val pubKeyHex: String

    /** Signed in through an external NIP-55 signer app such as Amber. */
    data class ExternalSigner(
        override val pubKeyHex: String,
        val signerPackage: String,
    ) : NostrAccount

    /** Private key stored on this device, encrypted with the Android Keystore. */
    data class LocalKey(
        override val pubKeyHex: String,
    ) : NostrAccount
}

/** The relays Twill starts with. Users can change both lists in Nostr settings. */
internal object NostrDefaults {
    /** Used for sending and receiving DMs until the user changes them. */
    val DEFAULT_RELAYS = listOf(
        "wss://relay.damus.io",
        "wss://nos.lol",
        "wss://relay.primal.net",
    )

    /**
     * Search relays until the user changes them: they answer NIP-50 people search (when that
     * is on) and, as indexers, hold profiles, follow lists and the lists of relays people
     * receive messages on. The last two are only indexers.
     */
    val SEARCH_RELAYS = listOf(
        "wss://relay.nostr.band",
        "wss://search.nos.today",
        "wss://relay.noswhere.com",
        "wss://purplepag.es",
        "wss://indexer.coracle.social",
    )

    /** Package of the Amber signer app. */
    const val AMBER_PACKAGE = "com.greenart7c3.nostrsigner"

    /** Blossom server attachments are uploaded to (encrypted) until the user picks another. */
    const val DEFAULT_MEDIA_SERVER = "https://blossom.primal.net"
}
