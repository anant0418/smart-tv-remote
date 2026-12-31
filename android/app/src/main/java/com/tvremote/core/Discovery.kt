package com.tvremote.core

import com.google.gson.JsonParser
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class DiscoveredTv(val name: String, val host: String, val kind: TvKind) {
    /** A name made from the address because the TV's own name isn't known yet. */
    val hasGenericName: Boolean get() = name.endsWith("($host)")

    companion object {
        fun genericName(kind: TvKind, host: String) = if (kind == TvKind.Lg) "LG TV ($host)" else "Android TV ($host)"
    }
}

object LocalNetwork {
    /** This phone's IPv4 addresses on networks that are up (Wi‑Fi, Ethernet), with prefix lengths. */
    fun interfaces(): List<Pair<Inet4Address, Int>> {
        val result = ArrayList<Pair<Inet4Address, Int>>()
        val all = try { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() } catch (_: Exception) { emptyList() }
        for (nic in all) {
            try {
                if (!nic.isUp || nic.isLoopback || nic.isPointToPoint) continue
                val name = nic.name.lowercase()
                // Mobile data and VPNs are not the home network.
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun") || name.startsWith("ppp")) continue
                for (a in nic.interfaceAddresses) {
                    val ip = a.address as? Inet4Address ?: continue
                    if (ip.isLoopbackAddress || ip.isLinkLocalAddress) continue
                    result.add(ip to a.networkPrefixLength.toInt())
                }
            } catch (_: Exception) {}
        }
        return result
    }

    /** Every host address on those networks (a /22 at most; bigger ones scan the /24). */
    fun hosts(): List<String> {
        val hosts = LinkedHashSet<String>()
        for ((address, prefix) in interfaces()) {
            val p = if (prefix < 22 || prefix > 30) 24 else prefix
            val own = toInt(address)
            val mask = if (p == 0) 0 else (-1 shl (32 - p))
            val base = own and mask
            val count = (mask.inv()).toLong()
            for (i in 1 until count) {
                val ip = (base + i).toInt()
                if (ip != own) hosts.add(fromInt(ip))
            }
        }
        return hosts.toList()
    }

    private fun toInt(a: Inet4Address): Int = a.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }
    private fun fromInt(v: Int) = "${v ushr 24 and 255}.${v ushr 16 and 255}.${v ushr 8 and 255}.${v and 255}"
}

/**
 * Finds TVs without multicast: tries every address on this network for the ports the TVs listen
 * on. Android TV / Google TV: 6466; LG webOS: 3001 (wss) or 3000 (ws), confirmed with a webOS
 * hello. Plain outgoing TCP, which routers and "client isolation" settings rarely block, unlike
 * multicast replies. Results arrive on the main thread.
 */
class NetworkScan(private val poster: Poster, private val onFound: (List<DiscoveredTv>) -> Unit, private val onScanning: (Boolean) -> Unit = {}) {
    private val found = LinkedHashMap<String, DiscoveredTv>()
    private val scanning = AtomicBoolean(false)
    @Volatile private var lastScan = 0L

    val isScanning get() = scanning.get()

    /** Scans now, unless a scan is running or one finished in the last 15 seconds. */
    fun scan() {
        if (System.currentTimeMillis() - lastScan < 15_000) return
        if (!scanning.compareAndSet(false, true)) return
        poster.post { onScanning(true) }
        Thread({
            val seen = ArrayList<DiscoveredTv>()
            try {
                val hosts = LocalNetwork.hosts()
                Log.d("Scan: ${LocalNetwork.interfaces().joinToString { "${it.first.hostAddress}/${it.second}" }}, ${hosts.size} addresses")
                val pool = Executors.newFixedThreadPool(48)
                for (ip in hosts) pool.execute {
                    try {
                        checkHost(ip)?.let { tv ->
                            synchronized(seen) { seen.add(tv) }
                            poster.post { add(tv) }
                        }
                    } catch (e: Exception) {
                        Log.d("Scan: $ip failed: ${e.message}")
                    }
                }
                pool.shutdown()
                pool.awaitTermination(90, TimeUnit.SECONDS)
                Log.d("Scan: found " + if (seen.isEmpty()) "no TV" else seen.joinToString { "${it.name} at ${it.host}" })
            } catch (e: Exception) {
                Log.d("Scan failed: ${e.message}")
            } finally {
                poster.post {
                    found.keys.filter { h -> seen.none { it.host == h } }.forEach { found.remove(it) }
                    lastScan = System.currentTimeMillis()
                    scanning.set(false)
                    publish()
                    onScanning(false)
                }
            }
        }, "tv-scan").apply { isDaemon = true }.start()
    }

    private fun add(tv: DiscoveredTv) {
        val existing = found[tv.host]
        if (existing != null && !existing.hasGenericName && tv.hasGenericName) return
        found[tv.host] = tv
        publish()
    }

    private fun publish() = onFound(found.values.sortedBy { it.name.lowercase() })

