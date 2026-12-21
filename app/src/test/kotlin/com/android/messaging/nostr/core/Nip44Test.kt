package com.android.messaging.nostr.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** NIP-44 against the vectors the spec points to (github.com/paulmillr/nip44, public domain). */
@RunWith(RobolectricTestRunner::class)
internal class Nip44Test {
    private val vectors = JSONObject(
        javaClass.classLoader!!.getResource("nostr/nip44.vectors.json")!!.readText(),
    ).getJSONObject("v2")

    private fun cases(group: String, name: String): List<JSONObject> {
        val list = vectors.getJSONObject(group).getJSONArray(name)
        return List(list.length()) { list.getJSONObject(it) }.also { check(it.isNotEmpty()) }
    }

    @Test
    fun conversationKeys() = cases("valid", "get_conversation_key").forEach {
        val key = Nip44.conversationKey(Hex.decode(it.getString("sec1")), it.getString("pub2"))
        assertEquals(it.getString("conversation_key"), Hex.encode(key))
    }

    @Test
    fun invalidKeysAreRefused() = cases("invalid", "get_conversation_key").forEach {
        assertThrows(it.optString("note"), Exception::class.java) {
            val secret = Hex.decode(it.getString("sec1"))
            require(Keys.isValidSecret(secret))
            Nip44.conversationKey(secret, it.getString("pub2"))
        }
    }

    @Test
    fun encryptAndDecrypt() = cases("valid", "encrypt_decrypt").forEach {
        val key = Hex.decode(it.getString("conversation_key"))
        val payload = it.getString("payload")
        val nonce = Hex.decode(it.getString("nonce"))
        assertEquals(payload, Nip44.encrypt(it.getString("plaintext"), key, nonce))
        assertEquals(it.getString("plaintext"), Nip44.decrypt(payload, key))
    }

    @Test
    fun brokenPayloadsAreRefused() = cases("invalid", "decrypt").forEach {
        assertThrows(it.optString("note"), Exception::class.java) {
            Nip44.decrypt(it.getString("payload"), Hex.decode(it.getString("conversation_key")))
        }
    }

    @Test
    fun paddedLengths() {
        val pairs = vectors.getJSONObject("valid").getJSONArray("calc_padded_len")
        for (i in 0 until pairs.length()) {
            val pair = pairs.getJSONArray(i)
            assertEquals(pair.getLong(1), Nip44.paddedLength(pair.getLong(0)))
        }
    }
}
