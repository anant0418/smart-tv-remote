package com.tvremote.core

import java.io.File

enum class ConnectionKind { Idle, Connecting, WaitingForApproval, Connected, Disconnected, NeedsPairing }

/**
 * The app's state and everything the screens can do. Main thread only. Screens read the
 * properties and redraw when [onChange] fires.
 */
class Controller(private val folder: File, private val scheduler: Scheduler) {
    val settings: Settings = Settings.load(folder)
    var identity: ClientIdentity? = null
        private set
    var identityError: String? = null
        private set
    var notice: String? = null
        private set

    var discovered: List<DiscoveredTv> = emptyList()
        private set
    val isScanning get() = scan.isScanning
    var connection = ConnectionKind.Idle
        private set
    var connectionReason: String? = null
        private set
    var volume: VolumeInfo? = null
        private set
    var screenOn: Boolean? = null
        private set
    var currentApp: String? = null
        private set
    var isTvKeyboardOpen = false
        private set

    private val changeListeners = ArrayList<() -> Unit>()
    /** Short messages to show for a moment ("Waking the TV…"). */
    var onToast: ((String) -> Unit)? = null

    private val scan = NetworkScan(scheduler, { scanFound = it; discoveryChanged() }, { changed() })
    private val ssdp = SsdpBrowser(scheduler) { ssdpFound = it; discoveryChanged() }
    private var mdnsFound: List<DiscoveredTv> = emptyList()
    private var ssdpFound: List<DiscoveredTv> = emptyList()
    private var scanFound: List<DiscoveredTv> = emptyList()
    private var session: TvSession? = null
    private var reconnect: Cancellable? = null
    private var periodic: Cancellable? = null
    private var earlyCloses = 0

    init {
        try {
            val id = ClientIdentity.loadOrCreate(folder)
            identity = id
            if (id.isNew && settings.tvs.any { it.kind == TvKind.AndroidTv })
                notice = "This phone's remote key had to be made again, so Android TVs need pairing once more."
        } catch (e: Exception) {
            identityError = "Couldn't make this phone's remote key: ${e.message}"
        }
        if (settings.selected == null || settings.tvs.none { it.name == settings.selected })
            settings.selected = settings.tvs.firstOrNull()?.name
    }

    fun addListener(listener: () -> Unit) { changeListeners.add(listener) }
    fun removeListener(listener: () -> Unit) { changeListeners.remove(listener) }
    private fun changed() = changeListeners.toList().forEach { it() }

    val selectedTv: SavedTv? get() = settings.tvs.firstOrNull { it.name == settings.selected }
    val isConnected get() = connection == ConnectionKind.Connected
    val unpairedDiscovered get() = discovered.filter { d -> settings.tvs.none { it.name == d.name || it.host == d.host } }
    fun isSaved(name: String) = settings.tvs.any { it.name == name }

    // MARK: life cycle (the screen is shown or hidden)

    fun resume() {
        if (session == null && selectedTv != null) connectSelected()
        searchNow()
        periodic?.cancel()
        periodic = repeatEvery(30_000) { ssdp.search() }
    }

    fun pause() {
        periodic?.cancel()
        periodic = null
        reconnect?.cancel()
        session?.stop()
        session = null
        setConnection(if (selectedTv == null) ConnectionKind.Idle else ConnectionKind.Disconnected, "Paused")
    }

    private fun repeatEvery(millis: Long, action: () -> Unit): Cancellable {
        var current: Cancellable? = null
        var cancelled = false
        fun next() { current = scheduler.postDelayed(millis) { if (!cancelled) { action(); next() } } }
        next()
        return Cancellable { cancelled = true; current?.cancel() }
    }

    fun searchNow() {
        ssdp.search()
        scan.scan()
    }

    /** Android's own mDNS (NSD) results for _androidtvremote2._tcp. */
    fun setMdnsResults(tvs: List<DiscoveredTv>) {
        mdnsFound = tvs
        discoveryChanged()
    }

    // MARK: selection and pairing

    fun select(name: String) {
        if (!isSaved(name)) return
        if (name == settings.selected && isConnected) return
        settings.selected = name
        settings.save()
        earlyCloses = 0
        connectSelected()
    }

    fun didPair(name: String, host: String, kind: TvKind, lgClientKey: String?) {
        val previous = settings.tvs.firstOrNull { it.host == host || it.name == name }
        settings.tvs.removeAll { it.host == host || it.name == name }
        settings.tvs.add(SavedTv(
            name, host, kind, lgClientKey, previous?.macAddress,
            if (previous != null && previous.kind == kind) previous.customKeys else CustomKey.defaults(kind),
        ))
        settings.selected = name
        settings.save()
        notice = null
        earlyCloses = 0
        connectSelected()
    }

