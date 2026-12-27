package com.filetransfer.app.data

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

interface PeerTransport {
    val maxChunkBytes: Int
        get() = 1_048_576
    val usesRawControlJson: Boolean
        get() = false
    val transportLabel: String
        get() = "Direct Wi-Fi / Relay"

    fun sendText(text: String): Boolean
    fun sendBinary(
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size,
        inPlaceMaskAllowed: Boolean = false
    ): Boolean
    fun queuedBytes(): Long
    fun close()
}

/**
 * Embedded RFC-6455 WebSocket server running inside the sender Android device so two devices
 * on the same Wi-Fi or Hotspot can connect and transfer files with zero external server setup.
 *
 * Security hardening:
 * - Pre-authentication isolation: ignores all text/binary payloads before `join-room` succeeds
 * - Per-IP brute-force lockout after 5 wrong 6-digit PIN attempts
 * - Socket timeout while awaiting `join-room` so unauthenticated sockets cannot linger
 */
class LocalRelayServer(
    private val expectedCode: String,
    private val localNameProvider: () -> String? = { null },
    private val onClientJoined: (peerName: String, transport: PeerTransport) -> Unit,
    private val onClientText: (String) -> Unit,
    private val onClientBinary: (ByteArray) -> Unit,
    private val onClientClosed: () -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private var activeTransport: SocketWebSocketTransport? = null

    private data class FailureRecord(val count: Int, val blockedUntilMs: Long)
    private val failedAttempts = ConcurrentHashMap<String, FailureRecord>()

    val listeningPort: Int
        get() = serverSocket?.localPort ?: 0

    fun start(): Int {
        if (running.getAndSet(true)) return listeningPort
        val ss = ServerSocket(0, 8, InetAddress.getByName("0.0.0.0")).apply {
            reuseAddress = true
        }
        serverSocket = ss

        thread(isDaemon = true, name = "ft-local-ws-accept") {
            while (running.get()) {
                try {
                    val socket = ss.accept()
                    handleClientSocket(socket)
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }
        return ss.localPort
    }

    fun stop() {
        running.set(false)
        activeTransport?.close()
        activeTransport = null
        failedAttempts.clear()
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
    }

    private fun handleClientSocket(socket: Socket) {
        thread(isDaemon = true, name = "ft-local-ws-client") {
            var transport: SocketWebSocketTransport? = null
            var joined = false
            var pingThread: Thread? = null
            val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
            try {
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.sendBufferSize = 2 * 1024 * 1024
                socket.receiveBufferSize = 2 * 1024 * 1024
                socket.soTimeout = 20_000
                val rawIn = BufferedInputStream(socket.getInputStream(), 1024 * 1024)
                val rawOut = BufferedOutputStream(socket.getOutputStream(), 1024 * 1024)

                val wsKey = performWebSocketHandshake(rawIn, rawOut)
                if (wsKey == null) {
                    socket.close()
                    return@thread
                }

                val active = SocketWebSocketTransport(socket, rawOut)
                transport = active
                val dataIn = DataInputStream(rawIn)
                val fragBuffer = ByteArrayOutputStream()
                var fragOpcode = -1

                fun onJoinedStateChanged(nowJoined: Boolean) {
                    if (!joined && nowJoined) {
                        socket.soTimeout = 25_000
                        joined = true
                        pingThread = thread(isDaemon = true, name = "ft-srv-ws-ping") {
                            while (running.get() && !socket.isClosed && joined) {
                                try {
                                    Thread.sleep(7_000)
                                    if (!running.get() || socket.isClosed) break
                                    active.sendControlFrame(0x9, ByteArray(0))
                                } catch (_: Exception) {
                                    break
                                }
                            }
                        }
                    }
                }

                while (running.get() && !socket.isClosed) {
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
                    if (payloadLen < 0 || payloadLen > MAX_FRAME_BYTES) break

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
                        0x8 -> { // Close
                            active.sendControlFrame(0x8, ByteArray(0))
                            break
                        }
                        0x9 -> { // Ping -> Pong
                            active.sendControlFrame(0xA, payload)
                        }
                        0xA -> { // Pong
                            // Heartbeat response from client
                        }
                        0x0 -> { // Continuation
                            if (fragOpcode != -1) {
                                if (fragBuffer.size() + payload.size > MAX_FRAME_BYTES) break
                                fragBuffer.write(payload)
                                if (fin) {
                                    val combined = fragBuffer.toByteArray()
                                    val origOp = fragOpcode
                                    fragBuffer.reset()
                                    fragOpcode = -1
                                    val nowJoined = dispatchFrame(origOp, combined, joined, remoteIp, active)
                                    onJoinedStateChanged(nowJoined)
                                }
                            }
                        }
                        0x1, 0x2 -> {
                            if (fin) {
                                val nowJoined = dispatchFrame(opcode, payload, joined, remoteIp, active)
                                onJoinedStateChanged(nowJoined)
                            } else {
                                fragOpcode = opcode
                                fragBuffer.reset()
                                fragBuffer.write(payload)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Socket closed or timeout/error
            } finally {
                try { pingThread?.interrupt() } catch (_: Exception) {}
                pingThread = null
                val shouldNotifyClose = joined && running.get() && transport != null && activeTransport === transport
                if (transport != null && activeTransport === transport) {
                    activeTransport = null
                }
                try { socket.close() } catch (_: Exception) {}
                if (shouldNotifyClose) {
                    onClientClosed()
                }
            }
        }
    }

    private fun isRateLimited(ip: String): Boolean {
        val now = System.currentTimeMillis()
        val rec = failedAttempts[ip] ?: return false
        if (rec.blockedUntilMs > now) return true
        if (rec.blockedUntilMs in 1..now) {
            failedAttempts.remove(ip)
        }
        return false
    }

    private fun recordFailedCode(ip: String) {
        val now = System.currentTimeMillis()
        val prev = failedAttempts[ip]
        val nextCount = if (prev == null || (prev.blockedUntilMs in 1..now)) 1 else prev.count + 1
        val blockedUntil = if (nextCount >= MAX_FAILED_ATTEMPTS) now + LOCKOUT_MS else 0L
        failedAttempts[ip] = FailureRecord(nextCount, blockedUntil)
    }

    private fun dispatchFrame(
        opcode: Int,
        payload: ByteArray,
        alreadyJoined: Boolean,
        remoteIp: String,
        transport: SocketWebSocketTransport
    ): Boolean {
        if (!alreadyJoined) {
            if (opcode != 0x1) return false
            val text = payload.toString(Charsets.UTF_8)
            val obj = try { JSONObject(text) } catch (_: Exception) { null } ?: return false
            if (obj.optString("type") == "join-room") {
                if (isRateLimited(remoteIp)) {
                    transport.sendText(JSONObject().apply {
                        put("type", "room-error")
                        put("code", "RATE_LIMITED")
                        put("message", "Too many wrong codes. Wait 30 seconds and try again.")
                    }.toString())
                    return false
                }
                val code = obj.optString("code").filter { it.isDigit() }
                if (code == expectedCode) {
                    failedAttempts.remove(remoteIp)
                    val peerName = obj.optJSONObject("device")?.optString("name")
                        ?.takeIf { it.isNotBlank() && it != "null null" } ?: "Nearby Device"
                    val hostName = localNameProvider()?.trim().takeUnless { it.isNullOrEmpty() }
                        ?: "Android Device"
                    activeTransport?.takeIf { it !== transport }?.close()
                    activeTransport = transport
                    transport.sendText(JSONObject().apply {
                        put("type", "room-joined")
                        put("code", expectedCode)
                        put("clientId", "local-guest")
                        put("peerDevice", JSONObject().apply {
                            put("name", hostName)
                            put("os", "Android")
                            put("browser", "FILE TRANSFER")
                        })
                        put("isInitiator", false)
                    }.toString())
                    // Signal Desktop/Web peers to use direct encrypted WebSocket immediately instead of waiting for WebRTC ICE
                    transport.sendText(JSONObject().apply {
                        put("type", "transport-mode")
                        put("mode", "relay")
                        put("reason", "local-direct")
                    }.toString())
                    onClientJoined(peerName, transport)
                    return true
                } else {
                    recordFailedCode(remoteIp)
                    transport.sendText(JSONObject().apply {
                        put("type", "room-error")
                        put("code", "ROOM_NOT_FOUND")
                        put("message", "Connection code does not match this device.")
                    }.toString())
                    return false
                }
            }
            // Reject/ignore any unauthenticated non-join messages
            return false
        }

        if (opcode == 0x2) {
            onClientBinary(payload)
            return true
        }
        onClientText(payload.toString(Charsets.UTF_8))
        return true
    }

    private fun performWebSocketHandshake(rawIn: BufferedInputStream, rawOut: OutputStream): String? {
        val headers = mutableMapOf<String, String>()
        var lineIndex = 0
        while (true) {
            val line = readHttpLine(rawIn) ?: return null
            if (line.isEmpty()) break
            if (lineIndex == 0 && !line.startsWith("GET ")) return null
            val colon = line.indexOf(':')
            if (colon > 0) {
                val k = line.substring(0, colon).trim().lowercase()
                val v = line.substring(colon + 1).trim()
                headers[k] = v
            }
            lineIndex++
            if (lineIndex > 64) return null
        }

        val key = headers["sec-websocket-key"] ?: return null
        val acceptRaw = (key + WS_GUID).toByteArray(Charsets.US_ASCII)
        val sha1 = MessageDigest.getInstance("SHA-1").digest(acceptRaw)
        val accept = Base64.getEncoder().encodeToString(sha1)

        val response = buildString {
            append("HTTP/1.1 101 Switching Protocols\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Accept: ").append(accept).append("\r\n\r\n")
        }
        rawOut.write(response.toByteArray(Charsets.US_ASCII))
        rawOut.flush()
        return key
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

    private class SocketWebSocketTransport(
        private val socket: Socket,
        private val out: OutputStream
    ) : PeerTransport {
        private val writeLock = Any()

        override fun sendText(text: String): Boolean {
            return writeFrame(0x1, text.toByteArray(Charsets.UTF_8))
        }

        override fun sendBinary(
            bytes: ByteArray,
            offset: Int,
            length: Int,
            inPlaceMaskAllowed: Boolean
        ): Boolean {
            val slice = if (offset == 0 && length == bytes.size) bytes else bytes.copyOfRange(offset, offset + length)
            return writeFrame(0x2, slice)
        }

        fun sendControlFrame(opcode: Int, payload: ByteArray): Boolean {
            return writeFrame(opcode, payload)
        }

        override fun queuedBytes(): Long = 0L

        override fun close() {
            try { socket.close() } catch (_: Exception) {}
        }

        private fun writeFrame(opcode: Int, payload: ByteArray): Boolean {
            return synchronized(writeLock) {
                try {
                    if (socket.isClosed) return false
                    out.write(0x80 or opcode)
                    val len = payload.size
                    when {
                        len < 126 -> out.write(len)
                        len <= 65_535 -> {
                            out.write(126)
                            out.write((len ushr 8) and 0xFF)
                            out.write(len and 0xFF)
                        }
                        else -> {
                            out.write(127)
                            val longLen = len.toLong()
                            for (shift in 56 downTo 0 step 8) {
                                out.write(((longLen ushr shift) and 0xFF).toInt())
                            }
                        }
                    }
                    if (len > 0) out.write(payload)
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
        private const val MAX_FRAME_BYTES = 16 * 1024 * 1024L
        private const val MAX_FAILED_ATTEMPTS = 5
        private const val LOCKOUT_MS = 30_000L
    }
}
