package com.android.messaging.nostr

import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.parseTags
import com.android.messaging.nostr.core.value
import com.android.messaging.nostr.core.values
import com.android.messaging.nostr.net.WebSocket
import java.io.DataInputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject

/**
 * A small relay on this computer, for testing against relays that behave badly on purpose: it
 * can cap answers, demand sign-in (NIP-42), refuse or ignore posts, and drop connections.
 */
internal class FakeRelay(
    /** Most events in one answer, whatever was asked for. */
    private val cap: Int = Int.MAX_VALUE,
    /** Requests and posts need a NIP-42 sign-in first. */
    @Volatile var needsAuth: Boolean = false,
    /** Says when an answer is complete (NIP-67). */
    private val hints: Boolean = false,
) {
    /** What a post is answered with: null takes it, "" says nothing, anything else refuses it. */
    @Volatile
    var refusal: String? = null

    /** Closes the connection instead of answering this many requests. */
    val dropRequests = AtomicInteger()

    val events: MutableList<Event> = CopyOnWriteArrayList()
    val requests: MutableList<JSONObject> = Collections.synchronizedList(ArrayList())
    val connections = AtomicInteger()
    private val server = ServerSocket(0)
    private val clients = CopyOnWriteArrayList<Client>()
    val url = "ws://127.0.0.1:${server.localPort}"

    init {
        Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                connections.incrementAndGet()
                Thread { runCatching { Client(socket).serve() } }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    /** Stores [event] and sends it to everyone listening for it. */
    fun add(event: Event) {
        if (events.any { it.id == event.id }) return
        events += event
        clients.forEach { it.deliver(event) }
    }

    /** Cuts every connection, as a network change does. */
    fun dropAll() = clients.forEach { it.close() }

    fun close() {
        server.close()
        dropAll()
    }

    private fun matches(filter: JSONObject, event: Event): Boolean {
        fun list(name: String) = filter.opt(name) as? JSONArray
        fun JSONArray.has(value: Any) = (0 until length()).any { optString(it) == "$value" }
        val people = list("#p")
        return list("kinds")?.has(event.kind) != false &&
            list("ids")?.has(event.id) != false &&
            list("authors")?.has(event.pubkey) != false &&
            (people == null || event.tags.values("p").any { people.has(it) }) &&
            event.createdAt >= (filter.opt("since") as? Number ?: 0).toLong() &&
            event.createdAt <= (filter.opt("until") as? Number ?: Long.MAX_VALUE).toLong()
    }

    private inner class Client(
        private val socket: Socket,
    ) {
        private val out: OutputStream = socket.getOutputStream()
        private val subs = Collections.synchronizedMap(HashMap<String, JSONObject>())
        private var signedIn = false

        fun close() = runCatching { socket.close() }

        fun deliver(event: Event) {
            val ids = synchronized(subs) { subs.filterValues { matches(it, event) }.keys.toList() }
            ids.forEach { send("""["EVENT","$it",${event.toJson()}]""") }
        }

        fun serve() = socket.use {
            val input = DataInputStream(socket.getInputStream())
            val headers = StringBuilder()
            while (!headers.endsWith("\r\n\r\n")) headers.append(input.readByte().toInt().toChar())
            val key = headers.lines().first { it.startsWith("Sec-WebSocket-Key") }
                .substringAfter(": ").trim()
            out.write(
                (
                    "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n" +
                        "Connection: Upgrade\r\n" +
                        "Sec-WebSocket-Accept: ${WebSocket.acceptFor(key)}\r\n\r\n"
                    ).toByteArray(),
            )
            clients += this
            if (needsAuth) send("""["AUTH","$CHALLENGE"]""")
            try {
                while (true) answer(JSONArray(readText(input) ?: break))
            } finally {
                clients -= this
            }
        }

        private fun answer(message: JSONArray) {
            val locked = needsAuth && !signedIn
            when (message.getString(0)) {
                "REQ" -> {
                    val id = message.getString(1)
                    val filter = message.optJSONObject(2)!!
                    requests += filter
                    when {
                        dropRequests.getAndUpdate { maxOf(0, it - 1) } > 0 -> close()
                        locked -> send("""["CLOSED","$id","auth-required: sign in first"]""")
                        else -> stored(id, filter)
                    }
                }
                "EVENT" -> post(message, locked)
                "AUTH" -> {
                    val auth = message.optJSONObject(1)!!
                    signedIn = parseTags(auth.getJSONArray("tags")).value("challenge") == CHALLENGE
                    send("""["OK","${auth.getString("id")}",$signedIn,""]""")
                }
                "CLOSE" -> subs.remove(message.getString(1))
            }
        }

        private fun stored(id: String, filter: JSONObject) {
            val all = events.filter { matches(filter, it) }.sortedByDescending { it.createdAt }
            val limit = (filter.opt("limit") as? Number)?.toInt() ?: Int.MAX_VALUE
            val some = all.take(minOf(limit, cap))
            subs[id] = filter
            some.forEach { send("""["EVENT","$id",${it.toJson()}]""") }
            val isWhole = hints && some.size == all.size
            send(if (isWhole) """["EOSE","$id",["finish"]]""" else """["EOSE","$id"]""")
        }

        private fun post(message: JSONArray, locked: Boolean) {
            val event = Event.parse(message.optJSONObject(1)!!)!!
            val reason = if (locked) "auth-required: sign in first" else refusal
            when (reason) {
                "" -> Unit
                null -> {
                    add(event)
                    send("""["OK","${event.id}",true,""]""")
                }
                else -> send("""["OK","${event.id}",false,"$reason"]""")
            }
        }

        private fun readText(input: DataInputStream): String? {
            val opcode = input.readUnsignedByte() and 0x0f
            val short = input.readUnsignedByte() and 0x7f
            val length = when (short) {
                126 -> input.readUnsignedShort()
                127 -> input.readLong().toInt()
                else -> short
            }
            val mask = ByteArray(4).also(input::readFully)
            val data = ByteArray(length).also(input::readFully)
            for (i in data.indices) data[i] = (data[i].toInt() xor mask[i and 3].toInt()).toByte()
            return if (opcode == 8) null else String(data)
        }

        private fun send(text: String) {
            val data = text.toByteArray()
            runCatching {
                synchronized(out) {
                    out.write(0x81)
                    when {
                        data.size < 126 -> out.write(data.size)
                        data.size < 65_536 -> {
                            out.write(126)
                            out.write(data.size ushr 8)
                            out.write(data.size)
                        }
                        else -> {
                            out.write(127)
                            repeat(4) { out.write(0) }
                            for (shift in intArrayOf(24, 16, 8, 0)) out.write(data.size ushr shift)
                        }
                    }
                    out.write(data)
                    out.flush()
                }
            }
        }
    }

    private companion object {
        const val CHALLENGE = "prove-it"
    }
}