    fun forget(name: String) {
        settings.tvs.removeAll { it.name == name }
        if (settings.selected == name) {
            settings.selected = settings.tvs.firstOrNull()?.name
            connectSelected()
        }
        settings.save()
        changed()
    }

    fun dismissNotice() { notice = null; changed() }

    fun showNotice(text: String) { notice = text; changed() }

    fun setLayout(name: String) {
        settings.layout = name
        settings.save()
        changed()
    }

    // MARK: commands

    fun send(command: RemoteCommand) {
        val tv = selectedTv
        if (command == RemoteCommand.Power && tv != null && (!isConnected || screenOn == false)) {
            powerOn(tv)
            return
        }
        session?.send(command)
        if (command == RemoteCommand.Back || command == RemoteCommand.Home) setKeyboard(false)
    }

    /**
     * Turns on a TV that is off or in standby. A TV in standby still talks on the network but its
     * screen is off ("Screen off"), so Power must wake it, not send another "turn off".
     */
    private fun powerOn(tv: SavedTv) {
        val s = session
        when (tv.kind) {
            TvKind.Lg -> {
                (s as? LgSession)?.powerOn()
                val mac = tv.macAddress
                if (mac != null) WakeOnLan.wake(mac, tv.host)
                onToast?.invoke(when {
                    mac != null || s != null -> "Turning the TV on…"
                    else -> "This TV can only be turned on from the phone after it has connected once while on."
                })
                if (s == null) scheduleReconnect(4)
            }
            TvKind.AndroidTv -> {
                if (s != null && isConnected) {
                    s.sendCustom("224")   // KEYCODE_WAKEUP: turns on, never off
                    onToast?.invoke("Turning the TV on…")
                } else {
                    onToast?.invoke("${tv.name} isn't answering. Turn it on with its own remote; Android TVs that are fully off can't be woken from the phone.")
                    scheduleReconnect(2)
                }
            }
        }
    }

    fun sendCustom(key: CustomKey) = session?.sendCustom(key.value)
    fun testCustom(value: String) = session?.sendCustom(value)
    fun sendDigit(digit: Int) = session?.sendDigit(digit)

    /** Types a whole channel number, then OK after a short pause (so the TV has the digits). */
    fun sendChannel(number: String) {
        val s = session ?: return
        number.filter { it.isDigit() }.forEach { s.sendDigit(it - '0') }
        scheduler.postDelayed(600) { session?.send(RemoteCommand.Ok) }
    }

    fun launch(app: QuickApp) = session?.launch(app)
    fun switchInput(hdmi: Int) = session?.switchInput(hdmi)
    fun setVolume(level: Int) = session?.setVolume(level)
    fun typeInsert(text: String) = session?.typeInsert(text)
    fun typeDelete(count: Int) = session?.typeDelete(count)

    fun typeEnter() {
        session?.typeEnter()
        setKeyboard(false)
    }

    /** Runs a typed or spoken instruction. Returns what was done, or null if it wasn't understood. */
    fun execute(text: String): String? = when (val c = CommandParser.parse(text, settings.apps, settings.channels)) {
        is TvCommand.Volume -> { setVolume(c.level); "Volume ${c.level}" }
        TvCommand.Mute -> { send(RemoteCommand.Mute); "Mute" }
        is TvCommand.Channel -> { sendChannel(c.number); "Channel ${c.number}" }
        is TvCommand.OpenApp -> { launch(c.app); "Opening ${c.app.name}" }
        TvCommand.Power -> { send(RemoteCommand.Power); "Power" }
        is TvCommand.Sleep -> { scheduler.postDelayed(c.minutes * 60_000L) { send(RemoteCommand.Sleep) }; "Off in ${c.minutes} min" }
        is TvCommand.Key -> { send(c.command); c.command.name }
        is TvCommand.Input -> { switchInput(c.hdmi); "HDMI ${c.hdmi}" }
        null -> null
    }

    fun updateCustomKeys(keys: List<CustomKey>) {
        val tv = selectedTv ?: return
        tv.customKeys = keys.toMutableList()
        settings.save()
        changed()
    }

    fun keysFor(tv: SavedTv?): List<CustomKey> =
        tv?.customKeys?.takeIf { it.isNotEmpty() } ?: CustomKey.defaults(tv?.kind ?: TvKind.AndroidTv)

    // MARK: connection

