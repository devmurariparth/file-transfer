package com.filetransfer.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

data class DiscoveredNearbyPeer(
    val code: String,
    val name: String,
    val avatar: AvatarChoice,
    val ip: String,
    val port: Int,
    val lastSeenMs: Long = System.currentTimeMillis(),
    val source: String = "Wi-Fi LAN",
    val rssi: Int? = null,
    val hotspotSsid: String? = null,
    val hotspotPassphrase: String? = null,
    val isStandby: Boolean = false
) {
    val wsUrl: String get() = "ws://$ip:$port"
    val proximityLabel: String
        get() = when {
            rssi != null && rssi >= -56 -> "Very Close • ~1m"
            rssi != null && rssi >= -74 -> "Nearby • ${rssi} dBm"
            rssi != null -> "In Range • ${rssi} dBm"
            else -> source
        }
}

/**
 * Zero-config local Wi-Fi / Hotspot peer discovery using:
 * 1. Wi-Fi Network-bound UDP broadcast + /24 subnet unicast probes + hotspot gateway probes
 *    (works even when 4G/5G Mobile Data is active alongside a Wi-Fi Hotspot without Internet!)
 * 2. Android NsdManager (mDNS) discovery with serialized resolution
 * 3. Continuous Nearby Radar discovery for Quick Connect
 */
