package com.android.messaging.nostr.core

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/* Nostr events, filters and signers (NIP-01), from Struthio. */

/** Nostr event kinds Twill reads or writes, by what they are. */
internal object Kind {
    const val METADATA = 0
    const val NOTE = 1
    const val FOLLOWS = 3
    const val LEGACY_DM = 4
    const val DELETION = 5
    const val REPOST = 6
    const val REACTION = 7
    const val SEAL = 13
    const val DM = 14
    const val FILE_DM = 15
    const val GIFT_WRAP = 1059
    const val ZAP_REQUEST = 9734
    const val ZAP_RECEIPT = 9735
    const val MUTES = 10000
    const val RELAYS = 10002
    const val DM_RELAYS = 10050
    const val NWC_INFO = 13194
    const val AUTH = 22242
    const val NWC_REQUEST = 23194
    const val NWC_RESPONSE = 23195
    const val BLOSSOM_AUTH = 24242
}

internal typealias Tags = List<List<String>>

/** The first tag called [name] that has a value, e.g. `["p", <pubkey>]`. */
internal fun Tags.first(name: String): List<String>? = firstOrNull { it.size >= 2 && it[0] == name }

/** The value of the first tag called [name]. */
internal fun Tags.value(name: String): String? = first(name)?.get(1)

/** The values of every tag called [name], e.g. all relays in a relay list. */
internal fun Tags.values(name: String): List<String> =
    filter { it.size >= 2 && it[0] == name }.map { it[1] }

/** JSON string escaping exactly as NIP-01 prescribes for event ids. */
private fun StringBuilder.jsonString(value: String) {
    append('"')
    for (c in value) {
        when (c) {
            '\n' -> append("\\n")
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            else -> if (c < ' ') append("\\u%04x".format(Locale.ROOT, c.code)) else append(c)
        }
    }
    append('"')
}

/** Writes [tags] as a JSON array of arrays, exactly as NIP-01 hashes them. */
private fun StringBuilder.jsonTags(tags: Tags) {
    append('[')
    tags.forEachIndexed { i, tag ->
        if (i > 0) append(',')
        append('[')
        tag.forEachIndexed { j, v ->
            if (j > 0) append(',')
            jsonString(v)
        }
        append(']')
    }
    append(']')
}

/** [value] as a JSON string literal, escaped the way NIP-01 requires. */
internal fun quoteJson(value: String) = StringBuilder().apply { jsonString(value) }.toString()

/** Reads an event's tags from JSON, skipping anything that isn't a list of strings. */
internal fun parseTags(array: JSONArray?): Tags {
    if (array == null) return emptyList()
    return List(array.length()) { i ->
        val tag = array.optJSONArray(i)
        if (tag == null) emptyList() else List(tag.length()) { j -> tag.optString(j) }
    }
}

/** An event's id: the SHA-256 of its fields serialised as NIP-01 specifies. */
internal fun computeEventId(
    pubkey: String,
    createdAt: Long,
    kind: Int,
    tags: Tags,
    content: String,
): String {
    val json = StringBuilder(content.length + 128).apply {
        append("[0,")
        jsonString(pubkey)
        append(',').append(createdAt).append(',').append(kind).append(',')
        jsonTags(tags)
        append(',')
        jsonString(content)
        append(']')
    }
    return Hex.encode(sha256(json.toString().toByteArray()))
}

/** An event template: not yet signed. The id is what a rumor carries too. */
internal class Draft(
    val pubkey: String,
    val createdAt: Long,
    val kind: Int,
    val tags: Tags,
    val content: String,
) {
    val id: String by lazy { computeEventId(pubkey, createdAt, kind, tags, content) }

    fun toJson(): String = StringBuilder(content.length + JSON_OVERHEAD).apply {
        append("{\"id\":\"").append(id).append("\",\"pubkey\":\"").append(pubkey)
        append("\",\"created_at\":").append(createdAt)
        append(",\"kind\":").append(kind).append(",\"tags\":")
        jsonTags(tags)
        append(",\"content\":")
        jsonString(content)
        append('}')
    }.toString()
}

/**
 * A signed Nostr event, as relays send and receive it. [isValid] checks that the id
 * matches the content and the signature matches the author.
 */