    companion object {
        fun checkHost(ip: String): DiscoveredTv? {
            val ports = listOf(6466, 3001, 3000)
            val open = BooleanArray(ports.size)
            val threads = ports.mapIndexed { i, port -> Thread { open[i] = portOpen(ip, port) }.apply { start() } }
            threads.forEach { it.join() }
            if (open[0]) {
                Log.d("Scan: $ip has port 6466 open (Android TV remote)")
                return DiscoveredTv(castName(ip) ?: DiscoveredTv.genericName(TvKind.AndroidTv, ip), ip, TvKind.AndroidTv)
            }
            if (open[1] || open[2]) {
                var name: String? = null
                if (open[1]) name = identifyLg(ip, URI("wss://$ip:3001"))
                if (name == null && open[2]) name = identifyLg(ip, URI("ws://$ip:3000"))
                if (name != null) return DiscoveredTv(name, ip, TvKind.Lg)
                Log.d("Scan: $ip has an LG port open but didn't answer the webOS hello")
            }
            return null
        }

        private fun portOpen(ip: String, port: Int): Boolean = try {
            Socket().use { it.connect(InetSocketAddress(ip, port), 1000) }
            true
        } catch (_: Exception) {
            false
        }

        /** Android TVs with Chromecast built in tell their name on port 8008. */
        private fun castName(ip: String): String? = try {
            val c = URI("http://$ip:8008/setup/eureka_info?params=name").toURL().openConnection() as HttpURLConnection
            c.connectTimeout = 1500
            c.readTimeout = 1500
            val text = c.inputStream.bufferedReader().use { it.readText() }
            JsonParser.parseString(text).asJsonObject.str("name")?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }

        /** Says hello; a webOS TV answers. Returns its model name, or null if it isn't webOS. Blocks up to 5 s. */
        internal fun identifyLg(ip: String, uri: URI): String? {
            val generic = DiscoveredTv.genericName(TvKind.Lg, ip)
            val result = AtomicReference<String?>(null)
            val isWebOs = AtomicBoolean(false)
            val done = CountDownLatch(1)
            val direct = Poster { it() }
            val socket = WebSocket(uri, direct, connectTimeoutMs = 3000)
            socket.listener = object : WebSocket.Listener {
                override fun onOpen() = socket.send("{\"id\":\"hello\",\"type\":\"hello\",\"payload\":{}}")
                override fun onText(text: String) {
                    val message = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
                    when (message.str("id")) {
                        "hello" -> if (message.str("type") == "hello") {
                            isWebOs.set(true)
                            socket.send("{\"id\":\"info\",\"type\":\"request\",\"uri\":\"ssap://system/getSystemInfo\",\"payload\":{}}")
                        }
                        "info" -> {
                            val model = message.obj("payload")?.str("modelName")?.trim()
                            result.set(if (model.isNullOrEmpty()) generic else "LG $model")
                            done.countDown()
                        }
                    }
                }
                override fun onClosed(reason: String?) {
                    if (!isWebOs.get()) Log.d("Scan: $uri closed before hello: ${reason ?: "closed"}")
                    done.countDown()
                }
            }
            socket.start()
            done.await(5, TimeUnit.SECONDS)
            socket.dispose()
            return result.get() ?: if (isWebOs.get()) generic else null
        }
    }
}

/** Finds LG TVs with SSDP. Results arrive on the main thread. Needs a multicast lock on Android. */
class SsdpBrowser(private val poster: Poster, private val onFound: (List<DiscoveredTv>) -> Unit) {
    private val found = LinkedHashMap<String, Pair<DiscoveredTv, Long>>()
    private val running = AtomicBoolean(false)

    fun search() {
        if (!running.compareAndSet(false, true)) return
        Thread({
            val replies = LinkedHashMap<String, String?>()
            try {
                DatagramSocket().use { socket ->
                    socket.soTimeout = 500
                    val request = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
                        "ST: urn:lge-com:service:webos-second-screen:1\r\n\r\n").toByteArray(Charsets.US_ASCII)
                    val target = InetAddress.getByName("239.255.255.250")
                    repeat(2) { socket.send(DatagramPacket(request, request.size, target, 1900)) }
                    val deadline = System.currentTimeMillis() + 3000
                    val buffer = ByteArray(4096)
                    while (System.currentTimeMillis() < deadline) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        if (!text.contains("webos-second-screen", ignoreCase = true)) continue
                        val location = text.split("\r\n").firstOrNull { it.startsWith("location:", ignoreCase = true) }?.substring(9)?.trim()
                        replies[packet.address.hostAddress ?: continue] = location
                    }
                }
            } catch (e: Exception) {
                Log.d("SSDP failed: ${e.message}")
            }
            val tvs = replies.map { (ip, location) ->
                DiscoveredTv(location?.let { friendlyName(it) } ?: DiscoveredTv.genericName(TvKind.Lg, ip), ip, TvKind.Lg)
            }
            poster.post {
                val now = System.currentTimeMillis()
                tvs.forEach { found[it.host] = it to now }
                found.entries.removeAll { now - it.value.second > 10 * 60_000 }
                running.set(false)
                onFound(found.values.map { it.first }.sortedBy { it.name.lowercase() })
            }
        }, "ssdp").apply { isDaemon = true }.start()
    }

    private fun friendlyName(location: String): String? = try {
        val c = URI(location).toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 2000
        c.readTimeout = 2000
        val xml = c.inputStream.bufferedReader().use { it.readText() }
        val start = xml.indexOf("<friendlyName>")
        val end = xml.indexOf("</friendlyName>")
        if (start < 0 || end <= start) null
        else xml.substring(start + 14, end).replace("&amp;", "&").replace("&apos;", "'").replace("&quot;", "\"").trim().takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }
}
