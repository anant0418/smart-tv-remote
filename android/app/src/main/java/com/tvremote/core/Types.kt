package com.tvremote.core

enum class TvKind {
    AndroidTv, Lg;

    val displayName: String get() = if (this == Lg) "LG webOS" else "Android TV"
}

/** One of the four coloured buttons. value is an Android key code ("222") or an LG button name ("SAP"). */
class CustomKey(var slot: String = "Red", var label: String = "", var value: String = "") {
    fun copy() = CustomKey(slot, label, value)

    companion object {
        fun defaults(kind: TvKind): MutableList<CustomKey> = if (kind == TvKind.Lg) mutableListOf(
            CustomKey("Red", "Audio", "SAP"), CustomKey("Green", "Subtitles", "CC"),
            CustomKey("Yellow", "Yellow", "YELLOW"), CustomKey("Blue", "Blue", "BLUE"),
        ) else mutableListOf(
            CustomKey("Red", "Audio", "222"), CustomKey("Green", "Subtitles", "175"),
            CustomKey("Yellow", "Yellow", "185"), CustomKey("Blue", "Blue", "186"),
        )

        /** (value, name) choices for the key editor. */
        fun presets(kind: TvKind): List<Pair<String, String>> = if (kind == TvKind.Lg) listOf(
            "SAP" to "Audio language (Multi Audio)", "CC" to "Subtitles", "RED" to "Red", "GREEN" to "Green",
            "YELLOW" to "Yellow", "BLUE" to "Blue", "QMENU" to "Quick menu", "INFO" to "Info", "GUIDE" to "Guide",
            "AD" to "Audio description", "LIST" to "Channel list", "CHANNELUP" to "Channel +", "CHANNELDOWN" to "Channel −",
        ) else listOf(
            "222" to "Audio language", "175" to "Subtitles", "183" to "Red", "184" to "Green", "185" to "Yellow",
            "186" to "Blue", "172" to "Guide", "165" to "Info", "166" to "Channel +", "167" to "Channel −",
            "229" to "Last channel", "82" to "Menu",
        )
    }
}

class SavedTv(
    var name: String = "",
    var host: String = "",
    var kind: TvKind = TvKind.AndroidTv,
    /** LG only: the key the TV gave this phone when Accept was pressed. */
    var lgClientKey: String? = null,
    /** LG only: MAC address for Wake-on-LAN. */
    var macAddress: String? = null,
    var customKeys: MutableList<CustomKey> = mutableListOf(),
)

class QuickApp(
    var name: String = "",
    /** Android TV: an app link (https://…). */
    var androidLink: String = "",
    /** LG: a webOS app id. */
    var lgAppId: String = "",
    /** "livetv" opens the TV tuner instead of a link. */
    var special: String? = null,
) {
    companion object {
        fun defaults() = mutableListOf(
            QuickApp("YouTube", "https://www.youtube.com", "youtube.leanback.v4"),
            QuickApp("Netflix", "https://www.netflix.com/title", "netflix"),
            QuickApp("Prime Video", "https://app.primevideo.com", "amazon"),
            QuickApp("Spotify", "spotify://", "spotify-beehive"),
            QuickApp("VLC", "vlc://", "com.vlc.webos"),
            QuickApp("Live TV", special = "livetv"),
        )
    }
}

class Channel(var name: String = "", var number: String = "") {
    companion object {
        fun defaults() = mutableListOf(
            Channel("News", "104"), Channel("Sports", "212"), Channel("Movies", "318"),
            Channel("Kids", "505"), Channel("Music", "620"), Channel("Devotional", "710"),
        )
    }
}

/** Buttons every TV has; each session maps them to its own protocol. */
enum class RemoteCommand {
    Up, Down, Left, Right, Ok, Back, Home, Search, PlayPause,
    VolumeUp, VolumeDown, Mute, Power, Sleep, Input, Settings, Guide, LiveTv, ChannelUp, ChannelDown,
}

data class VolumeInfo(val level: Int, val muted: Boolean)

enum class SessionPhase { Connecting, WaitingForApproval, Connected, Disconnected, NeedsPairing }

data class SessionState(val phase: SessionPhase, val reason: String? = null) {
    companion object {
        val Connecting = SessionState(SessionPhase.Connecting)
        val Connected = SessionState(SessionPhase.Connected)
        val Waiting = SessionState(SessionPhase.WaitingForApproval)
        fun disconnected(reason: String) = SessionState(SessionPhase.Disconnected, reason)
        fun needsPairing(reason: String) = SessionState(SessionPhase.NeedsPairing, reason)
    }
}

/** Runs work on the app's main thread. Every callback in this package arrives through one. */
fun interface Poster {
    fun post(action: () -> Unit)
}

/** Delayed work on the main thread; cancel() stops it if it hasn't run. */
interface Scheduler : Poster {
    fun postDelayed(millis: Long, action: () -> Unit): Cancellable
}

fun interface Cancellable {
    fun cancel()
}

/** Listener for a live connection to one TV. Called on the main thread. */
interface TvSessionListener {
    fun onState(state: SessionState) {}
    fun onVolume(volume: VolumeInfo) {}
    fun onScreenOn(on: Boolean) {}
    fun onCurrentApp(app: String) {}
    /** The TV opened (true) or closed (false) its on-screen keyboard. */
    fun onKeyboard(open: Boolean) {}
}

/** A live connection to one TV. Use it from the main thread only. */
interface TvSession {
    var listener: TvSessionListener?
    val state: SessionState
    fun start()
    fun stop()
    fun send(command: RemoteCommand)
    fun sendCustom(value: String)
    fun sendDigit(digit: Int)
    fun launch(app: QuickApp)
    fun switchInput(hdmi: Int)
    /** Sets the volume to an absolute level (LG directly; Android TV by stepping). */
    fun setVolume(level: Int)
    fun typeInsert(text: String)
    fun typeDelete(count: Int)
    fun typeEnter()
}

/** Where diagnostic lines go (Logcat on the phone, stdout in tests). */
object Log {
    @Volatile var sink: (String) -> Unit = { println(it) }
    fun d(line: String) = try { sink(line) } catch (_: Throwable) {}
}

/**
 * Closes a socket off the main thread. Closing a TLS socket sends a last message to the TV, and
 * Android stops the app (NetworkOnMainThreadException) if that happens on the main thread.
 */
fun closeInBackground(socket: java.net.Socket?) {
    if (socket == null) return
    Thread({ try { socket.close() } catch (_: Throwable) {} }, "socket-close").apply { isDaemon = true }.start()
}