internal class Event(
    val id: String,
    val pubkey: String,
    val createdAt: Long,
    val kind: Int,
    val tags: Tags,
    val content: String,
    val sig: String,
) {
    fun toJson(): String = StringBuilder(content.length + JSON_OVERHEAD + SIGNED_OVERHEAD).apply {
        append("{\"id\":\"").append(id).append("\",\"pubkey\":\"").append(pubkey)
        append("\",\"created_at\":").append(createdAt)
        append(",\"kind\":").append(kind).append(",\"tags\":")
        jsonTags(tags)
        append(",\"content\":")
        jsonString(content)
        append(",\"sig\":\"").append(sig).append("\"}")
    }.toString()

    fun hasValidId() = computeEventId(pubkey, createdAt, kind, tags, content) == id

    fun hasValidSignature() = try {
        Keys.verify(Hex.decode(sig), Hex.decode(id), Hex.decode(pubkey))
    } catch (_: Exception) {
        false
    }

    fun isValid() = hasValidId() && hasValidSignature()

    companion object {
        fun parse(o: JSONObject): Event? = try {
            val id = o.getString("id")
            val pubkey = o.getString("pubkey")
            val sig = o.getString("sig")
            if (Hex.isKey(id) && Hex.isKey(pubkey) && sig.length == Sizes.SIGNATURE_HEX) {
                Event(
                    id = id,
                    pubkey = pubkey,
                    createdAt = o.getLong("created_at"),
                    kind = o.getInt("kind"),
                    tags = parseTags(o.getJSONArray("tags")),
                    content = o.getString("content"),
                    sig = sig,
                )
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }

        fun parse(json: String): Event? = try {
            parse(JSONObject(json))
        } catch (_: Exception) {
            null
        }

        /** An unsigned event (a NIP-59 rumor). */
        fun parseRumor(json: String): Draft? = try {
            val o = JSONObject(json)
            Draft(
                pubkey = o.getString("pubkey"),
                createdAt = o.getLong("created_at"),
                kind = o.getInt("kind"),
                tags = parseTags(o.getJSONArray("tags")),
                content = o.getString("content"),
            )
        } catch (_: Exception) {
            null
        }
    }
}

internal const val MILLIS_PER_SECOND = 1_000L

/** The current time in seconds, as Nostr timestamps are. */
internal fun nowSeconds() = System.currentTimeMillis() / MILLIS_PER_SECOND

/** Room in an event's JSON for its fields and a few tags, beyond its content. */
private const val JSON_OVERHEAD = 256

/** And for a signed event's signature. */
private const val SIGNED_OVERHEAD = 144

/**
 * A NIP-01 subscription filter: which events to ask relays for (by author, kind, tag,
 * time range or search words).
 */
internal class Filter(
    val ids: Collection<String>? = null,
    val authors: Collection<String>? = null,
    val kinds: Collection<Int>? = null,
    val tags: Map<String, Collection<String>> = emptyMap(),
    val since: Long? = null,
    val until: Long? = null,
    val limit: Int? = null,
    val search: String? = null,
) {
    fun toJson(): String = StringBuilder("{").apply {
        var first = true
        fun key(name: String) {
            if (!first) append(',')
            first = false
            jsonString(name)
            append(':')
        }
        fun strings(name: String, values: Collection<String>) {
            key(name)
            append('[')
            values.forEachIndexed { i, v ->
                if (i > 0) append(',')
                jsonString(v)
            }
            append(']')
        }
        ids?.let { strings("ids", it) }
        authors?.let { strings("authors", it) }
        kinds?.let {
            key("kinds")
            append(it.joinToString(",", "[", "]"))
        }
        tags.forEach { (name, values) -> strings("#$name", values) }
        since?.let {
            key("since")
            append(it)
        }
        until?.let {
            key("until")
            append(it)
        }
        limit?.let {
            key("limit")
            append(it)
        }
        search?.let {
            key("search")
            jsonString(it)
        }
        append('}')
    }.toString()
}

/** Signs and encrypts on behalf of the user: with a local key or an external NIP-55 signer. */
internal interface Signer {
    val pubkey: String

    /** [background] means no prompt may be shown; a signer that needs one throws instead. */
    suspend fun sign(draft: Draft, background: Boolean = false): Event

    suspend fun nip44Encrypt(plaintext: String, peer: String): String

    /** [background] means no prompt may be shown; a signer that needs one throws instead. */
    suspend fun nip44Decrypt(payload: String, peer: String, background: Boolean = true): String
}

/**
 * Signs and encrypts with a private key held by Twill itself (the user's own key, or a
 * throwaway key for gift wraps). The other kind of signer is an app like Amber.
 */
internal class LocalSigner(
    private val secret: ByteArray,
) : Signer {
    override val pubkey: String = Keys.publicKey(secret)
    private val conversations = HashMap<String, ByteArray>()

    private fun conversation(peer: String): ByteArray = synchronized(conversations) {
        conversations.getOrPut(peer) { Nip44.conversationKey(secret, peer) }
    }

    fun signNow(draft: Draft): Event {
        require(draft.pubkey == pubkey)
        val sig = Hex.encode(Keys.sign(Hex.decode(draft.id), secret))
        return Event(
            draft.id,
            draft.pubkey,
            draft.createdAt,
            draft.kind,
            draft.tags,
            draft.content,
            sig
        )
    }

    override suspend fun sign(draft: Draft, background: Boolean) = signNow(draft)

    override suspend fun nip44Encrypt(plaintext: String, peer: String) =
        Nip44.encrypt(plaintext, conversation(peer))

    override suspend fun nip44Decrypt(payload: String, peer: String, background: Boolean) =
        Nip44.decrypt(payload, conversation(peer))
}

private const val RELAY_SCHEME = "wss://"

/** The shortest host name with a dot, such as "a.b". */
private const val MIN_HOST_LENGTH = 3

/** A relay address as Twill keeps it: lowercase wss://, no trailing slash. Null if invalid. */
internal fun normalizeRelay(url: String): String? {
    val u = url.trim().trimEnd('/').lowercase()
    if (!u.startsWith(RELAY_SCHEME) || u.length < RELAY_SCHEME.length + MIN_HOST_LENGTH) return null
    if (u.any { it.isWhitespace() }) return null
    return u
}
