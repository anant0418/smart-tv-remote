package com.tvremote.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.tvremote.core.Cancellable
import com.tvremote.core.Controller
import com.tvremote.core.DiscoveredTv
import com.tvremote.core.Log
import com.tvremote.core.Scheduler
import com.tvremote.core.TvKind
import java.io.File
import java.net.Inet4Address

/** One controller for the whole app, so turning the phone doesn't drop the TV connection. */
object AppState {
    private val handler = Handler(Looper.getMainLooper())

    val scheduler = object : Scheduler {
        override fun post(action: () -> Unit) { handler.post(action) }
        override fun postDelayed(millis: Long, action: () -> Unit): Cancellable {
            val r = Runnable(action)
            handler.postDelayed(r, millis)
            return Cancellable { handler.removeCallbacks(r) }
        }
    }

    @Volatile private var instance: Controller? = null

    fun controller(context: Context): Controller = instance ?: synchronized(this) {
        instance ?: Controller(context.applicationContext.filesDir, scheduler).also {
            Log.sink = { line -> android.util.Log.d("TVRemote", line) }
            instance = it
            reportLastCrash(context.applicationContext.filesDir, it)
        }
    }
}

private const val CRASH_FILE = "last-crash.txt"

/** Keeps the reason when the app closes unexpectedly, so it can be shown on the next start. */
@Volatile private var crashLogInstalled = false

fun installCrashLog(folder: File) {
    if (crashLogInstalled) return
    crashLogInstalled = true
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        runCatching {
            val lines = listOf(error.toString()) + error.stackTrace.take(8).map { "  at $it" } +
                (error.cause?.let { listOf("Caused by: $it") } ?: emptyList())
            File(folder, CRASH_FILE).writeText(lines.joinToString("\n"))
        }
        previous?.uncaughtException(thread, error)
    }
}

private fun reportLastCrash(folder: File, controller: Controller) {
    val file = File(folder, CRASH_FILE)
    if (!file.exists()) return
    val text = runCatching { file.readText() }.getOrDefault("")
    file.delete()
    if (text.isNotBlank()) controller.showNotice("The app closed unexpectedly last time. If it happens again, send a screenshot of this:\n" + text.lines().take(3).joinToString("\n"))
}

/**
 * Finds Android TVs with Android's own mDNS (NSD) and keeps a multicast lock while the remote is
 * on screen, so SSDP replies from LG TVs get through too.
 */
class TvFinder(context: Context, private val onResults: (List<DiscoveredTv>) -> Unit) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var lock: WifiManager.MulticastLock? = null
    private var listener: NsdManager.DiscoveryListener? = null
    private val found = LinkedHashMap<String, DiscoveredTv>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private val main = Handler(Looper.getMainLooper())

    fun start() {
        if (listener != null) return
        lock = wifi.createMulticastLock("tvremote").apply { setReferenceCounted(false); acquire() }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { Log.d("mDNS: start failed $errorCode") }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { queue.add(info); resolveNext() }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post {
                    found.remove(info.serviceName)
                    onResults(found.values.toList())
                }
            }
        }
        listener = l
        try {
            nsd.discoverServices("_androidtvremote2._tcp", NsdManager.PROTOCOL_DNS_SD, l)
        } catch (e: Exception) {
            Log.d("mDNS: ${e.message}")
            listener = null
        }
    }

    fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        queue.clear()
        resolving = false
        runCatching { lock?.release() }
        lock = null
    }

    /** Android resolves one service at a time, so they wait in a queue. */
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving || listener == null) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    main.post {
                        resolving = false
                        resolveNext()
                    }
                }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) { main.post {
                    resolving = false
                    val address = if (Build.VERSION.SDK_INT >= 34) {
                        serviceInfo.hostAddresses.firstOrNull { it is Inet4Address } ?: serviceInfo.hostAddresses.firstOrNull()
                    } else serviceInfo.host
                    val host = address?.hostAddress
                    if (host != null && listener != null) {
                        found[serviceInfo.serviceName] = DiscoveredTv(serviceInfo.serviceName, host, TvKind.AndroidTv)
                        onResults(found.values.toList())
                    }
                    resolveNext()
                } }
            })
        } catch (e: Exception) {
            resolving = false
            Log.d("mDNS resolve: ${e.message}")
        }
    }
}
