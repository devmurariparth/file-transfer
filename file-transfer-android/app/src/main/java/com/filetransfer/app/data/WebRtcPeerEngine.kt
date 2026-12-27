package com.filetransfer.app.data

import android.content.Context
import livekit.org.webrtc.CandidatePairChangeEvent
import livekit.org.webrtc.DataChannel
import livekit.org.webrtc.IceCandidate
import livekit.org.webrtc.MediaConstraints
import livekit.org.webrtc.MediaStream
import livekit.org.webrtc.PeerConnection
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.SdpObserver
import livekit.org.webrtc.SessionDescription
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class IceServerSpec(
    val urls: List<String>,
    val username: String? = null,
    val credential: String? = null
)

data class ServerlessRtcSignalBundle(
    val kind: String, // "offer" | "answer"
    val code: String,
    val senderName: String,
    val sdp: String,
    val candidates: List<JSONObject> = emptyList()
)

/**
 * Compresses full WebRTC Offer/Answer + ICE candidates into compact WhatsApp-safe tokens
 * and `filetransfer://pair?rtc=...` deep links so phones 500+ km apart can pair with zero server.
 */
object ServerlessRtcCodec {
    const val PREFIX = "FT_RTC_1:"
    private const val MAX_DECOMPRESSED_BYTES = 64 * 1024

    fun encode(bundle: ServerlessRtcSignalBundle): String {
        val iceArr = JSONArray().apply {
            bundle.candidates.forEach { c ->
                val candStr = c.optString("candidate")
                if (candStr.isNotBlank()) {
                    put(
                        JSONArray().apply {
                            put(c.optString("sdpMid", ""))
                            put(c.optInt("sdpMLineIndex", 0))
                            put(candStr)
                        }
                    )
                }
            }
        }
        val root = JSONObject().apply {
            put("v", 1)
            put("t", if (bundle.kind == "answer") "a" else "o")
            put("c", bundle.code.filter { it.isDigit() }.take(6).ifEmpty { "000000" })
            put("n", bundle.senderName.trim().take(36))
            put("s", bundle.sdp)
            put("i", iceArr)
        }
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { gzip ->
            gzip.write(root.toString().toByteArray(Charsets.UTF_8))
        }
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(bos.toByteArray())
        return "$PREFIX$b64"
    }

    fun extractPayloadToken(rawText: String): String? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null
        val tagged = Regex("FT_RTC_1:([A-Za-z0-9_-]{24,})").find(trimmed)?.groupValues?.getOrNull(1)
        if (!tagged.isNullOrBlank()) return "$PREFIX$tagged"
        val queryParam = Regex("[?&]rtc=([A-Za-z0-9_-]{24,})").find(trimmed)?.groupValues?.getOrNull(1)
        if (!queryParam.isNullOrBlank()) return "$PREFIX$queryParam"
        if (trimmed.matches(Regex("^[A-Za-z0-9_-]{40,}$"))) {
            return "$PREFIX$trimmed"
        }
        return null
    }

    fun decodeToken(rawText: String): ServerlessRtcSignalBundle? {
        val token = extractPayloadToken(rawText) ?: return null
        val b64 = token.removePrefix(PREFIX)
        return try {
            val compressed = Base64.getUrlDecoder().decode(b64)
            val jsonBytes = ByteArrayOutputStream()
            GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
                val buf = ByteArray(2048)
                var total = 0
                while (true) {
                    val read = gzip.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_DECOMPRESSED_BYTES) return null
                    jsonBytes.write(buf, 0, read)
                }
            }
            val root = JSONObject(String(jsonBytes.toByteArray(), Charsets.UTF_8))
            val kind = when (root.optString("t")) {
                "o" -> "offer"
                "a" -> "answer"
                else -> return null
            }
            val sdp = root.optString("s")
            if (sdp.isBlank()) return null
            val code = root.optString("c", "000000").filter { it.isDigit() }.take(6).ifEmpty { "000000" }
            val senderName = root.optString("n", "Remote Peer").ifBlank { "Remote Peer" }
            val cands = mutableListOf<JSONObject>()
            val arr = root.optJSONArray("i") ?: JSONArray()
            for (idx in 0 until arr.length()) {
                val entry = arr.optJSONArray(idx) ?: continue
                val candStr = entry.optString(2)
                if (candStr.isNotBlank()) {
                    cands.add(
                        JSONObject().apply {
                            put("sdpMid", entry.optString(0, ""))
                            put("sdpMLineIndex", entry.optInt(1, 0))
                            put("candidate", candStr)
                        }
                    )
                }
            }
            ServerlessRtcSignalBundle(
                kind = kind,
                code = code,
                senderName = senderName,
                sdp = sdp,
                candidates = cands
            )
        } catch (_: Exception) {
            null
        }
    }

    fun buildShareMessages(bundle: ServerlessRtcSignalBundle): Triple<String, String, String> {
        val token = encode(bundle)
        val rawPayload = token.removePrefix(PREFIX)
        val deepLink = "filetransfer://pair?rtc=$rawPayload"
        val formattedCode = bundle.code.chunked(3).joinToString(" ")
        val shareText = if (bundle.kind == "offer") {
            buildString {
                append("FILE TRANSFER • Direct 500+ km P2P Invite\n")
                append("Security Key Code: $formattedCode\n")
                append("Tap Link: $deepLink\n")
                append("(Or copy this whole message -> FILE TRANSFER -> Remote WebRTC -> Paste WhatsApp Link)\n")
                append(token)
            }
        } else {
            buildString {
                append("FILE TRANSFER • P2P Reply Answer\n")
                append("Security Key Code: $formattedCode\n")
                append("Send this reply back to Sender -> Tap Link or Paste Reply in Sender app:\n")
                append("$deepLink\n")
                append(token)
            }
        }
        return Triple(shareText, token, deepLink)
    }
}

