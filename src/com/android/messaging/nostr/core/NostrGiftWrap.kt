package com.android.messaging.nostr.core

import com.android.messaging.twill.catchingFailures

/** What came of opening a gift wrap. */
internal sealed interface OpenedWrap {
    /** The message inside, and when it disappears (NIP-40, seconds) if it does. */
    class Message(
        val rumor: Draft,
        val expiresAt: Long?,
    ) : OpenedWrap

    /** Broken, forged or not for us: opening it again can't help. */
    class Invalid(
        val reason: String,
    ) : OpenedWrap

    /** The signer app didn't decrypt it, which may change: keep it and try again later. */
    data object SignerUnavailable : OpenedWrap
}

/**
 * NIP-59 gift wraps: a message (the "rumor") sealed by its author, then wrapped by a throwaway
 * key, so relays see neither who wrote it nor when. Free of Android, storage and network code, so
 * every rule here is tested directly (see NOSTR.md).
 */
internal object GiftWrap {
    private const val TWO_DAYS_SECONDS = 2 * 24 * 60 * 60

    /**
     * Wraps [rumorJson] for [recipient]. [signer] seals it; the wrapper key is new each time. A
     * disappearing message ([expiresAt]) carries a NIP-40 expiration on the wrap only: NIP-17
     * suggests one on the seal too, but NIP-59 says seals have no tags, and some apps drop those
     * that do.
     */
    suspend fun wrap(
        rumorJson: String,
        recipient: String,
        signer: Signer,
        expiresAt: Long? = null,
    ): Event {
        val expiration = listOfNotNull(expiresAt?.let { listOf("expiration", it.toString()) })
        val seal = signer.sign(
            Draft(
                pubkey = signer.pubkey,
                createdAt = pastTime(),
                kind = Kind.SEAL,
                tags = emptyList(),
                content = signer.nip44Encrypt(rumorJson, recipient),
            ),
        )
        val ephemeral = Keys.generate()
        val wrapper = LocalSigner(ephemeral)
        return wrapper.signNow(
            Draft(
                pubkey = wrapper.pubkey,
                createdAt = pastTime(),
                kind = Kind.GIFT_WRAP,
                tags = listOf(listOf("p", recipient)) + expiration,
                content = Nip44.encrypt(
                    seal.toJson(),
                    Nip44.conversationKey(ephemeral, recipient),
                ),
            ),
        )
    }

    /**
     * Opens [wrap], checking what NIP-17 and NIP-59 require: the seal is signed by its author,
     * and the message inside names that same author, or anyone could write as anyone. The wrap's
     * own id and signature were checked when it arrived (see RelayPool).
     */
    suspend fun open(wrap: Event, signer: Signer): OpenedWrap {
        if (wrap.kind != Kind.GIFT_WRAP) return OpenedWrap.Invalid("not a gift wrap")
        val sealJson = decrypt(wrap.content, wrap.pubkey, signer)
            ?: return undecryptable(signer)
        val seal = Event.parse(sealJson)
        val problem = sealProblem(seal)
        return if (seal == null || problem != null) {
            OpenedWrap.Invalid(problem.orEmpty())
        } else {
            openSeal(wrap, seal, signer)
        }
    }

    /** The message inside a [seal] already checked by [sealProblem]. */
    private suspend fun openSeal(wrap: Event, seal: Event, signer: Signer): OpenedWrap {
        val rumorJson = decrypt(seal.content, seal.pubkey, signer)
            ?: return undecryptable(signer)
        val rumor = Event.parseRumor(rumorJson)
        return when {
            rumor == null -> OpenedWrap.Invalid("no message inside")
            rumor.pubkey != seal.pubkey -> OpenedWrap.Invalid("author doesn't match the seal")
            else -> OpenedWrap.Message(rumor, earliestExpiration(wrap, seal))
        }
    }

    private fun sealProblem(seal: Event?): String? = when {
        seal == null -> "no seal inside"
        seal.kind != Kind.SEAL -> "not a seal"
        !seal.isValid() -> "the seal's signature is wrong"
        // NIP-59 wants no tags; NIP-17 allows an expiration. Both are accepted.
        seal.tags.any { it.firstOrNull() != "expiration" } -> "the seal has tags"
        else -> null
    }

    private fun earliestExpiration(wrap: Event, seal: Event): Long? =
        listOfNotNull(wrap.tags.value("expiration"), seal.tags.value("expiration"))
            .mapNotNull(String::toLongOrNull)
            .minOrNull()

    /** Null when it can't be decrypted, whatever the reason. */
    private suspend fun decrypt(payload: String, peer: String, signer: Signer): String? =
        catchingFailures {
            signer.nip44Decrypt(payload, peer)
        }.getOrElse {
            null
        }

    /**
     * With our own key, failing to decrypt is final. A signer app doesn't say whether it refused,
     * wasn't reachable or got garbage, so its failures are worth another try.
     */
    private fun undecryptable(signer: Signer): OpenedWrap =
        if (signer is LocalSigner) {
            OpenedWrap.Invalid("can't be decrypted")
        } else {
            OpenedWrap.SignerUnavailable
        }

    /** Seals and wraps carry a random time in the last two days, hiding when it was sent. */
    private fun pastTime() = nowSeconds() - secureRandom.nextInt(TWO_DAYS_SECONDS)
}
