package com.tvremote.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URI

/**
 * Remote control of an LG webOS TV over its SSAP WebSocket (wss://TV:3001, then ws://TV:3000).
 * Without a client key the TV shows an Allow prompt (or a PIN); after Accept it hands back a key
 * that is stored and sent on every later connection, so it never asks again. Main thread only.
 */
class LgSession(
    private val host: String,
    private var clientKey: String?,
    private val scheduler: Scheduler,
    private val usePin: Boolean = false,
) : TvSession {
    override var listener: TvSessionListener? = null
    /** The TV accepted this phone: store the key. */
    var onRegistered: ((String) -> Unit)? = null
    var onMacAddress: ((String) -> Unit)? = null
    /** What the connection is doing now, for the pairing screen. */
    var onStep: ((String) -> Unit)? = null

    override var state = SessionState.Connecting
        private set
    var lastStep = ""
        private set

    private var main: WebSocket? = null
    private var input: WebSocket? = null
    private var secure = true
    private var triedOther = false
    private var gotHello = false
    /** The unsigned manifest first: it is what made this LG (webOS 4.10) show its prompt in a direct test. */
    private var signedManifest = false
    private var otherManifestTried = false
    private var registerSent = false
    private var helloWait: Cancellable? = null
    private var promptShown = false
    private var stopped = false
    private var nextId = 1
    private val handlers = HashMap<String, (JsonObject) -> Unit>()
    private val subscriptions = HashSet<String>()
    private var timer: Cancellable? = null
    private var muted = false
    private var powerState = ""

    /** Turns the picture on when the TV is in standby or has its screen off. */
    fun powerOn() {
        if (state.phase != SessionPhase.Connected) return
        request("com.webos.service.tvpower/power/turnOnScreen")
        // In network standby some models only wake to their remote's power button.
        if (powerState != "Screen Off") button("POWER")
    }
    private var playing = true

    // MARK: lifecycle

    override fun start() {
        stopped = false
        setState(SessionState.Connecting)
        openMain(true)
    }

    override fun stop() {
        stopped = true
        timer?.cancel()
        helloWait?.cancel()
        main?.dispose()
        input?.dispose()
        main = null
        input = null
        handlers.clear()
        subscriptions.clear()
    }

    fun submitPin(pin: String) {
        step("Sending the PIN…")
        request("pairing/setPin", JsonObject().apply { addProperty("pin", pin) }, "set_pin") {}
    }

    private fun step(text: String) {
        lastStep = text
        onStep?.invoke(text)
    }

    private fun openMain(useSecure: Boolean) {
        secure = useSecure
        gotHello = false
        val address = if (useSecure) "wss://$host:3001" else "ws://$host:3000"
        step("Connecting to $address…")
        val socket = WebSocket(URI(address), scheduler)
        socket.listener = object : WebSocket.Listener {
            override fun onOpen() {
                if (socket !== main) return
                step("Connected. Saying hello to the TV…")
                registerSent = false
                handlers["hello"] = { gotHello = true; helloWait?.cancel(); register() }
                // Some TVs never answer hello; ask for permission anyway after a moment.
                helloWait = scheduler.postDelayed(3000) { if (socket === main && !registerSent && !stopped) register() }
                sendJson(JsonObject().apply {
                    addProperty("id", "hello"); addProperty("type", "hello"); add("payload", JsonObject())
                })
            }
            override fun onText(text: String) { if (socket === main) received(text) }
            override fun onClosed(reason: String?) { if (socket === main) mainClosed(reason) }
        }
        main = socket
        arm(8)
        socket.start()
    }

    private fun register() {
        if (registerSent && handlers.containsKey("register_0") && !otherManifestTriedNow) return
        otherManifestTriedNow = false
        registerSent = true
        step(if (clientKey == null) "Asking the TV for permission${if (signedManifest) " (signed request)" else ""}…"
             else "Signing in with this phone's saved key…")
        handlers["register_0"] = ::handleRegistration
        main?.send(LgRegistration.message(signedManifest, clientKey, if (usePin) "PIN" else "PROMPT"))
        timer?.cancel()
        // No answer at all: try the other manifest once before giving up.
        timer = scheduler.postDelayed(6000) {
            if (stopped || promptShown || state.phase == SessionPhase.Connected) return@postDelayed
            if (!otherManifestTried) switchManifest("The TV didn't answer; trying the other request…")
            else fail(SessionState.disconnected("The TV didn't answer the pairing request (at: $lastStep)"))
        }
    }

    private var otherManifestTriedNow = false

    private fun switchManifest(why: String) {
        otherManifestTried = true
        otherManifestTriedNow = true
        signedManifest = !signedManifest
        step(why)
        register()
    }

    private fun handleRegistration(message: JsonObject) {
        val payload = message.obj("payload")
        when (message.str("type")) {
            "registered" -> {
                handlers.remove("register_0")
                payload?.str("client-key")?.takeIf { it.isNotEmpty() }?.let { key ->
                    clientKey = key
                    onRegistered?.invoke(key)
                }
                if (clientKey == null) { fail(SessionState.needsPairing("The TV didn't give this phone a key.")); return }
                timer?.cancel()
                openInput()
            }
            "response" -> if (payload?.has("pairingType") == true) {
                promptShown = true
                step(if (usePin) "The TV is showing a PIN." else "The TV is showing the Allow prompt.")
                setState(SessionState.Waiting)
                arm(90)
            }
            "error" -> {
                val detail = message.str("error")
                when {
                    promptShown -> fail(SessionState.needsPairing(if (detail == null) "The TV declined this phone." else "The TV said no: $detail"))
                    !otherManifestTried -> switchManifest("The TV refused that request (${detail ?: "error"}); trying the other one…")
                    clientKey != null -> fail(SessionState.disconnected(detail ?: "The TV is still starting up"))
                    else -> fail(SessionState.needsPairing(detail ?: "The TV refused to pair"))
                }
            }
        }
    }

    private fun openInput() {
        step("Opening the button channel…")
        request("com.webos.service.networkinput/getPointerInputSocket") { response ->
            val path = response.obj("payload")?.str("socketPath")
            val uri = path?.let { runCatching { URI(it) }.getOrNull() }
            if (uri?.host == null) {
                fail(SessionState.disconnected("The TV didn't open its button channel"))
                return@request
            }
            val socket = WebSocket(uri, scheduler)
            socket.listener = object : WebSocket.Listener {
                override fun onOpen() {
                    if (socket !== input) return
                    step("Connected.")
                    setState(SessionState.Connected)
                    subscribeToState()
                }
                override fun onClosed(reason: String?) {
                    if (socket === input) fail(SessionState.disconnected(reason ?: "The TV closed the button channel"))
                }
            }
            input = socket
            socket.start()
        }
    }

    private fun subscribeToState() {
        subscribe("audio/getVolume") { p ->
            val status = p.obj("volumeStatus") ?: p
            val level = status.int("volume") ?: p.int("volume")
            val m = status.bool("muteStatus") ?: status.bool("muted") ?: p.bool("muted") ?: false
            muted = m
            if (level != null) listener?.onVolume(VolumeInfo(level, m))
        }
        subscribe("com.webos.applicationManager/getForegroundAppInfo") { p ->
            p.str("appId")?.takeIf { it.isNotEmpty() }?.let { listener?.onCurrentApp(it) }
        }
        subscribe("com.webos.service.tvpower/power/getPowerState") { p ->
            p.str("state")?.let { state ->
                powerState = state
                // "Active" is on. "Active Standby", "Screen Off", "Suspend" and "Power Off" all mean the picture is off.
                listener?.onScreenOn(state == "Active" && p.str("processing") == null)
            }
        }
        subscribe("com.webos.service.ime/registerRemoteKeyboard") { p ->
            p.obj("currentWidget")?.bool("focus")?.let { listener?.onKeyboard(it) }
        }
        request("com.webos.service.connectionmanager/getinfo") { response ->
            val p = response.obj("payload")
            for (name in listOf("wiredInfo", "wifiInfo")) {
                val mac = p?.obj(name)?.str("macAddress")
                if (mac != null && mac.length >= 12 && mac != "00:00:00:00:00:00") {
                    onMacAddress?.invoke(mac)
                    return@request
                }
            }
        }
    }

    // MARK: commands

    override fun send(command: RemoteCommand) {
        when (command) {
            RemoteCommand.Up -> button("UP")
            RemoteCommand.Down -> button("DOWN")
            RemoteCommand.Left -> button("LEFT")
            RemoteCommand.Right -> button("RIGHT")
            RemoteCommand.Ok -> button("ENTER")
            RemoteCommand.Back -> button("BACK")
            RemoteCommand.Home -> button("HOME")
            RemoteCommand.Settings -> button("MENU")
            RemoteCommand.Guide -> button("GUIDE")
            RemoteCommand.Input -> button("INPUT_HUB")
            RemoteCommand.ChannelUp -> button("CHANNELUP")
            RemoteCommand.ChannelDown -> button("CHANNELDOWN")
            RemoteCommand.Search -> button("SEARCH")
            RemoteCommand.PlayPause -> {
                playing = !playing
                request(if (playing) "media.controls/play" else "media.controls/pause")
            }
            RemoteCommand.VolumeUp -> request("audio/volumeUp")
            RemoteCommand.VolumeDown -> request("audio/volumeDown")
            RemoteCommand.Mute -> request("audio/setMute", JsonObject().apply { addProperty("mute", !muted) })
            RemoteCommand.Power, RemoteCommand.Sleep -> request("system/turnOff")
            RemoteCommand.LiveTv -> request("system.launcher/launch", JsonObject().apply { addProperty("id", "com.webos.app.livetv") })
        }
    }

    override fun sendCustom(value: String) {
        val name = value.trim().uppercase()
        if (name.isNotEmpty()) button(name)
    }

    override fun sendDigit(digit: Int) {
        if (digit in 0..9) button(digit.toString())
    }

    override fun launch(app: QuickApp) {
        if (app.special == "livetv") { send(RemoteCommand.LiveTv); return }
        if (app.lgAppId.isNotBlank()) request("system.launcher/launch", JsonObject().apply { addProperty("id", app.lgAppId) })
    }

    override fun switchInput(hdmi: Int) =
        request("tv/switchInput", JsonObject().apply { addProperty("inputId", "HDMI_$hdmi") })

    override fun setVolume(level: Int) =
        request("audio/setVolume", JsonObject().apply { addProperty("volume", level.coerceIn(0, 100)) })

    override fun typeInsert(text: String) {
        if (text.isNotEmpty()) request("com.webos.service.ime/insertText", JsonObject().apply {
            addProperty("text", text); addProperty("replace", 0)
        })
    }

    override fun typeDelete(count: Int) {
        if (count > 0) request("com.webos.service.ime/deleteCharacters", JsonObject().apply { addProperty("count", count) })
    }

    override fun typeEnter() = request("com.webos.service.ime/sendEnterKey")

    private fun button(name: String) {
        if (state.phase != SessionPhase.Connected) return
        input?.send("type:button\nname:$name\n\n")
    }

    // MARK: messaging

    private fun request(uri: String, payload: JsonObject? = null, id: String? = null, handler: ((JsonObject) -> Unit)? = null) {
        val messageId = id ?: nextId()
        if (handler != null) handlers[messageId] = handler
        sendJson(JsonObject().apply {
            addProperty("id", messageId); addProperty("type", "request")
            addProperty("uri", "ssap://$uri"); add("payload", payload ?: JsonObject())
        })
    }

    private fun subscribe(uri: String, handler: (JsonObject) -> Unit) {
        val messageId = nextId()
        subscriptions.add(messageId)
        handlers[messageId] = { message -> message.obj("payload")?.let(handler) }
        sendJson(JsonObject().apply {
            addProperty("id", messageId); addProperty("type", "subscribe")
            addProperty("uri", "ssap://$uri"); add("payload", JsonObject())
        })
    }

    private fun nextId() = "m${++nextId}"

    private fun sendJson(message: JsonObject) {
        main?.send(message.toString())
    }

    private fun received(text: String) {
        val message = runCatching { JsonParser.parseString(text) }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return
        val idElement = message.get("id")
        val id = when {
            idElement == null || !idElement.isJsonPrimitive -> null
            idElement.asJsonPrimitive.isNumber -> idElement.asInt.toString()
            else -> idElement.asString
        } ?: return
        val handler = handlers[id] ?: return
        // One-shot requests are done once answered; subscriptions and the registration stay.
        if (id !in subscriptions && id != "register_0") handlers.remove(id)
        handler(message)
    }

    private fun mainClosed(reason: String?) {
        if (stopped) return
        // Before hello: try the other address once (old TVs only have ws://3000, updated ones only wss://3001).
        if (!gotHello && !triedOther) {
            triedOther = true
            main?.dispose()
            handlers.clear()
            openMain(!secure)
            return
        }
        val detail = reason ?: "The TV closed the connection"
        fail(SessionState.disconnected(if (lastStep.isEmpty()) detail else "$detail (at: $lastStep)"))
    }

    private fun fail(s: SessionState) {
        if (stopped) return
        stop()
        setState(s)
    }

    private fun arm(seconds: Int) {
        timer?.cancel()
        timer = scheduler.postDelayed(seconds * 1000L) {
            if (stopped || state.phase == SessionPhase.Connected) return@postDelayed
            when {
                state.phase == SessionPhase.WaitingForApproval -> fail(SessionState.needsPairing("Nobody answered the prompt on the TV."))
                !gotHello && !triedOther -> mainClosed("No answer")
                else -> fail(SessionState.disconnected("The TV stopped answering (at: $lastStep)"))
            }
        }
    }

    private fun setState(s: SessionState) {
        if (state == s) return
        state = s
        listener?.onState(s)
    }
}