interface WebRtcBridge {
    fun start(iceServers: List<IceServerSpec>, isInitiator: Boolean)
    fun startServerlessOffer(iceServers: List<IceServerSpec>) {}
    fun acceptServerlessOffer(
        iceServers: List<IceServerSpec>,
        remoteSdpJson: JSONObject,
        remoteCandidates: List<JSONObject>
    ) {}
    fun applyServerlessAnswer(
        remoteSdpJson: JSONObject,
        remoteCandidates: List<JSONObject>
    ) {}
    fun handleRemoteOffer(sdpJson: JSONObject)
    fun handleRemoteAnswer(sdpJson: JSONObject)
    fun handleRemoteIce(candidateJson: JSONObject)
    fun negotiateMaxChunkBytes(remoteMaxChunkBytes: Int)
    fun close()
}

interface WebRtcBridgeCallbacks {
    fun onLocalOffer(sdpJson: JSONObject)
    fun onLocalAnswer(sdpJson: JSONObject)
    fun onLocalIceCandidate(candidateJson: JSONObject)
    fun onFullLocalSignalReady(kind: String, sdpJson: JSONObject, candidates: List<JSONObject>) {}
    fun onP2pConnected(transport: PeerTransport, initialMaxChunkBytes: Int, routeLabel: String)
    fun onControlMessage(rawJson: String)
    fun onBinaryChunk(bytes: ByteArray)
    fun onRouteLabelUpdated(routeLabel: String)
    fun onBackpressureDrained()
    fun onP2pFailed(reason: String)
}

/**
 * Pure WebRTC DataChannel peer-to-peer engine for Android <-> Android and Android <-> Web/Desktop
 * over cellular 4G/5G Mobile Data or cross-network Internet links without relying on local Wi-Fi.
 *
 * Uses ordered DataChannels ("control" for JSON/E2EE signaling, "data" for encrypted FTE1 chunks)
 * wire-compatible with our Web/Desktop TransferEngine.
 */
