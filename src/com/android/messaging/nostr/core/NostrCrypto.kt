package com.android.messaging.nostr.core

import fr.acinq.secp256k1.Secp256k1
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/*
 * Twill's Nostr cryptography, from Struthio: keys and BIP-340 signatures through libsecp256k1,
 * and NIP-44 v2 encryption (ChaCha20 + HMAC-SHA256).
 */

/** Sizes shared by Nostr's keys, hashes and signatures, in bytes. */
internal object Sizes {
    /** A secret key, an x-only public key, an event id or a SHA-256 hash. */
    const val KEY = 32

    /** A compressed public key: one byte for the parity of y, then x. */
    const val COMPRESSED_KEY = KEY + 1

    /** A key, an event id or a hash written in hex. */
    const val KEY_HEX = KEY * 2

    /** A BIP-340 signature written in hex: 64 bytes. */
    const val SIGNATURE_HEX = KEY_HEX * 2
}

/** Converts between bytes and the lowercase hex Nostr uses for keys, ids and signatures. */
internal object Hex {
    private const val CHARS = "0123456789abcdef"
    private const val RADIX = 16
    private const val NIBBLE_BITS = 4
    private const val NIBBLE_MASK = 0x0f
    private const val BYTE_MASK = 0xff

    fun encode(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and BYTE_MASK
            out[i * 2] = CHARS[v ushr NIBBLE_BITS]
            out[i * 2 + 1] = CHARS[v and NIBBLE_MASK]
        }
        return String(out)
    }

    fun decode(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "odd hex length" }
        return ByteArray(hex.length / 2) {
            val hi = Character.digit(hex[it * 2], RADIX)
            val lo = Character.digit(hex[it * 2 + 1], RADIX)
            require(hi >= 0 && lo >= 0) { "invalid hex" }
            ((hi shl NIBBLE_BITS) or lo).toByte()
        }
    }

    /** A lowercase 64-character hex string: a key or an event id. */
    fun isKey(s: String?) =
        s != null && s.length == Sizes.KEY_HEX && s.all { it in '0'..'9' || it in 'a'..'f' }
}

internal val secureRandom = SecureRandom()

/** [n] cryptographically secure random bytes. */
internal fun randomBytes(n: Int) = ByteArray(n).also { secureRandom.nextBytes(it) }

/** The SHA-256 hash of [data], as used for event ids and file hashes. */
internal fun sha256(data: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(data)

/** HMAC-SHA256 over [parts] in order. NIP-44 uses it for keys and message authentication. */
internal fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    parts.forEach(mac::update)
    return mac.doFinal()
}

/** BIP-340 keys and signatures, through libsecp256k1. */
internal object Keys {
    /** The first byte of a compressed key whose y is even, which BIP-340 assumes. */
    private const val EVEN_Y: Byte = 2

    fun generate(): ByteArray {
        while (true) {
            val key = randomBytes(Sizes.KEY)
            if (Secp256k1.secKeyVerify(key)) return key
        }
    }

    fun isValidSecret(key: ByteArray) = key.size == Sizes.KEY && Secp256k1.secKeyVerify(key)

    fun publicKey(secret: ByteArray): String = Hex.encode(xOf(Secp256k1.pubkeyCreate(secret)))

    fun sign(hash: ByteArray, secret: ByteArray): ByteArray =
        Secp256k1.signSchnorr(hash, secret, randomBytes(Sizes.KEY))

    /** False for a wrong signature, and for one libsecp256k1 can't even read. */
    fun verify(signature: ByteArray, hash: ByteArray, pubkey: ByteArray): Boolean = try {
        Secp256k1.verifySchnorr(signature, hash, pubkey)
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: fr.acinq.secp256k1.Secp256k1Exception) {
        false
    }

    /** Unhashed x coordinate of the shared point, as NIP-44 requires. */
    fun sharedX(secret: ByteArray, pubkeyHex: String): ByteArray {
        val compressed = byteArrayOf(EVEN_Y) + Hex.decode(pubkeyHex)
        return xOf(Secp256k1.pubKeyTweakMul(compressed, secret))
    }

    /** The x coordinate of a point libsecp256k1 returns, after its one-byte prefix. */
    private fun xOf(point: ByteArray) = point.copyOfRange(1, Sizes.COMPRESSED_KEY)
}

/** ChaCha20 from RFC 8439, starting at block counter 0. */
internal object ChaCha20 {
    private const val KEY_BYTES = 32
    private const val NONCE_BYTES = 12
    private const val BLOCK_BYTES = 64
    private const val WORD_BYTES = 4
    private const val WORD_BITS = 32
    private const val STATE_WORDS = 16
    private const val DOUBLE_ROUNDS = 10
    private const val KEY_AT = 4
    private const val COUNTER_AT = 12
    private const val NONCE_AT = 13

