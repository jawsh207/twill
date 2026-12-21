package com.android.messaging.nostr.net

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Takes turns between address families, keeping the system's order within each. */
internal fun <T> alternateFamilies(items: List<T>, isFirstFamily: (T) -> Boolean): List<T> {
    val startsWith = items.firstOrNull()?.let(isFirstFamily) ?: return items
    val (lead, follow) = items.partition { isFirstFamily(it) == startsWith }
    return List(maxOf(lead.size, follow.size)) {
        listOfNotNull(lead.getOrNull(it), follow.getOrNull(it))
    }.flatten()
}

/**
 * A minimal RFC 6455 client (from Struthio): text messages, fragmentation, ping and pong. One
 * daemon thread per connection reads; [send] writes from the caller's thread, so call it off the
 * main thread.
 */
internal class WebSocket(
    private val url: String,
    private val onOpen: () -> Unit,
    private val onText: (String) -> Unit,
    private val onClosed: (Throwable?) -> Unit,
    private val idleTimeoutMs: Int = 45_000,
) {
    private val random = SecureRandom()
    private val writeLock = Any()

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var output: OutputStream? = null

    @Volatile
    private var closing = false

    private var closedNotified = false

    fun connect() {
        Thread({ run() }, "ws").apply { isDaemon = true }.start()
    }

    // Anything at all ends this connection's thread, and must reach onClosed, or the pool would
    // wait for a relay that's gone. A malformed address, for one, isn't an IOException.
    @Suppress("TooGenericExceptionCaught")
    private fun run() {
        var failure: Throwable? = null
        try {
            val uri = URI(url)
            val secure = uri.scheme == "wss"
            val host = uri.host ?: throw IOException("no host in $url")
            val port = if (uri.port > 0) {
                uri.port
            } else if (secure) {
                443
            } else {
                80
            }
            val plain = dial(host, port)
            socket = plain
            if (closing) throw IOException("closed")
            plain.soTimeout = CONNECT_TIMEOUT_MS
            val sock = if (secure) upgradeTls(plain, host, port) else plain
            socket = sock
            val input = BufferedInputStream(sock.getInputStream(), BUFFER_BYTES)
            val out = BufferedOutputStream(sock.getOutputStream(), BUFFER_BYTES)
            handshake(uri, host, port, secure, input, out)
            output = out
            sock.soTimeout = idleTimeoutMs
            onOpen()
            readLoop(input)
        } catch (e: Throwable) {
            if (!closing) failure = e
        } finally {
            shutdown()
            synchronized(writeLock) {
                if (closedNotified) return
                closedNotified = true
            }
            onClosed(failure)
        }
    }

    /**
     * Happy Eyeballs (RFC 8305): a host can have an address that doesn't work from this network,
     * often over IPv6, so its addresses race a moment apart and the first to connect wins.
     */
    private fun dial(host: String, port: Int): Socket {
        val addresses = alternateFamilies(InetAddress.getAllByName(host).toList()) {
            it is Inet6Address
        }.take(MAX_DIALS)
        val results = LinkedBlockingQueue<Result<Socket>>()
        val won = AtomicBoolean()
        addresses.forEachIndexed { index, address ->
            Thread({
                Thread.sleep(index * DIAL_STAGGER_MS)
                if (won.get()) return@Thread
                val attempt = Socket()
                try {
                    attempt.tcpNoDelay = true
                    attempt.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
                    if (won.compareAndSet(false, true)) {
                        results.put(Result.success(attempt))
                    } else {
                        attempt.close()
                    }
                } catch (e: IOException) {
                    runCatching { attempt.close() }
                    results.put(Result.failure(e))
                }
            }, "ws-dial").apply { isDaemon = true }.start()
        }
        var failure: Throwable = IOException("no address for $host")
        repeat(addresses.size) {
            val result = results.take()
            result.getOrNull()?.let { connected -> return connected }
            failure = result.exceptionOrNull() ?: failure
        }
        throw failure
    }

    private fun upgradeTls(plain: Socket, host: String, port: Int): Socket {
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val tls = factory.createSocket(plain, host, port, true) as SSLSocket
        tls.sslParameters = tls.sslParameters.apply {
            endpointIdentificationAlgorithm = "HTTPS"
            serverNames = listOf(SNIHostName(host))
        }
        tls.startHandshake()
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, tls.session)) {
            throw IOException("certificate does not match $host")
        }
        return tls
    }

    private fun handshake(
        uri: URI,
        host: String,
        port: Int,
        secure: Boolean,
        input: InputStream,
        out: OutputStream,
    ) {
        val key = Base64.getEncoder().encodeToString(ByteArray(KEY_BYTES).also(random::nextBytes))
        val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") +
            uri.rawQuery?.let { "?$it" }.orEmpty()
        val hostHeader = if (port == (if (secure) 443 else 80)) host else "$host:$port"
        val request = "GET $path HTTP/1.1\r\nHost: $hostHeader\r\n" +
            "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n"
        out.write(request.toByteArray())
        out.flush()

        val status = readLine(input)
        if (status.split(' ').getOrNull(1) != "101") throw IOException("handshake refused: $status")
        var accept: String? = null
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            val name = if (colon > 0) line.substring(0, colon) else ""
            if (name.equals("sec-websocket-accept", ignoreCase = true)) {
                accept = line.substring(colon + 1).trim()
            }
        }
        if (accept != acceptFor(key)) throw IOException("bad accept header")
    }

    private fun readLine(input: InputStream): String {
        val out = ByteArrayOutputStream(64)
        while (true) {
            val b = input.read()
            if (b < 0) throw EOFException()
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
            if (out.size() > MAX_HEADER_LINE) throw IOException("header too long")
        }
        return out.toString("UTF-8")
    }

    private fun readFully(input: InputStream, buffer: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val n = input.read(buffer, offset, length - offset)
            if (n < 0) throw EOFException()
            offset += n
        }
    }

    /** A read that survives idle timeouts by pinging, and gives up after a silent ping. */
    private fun firstByte(input: InputStream): Int {
        var pinged = false
        while (true) {
            try {
                return input.read().also { if (it < 0) throw EOFException() }
            } catch (e: SocketTimeoutException) {
                if (pinged) throw e
                pinged = true
                writeFrame(OP_PING, ByteArray(0))
            }
        }
    }

    /** One frame's header (RFC 6455, section 5.2). */
    private class FrameHeader(
        val isFinal: Boolean,
        val opcode: Int,
        val length: Long,
    )

    private fun readHeader(input: InputStream, scratch: ByteArray): FrameHeader {
        val b0 = firstByte(input)
        readFully(input, scratch, 1)
        val b1 = scratch[0].toInt() and BYTE_MASK
        // Relays never mask what they send, and no extension sets the reserved bits.
        if (b0 and RESERVED_BITS != 0 || b1 and MASKED_BIT != 0) throw IOException("invalid frame")
        var length = (b1 and SHORT_LENGTH_MASK).toLong()
        val extended = when (length) {
            LENGTH_IN_TWO_BYTES.toLong() -> 2
            LENGTH_IN_EIGHT_BYTES.toLong() -> LONG_LENGTH_BYTES
            else -> 0
        }
        if (extended > 0) {
            readFully(input, scratch, extended)
            length = (0 until extended).fold(0L) { acc, i ->
                (acc shl Byte.SIZE_BITS) or (scratch[i].toLong() and BYTE_MASK.toLong())
            }
        }
        if (length < 0 || length > MAX_MESSAGE) throw IOException("message too large")
        return FrameHeader(b0 and FINAL_BIT != 0, b0 and OPCODE_MASK, length)
    }

    private fun readLoop(input: InputStream) {
        val message = ByteArrayOutputStream()
        var isInMessage = false
        val scratch = ByteArray(LONG_LENGTH_BYTES)
        while (true) {
            val header = readHeader(input, scratch)
            val payload = ByteArray(header.length.toInt())
            readFully(input, payload, payload.size)
            when (header.opcode) {
                OP_TEXT, OP_BINARY, OP_CONTINUATION -> {
                    if (header.isFinal && !isInMessage) {
                        if (header.opcode == OP_TEXT) onText(String(payload))
                    } else {
                        if (message.size() + payload.size > MAX_MESSAGE) {
                            throw IOException("message too large")
                        }
                        message.write(payload)
                        isInMessage = !header.isFinal
                        if (header.isFinal) {
                            onText(message.toString("UTF-8"))
                            message.reset()
                        }
                    }
                }

                OP_PING -> writeFrame(OP_PONG, payload)

                OP_PONG -> Unit

                OP_CLOSE -> {
                    closing = true
                    runCatching { writeFrame(OP_CLOSE, ByteArray(0)) }
                    return
                }

                else -> throw IOException("unknown opcode ${header.opcode}")
            }
        }
    }

    /** Sends a text message; false when the socket is not open. */
    fun send(text: String): Boolean = try {
        writeFrame(OP_TEXT, text.toByteArray())
        true
    } catch (_: IOException) {
        false
    }

    private fun writeFrame(opcode: Int, payload: ByteArray) {
        synchronized(writeLock) {
            val out = output ?: throw IOException("not connected")
            val head = ByteArray(MAX_HEADER_BYTES)
            var n = 0
            head[n++] = (FINAL_BIT or opcode).toByte()
            // Everything a client sends is masked (RFC 6455, section 5.3).
            val lengthBytes = when {
                payload.size < LENGTH_IN_TWO_BYTES -> {
                    head[n++] = (MASKED_BIT or payload.size).toByte()
                    0
                }

                payload.size <= MAX_TWO_BYTE_LENGTH -> {
                    head[n++] = (MASKED_BIT or LENGTH_IN_TWO_BYTES).toByte()
                    2
                }

                else -> {
                    head[n++] = (MASKED_BIT or LENGTH_IN_EIGHT_BYTES).toByte()
                    LONG_LENGTH_BYTES
                }
            }
            for (i in lengthBytes - 1 downTo 0) {
                head[n++] = (payload.size.toLong() ushr (i * Byte.SIZE_BITS)).toByte()
            }
            val mask = ByteArray(MASK_BYTES).also(random::nextBytes)
            mask.copyInto(head, n)
            n += MASK_BYTES
            val masked = ByteArray(payload.size) {
                (payload[it].toInt() xor mask[it % MASK_BYTES].toInt()).toByte()
            }
            out.write(head, 0, n)
            out.write(masked)
            out.flush()
        }
    }

    /** Starts a clean close; [onClosed] follows from the reader thread. */
    fun close() {
        closing = true
        runCatching { writeFrame(OP_CLOSE, ByteArray(0)) }
        shutdown()
    }

    private fun shutdown() {
        output = null
        runCatching { socket?.close() }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val DIAL_STAGGER_MS = 250L
        private const val MAX_DIALS = 4
        private const val MAX_MESSAGE = 4 * 1024 * 1024L
        private const val OP_CONTINUATION = 0
        private const val OP_TEXT = 1
        private const val OP_BINARY = 2
        private const val OP_CLOSE = 8
        private const val OP_PING = 9
        private const val OP_PONG = 10
        private const val FINAL_BIT = 0x80
        private const val RESERVED_BITS = 0x70
        private const val OPCODE_MASK = 0x0f
        private const val MASKED_BIT = 0x80
        private const val SHORT_LENGTH_MASK = 0x7f
        private const val BYTE_MASK = 0xff

        /** A length of 126 means two more bytes hold it; 127, eight more. */
        private const val LENGTH_IN_TWO_BYTES = 126
        private const val LENGTH_IN_EIGHT_BYTES = 127
        private const val MAX_TWO_BYTE_LENGTH = 0xffff
        private const val LONG_LENGTH_BYTES = 8
        private const val MASK_BYTES = 4
        private const val MAX_HEADER_BYTES = 2 + LONG_LENGTH_BYTES + MASK_BYTES
        private const val MAX_HEADER_LINE = 8_192
        private const val KEY_BYTES = 16
        private const val BUFFER_BYTES = 16 * 1024

        fun acceptFor(key: String): String = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
        )
    }
}