class WebRtcPeerEngine(
    context: Context,
    private val callbacks: WebRtcBridgeCallbacks
) : WebRtcBridge {
    private val appContext = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val connectedOnce = AtomicBoolean(false)
    private val pendingRemoteIce = CopyOnWriteArrayList<IceCandidate>()
    private val earlyControlMessages = CopyOnWriteArrayList<String>()
    private val negotiatedChunkBytes = AtomicInteger(P2P_DEFAULT_CHUNK_BYTES)
    private val gatheredLocalIce = CopyOnWriteArrayList<JSONObject>()
    private val manualSignalEmitted = AtomicBoolean(false)
    private val hasSrflxCandidate = AtomicBoolean(false)
    private val serverlessRemoteApplied = AtomicBoolean(false)
    private val serverlessAnswerEmittedAtMs = AtomicLong(0L)

    @Volatile
    private var manualGatherKind: String? = null

    @Volatile
    private var manualLocalSdp: JSONObject? = null

    @Volatile
    private var gatherCompleteObserved: Boolean = false

    @Volatile
    private var gatherExecutor: ScheduledExecutorService? = null

    @Volatile
    private var factory: PeerConnectionFactory? = null

    @Volatile
    private var peerConnection: PeerConnection? = null

    @Volatile
    private var controlDc: DataChannel? = null

    @Volatile
    private var dataDc: DataChannel? = null

    @Volatile
    private var activeRouteLabel: String = "WebRTC Direct P2P"

    private val rtcLock = Any()

    override fun start(iceServers: List<IceServerSpec>, isInitiator: Boolean) {
        if (closed.get()) return
        val pcf = try {
            ensureFactoryInitialized(appContext)
            PeerConnectionFactory.builder().createPeerConnectionFactory()
        } catch (t: Throwable) {
            callbacks.onP2pFailed("WebRTC native engine unavailable: ${t.message ?: t.javaClass.simpleName}")
            return
        }
        synchronized(rtcLock) {
            if (closed.get()) {
                teardownExecutor.execute {
                    try { pcf.dispose() } catch (_: Throwable) {}
                }
                return
            }
            factory = pcf
        }

        val rtcServers = iceServers.mapNotNull { spec ->
            val cleanUrls = spec.urls.filter { it.isNotBlank() }
            if (cleanUrls.isEmpty()) return@mapNotNull null
            val builder = if (cleanUrls.size == 1) {
                PeerConnection.IceServer.builder(cleanUrls.first())
            } else {
                PeerConnection.IceServer.builder(cleanUrls)
            }
            if (!spec.username.isNullOrBlank()) {
                builder.setUsername(spec.username)
            }
            if (!spec.credential.isNullOrBlank()) {
                builder.setPassword(spec.credential)
            }
            builder.createIceServer()
        }

        val config = PeerConnection.RTCConfiguration(rtcServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceCandidatePoolSize = 4
            enableDscp = true
        }

        val pc = try {
            pcf.createPeerConnection(config, object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState?) {}

                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                    if (closed.get()) return
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> refreshRouteLabel()
                        PeerConnection.IceConnectionState.FAILED -> {
                            if (!connectedOnce.get() && !shouldSuppressPrematureServerlessFailure()) {
                                callbacks.onP2pFailed("WebRTC ICE negotiation failed")
                            }
                        }
                        else -> {}
                    }
                }

                override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                    if (closed.get()) return
                    when (newState) {
                        PeerConnection.PeerConnectionState.CONNECTED -> refreshRouteLabel()
                        PeerConnection.PeerConnectionState.FAILED -> {
                            if (!connectedOnce.get() && !shouldSuppressPrematureServerlessFailure()) {
                                callbacks.onP2pFailed("WebRTC peer connection failed")
                            }
                        }
                        else -> {}
                    }
                }

                override fun onSelectedCandidatePairChanged(event: CandidatePairChangeEvent?) {
                    if (!closed.get()) refreshRouteLabel()
                }

                override fun onIceConnectionReceivingChange(receiving: Boolean) {}

                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                    if (closed.get() || manualGatherKind == null) return
                    if (state == PeerConnection.IceGatheringState.COMPLETE) {
                        gatherCompleteObserved = true
                        tryEmitManualSignal()
                    }
                }

                override fun onIceCandidate(candidate: IceCandidate?) {
                    if (closed.get() || candidate == null) return
                    val candJson = JSONObject().apply {
                        put("candidate", candidate.sdp)
                        put("sdpMid", candidate.sdpMid)
                        put("sdpMLineIndex", candidate.sdpMLineIndex)
                    }
                    if (manualGatherKind != null) {
                        gatheredLocalIce.add(candJson)
                        if (candidate.sdp.contains(" typ srflx", ignoreCase = true) &&
                            hasSrflxCandidate.compareAndSet(false, true)
                        ) {
                            scheduleManualEmitFallback(2_100L)
                        }
                    }
                    callbacks.onLocalIceCandidate(candJson)
                }

                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}

                override fun onAddStream(stream: MediaStream?) {}

                override fun onRemoveStream(stream: MediaStream?) {}

                override fun onDataChannel(channel: DataChannel?) {
                    if (closed.get() || channel == null) return
                    when (channel.label()) {
                        "control" -> bindControlChannel(channel)
                        "data" -> bindDataChannel(channel)
                    }
                }

                override fun onRenegotiationNeeded() {}
            })
        } catch (t: Throwable) {
            callbacks.onP2pFailed("PeerConnection init failed: ${t.message ?: t.javaClass.simpleName}")
            return
        } ?: run {
            callbacks.onP2pFailed("Unable to initialize WebRTC PeerConnection")
            return
        }

        synchronized(rtcLock) {
            if (closed.get()) {
                teardownExecutor.execute {
                    try { pc.close(); pc.dispose() } catch (_: Throwable) {}
                }
                return
            }
            peerConnection = pc
        }

        if (isInitiator) {
            try {
                val ctrlInit = DataChannel.Init().apply { ordered = true }
                val dataInit = DataChannel.Init().apply { ordered = true }
                pc.createDataChannel("control", ctrlInit)?.let { bindControlChannel(it) }
                pc.createDataChannel("data", dataInit)?.let { bindDataChannel(it) }

                pc.createOffer(object : SdpAdapter() {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        if (closed.get() || desc == null) return
                        try {
                            pc.setLocalDescription(object : SdpAdapter() {
                                override fun onSetSuccess() {
                                    if (closed.get()) return
                                    val local = pc.localDescription ?: desc
                                    val sdpObj = JSONObject().apply {
                                        put("type", local.type.canonicalForm())
                                        put("sdp", local.description)
                                    }
                                    if (manualGatherKind == "offer") {
                                        manualLocalSdp = sdpObj
                                        if (gatherCompleteObserved) tryEmitManualSignal()
                                    }
                                    callbacks.onLocalOffer(sdpObj)
                                }

                                override fun onSetFailure(err: String?) {
                                    if (!connectedOnce.get()) callbacks.onP2pFailed("Offer setLocal error: $err")
                                }
                            }, desc)
                        } catch (t: Throwable) {
                            if (!connectedOnce.get()) callbacks.onP2pFailed("Offer setLocal exception: ${t.message}")
                        }
                    }

                    override fun onCreateFailure(err: String?) {
                        if (!connectedOnce.get()) callbacks.onP2pFailed("Create offer failed: $err")
                    }
                }, MediaConstraints())
            } catch (t: Throwable) {
                if (!connectedOnce.get()) callbacks.onP2pFailed("WebRTC channel error: ${t.message}")
            }
        }
    }

    override fun handleRemoteOffer(sdpJson: JSONObject) {
        val pc = peerConnection ?: return
        if (closed.get()) return
        val sdpStr = sdpJson.optString("sdp")
        if (sdpStr.isBlank()) return
        val remote = SessionDescription(SessionDescription.Type.OFFER, sdpStr)

        pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() {
                flushPendingRemoteIce(pc)
                pc.createAnswer(object : SdpAdapter() {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        if (closed.get() || desc == null) return
                        pc.setLocalDescription(object : SdpAdapter() {
                            override fun onSetSuccess() {
                                if (closed.get()) return
                                val local = pc.localDescription ?: desc
                                val sdpObj = JSONObject().apply {
                                    put("type", local.type.canonicalForm())
                                    put("sdp", local.description)
                                }
                                if (manualGatherKind == "answer") {
                                    manualLocalSdp = sdpObj
                                    if (gatherCompleteObserved) tryEmitManualSignal()
                                }
                                callbacks.onLocalAnswer(sdpObj)
                            }

                            override fun onSetFailure(err: String?) {
                                if (!connectedOnce.get()) callbacks.onP2pFailed("Answer setLocal error: $err")
                            }
                        }, desc)
                    }

                    override fun onCreateFailure(err: String?) {
                        if (!connectedOnce.get()) callbacks.onP2pFailed("Create answer failed: $err")
                    }
                }, MediaConstraints())
            }

            override fun onSetFailure(err: String?) {
                if (!connectedOnce.get()) callbacks.onP2pFailed("Offer setRemote error: $err")
            }
        }, remote)
    }

    override fun handleRemoteAnswer(sdpJson: JSONObject) {
        val pc = peerConnection ?: return
        if (closed.get()) return
        val sdpStr = sdpJson.optString("sdp")
        if (sdpStr.isBlank()) return
        val remote = SessionDescription(SessionDescription.Type.ANSWER, sdpStr)

        pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() {
                flushPendingRemoteIce(pc)
            }

            override fun onSetFailure(err: String?) {
                if (!connectedOnce.get()) callbacks.onP2pFailed("Answer setRemote error: $err")
            }
        }, remote)
    }

    override fun handleRemoteIce(candidateJson: JSONObject) {
        if (closed.get()) return
        val sdp = candidateJson.optString("candidate")
        if (sdp.isBlank()) return
        val sdpMid = candidateJson.optString("sdpMid", "")
        val idx = candidateJson.optInt("sdpMLineIndex", 0)
        val cand = IceCandidate(sdpMid, idx, sdp)
        val pc = peerConnection
        if (pc != null && pc.remoteDescription != null) {
            try {
                pc.addIceCandidate(cand)
            } catch (_: Exception) {}
        } else {
            pendingRemoteIce.add(cand)
        }
    }

    override fun startServerlessOffer(iceServers: List<IceServerSpec>) {
        manualGatherKind = "offer"
        manualLocalSdp = null
        gatherCompleteObserved = false
        manualSignalEmitted.set(false)
        hasSrflxCandidate.set(false)
        serverlessRemoteApplied.set(false)
        serverlessAnswerEmittedAtMs.set(0L)
        gatheredLocalIce.clear()
        start(iceServers, isInitiator = true)
        scheduleManualEmitFallback(4_800L)
    }

    override fun acceptServerlessOffer(
        iceServers: List<IceServerSpec>,
        remoteSdpJson: JSONObject,
        remoteCandidates: List<JSONObject>
    ) {
        manualGatherKind = "answer"
        manualLocalSdp = null
        gatherCompleteObserved = false
        manualSignalEmitted.set(false)
        hasSrflxCandidate.set(false)
        serverlessRemoteApplied.set(true)
        serverlessAnswerEmittedAtMs.set(0L)
        gatheredLocalIce.clear()
        start(iceServers, isInitiator = false)
        remoteCandidates.forEach { handleRemoteIce(it) }
        handleRemoteOffer(remoteSdpJson)
        scheduleManualEmitFallback(4_800L)
    }

    override fun applyServerlessAnswer(
        remoteSdpJson: JSONObject,
        remoteCandidates: List<JSONObject>
    ) {
        serverlessRemoteApplied.set(true)
        remoteCandidates.forEach { handleRemoteIce(it) }
        handleRemoteAnswer(remoteSdpJson)
    }

    private fun shouldSuppressPrematureServerlessFailure(): Boolean {
        return when (manualGatherKind) {
            "offer" -> !serverlessRemoteApplied.get()
            "answer" -> {
                val emittedAt = serverlessAnswerEmittedAtMs.get()
                emittedAt == 0L || (System.currentTimeMillis() - emittedAt) < 60_000L
            }
            else -> false
        }
    }

    private fun scheduleManualEmitFallback(delayMs: Long) {
        val exec = gatherExecutor ?: Executors.newSingleThreadScheduledExecutor().also {
            gatherExecutor = it
        }
        try {
            exec.schedule({
                tryEmitManualSignal()
            }, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {}
    }

    private fun tryEmitManualSignal() {
        val kind = manualGatherKind ?: return
        val sdpObj = manualLocalSdp ?: return
        if (closed.get()) return
        if (manualSignalEmitted.compareAndSet(false, true)) {
            if (kind == "answer") {
                serverlessAnswerEmittedAtMs.set(System.currentTimeMillis())
            }
            callbacks.onFullLocalSignalReady(kind, sdpObj, gatheredLocalIce.toList())
        }
    }

    override fun negotiateMaxChunkBytes(remoteMaxChunkBytes: Int) {
        if (remoteMaxChunkBytes > 0) {
            val clamped = minOf(P2P_DEFAULT_CHUNK_BYTES, remoteMaxChunkBytes).coerceAtLeast(16_384)
            negotiatedChunkBytes.set(clamped)
        }
    }

    override fun close() {
        if (closed.getAndSet(true)) return
        pendingRemoteIce.clear()
        gatheredLocalIce.clear()
        try { gatherExecutor?.shutdownNow() } catch (_: Exception) {}
        gatherExecutor = null

        val ctrlToClose: DataChannel?
        val dataToClose: DataChannel?
        val pcToClose: PeerConnection?
        val facToClose: PeerConnectionFactory?
        synchronized(rtcLock) {
            ctrlToClose = controlDc
            dataToClose = dataDc
            pcToClose = peerConnection
            facToClose = factory
            controlDc = null
            dataDc = null
            peerConnection = null
            factory = null
        }

        // CRITICAL: Never dispose PeerConnection or PeerConnectionFactory synchronously inside
        // WebRTC's signaling_thread callback (e.g. onIceConnectionChange), or native libwebrtc will
        // deadlock/abort on pthread_join. Always tear down on a dedicated non-WebRTC thread.
        teardownExecutor.schedule({
            try { ctrlToClose?.unregisterObserver(); ctrlToClose?.close() } catch (_: Throwable) {}
            try { dataToClose?.unregisterObserver(); dataToClose?.close() } catch (_: Throwable) {}
            try { pcToClose?.close(); pcToClose?.dispose() } catch (_: Throwable) {}
            try { facToClose?.dispose() } catch (_: Throwable) {}
        }, 60L, TimeUnit.MILLISECONDS)
    }

    private fun flushPendingRemoteIce(pc: PeerConnection) {
        val snapshot = pendingRemoteIce.toList()
        pendingRemoteIce.clear()
        for (c in snapshot) {
            try {
                pc.addIceCandidate(c)
            } catch (_: Exception) {}
        }
    }

    private fun bindControlChannel(dc: DataChannel) {
        controlDc = dc
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}

            override fun onStateChange() {
                checkChannelsOpen()
            }

            override fun onMessage(buffer: DataChannel.Buffer?) {
                if (closed.get() || buffer == null || buffer.binary) return
                val data = buffer.data
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                val text = String(bytes, Charsets.UTF_8)
                if (connectedOnce.get()) {
                    callbacks.onControlMessage(text)
                } else {
                    earlyControlMessages.add(text)
                }
            }
        })
        checkChannelsOpen()
    }

    private fun bindDataChannel(dc: DataChannel) {
        dataDc = dc
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {
                if (dc.bufferedAmount() <= RTC_LOW_WATER_BYTES) {
                    callbacks.onBackpressureDrained()
                }
            }

            override fun onStateChange() {
                checkChannelsOpen()
            }

            override fun onMessage(buffer: DataChannel.Buffer?) {
                if (closed.get() || buffer == null) return
                val data = buffer.data
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                if (buffer.binary) {
                    callbacks.onBinaryChunk(bytes)
                } else {
                    callbacks.onControlMessage(String(bytes, Charsets.UTF_8))
                }
            }
        })
        checkChannelsOpen()
    }

    private fun checkChannelsOpen() {
        if (closed.get()) return
        val ctrl = controlDc ?: return
        val data = dataDc ?: return
        if (ctrl.state() == DataChannel.State.OPEN &&
            data.state() == DataChannel.State.OPEN &&
            connectedOnce.compareAndSet(false, true)
        ) {
            refreshRouteLabel()
            callbacks.onP2pConnected(
                transport = WebRtcDataTransport(ctrl, data),
                initialMaxChunkBytes = negotiatedChunkBytes.get(),
                routeLabel = activeRouteLabel
            )
            val early = earlyControlMessages.toList()
            earlyControlMessages.clear()
            for (msg in early) {
                callbacks.onControlMessage(msg)
            }
        }
    }

    private fun refreshRouteLabel() {
        if (closed.get()) return
        val pc = peerConnection ?: return
        try {
            pc.getStats { report ->
                if (closed.get()) return@getStats
                val statsMap = report?.statsMap ?: return@getStats
                var selectedPairId: String? = null
                for (st in statsMap.values) {
                    if (st.type == "transport") {
                        val sel = st.members["selectedCandidatePairId"] as? String
                        if (!sel.isNullOrBlank()) {
                            selectedPairId = sel
                            break
                        }
                    }
                }
                val pair = selectedPairId?.let { statsMap[it] } ?: statsMap.values.firstOrNull {
                    it.type == "candidate-pair" &&
                        (it.members["nominated"] == true || it.members["state"] == "succeeded")
                } ?: return@getStats

                val remoteId = pair.members["remoteCandidateId"] as? String
                val localId = pair.members["localCandidateId"] as? String
                val cType = (localId?.let { statsMap[it]?.members?.get("candidateType") as? String })
                    ?: (remoteId?.let { statsMap[it]?.members?.get("candidateType") as? String })
                    ?: "p2p"

                val label = when (cType) {
                    "host" -> "WebRTC Direct P2P (Host)"
                    "srflx" -> "WebRTC Direct P2P (STUN)"
                    "prflx" -> "WebRTC Direct P2P (Peer)"
                    "relay" -> "WebRTC P2P (TURN Relay)"
                    else -> "WebRTC Direct P2P"
                }
                activeRouteLabel = label
                callbacks.onRouteLabelUpdated(label)
            }
        } catch (_: Exception) {}
    }

    private inner class WebRtcDataTransport(
        private val ctrl: DataChannel,
        private val data: DataChannel
    ) : PeerTransport {
        private val ctrlLock = Any()
        private val dataLock = Any()

        override val maxChunkBytes: Int
            get() = negotiatedChunkBytes.get()

        override val usesRawControlJson: Boolean
            get() = true

        override val transportLabel: String
            get() = activeRouteLabel

        override fun sendText(text: String): Boolean {
            if (closed.get() || ctrl.state() != DataChannel.State.OPEN) return false
            val bytes = text.toByteArray(Charsets.UTF_8)
            val buf = ByteBuffer.wrap(bytes)
            return synchronized(ctrlLock) {
                try {
                    ctrl.send(DataChannel.Buffer(buf, false))
                } catch (_: Exception) {
                    false
                }
            }
        }

        override fun sendBinary(
            bytes: ByteArray,
            offset: Int,
            length: Int,
            inPlaceMaskAllowed: Boolean
        ): Boolean {
            if (closed.get() || data.state() != DataChannel.State.OPEN) return false
            val slice = if (offset == 0 && length == bytes.size) bytes else bytes.copyOfRange(offset, offset + length)
            val buf = ByteBuffer.wrap(slice)
            return synchronized(dataLock) {
                try {
                    data.send(DataChannel.Buffer(buf, true))
                } catch (_: Exception) {
                    false
                }
            }
        }

        override fun queuedBytes(): Long {
            return try {
                data.bufferedAmount()
            } catch (_: Exception) {
                0L
            }
        }

        override fun close() {
            this@WebRtcPeerEngine.close()
        }
    }

    private open class SdpAdapter : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(err: String?) {}
        override fun onSetFailure(err: String?) {}
    }

    companion object {
        const val P2P_DEFAULT_CHUNK_BYTES = 229_376 // 224 KB (+28B FTE1 overhead = ~224 KB, safely under SCTP 256 KB maxMessageSize)
        private const val RTC_LOW_WATER_BYTES = 4 * 1024 * 1024L
        private val factoryInitialized = AtomicBoolean(false)
        private val teardownExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "ft-webrtc-teardown").apply { isDaemon = true }
        }

        fun ensureFactoryInitialized(context: Context) {
            if (factoryInitialized.compareAndSet(false, true)) {
                try {
                    PeerConnectionFactory.initialize(
                        PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                            .createInitializationOptions()
                    )
                } catch (t: Throwable) {
                    factoryInitialized.set(false)
                    throw t
                }
            }
        }

        fun defaultIceServers(): List<IceServerSpec> = listOf(
            IceServerSpec(listOf("stun:stun.l.google.com:19302")),
            IceServerSpec(listOf("stun:stun1.l.google.com:19302")),
            IceServerSpec(listOf("stun:stun2.l.google.com:19302")),
            IceServerSpec(listOf("stun:stun.cloudflare.com:3478"))
        )

        fun parseIceServersFromApiJson(jsonText: String): List<IceServerSpec> {
            val out = mutableListOf<IceServerSpec>()
            try {
                val root = JSONObject(jsonText)
                val arr = root.optJSONArray("iceServers") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val urlsField = obj.opt("urls")
                    val urls = when (urlsField) {
                        is String -> listOf(urlsField)
                        is JSONArray -> (0 until urlsField.length()).mapNotNull { idx ->
                            urlsField.optString(idx).takeIf { it.isNotBlank() }
                        }
                        null -> emptyList()
                        else -> emptyList()
                    }
                    if (urls.isNotEmpty()) {
                        out.add(
                            IceServerSpec(
                                urls = urls,
                                username = obj.optString("username", "").ifBlank { null },
                                credential = obj.optString("credential", "").ifBlank { null }
                            )
                        )
                    }
                }
            } catch (_: Exception) {}
            return if (out.isNotEmpty()) out else defaultIceServers()
        }
    }
}