    /** "expand 32-byte k", the first four words of every block. */
    private val SIGMA = intArrayOf(0x61707865, 0x3320646e, 0x79622d32, 0x6b206574)

    // How far each of a quarter round's four steps rotates (RFC 8439, section 2.1).
    private const val ROTATE_FIRST = 16
    private const val ROTATE_SECOND = 12
    private const val ROTATE_THIRD = 8
    private const val ROTATE_FOURTH = 7

    /** The words each quarter round mixes: four columns, then four diagonals. */
    private val QUARTERS = arrayOf(
        intArrayOf(0, 4, 8, 12),
        intArrayOf(1, 5, 9, 13),
        intArrayOf(2, 6, 10, 14),
        intArrayOf(3, 7, 11, 15),
        intArrayOf(0, 5, 10, 15),
        intArrayOf(1, 6, 11, 12),
        intArrayOf(2, 7, 8, 13),
        intArrayOf(3, 4, 9, 14),
    )

    private fun rotl(v: Int, c: Int) = (v shl c) or (v ushr (WORD_BITS - c))

    private fun quarter(s: IntArray, q: IntArray) {
        val (a, b, c) = q
        val d = q.last()
        s[a] += s[b]
        s[d] = rotl(s[d] xor s[a], ROTATE_FIRST)
        s[c] += s[d]
        s[b] = rotl(s[b] xor s[c], ROTATE_SECOND)
        s[a] += s[b]
        s[d] = rotl(s[d] xor s[a], ROTATE_THIRD)
        s[c] += s[d]
        s[b] = rotl(s[b] xor s[c], ROTATE_FOURTH)
    }

    private fun rounds(s: IntArray) = repeat(DOUBLE_ROUNDS) {
        QUARTERS.forEach { q -> quarter(s, q) }
    }

    fun apply(key: ByteArray, nonce: ByteArray, input: ByteArray): ByteArray {
        require(key.size == KEY_BYTES && nonce.size == NONCE_BYTES)
        val k = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
        val n = ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN)
        val state = IntArray(STATE_WORDS)
        SIGMA.copyInto(state)
        for (i in 0 until KEY_BYTES / WORD_BYTES) state[KEY_AT + i] = k.getInt(i * WORD_BYTES)
        state[COUNTER_AT] = 0
        for (i in 0 until NONCE_BYTES / WORD_BYTES) state[NONCE_AT + i] = n.getInt(i * WORD_BYTES)

        val out = ByteArray(input.size)
        val working = IntArray(STATE_WORDS)
        val block = ByteBuffer.allocate(BLOCK_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 0
        while (offset < input.size) {
            state.copyInto(working)
            rounds(working)
            block.clear()
            for (i in 0 until STATE_WORDS) block.putInt(working[i] + state[i])
            val bytes = block.array()
            val count = minOf(BLOCK_BYTES, input.size - offset)
            for (i in 0 until count) {
                out[offset + i] = (input[offset + i].toInt() xor bytes[i].toInt()).toByte()
            }
            offset += count
            state[COUNTER_AT]++
        }
        return out
    }
}

/** NIP-44 version 2 payload encryption. */
internal object Nip44 {
    private val SALT = "nip44-v2".toByteArray()
    private const val MAX_PAYLOAD_CHARS = 2_000_000
    private const val MIN_PAYLOAD_CHARS = 132
    private const val VERSION: Byte = 2
    private const val NONCE_BYTES = 32
    private const val MAC_BYTES = 32
    private const val CHACHA_KEY_BYTES = 32
    private const val CHACHA_NONCE_BYTES = 12
    private const val HKDF_BLOCKS = 3

    /** Messages up to this are padded to it; longer ones to steps that grow with them. */
    private const val MIN_PADDED = 32
    private const val SMALL_STEPS_UP_TO = 256
    private const val STEPS_PER_POWER = 8

    /** Version, nonce, the smallest padded message, and the MAC. */
    private const val MIN_DATA_BYTES = 1 + NONCE_BYTES + 2 + MIN_PADDED + MAC_BYTES

    /** Longer messages carry their length in four bytes after two zero bytes. */
    private const val LONG_FROM = 65_536
    private const val SHORT_PREFIX = 2
    private const val LONG_PREFIX = 6
    private const val SHORT_MASK = 0xffff
    private const val INT_MASK = 0xffffffffL

    fun conversationKey(secret: ByteArray, pubkeyHex: String): ByteArray =
        hmacSha256(SALT, Keys.sharedX(secret, pubkeyHex))

    /** The ChaCha20 key and nonce, and the HMAC key: HKDF-expand to 76 bytes, three blocks. */
    private class MessageKeys(
        val chachaKey: ByteArray,
        val chachaNonce: ByteArray,
        val hmacKey: ByteArray,
    )