class LocalPeerDiscovery(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var advertiseJob: Job? = null
    private var udpListenSocket: DatagramSocket? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private val nsdRegistrationActive = AtomicBoolean(false)
    private var multicastLock: WifiManager.MulticastLock? = null

    fun startAdvertising(
        code: String,
        tcpPort: Int,
        deviceName: String = "Android Device",
        avatar: AvatarChoice = AvatarChoice.BOY_BEARD
    ) {
        stopAdvertising()
        acquireMulticastLock()
        val safeName = deviceName.replace("|", " ").trim().take(28).ifEmpty { "Android Device" }
        registerNsdService(code, tcpPort, safeName, avatar)

        val announcePayload = "FT2|$code|$tcpPort|$safeName|${avatar.id}|1".toByteArray(Charsets.UTF_8)

        advertiseJob = scope.launch {
            val socket = bindReusableUdpSocket(DISCOVERY_PORT)
                ?: bindReusableUdpSocket(0)
                ?: return@launch
            udpListenSocket = socket

            // Respond immediately to both targeted FT_PROBE|<code> and radar FT_SCAN probes
            launch {
                val buf = ByteArray(512)
                val probePrefix = "FT_PROBE|$code"
                while (isActive && !socket.isClosed) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                        if (msg == probePrefix || msg == "FT_SCAN") {
                            socket.send(
                                DatagramPacket(announcePayload, announcePayload.size, packet.address, packet.port)
                            )
                        }
                    } catch (_: Exception) {
                        if (socket.isClosed) break
                    }
                }
            }

            // Periodically announce across Wi-Fi / Hotspot broadcast addresses
            while (isActive && !socket.isClosed) {
                for (addr in getBroadcastTargets()) {
                    try {
                        socket.send(DatagramPacket(announcePayload, announcePayload.size, addr, DISCOVERY_PORT))
                    } catch (_: Exception) {}
                }
                delay(500)
            }
        }
    }

    fun stopAdvertising() {
        advertiseJob?.cancel()
        advertiseJob = null
        try { udpListenSocket?.close() } catch (_: Exception) {}
        udpListenSocket = null
        unregisterNsdService()
        releaseMulticastLock()
    }

    suspend fun discoverSenderUrl(targetCode: String, timeoutMs: Long = 12_000L): String? {
        acquireMulticastLock()
        val found = CompletableDeferred<String>()
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        var discoveryListener: NsdManager.DiscoveryListener? = null
        val resolveBusy = AtomicBoolean(false)

        val udpJob = scope.launch {
            val socket = bindReusableUdpSocket(0)?.apply { soTimeout = 450 } ?: return@launch
            val listenOnPortSocket = bindReusableUdpSocket(DISCOVERY_PORT)?.apply { soTimeout = 450 }

            val done = AtomicBoolean(false)
            val probeBytes = "FT_PROBE|$targetCode".toByteArray(Charsets.UTF_8)
            val priorityTargets = (getBroadcastTargets() + getHotspotGatewayTargets()).distinct()
            val subnetTargets = getSubnetUnicastTargets()

            fun handlePacket(packet: DatagramPacket) {
                val peer = parseBeacon(packet) ?: return
                if (peer.code == targetCode && !done.getAndSet(true)) {
                    found.complete(peer.wsUrl)
                }
            }

            launch {
                val buf = ByteArray(512)
                while (isActive && !done.get() && !found.isCompleted) {
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        socket.receive(p)
                        handlePacket(p)
                    } catch (_: Exception) {}
                }
            }

            if (listenOnPortSocket != null) {
                launch {
                    val buf = ByteArray(512)
                    while (isActive && !done.get() && !found.isCompleted) {
                        try {
                            val p = DatagramPacket(buf, buf.size)
                            listenOnPortSocket.receive(p)
                            handlePacket(p)
                        } catch (_: Exception) {}
                    }
                }
            }

            // Subnet unicast sweep catches hotspots/routers where broadcast packets are dropped
            launch {
                var round = 0
                while (isActive && !done.get() && !found.isCompleted && subnetTargets.isNotEmpty() && round < 4) {
                    for (addr in subnetTargets) {
                        if (done.get() || found.isCompleted) break
                        try {
                            socket.send(DatagramPacket(probeBytes, probeBytes.size, addr, DISCOVERY_PORT))
                        } catch (_: Exception) {}
                    }
                    round++
                    delay(1800)
                }
            }

            try {
                while (isActive && !done.get() && !found.isCompleted) {
                    for (addr in priorityTargets) {
                        try {
                            socket.send(DatagramPacket(probeBytes, probeBytes.size, addr, DISCOVERY_PORT))
                        } catch (_: Exception) {}
                    }
                    delay(450)
                }
            } finally {
                done.set(true)
                try { socket.close() } catch (_: Exception) {}
                try { listenOnPortSocket?.close() } catch (_: Exception) {}
            }
        }

        if (nsd != null) {
            try {
                val resolveQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
                fun drainResolveQueue() {
                    if (!resolveBusy.compareAndSet(false, true)) return
                    val next = resolveQueue.poll()
                    if (next == null) {
                        resolveBusy.set(false)
                        return
                    }
                    try {
                        @Suppress("DEPRECATION")
                        nsd.resolveService(next, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                                resolveBusy.set(false)
                                drainResolveQueue()
                            }

                            override fun onServiceResolved(info: NsdServiceInfo) {
                                resolveBusy.set(false)
                                @Suppress("DEPRECATION")
                                val ip = info.host?.hostAddress
                                val port = info.port
                                if (!ip.isNullOrBlank() && port > 0) {
                                    found.complete("ws://$ip:$port")
                                }
                                drainResolveQueue()
                            }
                        })
                    } catch (_: Exception) {
                        resolveBusy.set(false)
                        drainResolveQueue()
                    }
                }

                val dl = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) {}
                    override fun onServiceFound(service: NsdServiceInfo) {
                        if (service.serviceName.startsWith("FT_$targetCode")) {
                            resolveQueue.offer(service)
                            drainResolveQueue()
                        }
                    }
                    override fun onServiceLost(service: NsdServiceInfo) {}
                    override fun onDiscoveryStopped(serviceType: String) {}
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                        try { nsd.stopServiceDiscovery(this) } catch (_: Exception) {}
                    }
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                }
                discoveryListener = dl
                nsd.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, dl)
            } catch (_: Exception) {}
        }

        return try {
            withTimeoutOrNull(timeoutMs) { found.await() }
        } finally {
            udpJob.cancel()
            if (nsd != null && discoveryListener != null) {
                try { nsd.stopServiceDiscovery(discoveryListener) } catch (_: Exception) {}
            }
            releaseMulticastLock()
        }
    }

    /**
     * Streams live nearby senders discovered via Wi-Fi UDP + mDNS/NSD (for macOS/iOS/Windows/Android parity).
     * Automatically pauses after [maxScanDurationMs] (default 45s) to preserve mobile battery life.
     */
    fun scanNearbySenders(maxScanDurationMs: Long = RADAR_SCAN_WINDOW_MS): Flow<List<DiscoveredNearbyPeer>> = flow {
        acquireMulticastLock()
        val peers = ConcurrentHashMap<String, DiscoveredNearbyPeer>()
        val socket = bindReusableUdpSocket(0)?.apply { soTimeout = 450 }
        val listenSocket = bindReusableUdpSocket(DISCOVERY_PORT)?.apply { soTimeout = 450 }
        val scanBytes = "FT_SCAN".toByteArray(Charsets.UTF_8)
        val selfIps = getWifiLanIps().toSet()

        val receiveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        // Also run mDNS/DNS-SD discovery so macOS/iOS NWListener & Windows Dnssd devices appear cleanly
        val nsd = try { context.getSystemService(Context.NSD_SERVICE) as? NsdManager } catch (_: Exception) { null }
        var radarNsdListener: NsdManager.DiscoveryListener? = null
        val nsdActive = AtomicBoolean(false)
        val nsdResolveBusy = AtomicBoolean(false)
        val nsdQueue = ConcurrentLinkedQueue<NsdServiceInfo>()

        fun drainRadarNsdQueue() {
            val mgr = nsd ?: return
            if (!nsdResolveBusy.compareAndSet(false, true)) return
            val next = nsdQueue.poll()
            if (next == null) {
                nsdResolveBusy.set(false)
                return
            }
            try {
                @Suppress("DEPRECATION")
                mgr.resolveService(next, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        nsdResolveBusy.set(false)
                        drainRadarNsdQueue()
                    }
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        nsdResolveBusy.set(false)
                        try {
                            @Suppress("DEPRECATION")
                            val ip = info.host?.hostAddress
                            val port = info.port
                            val code = info.serviceName.removePrefix("FT_").filter { it.isDigit() }.take(6)
                            if (!ip.isNullOrBlank() && ip !in selfIps && port > 0 && code.length == 6) {
                                val attrName = info.attributes["name"]?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
                                val attrAvatar = info.attributes["avatar"]?.toString(Charsets.UTF_8)
                                peers["$ip:$port"] = DiscoveredNearbyPeer(
                                    code = code,
                                    name = attrName ?: "Bonjour Device ($ip)",
                                    avatar = AvatarChoice.fromId(attrAvatar),
                                    ip = ip,
                                    port = port,
                                    lastSeenMs = System.currentTimeMillis(),
                                    source = "mDNS Bonjour"
                                )
                            }
                        } catch (_: Exception) {}
                        drainRadarNsdQueue()
                    }
                })
            } catch (_: Exception) {
                nsdResolveBusy.set(false)
                drainRadarNsdQueue()
            }
        }

        if (nsd != null) {
            try {
                val dl = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) {
                        nsdActive.set(true)
                    }
                    override fun onServiceFound(service: NsdServiceInfo) {
                        if (service.serviceName.startsWith("FT_")) {
                            nsdQueue.offer(service)
                            drainRadarNsdQueue()
                        }
                    }
                    override fun onServiceLost(service: NsdServiceInfo) {}
                    override fun onDiscoveryStopped(serviceType: String) {
                        nsdActive.set(false)
                    }
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                        nsdActive.set(false)
                    }
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                        nsdActive.set(false)
                    }
                }
                radarNsdListener = dl
                nsd.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, dl)
            } catch (_: Exception) {}
        }

        fun ingest(packet: DatagramPacket) {
            val peer = parseBeacon(packet) ?: return
            if (peer.ip in selfIps) return
            // Deduplicate stale codes from the same peer IP + name
            peers.entries.removeIf { (_, existing) ->
                existing.ip == peer.ip && existing.name == peer.name && existing.port != peer.port
            }
            peers["${peer.ip}:${peer.port}"] = peer.copy(lastSeenMs = System.currentTimeMillis())
        }

        val r1 = if (socket != null) {
            receiveScope.launch {
                val buf = ByteArray(512)
                while (isActive && !socket.isClosed) {
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        socket.receive(p)
                        ingest(p)
                    } catch (_: Exception) {}
                }
            }
        } else null

        val r2 = if (listenSocket != null) {
            receiveScope.launch {
                val buf = ByteArray(512)
                while (isActive && !listenSocket.isClosed) {
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        listenSocket.receive(p)
                        ingest(p)
                    } catch (_: Exception) {}
                }
            }
        } else null

        val subnetSweep = if (socket != null) {
            receiveScope.launch {
                val targets = getSubnetUnicastTargets()
                var ticks = 0
                while (isActive && !socket.isClosed) {
                    if (ticks % 4 == 0) {
                        for (addr in targets) {
                            if (!isActive || socket.isClosed) break
                            try {
                                socket.send(DatagramPacket(scanBytes, scanBytes.size, addr, DISCOVERY_PORT))
                            } catch (_: Exception) {}
                        }
                    }
                    ticks++
                    delay(900)
                }
            }
        } else null

        try {
            val targets = (getBroadcastTargets() + getHotspotGatewayTargets()).distinct()
            val scanStartedAt = System.currentTimeMillis()
            while (System.currentTimeMillis() - scanStartedAt < maxScanDurationMs) {
                if (socket != null && !socket.isClosed) {
                    for (addr in targets) {
                        try {
                            socket.send(DatagramPacket(scanBytes, scanBytes.size, addr, DISCOVERY_PORT))
                        } catch (_: Exception) {}
                    }
                }
                val now = System.currentTimeMillis()
                peers.entries.removeIf { now - it.value.lastSeenMs > 9_000L }
                emit(peers.values.sortedByDescending { it.lastSeenMs })
                delay(650)
            }
        } finally {
            r1?.cancel()
            r2?.cancel()
            subnetSweep?.cancel()
            if (nsd != null && radarNsdListener != null && nsdActive.compareAndSet(true, false)) {
                try { nsd.stopServiceDiscovery(radarNsdListener) } catch (_: Exception) {}
            }
            try { socket?.close() } catch (_: Exception) {}
            try { listenSocket?.close() } catch (_: Exception) {}
            releaseMulticastLock()
        }
    }.flowOn(Dispatchers.IO)

    fun getLocalIpSummary(): String {
        val wifiIps = getWifiLanIps()
        if (wifiIps.isNotEmpty()) return wifiIps.joinToString(", ")
        return ""
    }

    fun getHotspotInterfaceIps(): List<String> {
        val apIps = mutableListOf<String>()
        val secondaryIps = mutableListOf<String>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val n = iface.name.lowercase()
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("dummy")) {
                    continue
                }
                val isHotspotIface = n.startsWith("ap") ||
                    n.startsWith("softap") ||
                    n.startsWith("swlan") ||
                    n.startsWith("wlan1") ||
                    n.startsWith("wlan2") ||
                    n.startsWith("p2p")
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (isHotspotIface) {
                            apIps.add(ip)
                        } else if (ip == "192.168.43.1" || ip == "192.168.49.1") {
                            secondaryIps.add(ip)
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return (apIps + secondaryIps).distinct()
    }

    private fun getWifiLanIps(): List<String> {
        val preferred = mutableListOf<String>()
        val fallbackLan = mutableListOf<String>()
        try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val wifiNet = LanWebSocketClient.findActiveWifiNetwork(context)
            if (cm != null && wifiNet != null) {
                val lp: LinkProperties? = cm.getLinkProperties(wifiNet)
                lp?.linkAddresses?.forEach { la ->
                    val addr = la.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        addr.hostAddress?.let { preferred.add(it) }
                    }
                }
            }
        } catch (_: Exception) {}

        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val n = iface.name.lowercase()
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("dummy")) {
                    continue
                }
                val isWifiOrAp = n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("softap") || n.startsWith("swlan") || n.startsWith("p2p") || n.startsWith("eth")
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (isWifiOrAp) preferred.add(ip) else fallbackLan.add(ip)
                    }
                }
            }
        } catch (_: Exception) {}

        return (preferred + fallbackLan).distinct()
    }

    private fun parseBeacon(packet: DatagramPacket): DiscoveredNearbyPeer? {
        val text = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
        val ip = packet.address?.hostAddress ?: return null
        return parseBeaconText(text, ip)
    }

    private fun bindReusableUdpSocket(port: Int): DatagramSocket? {
        return try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(port))
                bindSocketToWifi(this)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun bindSocketToWifi(socket: DatagramSocket) {
        val wifiNet: Network = LanWebSocketClient.findActiveWifiNetwork(context) ?: return
        try {
            wifiNet.bindSocket(socket)
        } catch (_: Exception) {}
    }

    private fun getBroadcastTargets(): List<InetAddress> {
        val list = mutableListOf<InetAddress>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val n = iface.name.lowercase()
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun")) continue
                for (ia in iface.interfaceAddresses) {
                    ia.broadcast?.let { list.add(it) }
                }
            }
        } catch (_: Exception) {}
        // Put directed subnet broadcasts BEFORE global 255.255.255.255
        for (ip in getWifiLanIps()) {
            val parts = ip.split(".")
            if (parts.size == 4) {
                try { list.add(InetAddress.getByName("${parts[0]}.${parts[1]}.${parts[2]}.255")) } catch (_: Exception) {}
            }
        }
        try { list.add(InetAddress.getByName("255.255.255.255")) } catch (_: Exception) {}
        return list.distinct()
    }

    private fun getSubnetUnicastTargets(): List<InetAddress> {
        val selfIps = getWifiLanIps().toSet()
        val list = mutableListOf<InetAddress>()
        for (ip in selfIps) {
            val parts = ip.split(".")
            if (parts.size != 4) continue
            val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
            val selfLast = parts[3].toIntOrNull() ?: -1
            // Only sweep private RFC-1918 /24 subnets
            val a = parts[0].toIntOrNull() ?: continue
            val b = parts[1].toIntOrNull() ?: continue
            val isPrivate = (a == 192 && b == 168) || a == 10 || (a == 172 && b in 16..31)
            if (!isPrivate) continue
            for (host in 1..254) {
                if (host == selfLast) continue
                try {
                    list.add(InetAddress.getByName("$prefix.$host"))
                } catch (_: Exception) {}
            }
        }
        return list
    }

    private fun getHotspotGatewayTargets(): List<InetAddress> {
        val list = mutableListOf<InetAddress>()
        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val gw = wifi?.dhcpInfo?.gateway ?: 0
            if (gw != 0) {
                val bytes = byteArrayOf(
                    (gw and 0xFF).toByte(),
                    ((gw shr 8) and 0xFF).toByte(),
                    ((gw shr 16) and 0xFF).toByte(),
                    ((gw shr 24) and 0xFF).toByte()
                )
                list.add(InetAddress.getByAddress(bytes))
            }
        } catch (_: Exception) {}
        for (ip in getWifiLanIps()) {
            val parts = ip.split(".")
            if (parts.size == 4) {
                try { list.add(InetAddress.getByName("${parts[0]}.${parts[1]}.${parts[2]}.1")) } catch (_: Exception) {}
            }
        }
        listOf("192.168.43.1", "192.168.49.1", "192.168.137.1", "192.168.0.1", "192.168.1.1").forEach { ip ->
            try { list.add(InetAddress.getByName(ip)) } catch (_: Exception) {}
        }
        return list.distinct()
    }

    private fun registerNsdService(
        code: String,
        port: Int,
        deviceName: String,
        avatar: AvatarChoice
    ) {
        try {
            val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = nsd
            val info = NsdServiceInfo().apply {
                serviceName = "FT_$code"
                serviceType = NSD_SERVICE_TYPE
                setPort(port)
                setAttribute("v", "1")
                setAttribute("name", deviceName.take(24))
                setAttribute("os", "android")
                setAttribute("avatar", avatar.id)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                    nsdRegistrationActive.set(true)
                }
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    nsdRegistrationActive.set(false)
                }
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                    nsdRegistrationActive.set(false)
                }
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    nsdRegistrationActive.set(false)
                }
            }
            registrationListener = listener
            nsdRegistrationActive.set(true)
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            nsdRegistrationActive.set(false)
        }
    }

    private fun unregisterNsdService() {
        val mgr = nsdManager
        val listener = registrationListener
        if (mgr != null && listener != null && nsdRegistrationActive.compareAndSet(true, false)) {
            try { mgr.unregisterService(listener) } catch (_: Exception) {}
        }
        registrationListener = null
    }

    private fun acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                multicastLock = wifi?.createMulticastLock("FileTransferLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) multicastLock?.acquire()
        } catch (_: Exception) {}
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Exception) {}
    }

    companion object {
        const val DISCOVERY_PORT = 38451
        const val RADAR_SCAN_WINDOW_MS = 45_000L
        private const val NSD_SERVICE_TYPE = "_filetransfer._tcp."

        fun parseBeaconText(text: String, sourceIp: String): DiscoveredNearbyPeer? {
            val parts = text.trim().split("|")
            return when {
                parts.size >= 5 && parts[0] == "FT2" -> {
                    val code = parts[1].filter { it.isDigit() }
                    val port = parts[2].toIntOrNull() ?: return null
                    if (code.length != 6 || port <= 0) return null
                    val osHint = parts.getOrNull(5)
                    val sourceLabel = when (osHint) {
                        "win", "mac", "desktop" -> "Desktop LAN"
                        "ios" -> "iPhone / iPad LAN"
                        else -> "Wi-Fi LAN"
                    }
                    val isStandby = parts.getOrNull(6) == "standby"
                    DiscoveredNearbyPeer(
                        code = code,
                        name = parts[3].ifBlank { "Nearby Device" },
                        avatar = AvatarChoice.fromId(parts[4]),
                        ip = sourceIp,
                        port = port,
                        source = sourceLabel,
                        isStandby = isStandby
                    )
                }
                parts.size == 3 && parts[0] == "FT1" -> {
                    val code = parts[1].filter { it.isDigit() }
                    val port = parts[2].toIntOrNull() ?: return null
                    if (code.length != 6 || port <= 0) return null
                    DiscoveredNearbyPeer(
                        code = code,
                        name = "Nearby Device ($sourceIp)",
                        avatar = AvatarChoice.BOY_BEARD,
                        ip = sourceIp,
                        port = port
                    )
                }
                else -> null
            }
        }
    }
}
