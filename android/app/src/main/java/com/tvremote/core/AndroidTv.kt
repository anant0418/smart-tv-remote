package com.tvremote.core

import java.security.MessageDigest
import java.security.cert.X509Certificate
import kotlin.math.abs
import kotlin.math.roundToInt

enum class PairingPhase { Connecting, WaitingForCode, Verifying, Paired, Failed }

/**
 * Pairs this phone with an Android TV on port 6467. The TV shows a 6-character hex code; the
 * person types it here. Use from the main thread; callbacks arrive there.
 */
class AndroidTvPairing(
    private val host: String,
    private val identity: ClientIdentity,
    private val poster: Poster,
    private val clientName: String = "Android TV Remote",
    private val onPhase: (PairingPhase, String?) -> Unit,
) {
    companion object {
        const val PORT = 6467

        /** SHA-256 over both RSA keys and code[2..5]; its first byte must equal code[0..1]. Null when it can't be the code. */
        fun secret(code: String, client: Pair<ByteArray, ByteArray>, server: Pair<ByteArray, ByteArray>): ByteArray? {
            val c = code.trim().uppercase()
            if (c.length != 6 || c.any { it !in "0123456789ABCDEF" }) return null
            val bytes = ByteArray(3) { c.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            val sha = MessageDigest.getInstance("SHA-256")
            sha.update(client.first); sha.update(client.second)
            sha.update(server.first); sha.update(server.second)
            sha.update(bytes, 1, 2)
            val digest = sha.digest()
            return if (digest[0] == bytes[0]) digest else null
        }
    }

    var phase = PairingPhase.Connecting
        private set

    private var connection: FramedTlsConnection? = null
    private var serverKey: Pair<ByteArray, ByteArray>? = null

    fun start() {
        val c = FramedTlsConnection(host, PORT, identity, poster)
        c.listener = object : FramedTlsConnection.Listener {
            override fun onReady(serverCertificate: X509Certificate?) {
                if (c !== connection) return
                val key = serverCertificate?.let { ClientIdentity.publicKeyOf(it) }
                if (key == null) { fail("Couldn't read the TV's certificate."); return }
                serverKey = key
                send { message(10) { string(1, "atvremote"); string(2, clientName) } }
            }
            override fun onMessage(message: ByteArray) { if (c === connection) received(message) }
            override fun onClosed(reason: String?, handshakeFailed: Boolean) {
                if (c !== connection || phase == PairingPhase.Paired) return
                fail(if (reason == null) "The TV closed the pairing connection." else "Couldn't reach the TV: $reason")
            }
        }
        connection = c
        setPhase(PairingPhase.Connecting)
        c.start()
    }

    fun cancel() {
        connection?.dispose()
        connection = null
    }

    /** False (and nothing sent) when the code can't be the one on screen. */
    fun submit(code: String): Boolean {
        val server = serverKey ?: return false
        if (phase != PairingPhase.WaitingForCode) return false
        val secret = secret(code, identity.modulus to identity.exponent, server) ?: return false
        setPhase(PairingPhase.Verifying)
        send { message(40) { bytes(1, secret) } }
        return true
    }

    private fun received(data: ByteArray) {
        val message = ProtoMessage.parse(data) ?: return
        val status = message.uint(2) ?: 200
        if (status != 200L) {
            fail(if (phase == PairingPhase.Verifying) "The TV didn't accept that code. Start again to get a new one."
                 else "The TV stopped pairing (status $status).")
            return
        }
        when {
            message.has(11) -> send { message(20) { message(1) { uint(1, 3); uint(2, 6) }; uint(3, 1) } }
            message.has(20) -> send { message(30) { message(1) { uint(1, 3); uint(2, 6) }; uint(2, 1) } }
            message.has(31) -> setPhase(PairingPhase.WaitingForCode)
            message.has(41) -> { cancel(); setPhase(PairingPhase.Paired) }
        }
    }

    private fun send(build: ProtoWriter.() -> Unit) {
        connection?.send(Proto.message { uint(1, 2); uint(2, 200); build() })
    }

    private fun fail(text: String) {
        cancel()
        setPhase(PairingPhase.Failed, text)
    }

    private fun setPhase(p: PairingPhase, text: String? = null) {
        phase = p
        onPhase(p, text)
    }
}

/** Remote control of a paired Android TV / Google TV on port 6466. Main thread only. */
class AndroidTvSession(
    private val host: String,
    private val identity: ClientIdentity,
    private val scheduler: Scheduler,
) : TvSession {
    companion object {
        const val PORT = 6466
        /** Reason used when the TV hangs up straight after the handshake (it may not know this phone). */
        const val CLOSED_EARLY = "The TV closed the connection straight away"
        private const val WANTED_FEATURES = 1 or 2 or 4 or 32 or 64 or 512   // ping, key, IME, power, volume, app link
    }

    override var listener: TvSessionListener? = null
    override var state = SessionState.Connecting
        private set

    private var connection: FramedTlsConnection? = null
    private var watchdog: Cancellable? = null
    private var lastMessage = 0L
    private var ready = false
    private var gotMessage = false
    private var features = WANTED_FEATURES
    private var imeCounter = 0
    private var imeField = 0
    private var currentApp = ""
    private var keyboardOpen = false
    private var rawVolume = -1
    private var maxVolume = 100

    override fun start() {
        val c = FramedTlsConnection(host, PORT, identity, scheduler)
        c.listener = object : FramedTlsConnection.Listener {
            override fun onReady(serverCertificate: X509Certificate?) {
                if (c !== connection) return
                ready = true
                lastMessage = System.currentTimeMillis()
                armWatchdog()
            }
            override fun onMessage(message: ByteArray) { if (c === connection) received(message) }
            override fun onClosed(reason: String?, handshakeFailed: Boolean) { if (c === connection) closed(reason, handshakeFailed) }
        }
        connection = c
        setState(SessionState.Connecting)
        c.start()
    }

    override fun stop() {
        watchdog?.cancel()
        watchdog = null
        connection?.dispose()
        connection = null
    }

    // MARK: commands

    override fun send(command: RemoteCommand) {
        val key = when (command) {
            RemoteCommand.Up -> 19; RemoteCommand.Down -> 20; RemoteCommand.Left -> 21; RemoteCommand.Right -> 22
            RemoteCommand.Ok -> 23; RemoteCommand.Back -> 4; RemoteCommand.Home -> 3; RemoteCommand.Search -> 84
            RemoteCommand.PlayPause -> 85; RemoteCommand.VolumeUp -> 24; RemoteCommand.VolumeDown -> 25
            RemoteCommand.Mute -> 164; RemoteCommand.Power -> 26; RemoteCommand.Sleep -> 223
            RemoteCommand.Input -> 178; RemoteCommand.Settings -> 176; RemoteCommand.Guide -> 172
            RemoteCommand.LiveTv -> 170; RemoteCommand.ChannelUp -> 166; RemoteCommand.ChannelDown -> 167
        }
        press(key)
        if (command == RemoteCommand.Back || command == RemoteCommand.Home) setKeyboard(false)
    }

    override fun sendCustom(value: String) {
        val code = value.trim().toIntOrNull() ?: return
        if (code > 0) press(code)
    }

    override fun sendDigit(digit: Int) {
        if (digit in 0..9) press(7 + digit)   // KEYCODE_0 … KEYCODE_9
    }

    override fun launch(app: QuickApp) {
        if (app.special == "livetv") { send(RemoteCommand.LiveTv); return }
        if (state.phase != SessionPhase.Connected || app.androidLink.isBlank()) return
        sendMessage { message(90) { string(1, app.androidLink) } }
    }

    override fun switchInput(hdmi: Int) {
        if (hdmi in 1..4) press(242 + hdmi)   // KEYCODE_TV_INPUT_HDMI_1 = 243
    }

    override fun setVolume(level: Int) {
        if (rawVolume < 0 || maxVolume <= 0) return
        val target = (level.coerceIn(0, 100) * maxVolume / 100.0).roundToInt()
        val steps = (target - rawVolume).coerceIn(-50, 50)
        repeat(abs(steps)) { press(if (steps > 0) 24 else 25) }
    }

    override fun typeInsert(text: String) {
        if (state.phase != SessionPhase.Connected || text.isEmpty()) return
        val length = text.length
        sendMessage {
            message(21) {
                int(1, imeCounter)
                int(2, imeField)
                message(3) {
                    int(1, 1)
                    message(2) { int(1, length); int(2, length); string(3, text) }
                }
            }
        }
    }

    override fun typeDelete(count: Int) = repeat(count.coerceAtLeast(0)) { press(67) }   // KEYCODE_DEL

    override fun typeEnter() {
        press(66)   // KEYCODE_ENTER
        setKeyboard(false)
    }

    private fun press(code: Int) {
        if (state.phase != SessionPhase.Connected) return
        sendMessage { message(10) { uint(1, code.toLong()); uint(2, 3) } }   // SHORT press
    }

    // MARK: messages

    private fun received(data: ByteArray) {
        lastMessage = System.currentTimeMillis()
        gotMessage = true
        val message = ProtoMessage.parse(data) ?: return

        message.message(1)?.let { configure ->
            features = WANTED_FEATURES and (configure.int(1) ?: WANTED_FEATURES)
            val f = features
            sendMessage {
                message(1) {
                    int(1, f)
                    message(2) { int(3, 1); string(4, "1"); string(5, "atvremote"); string(6, "1.0.0") }
                }
            }
        }
        if (message.has(2)) {
            val f = features
            sendMessage { message(2) { int(1, f) } }
            setState(SessionState.Connected)
        }
        message.message(8)?.let { ping ->
            val value = ping.uint(1) ?: 0
            sendMessage { message(9) { uint(1, value) } }
        }
        message.message(20)?.let { inject ->
            inject.message(1)?.let { appInfo ->
                appInfo.int(1)?.takeIf { it != 0 }?.let { imeCounter = it }
                appInfo.string(12)?.takeIf { it.isNotEmpty() }?.let { app ->
                    if (app != currentApp && currentApp.isNotEmpty()) setKeyboard(false)
                    currentApp = app
                    listener?.onCurrentApp(app)
                }
            }
            inject.message(2)?.int(1)?.takeIf { it != 0 }?.let { imeField = it }
        }
        message.message(22)?.let { show ->
            show.message(2)?.int(1)?.takeIf { it != 0 }?.let { imeField = it }
            setKeyboard(true)
        }
        message.message(21)?.let { batch ->
            if (imeCounter == 0) batch.int(1)?.let { imeCounter = it }
            if (imeField == 0) batch.int(2)?.let { imeField = it }
        }
        message.message(40)?.let { start ->
            val on = start.bool(1) ?: false
            listener?.onScreenOn(on)
            if (!on) setKeyboard(false)
        }
        message.message(50)?.let { volume ->
            maxVolume = volume.int(6) ?: 100
            rawVolume = volume.int(7) ?: 0
            val shown = if (maxVolume > 0 && maxVolume != 100) (rawVolume * 100.0 / maxVolume).roundToInt() else rawVolume
            listener?.onVolume(VolumeInfo(shown, volume.bool(8) ?: false))
        }
    }

    private fun closed(reason: String?, handshakeFailed: Boolean) {
        stop()
        setKeyboard(false)
        setState(when {
            handshakeFailed && !ready -> SessionState.needsPairing("The TV doesn't recognise this phone.")
            ready && !gotMessage -> SessionState.disconnected(CLOSED_EARLY)
            else -> SessionState.disconnected(reason ?: "The TV closed the connection")
        })
    }

    private fun armWatchdog() {
        watchdog?.cancel()
        watchdog = scheduler.postDelayed(5000) {
            if (connection == null) return@postDelayed
            if (System.currentTimeMillis() - lastMessage > 20_000) {
                stop()
                setKeyboard(false)
                setState(SessionState.disconnected("The TV stopped responding"))
            } else armWatchdog()
        }
    }

    private fun sendMessage(build: ProtoWriter.() -> Unit) {
        connection?.send(Proto.message(build))
    }

    private fun setKeyboard(open: Boolean) {
        if (keyboardOpen == open) return
        keyboardOpen = open
        listener?.onKeyboard(open)
    }

    private fun setState(s: SessionState) {
        if (state == s) return
        state = s
        listener?.onState(s)
    }
}