    private fun connectSelected() {
        reconnect?.cancel()
        session?.stop()
        session = null
        volume = null
        screenOn = null
        currentApp = null
        isTvKeyboardOpen = false

        val tv = selectedTv
        if (tv == null) { setConnection(ConnectionKind.Idle, null); return }
        val s: TvSession = if (tv.kind == TvKind.AndroidTv) {
            val id = identity
            if (id == null) { setConnection(ConnectionKind.Disconnected, identityError ?: "This phone's remote key isn't available"); return }
            AndroidTvSession(tv.host, id, scheduler)
        } else {
            val name = tv.name
            LgSession(tv.host, tv.lgClientKey, scheduler).apply {
                onRegistered = { key -> updateTv(name) { it.lgClientKey = key } }
                onMacAddress = { mac -> updateTv(name) { it.macAddress = mac } }
            }
        }
        s.listener = object : TvSessionListener {
            override fun onState(state: SessionState) { if (s === session) sessionState(state) }
            override fun onVolume(volume: VolumeInfo) { if (s === session) { this@Controller.volume = volume; changed() } }
            override fun onScreenOn(on: Boolean) { if (s === session) { screenOn = on; changed() } }
            override fun onCurrentApp(app: String) { if (s === session) { currentApp = friendlyAppName(app); changed() } }
            override fun onKeyboard(open: Boolean) { if (s === session) setKeyboard(open) }
        }
        session = s
        setConnection(ConnectionKind.Connecting, null)
        s.start()
    }

    private fun updateTv(name: String, change: (SavedTv) -> Unit) {
        val tv = settings.tvs.firstOrNull { it.name == name } ?: return
        change(tv)
        settings.save()
    }

    private fun sessionState(state: SessionState) {
        when (state.phase) {
            SessionPhase.Connecting -> setConnection(ConnectionKind.Connecting, null)
            SessionPhase.WaitingForApproval -> setConnection(ConnectionKind.WaitingForApproval, null)
            SessionPhase.Connected -> { earlyCloses = 0; setConnection(ConnectionKind.Connected, null) }
            SessionPhase.NeedsPairing -> { session = null; setConnection(ConnectionKind.NeedsPairing, state.reason) }
            SessionPhase.Disconnected -> {
                session = null
                setKeyboard(false)
                if (state.reason == AndroidTvSession.CLOSED_EARLY && ++earlyCloses >= 4) {
                    setConnection(ConnectionKind.NeedsPairing, "The TV keeps refusing this phone.")
                    return
                }
                setConnection(ConnectionKind.Disconnected, state.reason)
                scheduleReconnect(if (earlyCloses > 0) 2 else 4)
            }
        }
    }

    private fun scheduleReconnect(seconds: Int) {
        reconnect?.cancel()
        reconnect = scheduler.postDelayed(seconds * 1000L) { if (periodic != null) connectSelected() }
    }

    private fun discoveryChanged() {
        // One entry per address: a TV found several ways keeps its real name over "Android TV (ip)".
        discovered = (mdnsFound + ssdpFound + scanFound)
            .groupBy { it.host }
            .map { (_, list) -> list.firstOrNull { !it.hasGenericName } ?: list.first() }
            .sortedBy { it.name.lowercase() }
        var save = false
        for (d in discovered) {
            // TVs can get a new address from the router; follow it (matched by name).
            val saved = settings.tvs.firstOrNull { it.name == d.name && it.kind == d.kind }
            if (saved != null && saved.host != d.host) {
                saved.host = d.host
                save = true
                if (saved.name == settings.selected && !isConnected) connectSelected()
            }
        }
        if (save) settings.save()
        changed()
    }

    private fun setKeyboard(open: Boolean) {
        if (isTvKeyboardOpen == open) return
        isTvKeyboardOpen = open
        changed()
    }

    private fun setConnection(kind: ConnectionKind, reason: String?) {
        connection = kind
        connectionReason = reason
        changed()
    }

    companion object {
        fun friendlyAppName(pkg: String): String = when (pkg) {
            "com.google.android.youtube.tv", "youtube.leanback.v4" -> "YouTube"
            "com.netflix.ninja", "netflix" -> "Netflix"
            "com.amazon.amazonvideo.livingroom", "amazon" -> "Prime Video"
            "com.spotify.tv.android", "spotify-beehive" -> "Spotify"
            "org.videolan.vlc", "com.vlc.webos" -> "VLC"
            "com.webos.app.livetv" -> "Live TV"
            "com.google.android.tvlauncher", "com.google.android.apps.tv.launcherx", "com.webos.app.home" -> "Home screen"
            else -> if (pkg.contains("launcher", ignoreCase = true)) "Home screen" else pkg
        }
    }
}
