package com.tvremote.core

import com.google.gson.GsonBuilder
import java.io.File

/** A simple instruction typed or spoken, e.g. "volume 12", "netflix kholo", "channel 104". */
sealed class TvCommand {
    data class Volume(val level: Int) : TvCommand()
    data object Mute : TvCommand()
    data class Channel(val number: String) : TvCommand()
    data class OpenApp(val app: QuickApp) : TvCommand()
    data object Power : TvCommand()
    data class Sleep(val minutes: Int) : TvCommand()
    data class Key(val command: RemoteCommand) : TvCommand()
    data class Input(val hdmi: Int) : TvCommand()
}

object CommandParser {
    fun parse(text: String, apps: List<QuickApp>, channels: List<com.tvremote.core.Channel>): TvCommand? {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return null

        Regex("""\b(?:off|band|sleep)\b.*?\b(\d{1,3})\b""").find(t)?.takeIf { t.contains("min") }?.let {
            return TvCommand.Sleep(it.groupValues[1].toInt())
        }
        Regex("""^(?:sleep|off in|band karo)\s+(\d{1,3})""").find(t)?.let { return TvCommand.Sleep(it.groupValues[1].toInt()) }
        Regex("""\b(?:volume|vol|awaaz|awaz|aawaz)\b\D*(\d{1,3})""").find(t)?.let {
            return TvCommand.Volume(it.groupValues[1].toInt().coerceIn(0, 100))
        }
        if (Regex("""^(?:mute|unmute|chup)\b""").containsMatchIn(t)) return TvCommand.Mute
        (Regex("""\b(?:channel|ch|chainal)\b\D*(\d{1,4})""").find(t) ?: Regex("""^(\d{1,4})$""").find(t))?.let {
            return TvCommand.Channel(it.groupValues[1])
        }
        Regex("""\bhdmi\s*([1-4])\b""").find(t)?.let { return TvCommand.Input(it.groupValues[1].toInt()) }
        if (Regex("""^(?:off|turn off|power off|power|tv band|band karo|band)$""").matches(t)) return TvCommand.Power
        if (Regex("""^(?:home|ghar)$""").matches(t)) return TvCommand.Key(RemoteCommand.Home)
        if (Regex("""^(?:back|peeche|piche)$""").matches(t)) return TvCommand.Key(RemoteCommand.Back)
        if (Regex("""^(?:pause|play|ruko|chalao)$""").matches(t)) return TvCommand.Key(RemoteCommand.PlayPause)
        if (Regex("""^(?:guide)$""").matches(t)) return TvCommand.Key(RemoteCommand.Guide)

        for (channel in channels) {
            val name = channel.name.lowercase()
            if (name.isNotEmpty() && Regex("""\b${Regex.escape(name)}\b""").containsMatchIn(t) &&
                apps.none { t.contains(it.name.lowercase()) }
            ) return TvCommand.Channel(channel.number)
        }
        for (app in apps) {
            val name = app.name.lowercase()
            if (name.isNotEmpty() && (t.contains(name) || t.replace(" ", "").contains(name.replace(" ", "")))) return TvCommand.OpenApp(app)
        }
        return null
    }
}

/** Everything the app remembers, saved as JSON in the app's private folder. */
class Settings(
    var tvs: MutableList<SavedTv> = mutableListOf(),
    var selected: String? = null,
    var apps: MutableList<QuickApp> = QuickApp.defaults(),
    var channels: MutableList<Channel> = Channel.defaults(),
    /** "circle" (design T4, the default) or "classic" (design N4). */
    var layout: String? = "circle",
) {
    @Transient private var file: File? = null

    fun save() {
        val f = file ?: return
        try {
            val temp = File(f.parentFile, f.name + ".tmp")
            temp.writeText(gson.toJson(this))
            if (!temp.renameTo(f)) { f.delete(); temp.renameTo(f) }
        } catch (e: Exception) {
            Log.d("Settings: couldn't save (${e.message})")
        }
    }

    companion object {
        private val gson = GsonBuilder().setPrettyPrinting().create()

        fun load(folder: File): Settings {
            val f = File(folder, "settings.json")
            val s = try {
                if (f.exists()) gson.fromJson(f.readText(), Settings::class.java) ?: Settings() else Settings()
            } catch (e: Exception) {
                Log.d("Settings: couldn't read (${e.message}); starting fresh")
                Settings()
            }
            // Gson leaves fields that are missing in old files as null, whatever Kotlin says.
            @Suppress("SENSELESS_COMPARISON")
            run {
                if (s.tvs == null) s.tvs = mutableListOf()
                if (s.apps == null) s.apps = QuickApp.defaults()
                if (s.channels == null) s.channels = Channel.defaults()
                for (tv in s.tvs) {
                    if (tv.customKeys == null || tv.customKeys.isEmpty()) tv.customKeys = CustomKey.defaults(tv.kind)
                    if (tv.kind == null) tv.kind = TvKind.AndroidTv
                }
            }
            s.file = f
            return s
        }
    }
}
