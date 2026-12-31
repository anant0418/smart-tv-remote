package com.tvremote.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * A small WebSocket client for LG TVs (ws:// and wss://, text messages). Accepts the TV's
 * self-signed certificate. Callbacks arrive through [poster].
 */
class WebSocket(private val uri: URI, private val poster: Poster, private val connectTimeoutMs: Int = 6000) {
    interface Listener {
        fun onOpen() {}
        fun onText(text: String) {}
        /** reason null = closed normally. */
        fun onClosed(reason: String?) {}
    }

    @Volatile var listener: Listener? = null

    private val closed = AtomicBoolean(false)
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "ws-write").apply { isDaemon = true } }
    private val random = SecureRandom()
    @Volatile private var socket: Socket? = null

    fun start() {
        Thread({ run() }, "ws-read").apply { isDaemon = true }.start()
    }

    private fun run() {
        try {
            val secure = uri.scheme.equals("wss", ignoreCase = true)
            val host = uri.host ?: throw IOException("No host in $uri")
            val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
            val plain = Socket()
            socket = plain
            plain.connect(InetSocketAddress(host, port), connectTimeoutMs)
            val s: Socket = if (secure) {
                val context = SSLContext.getInstance("TLS")
                context.init(null, arrayOf(TrustAll), random)
                (context.socketFactory.createSocket(plain, host, port, true) as SSLSocket).also { it.startHandshake() }
            } else plain
            socket = s
            if (closed.get()) { s.close(); return }

            val key = Base64.getEncoder().encodeToString(ByteArray(16).also { random.nextBytes(it) })
            val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            val request = "GET $path HTTP/1.1\r\nHost: $host:$port\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n"
            s.soTimeout = connectTimeoutMs
            s.getOutputStream().apply { write(request.toByteArray(Charsets.US_ASCII)); flush() }
            val input = s.getInputStream()
            val status = readHeaders(input)
            if (!status.contains(" 101")) throw IOException("The TV refused the WebSocket ($status)")
            s.soTimeout = 0
            post { it.onOpen() }
            readFrames(input)
        } catch (e: SocketTimeoutException) {
            close("TV is off or not reachable (timed out)")
        } catch (e: Exception) {
            close(if (closed.get()) null else (e.message ?: e.toString()))
        }
    }

    private fun readHeaders(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("The TV closed the connection during the handshake")
            bytes.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
            if (bytes.size() > 16384) throw IOException("Handshake too long")
        }
        return bytes.toString(Charsets.ISO_8859_1.name()).lineSequence().first()
    }

    private fun readFrames(input: InputStream) {
        val message = ByteArrayOutputStream()
        while (!closed.get()) {
            val b0 = input.read()
            val b1 = input.read()
            if (b0 < 0 || b1 < 0) { close("The TV closed the connection"); return }
            val fin = b0 and 0x80 != 0
            val opcode = b0 and 0x0F
            var length = (b1 and 0x7F).toLong()
            if (length == 126L) length = ((readByte(input) shl 8) or readByte(input)).toLong()
            else if (length == 127L) { length = 0; repeat(8) { length = (length shl 8) or readByte(input).toLong() } }
            val mask = if (b1 and 0x80 != 0) ByteArray(4) { readByte(input).toByte() } else null
            if (length > 16L * 1024 * 1024) throw IOException("Message too large")
            val payload = readFully(input, length.toInt())
            if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (opcode) {
                0x0, 0x1, 0x2 -> {
                    message.write(payload)
                    if (fin) {
                        val text = message.toString(Charsets.UTF_8.name())
                        message.reset()
                        post { it.onText(text) }
                    }
                }
                0x8 -> { close("The TV closed the connection"); return }
                0x9 -> sendFrame(0xA, payload)
                else -> {}
            }
        }
    }

    private fun readByte(input: InputStream): Int {
        val b = input.read()
        if (b < 0) throw IOException("The TV closed the connection")
        return b
    }

    private fun readFully(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = input.read(out, read, n - read)
            if (r < 0) throw IOException("The TV closed the connection")
            read += r
        }
        return out
    }

    fun send(text: String) = sendFrame(0x1, text.toByteArray(Charsets.UTF_8))

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        if (closed.get()) return
        writer.execute {
            val s = socket ?: return@execute
            try {
                val frame = ByteArrayOutputStream()
                frame.write(0x80 or opcode)
                val n = payload.size
                when {
                    n < 126 -> frame.write(0x80 or n)
                    n < 65536 -> { frame.write(0x80 or 126); frame.write(n shr 8); frame.write(n and 0xFF) }
                    else -> { frame.write(0x80 or 127); for (i in 7 downTo 0) frame.write(((n.toLong() shr (8 * i)) and 0xFF).toInt()) }
                }
                val mask = ByteArray(4).also { random.nextBytes(it) }
                frame.write(mask)
                frame.write(ByteArray(n) { (payload[it].toInt() xor mask[it % 4].toInt()).toByte() })
                s.getOutputStream().apply { write(frame.toByteArray()); flush() }
            } catch (e: IOException) {
                close(e.message ?: "Write failed")
            }
        }
    }

    private fun post(block: (Listener) -> Unit) {
        poster.post { if (!closed.get()) listener?.let(block) }
    }

    private fun close(reason: String?) {
        if (!closed.compareAndSet(false, true)) return
        try { socket?.close() } catch (_: IOException) {}
        writer.shutdown()
        val l = listener
        poster.post { l?.onClosed(reason) }
    }

    /** Closes without telling the listener. */
    fun dispose() {
        listener = null
        if (!closed.compareAndSet(false, true)) return
        try { socket?.close() } catch (_: IOException) {}
        writer.shutdown()
    }

    private object TrustAll : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
