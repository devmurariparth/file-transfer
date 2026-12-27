package com.filetransfer.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Direct RFC-6455 WebSocket client over raw TCP sockets bound to Android's Wi-Fi network
 * for private LAN / Hotspot addresses ONLY (192.168.x.x, 10.x.x.x, 172.16-31.x.x, 127.0.0.1).
 *
 * Benefits:
 * 1. Allows keeping `android:usesCleartextTraffic="false"` in AndroidManifest.xml (zero unencrypted public internet traffic).
 * 2. Explicitly binds to the active Wi-Fi Network so Android cellular data (4G/5G) never hijacks hotspot socket routing.
 */
class LanWebSocketClient(
    private val context: Context?,
    private val rawUrl: String,
    private val onOpen: (PeerTransport) -> Unit,
    private val onText: (String) -> Unit,
    private val onBinary: (ByteArray) -> Unit,
    private val onClosed: () -> Unit,
    private val onFailure: (String) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var socket: Socket? = null
    private var transport: LanSocketTransport? = null
    private var pingThread: Thread? = null

    fun connect() {
        if (running.getAndSet(true)) return
        thread(isDaemon = true, name = "ft-lan-ws-client") {
            var opened = false
            try {
                val uri = URI(rawUrl)
                val host = uri.host ?: throw IllegalArgumentException("Missing LAN host")
                val port = if (uri.port > 0) uri.port else 80
                if (!isPrivateLanHost(host)) {
                    throw SecurityException("Public hosts must use encrypted wss:// TLS")
                }

                val addr = InetAddress.getByName(host)
                val sock = createWifiBoundSocket(addr, port)
                socket = sock
                sock.tcpNoDelay = true
                sock.keepAlive = true
                sock.sendBufferSize = 2 * 1024 * 1024
                sock.receiveBufferSize = 2 * 1024 * 1024
                sock.soTimeout = 25_000

                val rawIn = BufferedInputStream(sock.getInputStream(), 1024 * 1024)
                val rawOut = BufferedOutputStream(sock.getOutputStream(), 1024 * 1024)
                performClientHandshake(uri, host, port, rawIn, rawOut)

                val peerTransport = LanSocketTransport(sock, rawOut)
                transport = peerTransport
                opened = true
                onOpen(peerTransport)

                // Periodic keepalive ping every 5 seconds to prevent Wi-Fi power-save sleep or router timeout
                pingThread = thread(isDaemon = true, name = "ft-lan-ws-ping") {
                    while (running.get() && !sock.isClosed) {
                        try {
                            Thread.sleep(5_000)
                            if (!running.get() || sock.isClosed) break
                            peerTransport.sendControlFrame(0x9, ByteArray(0))
                        } catch (_: Exception) {
                            break
                        }
                    }
                }

                val dataIn = DataInputStream(rawIn)
                val fragBuffer = ByteArrayOutputStream()
                var fragOpcode = -1

                while (running.get() && !sock.isClosed) {
                    val b0 = try { dataIn.readUnsignedByte() } catch (_: EOFException) { break }
                    val b1 = dataIn.readUnsignedByte()
                    val fin = (b0 and 0x80) != 0
                    val opcode = b0 and 0x0F
                    val masked = (b1 and 0x80) != 0
                    var payloadLen = (b1 and 0x7F).toLong()

                    if (payloadLen == 126L) {
                        payloadLen = dataIn.readUnsignedShort().toLong()
                    } else if (payloadLen == 127L) {
                        payloadLen = dataIn.readLong()
                    }
                    if (payloadLen < 0 || payloadLen > 64 * 1024 * 1024L) break

                    val maskKey = if (masked) ByteArray(4).also { dataIn.readFully(it) } else null
                    val payload = ByteArray(payloadLen.toInt())
                    dataIn.readFully(payload)
                    if (maskKey != null) {
                        val m0 = maskKey[0].toInt()
                        val m1 = maskKey[1].toInt()
                        val m2 = maskKey[2].toInt()
                        val m3 = maskKey[3].toInt()
                        val len = payload.size
                        var i = 0
                        while (i + 3 < len) {
                            payload[i] = (payload[i].toInt() xor m0).toByte()
                            payload[i + 1] = (payload[i + 1].toInt() xor m1).toByte()
                            payload[i + 2] = (payload[i + 2].toInt() xor m2).toByte()
                            payload[i + 3] = (payload[i + 3].toInt() xor m3).toByte()
                            i += 4
                        }
                        while (i < len) {
                            payload[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                            i++
                        }
                    }

                    when (opcode) {
                        0x8 -> {
                            peerTransport.sendControlFrame(0x8, ByteArray(0))
                            break
                        }
                        0x9 -> peerTransport.sendControlFrame(0xA, payload)
                        0xA -> {
                            // Pong keepalive response received from host
                        }
                        0x0 -> {
                            if (fragOpcode != -1) {
                                fragBuffer.write(payload)
                                if (fin) {
                                    val combined = fragBuffer.toByteArray()
                                    val op = fragOpcode
                                    fragBuffer.reset()
                                    fragOpcode = -1
                                    dispatch(op, combined)
                                }
                            }
                        }
                        0x1, 0x2 -> {
                            if (fin) {
                                dispatch(opcode, payload)
                            } else {
                                fragOpcode = opcode
                                fragBuffer.reset()
                                fragBuffer.write(payload)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (!opened && running.get()) {
                    onFailure(e.message ?: "Unable to connect on Wi-Fi / Hotspot")
                }
            } finally {
                val notifyClose = opened && running.getAndSet(false)
                try { pingThread?.interrupt() } catch (_: Exception) {}
                pingThread = null
                try { socket?.close() } catch (_: Exception) {}
                socket = null
                transport = null
                if (notifyClose) {
                    onClosed()
                }
            }
        }
    }

    fun close() {
        running.set(false)
        try { pingThread?.interrupt() } catch (_: Exception) {}
        pingThread = null
        transport?.close()
        try { socket?.close() } catch (_: Exception) {}
    }

    private fun dispatch(opcode: Int, payload: ByteArray) {
        if (opcode == 0x2) {
            onBinary(payload)
        } else if (opcode == 0x1) {
            onText(payload.toString(Charsets.UTF_8))
        }
    }

    private fun createWifiBoundSocket(addr: InetAddress, port: Int): Socket {
        val ctx = context
        if (ctx == null || addr.isLoopbackAddress) {
            return Socket().apply {
                tcpNoDelay = true
                keepAlive = true
                connect(InetSocketAddress(addr, port), 5_000)
            }
        }
        val wifiNet = findActiveWifiNetwork(ctx)
        val localWifiAddr = findLocalWifiInetAddress(ctx)

        if (wifiNet != null) {
            val sock = Socket()
            try {
                sock.tcpNoDelay = true
                sock.keepAlive = true
                wifiNet.bindSocket(sock)
                if (localWifiAddr != null) {
                    try { sock.bind(InetSocketAddress(localWifiAddr, 0)) } catch (_: Exception) {}
                }
                sock.connect(InetSocketAddress(addr, port), 5_000)
                return sock
            } catch (_: Exception) {
                try { sock.close() } catch (_: Exception) {}
                try {
                    val s2 = wifiNet.socketFactory.createSocket()
                    s2.tcpNoDelay = true
                    s2.keepAlive = true
                    s2.connect(InetSocketAddress(addr, port), 5_000)
                    return s2
                } catch (e2: Exception) {
                    throw IllegalStateException(
                        "Wi-Fi connection failed: cannot reach ${addr.hostAddress}:$port on Wi-Fi. Ensure both phones are on the same Wi-Fi/Hotspot (router AP isolation may be blocking device communication: ${e2.message})."
                    )
                }
            }
        }

        // If no Wi-Fi network was found and the target is a private LAN address:
        if (isPrivateLanHost(addr.hostAddress ?: "")) {
            val netType = getActiveNetworkSummary(ctx)
            throw IllegalStateException(
                "Phone is on $netType. Cannot connect to local offline sender ${addr.hostAddress} over mobile cellular data. Please connect both phones to the same Wi-Fi or turn on the sender's Hotspot."
            )
        }

        return Socket().apply {
            tcpNoDelay = true
            keepAlive = true
            connect(InetSocketAddress(addr, port), 5_000)
        }
    }

    private fun performClientHandshake(
        uri: URI,
        host: String,
        port: Int,
        rawIn: BufferedInputStream,
        rawOut: OutputStream
    ) {
        val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val wsKey = Base64.getEncoder().encodeToString(keyBytes)
        val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val query = uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: ""

        val req = buildString {
            append("GET ").append(path).append(query).append(" HTTP/1.1\r\n")
            append("Host: ").append(host).append(':').append(port).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n\r\n")
        }
        rawOut.write(req.toByteArray(Charsets.US_ASCII))
        rawOut.flush()

        val statusLine = readHttpLine(rawIn) ?: throw IllegalStateException("No HTTP response from peer")
        if (!statusLine.startsWith("HTTP/1.1 101")) {
            throw IllegalStateException("WebSocket upgrade failed: $statusLine")
        }

        var acceptHeader: String? = null
        var lines = 0
        while (true) {
            val line = readHttpLine(rawIn) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).trim().equals("sec-websocket-accept", ignoreCase = true)) {
                acceptHeader = line.substring(colon + 1).trim()
            }
            lines++
            if (lines > 64) break
        }

        val expectedSha = MessageDigest.getInstance("SHA-1")
            .digest((wsKey + WS_GUID).toByteArray(Charsets.US_ASCII))
        val expectedAccept = Base64.getEncoder().encodeToString(expectedSha)
        if (acceptHeader != expectedAccept) {
            throw IllegalStateException("WebSocket handshake validation failed")
        }
    }

    private fun readHttpLine(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return null
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 8192) return null
        }
        return buf.toString(Charsets.US_ASCII.name())
    }

    private class LanSocketTransport(
        private val socket: Socket,
        private val out: OutputStream
    ) : PeerTransport {
        private val writeLock = Any()
        private val maskRandom = SecureRandom()

        override fun sendText(text: String): Boolean {
            return writeClientFrame(0x1, text.toByteArray(Charsets.UTF_8))
        }

        override fun sendBinary(
            bytes: ByteArray,
            offset: Int,
            length: Int,
            inPlaceMaskAllowed: Boolean
        ): Boolean {
            val wholeArray = offset == 0 && length == bytes.size
            val slice = if (wholeArray) bytes else bytes.copyOfRange(offset, offset + length)
            return writeClientFrame(0x2, slice, inPlace = inPlaceMaskAllowed || !wholeArray)
        }

        fun sendControlFrame(opcode: Int, payload: ByteArray): Boolean {
            return writeClientFrame(opcode, payload, inPlace = false)
        }

        override fun queuedBytes(): Long = 0L

        override fun close() {
            try { socket.close() } catch (_: Exception) {}
        }

        private fun writeClientFrame(opcode: Int, payload: ByteArray, inPlace: Boolean = false): Boolean {
            return synchronized(writeLock) {
                try {
                    if (socket.isClosed) return false
                    out.write(0x80 or opcode)
                    val len = payload.size
                    when {
                        len < 126 -> out.write(0x80 or len)
                        len <= 65_535 -> {
                            out.write(0x80 or 126)
                            out.write((len ushr 8) and 0xFF)
                            out.write(len and 0xFF)
                        }
                        else -> {
                            out.write(0x80 or 127)
                            val longLen = len.toLong()
                            for (shift in 56 downTo 0 step 8) {
                                out.write(((longLen ushr shift) and 0xFF).toInt())
                            }
                        }
                    }
                    val mask = ByteArray(4).also { maskRandom.nextBytes(it) }
                    out.write(mask)
                    if (len > 0) {
                        val m0 = mask[0].toInt()
                        val m1 = mask[1].toInt()
                        val m2 = mask[2].toInt()
                        val m3 = mask[3].toInt()
                        val dst = if (inPlace) payload else ByteArray(len)
                        var i = 0
                        while (i + 3 < len) {
                            dst[i] = (payload[i].toInt() xor m0).toByte()
                            dst[i + 1] = (payload[i + 1].toInt() xor m1).toByte()
                            dst[i + 2] = (payload[i + 2].toInt() xor m2).toByte()
                            dst[i + 3] = (payload[i + 3].toInt() xor m3).toByte()
                            i += 4
                        }
                        while (i < len) {
                            dst[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
                            i++
                        }
                        out.write(dst)
                    }
                    out.flush()
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }
    }

    companion object {
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        @Volatile
        var overrideWifiNetwork: Network? = null

        fun findActiveWifiNetwork(context: Context): Network? {
            overrideWifiNetwork?.let { return it }
            return try {
                val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return null
                @Suppress("DEPRECATION")
                val networks = cm.allNetworks
                for (net in networks) {
                    val caps = cm.getNetworkCapabilities(net) ?: continue
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    ) {
                        return net
                    }
                }
                // Second pass: any active Wi-Fi network even if VPN/private DNS is present
                for (net in networks) {
                    val caps = cm.getNetworkCapabilities(net) ?: continue
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        return net
                    }
                }
                null
            } catch (_: Exception) {
                null
            }
        }

        fun findLocalWifiInetAddress(context: Context): InetAddress? {
            return try {
                val ifaces = java.net.NetworkInterface.getNetworkInterfaces()
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val name = iface.name.lowercase()
                    if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("softap") || name.startsWith("swlan") || name.startsWith("p2p") || name.startsWith("eth")) {
                        val addrs = iface.inetAddresses
                        while (addrs.hasMoreElements()) {
                            val a = addrs.nextElement()
                            if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) {
                                return a
                            }
                        }
                    }
                }
                null
            } catch (_: Exception) {
                null
            }
        }

        fun getActiveNetworkSummary(context: Context?): String {
            if (context == null) return "No network"
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return "Unknown network"
                val active = cm.activeNetwork ?: return "No active network"
                val caps = cm.getNetworkCapabilities(active) ?: return "Unknown network"
                when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data (Cellular 4G/5G)"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN Active"
                    else -> "Non-Wi-Fi Network"
                }
            } catch (_: Exception) {
                "Unknown network"
            }
        }

        fun isPrivateLanHost(host: String): Boolean {
            val h = host.trim().lowercase()
            if (h == "localhost" || h == "127.0.0.1" || h == "::1") return true
            if (h.endsWith(".local")) return true
            val parts = h.split(".")
            if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
                val a = parts[0].toInt()
                val b = parts[1].toInt()
                if (a == 10 || a == 127) return true
                if (a == 192 && b == 168) return true
                if (a == 172 && b in 16..31) return true
                if (a == 169 && b == 254) return true
                return false
            }
            return try {
                val resolved = InetAddress.getByName(h)
                resolved.isSiteLocalAddress || resolved.isLoopbackAddress || resolved.isLinkLocalAddress
            } catch (_: Exception) {
                false
            }
        }

        fun isPrivateWebSocketUrl(url: String): Boolean {
            return try {
                val uri = URI(url)
                val host = uri.host ?: return false
                uri.scheme.equals("ws", ignoreCase = true) && isPrivateLanHost(host)
            } catch (_: Exception) {
                false
            }
        }
    }
}
