package com.android.messaging.nostr

import com.android.messaging.nostr.core.Draft
import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.LocalSigner
import com.android.messaging.nostr.core.Signer

/**
 * Stands in for a signer app such as Amber (NIP-55): it has the key, but may refuse. Refuses
 * every decryption from number [refuseFrom] on (counting from 1), and all signing if [refuseSign].
 */
internal class FakeSigner(
    secret: ByteArray,
    var refuseFrom: Int = Int.MAX_VALUE,
    var refuseSign: Boolean = false,
) : Signer {
    private val local = LocalSigner(secret)
    var decryptions = 0
    override val pubkey = local.pubkey

    override suspend fun sign(draft: Draft, background: Boolean): Event {
        check(!refuseSign) { "rejected" }
        return local.signNow(draft)
    }

    override suspend fun nip44Encrypt(plaintext: String, peer: String) =
        local.nip44Encrypt(plaintext, peer)

    override suspend fun nip44Decrypt(payload: String, peer: String, background: Boolean): String {
        decryptions++
        check(decryptions < refuseFrom) { "rejected" }
        return local.nip44Decrypt(payload, peer)
    }
}