    private fun messageKeys(conversationKey: ByteArray, nonce: ByteArray): MessageKeys {
        require(conversationKey.size == Sizes.KEY && nonce.size == NONCE_BYTES)
        var block = ByteArray(0)
        var okm = ByteArray(0)
        for (counter in 1..HKDF_BLOCKS) {
            block = hmacSha256(conversationKey, block, nonce, byteArrayOf(counter.toByte()))
            okm += block
        }
        val nonceEnd = CHACHA_KEY_BYTES + CHACHA_NONCE_BYTES
        return MessageKeys(
            chachaKey = okm.copyOfRange(0, CHACHA_KEY_BYTES),
            chachaNonce = okm.copyOfRange(CHACHA_KEY_BYTES, nonceEnd),
            hmacKey = okm.copyOfRange(nonceEnd, nonceEnd + Sizes.KEY),
        )
    }

    fun paddedLength(unpadded: Long): Long {
        if (unpadded <= MIN_PADDED) return MIN_PADDED.toLong()
        var nextPower = 1L
        while (nextPower < unpadded) nextPower = nextPower shl 1
        val chunk =
            if (nextPower <= SMALL_STEPS_UP_TO) MIN_PADDED.toLong() else nextPower / STEPS_PER_POWER
        return chunk * ((unpadded - 1) / chunk + 1)
    }

    private fun pad(plain: ByteArray): ByteArray {
        require(plain.isNotEmpty()) { "invalid plaintext length" }
        val prefix = if (plain.size >= LONG_FROM) LONG_PREFIX else SHORT_PREFIX
        val out = ByteArray(prefix + paddedLength(plain.size.toLong()).toInt())
        val buffer = ByteBuffer.wrap(out)
        if (prefix == LONG_PREFIX) {
            buffer.putShort(0)
            buffer.putInt(plain.size)
        } else {
            buffer.putShort(plain.size.toShort())
        }
        plain.copyInto(out, prefix)
        return out
    }

    private fun unpad(padded: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(padded)
        val first = buffer.short.toInt() and SHORT_MASK
        val isLong = first == 0
        val length = if (isLong) buffer.int.toLong() and INT_MASK else first.toLong()
        val prefix = if (isLong) LONG_PREFIX else SHORT_PREFIX
        require(!isLong || length >= LONG_FROM) { "invalid padding" }
        require(
            length > 0 &&
                prefix + length <= padded.size &&
                padded.size.toLong() == prefix + paddedLength(length),
        ) { "invalid padding" }
        return padded.copyOfRange(prefix, prefix + length.toInt())
    }

    fun encrypt(
        plaintext: String,
        conversationKey: ByteArray,
        nonce: ByteArray = randomBytes(NONCE_BYTES),
    ): String {
        val keys = messageKeys(conversationKey, nonce)
        val cipher = ChaCha20.apply(keys.chachaKey, keys.chachaNonce, pad(plaintext.toByteArray()))
        val mac = hmacSha256(keys.hmacKey, nonce, cipher)
        return Base64.getEncoder().encodeToString(byteArrayOf(VERSION) + nonce + cipher + mac)
    }

    fun decrypt(payload: String, conversationKey: ByteArray): String {
        require(payload.isNotEmpty() && payload[0] != '#') { "unknown version" }
        require(payload.length in MIN_PAYLOAD_CHARS..MAX_PAYLOAD_CHARS) { "invalid payload size" }
        val data = Base64.getDecoder().decode(payload)
        require(data.size >= MIN_DATA_BYTES) { "invalid data size" }
        require(data[0] == VERSION) { "unknown version ${data[0]}" }
        val nonce = data.copyOfRange(1, 1 + NONCE_BYTES)
        val cipher = data.copyOfRange(1 + NONCE_BYTES, data.size - MAC_BYTES)
        val mac = data.copyOfRange(data.size - MAC_BYTES, data.size)
        val keys = messageKeys(conversationKey, nonce)
        val expected = hmacSha256(keys.hmacKey, nonce, cipher)
        require(MessageDigest.isEqual(expected, mac)) { "invalid MAC" }
        return String(unpad(ChaCha20.apply(keys.chachaKey, keys.chachaNonce, cipher)))
    }
}

/** AES-GCM for NIP-17 kind 15 attachments; the tag sits at the end of the ciphertext. */
internal object FileCipher {
    const val ALGORITHM = "aes-gcm"

    private const val TAG_BITS = 128

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray) =
        javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(
                mode,
                javax.crypto.spec.SecretKeySpec(key, "AES"),
                javax.crypto.spec.GCMParameterSpec(TAG_BITS, nonce),
            )
        }

    fun encrypt(plain: ByteArray, key: ByteArray, nonce: ByteArray): ByteArray =
        cipher(javax.crypto.Cipher.ENCRYPT_MODE, key, nonce).doFinal(plain)

    fun decrypt(data: ByteArray, key: ByteArray, nonce: ByteArray): ByteArray =
        cipher(javax.crypto.Cipher.DECRYPT_MODE, key, nonce).doFinal(data)
}
