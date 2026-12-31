package com.tvremote.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/**
 * TLS to the TV with this phone's client certificate; sends and receives varint-length-prefixed
 * messages. Accepts the TV's self-signed certificate. Callbacks arrive through [poster].
 */
class FramedTlsConnection(
    private val host: String,
    private val port: Int,
    private val identity: ClientIdentity,
    private val poster: Poster,
) {
    interface Listener {
        fun onReady(serverCertificate: X509Certificate?)
        fun onMessage(message: ByteArray)
        /** reason null = closed normally; handshakeFailed = the TLS handshake itself failed. */
        fun onClosed(reason: String?, handshakeFailed: Boolean)
    }

    @Volatile var listener: Listener? = null

    private val closed = AtomicBoolean(false)
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "tv-write-$port").apply { isDaemon = true } }
    @Volatile private var socket: SSLSocket? = null
    @Volatile private var raw: Socket? = null
    @Volatile private var serverCertificate: X509Certificate? = null

    fun start() {
        Thread({ run() }, "tv-read-$port").apply { isDaemon = true }.start()
    }

    private fun run() {
        var handshakeDone = false
        try {
            val plain = Socket()
            raw = plain
            if (closed.get()) { closeInBackground(plain); return }
            plain.connect(InetSocketAddress(host, port), 6000)
            val context = identity.sslContext { serverCertificate = it }
            val ssl = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
            socket = ssl
            ssl.soTimeout = 0
            ssl.startHandshake()
            handshakeDone = true
            val cert = serverCertificate ?: (ssl.session.peerCertificates.firstOrNull() as? X509Certificate)
            post { it.onReady(cert) }

            val input = ssl.inputStream
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (!closed.get()) {
                val read = input.read(chunk)
                if (read < 0) { close(null, false); return }
                buffer.write(chunk, 0, read)
                var data = buffer.toByteArray()
                var offset = 0
                while (true) {
                    val (length, size) = Proto.readVarint(data, offset) ?: break
                    val start = offset + size
                    val end = start + length.toInt()
                    if (end > data.size) break
                    val message = data.copyOfRange(start, end)
                    offset = end
                    post { it.onMessage(message) }
                }
                if (offset > 0) {
                    buffer.reset()
                    buffer.write(data, offset, data.size - offset)
                }
            }
        } catch (e: SocketTimeoutException) {
            close("TV is off or not reachable", false)
        } catch (e: ConnectException) {
            close("TV is off or not reachable", false)
        } catch (e: NoRouteToHostException) {
            close("TV is off or not reachable", false)
        } catch (e: SSLException) {
            close(e.message ?: "Secure connection failed", !handshakeDone)
        } catch (e: IOException) {
            close(if (closed.get()) null else e.message ?: "Connection lost", false)
        } catch (e: Exception) {
            close(e.message ?: e.toString(), false)
        }
    }

    fun send(message: ByteArray) {
        val frame = Proto.varint(message.size.toLong()) + message
        if (closed.get()) return
        writer.execute {
            val s = socket ?: return@execute
            try {
                s.outputStream.write(frame)
                s.outputStream.flush()
            } catch (e: IOException) {
                close(e.message ?: "Write failed", false)
            }
        }
    }

    private fun post(block: (Listener) -> Unit) {
        poster.post { if (!closed.get()) listener?.let(block) }
    }

    private fun close(reason: String?, handshakeFailed: Boolean) {
        if (!closed.compareAndSet(false, true)) return
        closeInBackground(socket ?: raw)
        writer.shutdown()
        val l = listener
        poster.post { l?.onClosed(reason, handshakeFailed) }
    }

    /** Closes without telling the listener. */
    fun dispose() {
        listener = null
        if (!closed.compareAndSet(false, true)) return
        closeInBackground(socket ?: raw)
        writer.shutdown()
    }
}