// Small Gson helpers that return null instead of throwing.
internal fun JsonObject.obj(name: String): JsonObject? = get(name)?.takeIf { it.isJsonObject }?.asJsonObject
internal fun JsonObject.prim(name: String): JsonPrimitive? = get(name)?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
internal fun JsonObject.str(name: String): String? = prim(name)?.takeIf { it.isString }?.asString
internal fun JsonObject.int(name: String): Int? = prim(name)?.let { p ->
    when {
        p.isNumber -> p.asNumber.toInt()
        p.isString -> p.asString.toIntOrNull()
        else -> null
    }
}
internal fun JsonObject.bool(name: String): Boolean? = prim(name)?.let { p ->
    when {
        p.isBoolean -> p.asBoolean
        p.isString -> p.asString.toBooleanStrictOrNull()
        else -> null
    }
}

/** Turns on an LG TV in standby with a Wake-on-LAN magic packet. */
object WakeOnLan {
    fun wake(mac: String, host: String? = null) {
        val hex = mac.filter { it.isLetterOrDigit() }.lowercase()
        if (hex.length != 12 || hex.any { it !in "0123456789abcdef" }) return
        val macBytes = ByteArray(6) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val packet = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) packet[i] = 0xFF.toByte()
        for (i in 0 until 16) System.arraycopy(macBytes, 0, packet, 6 + i * 6, 6)
        Thread {
            try {
                // Some phones and routers drop 255.255.255.255, so the packet also goes to each
                // network's own broadcast address and straight to the TV, on ports 9 and 7.
                val targets = LinkedHashSet<String>()
                targets.add("255.255.255.255")
                for ((address, prefix) in LocalNetwork.interfaces()) {
                    val ip = address.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }
                    val mask = if (prefix <= 0) 0 else (-1 shl (32 - prefix.coerceAtMost(32)))
                    val b = ip or mask.inv()
                    targets.add("${b ushr 24 and 255}.${b ushr 16 and 255}.${b ushr 8 and 255}.${b and 255}")
                }
                host?.let { targets.add(it) }
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    repeat(3) {
                        for (target in targets) for (port in intArrayOf(9, 7)) {
                            try {
                                socket.send(DatagramPacket(packet, packet.size, InetAddress.getByName(target), port))
                            } catch (_: Exception) {}
                        }
                        Thread.sleep(120)
                    }
                }
                Log.d("Wake-on-LAN sent to ${targets.joinToString()}")
            } catch (e: Exception) {
                Log.d("Wake-on-LAN failed: ${e.message}")
            }
        }.apply { isDaemon = true }.start()
    }
}

