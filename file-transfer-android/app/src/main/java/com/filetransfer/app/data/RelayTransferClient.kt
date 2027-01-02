package com.filetransfer.app.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class TransferItemMetadata(
    val id: String,
    val name: String,
    val size: Long,
    val mimeType: String
)

data class IncomingBatchOffer(
    val batchId: String,
    val files: List<TransferItemMetadata>,
    val totalSize: Long
)

data class LocalFileSpec(
    val file: File,
    val displayName: String,
    val mimeType: String = "application/vnd.android.package-archive"
)

interface RelayListener {
    fun onRoomCreated(code: String)
    fun onPeerConnected(code: String, peerName: String)
    fun onE2eeEstablished(safetyCode: String) {}
    fun onTrustGrantReceived(deviceId: String, name: String, os: String, token: String) {}
    fun onTransportRouteChanged(mode: String, routeLabel: String) {}
    fun onServerlessSignalReady(
        kind: String,
        code: String,
        shareText: String,
        token: String,
        deepLink: String
    ) {}
    fun onRoomError(message: String)
    fun onPeerDisconnected()
    fun onServerUnavailable(error: String)
    fun onIncomingOffer(offer: IncomingBatchOffer)
    fun onFileProgress(
        fileId: String,
        direction: String,
        bytesTransferred: Long,
        totalBytes: Long,
        speedBytesPerSec: Long = 0L
    )
    fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?)
    fun onFileFailed(fileId: String, direction: String, error: String)
    fun onFileCancelled(fileId: String, direction: String) {}
    fun onBubbleSignal(event: BubbleSignalEvent) {}
}

interface AndroidFileBridge {
    fun inspectFile(uri: Uri): TransferItemMetadata
    fun openInputStream(uri: Uri): InputStream?
    fun createDownloadSink(fileName: String, mimeType: String): DownloadSink
}

interface DownloadSink {
    val savedUriString: String?
    fun write(bytes: ByteArray)
    fun finish()
    fun abort()
}

class MediaStoreFileBridge(private val context: Context) : AndroidFileBridge {

    override fun inspectFile(uri: Uri): TransferItemMetadata {
        val resolver = context.contentResolver
        var name = "file_${System.currentTimeMillis()}"
        var size = 0L
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        } catch (_: Throwable) {}
        if (size <= 0L) {
            try {
                resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length > 0L) size = afd.length
                }
            } catch (_: Throwable) {}
        }
        if (size <= 0L) {
            try {
                resolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    if (pfd.statSize > 0L) size = pfd.statSize
                }
            } catch (_: Throwable) {}
        }
        val cleanName = RelayTransferClient.sanitizeSafeFileName(name)
        val rawMime = try { resolver.getType(uri) } catch (_: Throwable) { null } ?: "application/octet-stream"
        val mime = RelayTransferClient.normalizeMimeType(cleanName, rawMime)
        return TransferItemMetadata(
            id = "and_${UUID.randomUUID().toString().take(8)}",
            name = cleanName,
            size = size.coerceAtLeast(0L),
            mimeType = mime
        )
    }

    override fun openInputStream(uri: Uri): InputStream? {
        return try {
            context.contentResolver.openInputStream(uri)
        } catch (_: Throwable) {
            null
        }
    }

    override fun createDownloadSink(fileName: String, mimeType: String): DownloadSink {
        val safeName = RelayTransferClient.sanitizeSafeFileName(fileName)
        val resolvedMime = RelayTransferClient.normalizeMimeType(safeName, mimeType)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mimeCandidates = listOf(resolvedMime, "application/octet-stream").distinct()
            for (candidateMime in mimeCandidates) {
                try {
                    val resolver = context.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                        put(MediaStore.Downloads.MIME_TYPE, candidateMime)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FILE_TRANSFER")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: continue
                    val rawOut: OutputStream = resolver.openOutputStream(itemUri) ?: continue
                    val buffered = BufferedOutputStream(rawOut, 2 * 1024 * 1024)
                    return object : DownloadSink {
                        override val savedUriString: String = itemUri.toString()
                        override fun write(bytes: ByteArray) = buffered.write(bytes)
                        override fun finish() {
                            buffered.flush()
                            buffered.close()
                            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                            resolver.update(itemUri, done, null, null)
                        }
                        override fun abort() {
                            try { buffered.close() } catch (_: Exception) {}
                            try { resolver.delete(itemUri, null, null) } catch (_: Exception) {}
                        }
                    }
                } catch (_: Exception) {
                    // Retry with octet-stream or fall back to app-external Download/FILE_TRANSFER
                }
            }
        }

        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val outDir = File(dir, "FILE_TRANSFER").apply { mkdirs() }
        val outFile = uniqueTargetFile(outDir, safeName)
        val buffered = BufferedOutputStream(FileOutputStream(outFile), 2 * 1024 * 1024)
        val providerUri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile).toString()
        } catch (_: Exception) {
            null
        }
        return object : DownloadSink {
            override val savedUriString: String? = providerUri
            override fun write(bytes: ByteArray) = buffered.write(bytes)
            override fun finish() {
                buffered.flush()
                buffered.close()
            }
            override fun abort() {
                try { buffered.close() } catch (_: Exception) {}
                outFile.delete()
            }
        }
    }

    private fun uniqueTargetFile(dir: File, fileName: String): File {
        val candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        return File(dir, "${stem}_${System.currentTimeMillis()}$ext")
    }
}

/**
 * Protocol-compatible WebSocket signaling + E2EE AES-256-GCM binary streaming client.
 * - Uses TLS (`wss://` via OkHttp) for public relay URLs
 * - Uses Wi-Fi-bound RFC-6455 Sockets (`LanWebSocketClient`) for private LAN/Hotspot IPs
 * - Upgrades every peer link with ECDH P-256 + HKDF-SHA256 -> AES-256-GCM + whole-file SHA-256 verification
 */
class RelayTransferClient(
    private val fileBridge: AndroidFileBridge?,
    private val listener: RelayListener,
    private val localNameProvider: () -> String? = { null },
    private val context: Context? = null,
    private val webRtcBridgeFactory: ((WebRtcBridgeCallbacks) -> WebRtcBridge)? = null
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> }
    )
    private val httpClient = OkHttpClient.Builder()
        // Rely on adaptive app heartbeat instead of strict 20s OkHttp PING watchdog so high-throughput
        // 500+ km uploads don't drop when cellular uplink queues frames
        .pingInterval(0, TimeUnit.MILLISECONDS)
        // Skip permessage-deflate zlib negotiation on WebSockets: transfers are already AES-256-GCM
        // ciphertext (incompressible random bytes), so deflate only wastes mobile CPU and throttles speed
        .addInterceptor { chain ->
            val req = chain.request()
            if ("websocket".equals(req.header("Upgrade"), ignoreCase = true) &&
                req.header("Sec-WebSocket-Extensions") != null
            ) {
                chain.proceed(req.newBuilder().removeHeader("Sec-WebSocket-Extensions").build())
            } else {
                chain.proceed(req)
            }
        }
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val iceFetchClient = httpClient.newBuilder()
        .callTimeout(2500, TimeUnit.MILLISECONDS)
        .build()

    @Volatile
    private var activeTransport: PeerTransport? = null

    @Volatile
    private var signalingTransport: PeerTransport? = null

    @Volatile
    private var activeLanClient: LanWebSocketClient? = null

    @Volatile
    private var activeWebRtcBridge: WebRtcBridge? = null

    @Volatile
    private var currentRoomCode: String? = null

    @Volatile
    private var remoteServerHttpBase: String? = null

    @Volatile
    private var transportState: String = "idle" // "idle" | "local" | "connecting" | "p2p" | "relay"

    @Volatile
    private var negotiatedChunkBytes: Int = 1_048_576

    @Volatile
    private var serverlessPeerNameHint: String = "Remote P2P Peer"

    @Volatile
    var bubbleAutoReceivePaired: Boolean = false
    var receivePolicy: ReceivePolicy = ReceivePolicy.ASK_EVERY_TIME
    var trustedPeerNames: Set<String> = emptySet()
    var peerNameProvider: () -> String? = { null }

    private val seenBubbleEventIds = ConcurrentHashMap.newKeySet<String>()
    private val pendingBubbleBatches = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var e2eeSession: PeerE2eeSession? = null

    @Volatile
    private var pendingRemoteE2eeHello: Pair<String, String>? = null

    @Volatile
    private var lastBinarySendMs: Long = 0L

    private val relayPaused = AtomicBoolean(false)
    private val remoteFlowPaused = AtomicBoolean(false)
    private var e2eeTimeoutJob: Job? = null
    private var p2pTimeoutJob: Job? = null
    private var wsHeartbeatJob: Job? = null
    private val rtcSignalLock = Any()
    private var pendingRemoteOffer: JSONObject? = null
    private var pendingRemoteAnswer: JSONObject? = null
    private val pendingRemoteIceCandidates = mutableListOf<JSONObject>()

    private sealed interface OutgoingSource {
        data class ContentUri(val uri: Uri) : OutgoingSource
        data class LocalFile(val file: File) : OutgoingSource
    }

    private data class OutgoingJob(val source: OutgoingSource, val meta: TransferItemMetadata)

    private val pendingOutgoing = ConcurrentHashMap<String, OutgoingJob>()
    private val unsentQueuedIds = mutableListOf<String>()
    private val queueLock = Any()

    private val sinkReadyWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val ackWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val cancelledFileIds = ConcurrentHashMap.newKeySet<String>()
    private val peerRxProgressBytes = ConcurrentHashMap<String, Long>()
    private val peerRxSpeedBps = ConcurrentHashMap<String, Long>()
    private var outgoingBatchChannel = Channel<List<String>>(Channel.UNLIMITED)
    private var sendLoopJob: Job? = null

    private class ActiveDownload(
        val fileId: String,
        val name: String,
        @Volatile var totalSize: Long,
        val sink: DownloadSink,
        val digest: MessageDigest = MessageDigest.getInstance("SHA-256"),
        val chunkQueue: Channel<ByteArray> = Channel(capacity = 48),
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        @Volatile var writerJob: Job? = null,
        @Volatile var receivedBytes: Long = 0L,
        @Volatile var startedAtMs: Long = System.currentTimeMillis(),
        @Volatile var lastProgressEmitMs: Long = 0L,
        @Volatile var lastRxReportMs: Long = 0L,
        @Volatile var speedWindowStartMs: Long = System.currentTimeMillis(),
        @Volatile var speedWindowBytes: Long = 0L,
        @Volatile var smoothedSpeedBps: Long = 0L,
        @Volatile var endSignalled: Boolean = false,
        @Volatile var expectedSha256: String = ""
    )

    private data class PreparedChunk(val encrypted: ByteArray, val plainLen: Int)

    @Volatile
    private var activeDownload: ActiveDownload? = null
    private val pendingOffers = ConcurrentHashMap<String, IncomingBatchOffer>()

    fun connectAndCreateRoom(serverUrl: String, preserveQueuedSends: Boolean = true) {
        connect(serverUrl, preserveQueuedSends) { transport ->
            sendJson(transport, JSONObject().apply {
                put("type", "create-room")
                put("device", deviceMeta())
            })
        }
    }

    fun connectAndJoinRoom(serverUrl: String, code: String) {
        connect(serverUrl, preserveQueuedSends = true) { transport ->
            sendJson(transport, JSONObject().apply {
                put("type", "join-room")
                put("code", code)
                put("device", deviceMeta())
            })
        }
    }

    fun attachHostedPeer(code: String, peerName: String, transport: PeerTransport) {
        sendLoopJob?.cancel()
        sendLoopJob = null
        e2eeTimeoutJob?.cancel()
        p2pTimeoutJob?.cancel()
        wsHeartbeatJob?.cancel()
        activeWebRtcBridge?.close()
        activeWebRtcBridge = null
        clearPendingRtcSignals()
        outgoingBatchChannel.close()
        outgoingBatchChannel = Channel(Channel.UNLIMITED)
        abortActiveDownload()
        pendingOffers.clear()
        pendingRemoteE2eeHello = null
        cancelledFileIds.clear()
        peerRxProgressBytes.clear()
        peerRxSpeedBps.clear()
        relayPaused.set(false)
        remoteFlowPaused.set(false)

        signalingTransport = transport
        activeTransport = transport
        remoteServerHttpBase = null
        transportState = "local"
        negotiatedChunkBytes = transport.maxChunkBytes
        currentRoomCode = code
        listener.onTransportRouteChanged("local", transport.transportLabel)
        startE2eeHandshake(transport, code)
        listener.onPeerConnected(code, peerName)
    }

    internal fun attachRemoteSignalingForTest(
        signaling: PeerTransport,
        remoteHttpBase: String? = null
    ) {
        disconnect(preserveQueuedSends = true)
        signalingTransport = signaling
        remoteServerHttpBase = remoteHttpBase
    }

    internal fun deliverSignalingTextForTest(signaling: PeerTransport, text: String) {
        handleSignalingJson(signaling, text)
    }

    internal fun deliverSignalingBinaryForTest(signaling: PeerTransport, bytes: ByteArray) {
        if (transportState == "p2p") return
        val target = activeTransport ?: signaling
        handleBinaryChunk(target, bytes)
    }

    fun handleHostedText(text: String) {
        val transport = activeTransport ?: return
        handleSignalingJson(transport, text)
    }

    fun handleHostedBinary(bytes: ByteArray) {
        val transport = activeTransport ?: return
        handleBinaryChunk(transport, bytes)
    }

    fun handleHostedPeerClosed() {
        val hadRoom = currentRoomCode != null
        currentRoomCode = null
        signalingTransport = null
        activeTransport = null
        remoteServerHttpBase = null
        transportState = "idle"
        negotiatedChunkBytes = 1_048_576
        e2eeSession = null
        e2eeTimeoutJob?.cancel()
        p2pTimeoutJob?.cancel()
        wsHeartbeatJob?.cancel()
        activeWebRtcBridge?.close()
        activeWebRtcBridge = null
        clearPendingRtcSignals()
        abortActiveDownload()
        failPendingWaiters()
        if (hadRoom) {
            listener.onPeerDisconnected()
        }
    }

    fun disconnect(preserveQueuedSends: Boolean = false) {
        sendLoopJob?.cancel()
        sendLoopJob = null
        e2eeTimeoutJob?.cancel()
        e2eeTimeoutJob = null
        p2pTimeoutJob?.cancel()
        p2pTimeoutJob = null
        wsHeartbeatJob?.cancel()
        wsHeartbeatJob = null
        outgoingBatchChannel.close()
        outgoingBatchChannel = Channel(Channel.UNLIMITED)
        failPendingWaiters()

        activeWebRtcBridge?.close()
        activeWebRtcBridge = null
        clearPendingRtcSignals()

        activeLanClient?.close()
        activeLanClient = null
        val sig = signalingTransport
        val act = activeTransport
        if (sig != null) {
            try {
                sendJson(sig, JSONObject().put("type", "leave-room"))
                sig.close()
            } catch (_: Exception) {}
        }
        if (act != null && act !== sig) {
            try {
                act.close()
            } catch (_: Exception) {}
        }
        signalingTransport = null
        activeTransport = null
        remoteServerHttpBase = null
        transportState = "idle"
        negotiatedChunkBytes = 1_048_576
        currentRoomCode = null
        e2eeSession = null
        pendingRemoteE2eeHello = null
        abortActiveDownload()
        pendingOffers.clear()
        cancelledFileIds.clear()
        peerRxProgressBytes.clear()
        peerRxSpeedBps.clear()
        relayPaused.set(false)
        remoteFlowPaused.set(false)

        if (!preserveQueuedSends) {
            pendingOutgoing.clear()
            synchronized(queueLock) {
                unsentQueuedIds.clear()
            }
        }
    }

    private fun abortActiveDownload() {
        val dl = activeDownload ?: return
        activeDownload = null
        dl.cancelled.set(true)
        dl.chunkQueue.cancel()
        dl.writerJob?.cancel()
        try { dl.sink.abort() } catch (_: Exception) {}
    }

    fun cancelFile(fileId: String, directionHint: String? = null) {
        cancelledFileIds.add(fileId)
        val outgoingRemoved = pendingOutgoing.remove(fileId) != null
        synchronized(queueLock) {
            unsentQueuedIds.removeAll { it == fileId }
        }
        sinkReadyWaiters.remove(fileId)?.complete(false)
        ackWaiters.remove(fileId)?.complete(false)

        val dl = activeDownload
        val isActiveDl = dl?.fileId == fileId
        if (isActiveDl) {
            abortActiveDownload()
        }

        val dir = directionHint ?: if (isActiveDl) "receive" else if (outgoingRemoved) "send" else "send"
        val transport = activeTransport
        if (transport != null) {
            if (dir == "receive") {
                sendPeerControl(transport, JSONObject().apply {
                    put("type", "FILE_DECLINED")
                    put("fileId", fileId)
                })
            } else {
                sendPeerControl(transport, JSONObject().apply {
                    put("type", "FILE_CANCELLED")
                    put("fileId", fileId)
                })
            }
        }
        listener.onFileCancelled(fileId, dir)
    }

    fun cancelAllTransfers() {
        val transport = activeTransport
        val idsToCancel = mutableListOf<Pair<String, String>>()
        activeDownload?.let { idsToCancel.add(it.fileId to "receive") }
        synchronized(queueLock) {
            unsentQueuedIds.forEach { idsToCancel.add(it to "send") }
            unsentQueuedIds.clear()
        }
        pendingOutgoing.keys.forEach { id ->
            if (idsToCancel.none { it.first == id }) {
                idsToCancel.add(id to "send")
            }
        }
        for ((fid, dir) in idsToCancel) {
            cancelledFileIds.add(fid)
            pendingOutgoing.remove(fid)
            peerRxProgressBytes.remove(fid)
            peerRxSpeedBps.remove(fid)
            sinkReadyWaiters.remove(fid)?.complete(false)
            ackWaiters.remove(fid)?.complete(false)
            if (transport != null) {
                sendPeerControl(transport, JSONObject().apply {
                    put("type", if (dir == "receive") "FILE_DECLINED" else "FILE_CANCELLED")
                    put("fileId", fid)
                })
            }
            listener.onFileCancelled(fid, dir)
        }
        abortActiveDownload()
    }

    fun sendFiles(uris: List<Uri>): List<TransferItemMetadata> {
        val bridge = fileBridge ?: return emptyList()
        if (uris.isEmpty()) return emptyList()

        val metas = uris.map { uri ->
            val meta = bridge.inspectFile(uri)
            pendingOutgoing[meta.id] = OutgoingJob(OutgoingSource.ContentUri(uri), meta)
            meta
        }
        return submitOutgoingBatch(metas)
    }

    fun sendLocalFiles(specs: List<LocalFileSpec>): List<TransferItemMetadata> {
        val valid = specs.filter { it.file.exists() && it.file.canRead() }
        if (valid.isEmpty()) return emptyList()

        val metas = valid.map { spec ->
            val safeName = sanitizeSafeFileName(spec.displayName)
            val meta = TransferItemMetadata(
                id = "apk_${UUID.randomUUID().toString().take(8)}",
                name = safeName,
                size = spec.file.length(),
                mimeType = normalizeMimeType(safeName, spec.mimeType)
            )
            pendingOutgoing[meta.id] = OutgoingJob(OutgoingSource.LocalFile(spec.file), meta)
            meta
        }
        return submitOutgoingBatch(metas)
    }

    fun flushPreQueuedBatch(): Int {
        val transport = activeTransport ?: return 0
        val metas = synchronized(queueLock) {
            if (unsentQueuedIds.isEmpty()) return 0
            val list = unsentQueuedIds.mapNotNull { pendingOutgoing[it]?.meta }
            unsentQueuedIds.clear()
            list
        }
        if (metas.isEmpty()) return 0
        sendOfferBatch(transport, metas)
        return metas.size
    }

    private fun submitOutgoingBatch(metas: List<TransferItemMetadata>): List<TransferItemMetadata> {
        if (metas.isEmpty()) return emptyList()
        val transport = activeTransport
        val e2eeReady = e2eeSession?.isEstablished == true
        if (transport == null ||
            transportState == "connecting" ||
            (!e2eeReady && currentRoomCode != null) ||
            currentRoomCode == null
        ) {
            synchronized(queueLock) {
                metas.forEach { unsentQueuedIds.add(it.id) }
            }
        } else {
            sendOfferBatch(transport, metas)
        }
        return metas
    }

    fun sendBubbleSignal(
        bubbleType: String,
        transferId: String? = null,
        fileName: String = "",
        fileSize: Long = 0L,
        fileType: String = "application/octet-stream",
        previewDataUrl: String = "",
        edge: String = "right",
        itemCount: Int = 1,
        totalSize: Long = 0L,
        batchId: String? = null,
        sha256: String = "",
        sha256Verified: Boolean? = null,
        reason: String = ""
    ) {
        val canonical = BubbleStateEngine.normalizeEventType(bubbleType)
        val allowed = setOf(
            "bubble:hover", "bubble:heartbeat", "bubble:cancel",
            "bubble:commit", "bubble:complete", "bubble:error"
        )
        if (canonical !in allowed) return
        val transport = activeTransport ?: signalingTransport ?: return
        val eventId = "be_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(5)}"
        val safeThumb = if (previewDataUrl.length <= BubbleStateEngine.MAX_PREVIEW_CHARS) previewDataUrl else ""

        val payload = JSONObject().apply {
            put("eventId", eventId)
            if (!transferId.isNullOrBlank()) put("transferId", transferId)
            if (fileName.isNotEmpty()) put("fileName", fileName.take(180))
            if (fileSize > 0L) put("fileSize", fileSize)
            if (fileType.isNotEmpty()) put("fileType", fileType.take(100))
            if (safeThumb.isNotEmpty()) put("previewDataUrl", safeThumb)
            put("edge", if (edge == "left") "left" else "right")
            put("itemCount", itemCount.coerceAtLeast(1))
            if (totalSize > 0L) put("totalSize", totalSize)
            if (!batchId.isNullOrBlank()) put("batchId", batchId)
            if (sha256.isNotEmpty()) put("sha256", sha256.take(64))
            if (sha256Verified != null) put("sha256Verified", sha256Verified)
            if (reason.isNotEmpty()) put("reason", reason.take(160))
        }

        val session = e2eeSession
        if (session != null && session.isEstablished) {
            payload.put("type", "BUBBLE_SIGNAL")
            payload.put("bubbleType", canonical)
            if (payload.toString().toByteArray(Charsets.UTF_8).size > BubbleStateEngine.MAX_SIGNAL_BYTES - 128) {
                payload.remove("previewDataUrl")
            }
            sendPeerControl(transport, payload)
        } else {
            val sig = signalingTransport ?: transport
            payload.put("type", canonical)
            if (payload.toString().toByteArray(Charsets.UTF_8).size > BubbleStateEngine.MAX_SIGNAL_BYTES - 128) {
                payload.remove("previewDataUrl")
            }
            sendJson(sig, payload)
        }
    }

    fun sendBubbleFiles(
        uris: List<Uri>,
        transferId: String,
        edge: String,
        previewDataUrl: String = ""
    ): List<TransferItemMetadata> {
        val bridge = fileBridge ?: return emptyList()
        if (uris.isEmpty()) return emptyList()

        val metas = uris.map { uri ->
            val meta = bridge.inspectFile(uri)
            pendingOutgoing[meta.id] = OutgoingJob(OutgoingSource.ContentUri(uri), meta)
            meta
        }
        val batchId = "bb_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(5)}"
        val total = metas.sumOf { it.size }
        val primary = metas.first()

        val transport = activeTransport
        val e2eeReady = e2eeSession?.isEstablished == true
        if (transport == null || transportState == "connecting" || !e2eeReady || currentRoomCode == null) {
            synchronized(queueLock) {
                metas.forEach { unsentQueuedIds.add(it.id) }
            }
        } else {
            sendOfferBatch(transport, metas, batchId = batchId, bubbleCommit = true)
        }

        sendBubbleSignal(
            bubbleType = "bubble:commit",
            transferId = transferId,
            fileName = primary.name,
            fileSize = primary.size,
            fileType = primary.mimeType,
            previewDataUrl = previewDataUrl,
            edge = edge,
            itemCount = metas.size,
            totalSize = total,
            batchId = batchId
        )
        return metas
    }

    private fun sendOfferBatch(
        transport: PeerTransport,
        metas: List<TransferItemMetadata>,
        batchId: String = "b_${System.currentTimeMillis()}",
        bubbleCommit: Boolean = false
    ) {
        val filesArr = JSONArray().apply {
            metas.forEach { m ->
                put(JSONObject().apply {
                    put("id", m.id)
                    put("name", m.name)
                    put("size", m.size)
                    put("mimeType", m.mimeType)
                })
            }
        }
        sendPeerControl(transport, JSONObject().apply {
            put("type", "OFFER_BATCH")
            put("batchId", batchId)
            if (bubbleCommit) put("bubbleCommit", true)
            put("files", filesArr)
        })
    }

    @Volatile private var pendingTrustedAuth: PendingTrustedAuth? = null

    private data class PendingTrustedAuth(
        val deviceId: String,
        val deviceName: String,
        val os: String,
        val trustToken: String
    )

    fun sendTrustGrant(deviceId: String, deviceName: String, os: String, token: String): Boolean {
        val transport = activeTransport ?: return false
        val session = e2eeSession ?: return false
        if (!session.isEstablished || token.isBlank()) return false
        sendPeerControl(transport, JSONObject().apply {
            put("type", "TRUST_GRANT")
            put("deviceId", deviceId)
            put("deviceName", deviceName)
            put("os", os)
            put("token", token)
        })
        return true
    }

    fun connectTrustedStandby(
        wsUrl: String,
        deviceId: String,
        deviceName: String,
        os: String = "Android",
        trustToken: String
    ) {
        pendingTrustedAuth = PendingTrustedAuth(deviceId, deviceName, os, trustToken)
        connect(wsUrl, preserveQueuedSends = true) { t ->
            sendJson(t, JSONObject().apply {
                put("type", "trusted-connect-init")
                put("deviceId", deviceId)
                put("deviceName", deviceName)
                put("os", os)
            })
        }
    }

    fun acceptOffer(batchId: String) {
        val transport = activeTransport ?: return
        val offer = pendingOffers.remove(batchId) ?: return
        val ids = JSONArray().apply {
            offer.files.forEach { put(it.id) }
        }
        sendPeerControl(transport, JSONObject().apply {
            put("type", "BATCH_ACCEPTED")
            put("batchId", batchId)
            put("fileIds", ids)
        })
    }

    fun declineOffer(batchId: String) {
        val transport = activeTransport ?: return
        val offer = pendingOffers.remove(batchId) ?: return
        offer.files.forEach { f ->
            sendPeerControl(transport, JSONObject().apply {
                put("type", "FILE_DECLINED")
                put("fileId", f.id)
            })
        }
    }

    private fun connect(
        serverUrl: String,
        preserveQueuedSends: Boolean,
        onOpenAction: (PeerTransport) -> Unit
    ) {
        disconnect(preserveQueuedSends = preserveQueuedSends)
        val wsUrl = normalizeWebSocketUrl(serverUrl)
        if (wsUrl.isEmpty()) {
            listener.onServerUnavailable("Invalid server or device address")
            return
        }

        if (LanWebSocketClient.isPrivateWebSocketUrl(wsUrl)) {
            remoteServerHttpBase = null
            val lanClient = LanWebSocketClient(
                context = context,
                rawUrl = wsUrl,
                onOpen = { t ->
                    signalingTransport = t
                    activeTransport = t
                    transportState = "local"
                    negotiatedChunkBytes = t.maxChunkBytes
                    onOpenAction(t)
                },
                onText = { text ->
                    val sig = signalingTransport ?: activeTransport
                    sig?.let { handleSignalingJson(it, text) }
                },
                onBinary = { bytes ->
                    val target = activeTransport ?: signalingTransport
                    if (transportState != "p2p" && target != null) {
                        handleBinaryChunk(target, bytes)
                    }
                },
                onClosed = {
                    failPendingWaiters()
                    if (currentRoomCode != null) {
                        currentRoomCode = null
                        signalingTransport = null
                        activeTransport = null
                        transportState = "idle"
                        e2eeSession = null
                        listener.onPeerDisconnected()
                    }
                },
                onFailure = { reason ->
                    failPendingWaiters()
                    signalingTransport = null
                    activeTransport = null
                    transportState = "idle"
                    e2eeSession = null
                    listener.onServerUnavailable(reason)
                }
            )
            activeLanClient = lanClient
            lanClient.connect()
            return
        }

        if (!wsUrl.startsWith("wss://", ignoreCase = true)) {
            listener.onServerUnavailable("Public relay URLs must use HTTPS / WSS encryption.")
            return
        }

        remoteServerHttpBase = deriveHttpBaseUrl(wsUrl)

        val request = try {
            Request.Builder().url(wsUrl).build()
        } catch (e: Exception) {
            listener.onServerUnavailable(e.message ?: "Invalid server URL")
            return
        }

        var opened = false
        lateinit var transport: OkHttpPeerTransport

        val ws = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                signalingTransport = transport
                startWsHeartbeat(transport)
                onOpenAction(transport)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleSignalingJson(transport, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (transportState == "p2p") return
                val target = activeTransport ?: transport
                handleBinaryChunk(target, bytes.toByteArray())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val reason = t.message ?: "Unable to reach transfer server"
                wsHeartbeatJob?.cancel()
                failPendingWaiters()
                if (!opened) {
                    signalingTransport = null
                    activeTransport = null
                    transportState = "idle"
                    listener.onServerUnavailable(reason)
                } else if (currentRoomCode != null && transportState != "p2p") {
                    currentRoomCode = null
                    signalingTransport = null
                    activeTransport = null
                    transportState = "idle"
                    e2eeSession = null
                    activeWebRtcBridge?.close()
                    activeWebRtcBridge = null
                    p2pTimeoutJob?.cancel()
                    listener.onPeerDisconnected()
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                wsHeartbeatJob?.cancel()
                failPendingWaiters()
                if (currentRoomCode != null && transportState != "p2p") {
                    currentRoomCode = null
                    signalingTransport = null
                    activeTransport = null
                    transportState = "idle"
                    e2eeSession = null
                    activeWebRtcBridge?.close()
                    activeWebRtcBridge = null
                    p2pTimeoutJob?.cancel()
                    listener.onPeerDisconnected()
                }
            }
        })
        transport = OkHttpPeerTransport(ws)
        signalingTransport = transport
    }

    private fun startWsHeartbeat(transport: PeerTransport) {
        wsHeartbeatJob?.cancel()
        wsHeartbeatJob = scope.launch {
            while (isActive) {
                delay(12_000)
                if (signalingTransport !== transport) break
                // Skip extra ping JSON while binary transfer traffic is actively keeping the link alive
                if (System.currentTimeMillis() - lastBinarySendMs < 8_000L) continue
                try {
                    sendJson(transport, JSONObject().put("type", "ping"))
                } catch (_: Exception) {
                    break
                }
            }
        }
    }

    private fun clearPendingRtcSignals() {
        synchronized(rtcSignalLock) {
            pendingRemoteOffer = null
            pendingRemoteAnswer = null
            pendingRemoteIceCandidates.clear()
        }
    }

    private fun startRemoteWebRtcNegotiation(
        signaling: PeerTransport,
        code: String,
        isInitiator: Boolean
    ) {
        p2pTimeoutJob?.cancel()
        activeWebRtcBridge?.close()
        activeWebRtcBridge = null
        clearPendingRtcSignals()

        transportState = "connecting"
        activeTransport = null
        negotiatedChunkBytes = WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES
        listener.onTransportRouteChanged("connecting", "Connecting WebRTC P2P...")

        p2pTimeoutJob = scope.launch {
            // Allow 8.5s for Cloudflare Anycast TURN/STUN ICE negotiation across carrier CGNAT
            delay(8_500)
            if (currentRoomCode == code && transportState == "connecting") {
                switchToWsRelay(signaling, code, "Switching to Encrypted Cloud Relay for 500+ km speed")
            }
        }

        scope.launch {
            val iceServers = fetchIceServersAsync()
            if (currentRoomCode != code || transportState != "connecting") return@launch

            val bridgeCallbacks = createWebRtcCallbacks(signaling, code)

            val bridge = try {
                webRtcBridgeFactory?.invoke(bridgeCallbacks)
                    ?: context?.let { WebRtcPeerEngine(it, bridgeCallbacks) }
            } catch (t: Throwable) {
                switchToWsRelay(signaling, code, t.message ?: "WebRTC init error")
                return@launch
            }

            if (bridge == null) {
                switchToWsRelay(signaling, code, "WebRTC unavailable")
                return@launch
            }

            if (currentRoomCode != code || transportState != "connecting") {
                try { bridge.close() } catch (_: Exception) {}
                return@launch
            }

            activeWebRtcBridge = bridge
            try {
                bridge.start(iceServers, isInitiator)
            } catch (t: Throwable) {
                switchToWsRelay(signaling, code, t.message ?: "WebRTC start failure")
                return@launch
            }

            var offerToProcess: JSONObject? = null
            var answerToProcess: JSONObject? = null
            var iceToProcess: List<JSONObject> = emptyList()
            synchronized(rtcSignalLock) {
                offerToProcess = pendingRemoteOffer
                pendingRemoteOffer = null
                answerToProcess = pendingRemoteAnswer
                pendingRemoteAnswer = null
                if (pendingRemoteIceCandidates.isNotEmpty()) {
                    iceToProcess = pendingRemoteIceCandidates.toList()
                    pendingRemoteIceCandidates.clear()
                }
            }
            try {
                offerToProcess?.let { bridge.handleRemoteOffer(it) }
                answerToProcess?.let { bridge.handleRemoteAnswer(it) }
                iceToProcess.forEach { bridge.handleRemoteIce(it) }
            } catch (_: Throwable) {}
        }
    }

    fun startServerlessWebRtcOffer(code: String) {
        disconnect(preserveQueuedSends = true)
        currentRoomCode = code
        signalingTransport = null
        remoteServerHttpBase = null
        transportState = "connecting"
        negotiatedChunkBytes = WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES
        serverlessPeerNameHint = "Remote P2P Peer"
        listener.onTransportRouteChanged("connecting", "Creating P2P Offer Link...")

        val bridgeCallbacks = createWebRtcCallbacks(signaling = null, code = code)
        val bridge = try {
            webRtcBridgeFactory?.invoke(bridgeCallbacks)
                ?: context?.let { WebRtcPeerEngine(it, bridgeCallbacks) }
        } catch (t: Throwable) {
            transportState = "idle"
            currentRoomCode = null
            listener.onRoomError(t.message ?: "WebRTC init failed")
            return
        }
        if (bridge == null) {
            transportState = "idle"
            currentRoomCode = null
            listener.onRoomError("WebRTC unavailable on this device")
            return
        }
        activeWebRtcBridge = bridge
        try {
            bridge.startServerlessOffer(WebRtcPeerEngine.defaultIceServers())
        } catch (t: Throwable) {
            transportState = "idle"
            currentRoomCode = null
            activeWebRtcBridge = null
            try { bridge.close() } catch (_: Throwable) {}
            listener.onRoomError(t.message ?: "Unable to create WebRTC Offer")
        }
    }

    fun acceptServerlessWebRtcOffer(bundle: ServerlessRtcSignalBundle) {
        disconnect(preserveQueuedSends = true)
        currentRoomCode = bundle.code
        signalingTransport = null
        remoteServerHttpBase = null
        transportState = "connecting"
        negotiatedChunkBytes = WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES
        serverlessPeerNameHint = bundle.senderName.ifBlank { "Remote P2P Peer" }
        listener.onTransportRouteChanged("connecting", "Generating P2P Answer Link...")

        val bridgeCallbacks = createWebRtcCallbacks(signaling = null, code = bundle.code)
        val bridge = try {
            webRtcBridgeFactory?.invoke(bridgeCallbacks)
                ?: context?.let { WebRtcPeerEngine(it, bridgeCallbacks) }
        } catch (t: Throwable) {
            transportState = "idle"
            currentRoomCode = null
            listener.onRoomError(t.message ?: "WebRTC init failed")
            return
        }
        if (bridge == null) {
            transportState = "idle"
            currentRoomCode = null
            listener.onRoomError("WebRTC unavailable on this device")
            return
        }
        activeWebRtcBridge = bridge
        val offerSdp = JSONObject().put("type", "offer").put("sdp", bundle.sdp)
        try {
            bridge.acceptServerlessOffer(WebRtcPeerEngine.defaultIceServers(), offerSdp, bundle.candidates)
        } catch (t: Throwable) {
            transportState = "idle"
            currentRoomCode = null
            activeWebRtcBridge = null
            try { bridge.close() } catch (_: Throwable) {}
            listener.onRoomError(t.message ?: "Unable to generate WebRTC Answer")
        }
    }

    fun applyServerlessWebRtcAnswer(bundle: ServerlessRtcSignalBundle): Boolean {
        val bridge = activeWebRtcBridge ?: return false
        val code = currentRoomCode ?: return false
        if (code != bundle.code || transportState != "connecting") return false

        serverlessPeerNameHint = bundle.senderName.ifBlank { "Remote P2P Peer" }
        listener.onTransportRouteChanged("connecting", "Connecting Direct P2P (STUN)...")
        p2pTimeoutJob?.cancel()
        p2pTimeoutJob = scope.launch {
            delay(18_000)
            if (currentRoomCode == code && transportState == "connecting") {
                activeWebRtcBridge?.close()
                activeWebRtcBridge = null
                transportState = "idle"
                currentRoomCode = null
                listener.onRoomError("Direct serverless P2P timed out on carrier firewall. Tap 'Use 6-Digit Cloud Relay' to connect on any 4G/5G SIM!")
            }
        }
        val ansSdp = JSONObject().put("type", "answer").put("sdp", bundle.sdp)
        try {
            bridge.applyServerlessAnswer(ansSdp, bundle.candidates)
        } catch (t: Throwable) {
            p2pTimeoutJob?.cancel()
            p2pTimeoutJob = null
            activeWebRtcBridge?.close()
            activeWebRtcBridge = null
            transportState = "idle"
            currentRoomCode = null
            listener.onRoomError(t.message ?: "Unable to apply WebRTC Answer")
            return false
        }
        return true
    }

    private fun createWebRtcCallbacks(
        signaling: PeerTransport?,
        code: String
    ): WebRtcBridgeCallbacks = object : WebRtcBridgeCallbacks {
        override fun onLocalOffer(sdpJson: JSONObject) {
            if (signaling == null || currentRoomCode != code || transportState != "connecting") return
            sendJson(signaling, JSONObject().apply {
                put("type", "rtc-offer")
                put("sdp", sdpJson)
            })
        }

        override fun onLocalAnswer(sdpJson: JSONObject) {
            if (signaling == null || currentRoomCode != code || transportState != "connecting") return
            sendJson(signaling, JSONObject().apply {
                put("type", "rtc-answer")
                put("sdp", sdpJson)
            })
        }

        override fun onLocalIceCandidate(candidateJson: JSONObject) {
            if (signaling == null || currentRoomCode != code) return
            if (transportState == "connecting" || transportState == "p2p") {
                sendJson(signaling, JSONObject().apply {
                    put("type", "ice-candidate")
                    put("candidate", candidateJson)
                })
            }
        }

        override fun onFullLocalSignalReady(
            kind: String,
            sdpJson: JSONObject,
            candidates: List<JSONObject>
        ) {
            if (signaling != null || currentRoomCode != code || transportState != "connecting") return
            val myName = deviceMeta().optString("name", "Android Device")
            val bundle = ServerlessRtcSignalBundle(
                kind = kind,
                code = code,
                senderName = myName,
                sdp = sdpJson.optString("sdp"),
                candidates = candidates
            )
            val (shareText, token, deepLink) = ServerlessRtcCodec.buildShareMessages(bundle)
            listener.onServerlessSignalReady(kind, code, shareText, token, deepLink)
        }

        override fun onP2pConnected(
            transport: PeerTransport,
            initialMaxChunkBytes: Int,
            routeLabel: String
        ) {
            synchronized(rtcSignalLock) {
                if (currentRoomCode != code || transportState != "connecting") {
                    try { transport.close() } catch (_: Exception) {}
                    return
                }
                transportState = "p2p"
            }
            p2pTimeoutJob?.cancel()
            p2pTimeoutJob = null
            activeTransport = transport
            negotiatedChunkBytes = minOf(initialMaxChunkBytes, transport.maxChunkBytes)
                .coerceIn(16_384, WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES)
            if (signaling != null) {
                sendJson(signaling, JSONObject().apply {
                    put("type", "transport-mode")
                    put("mode", "p2p")
                    put("reason", routeLabel)
                })
            } else {
                listener.onPeerConnected(code, serverlessPeerNameHint)
            }
            listener.onTransportRouteChanged("p2p", routeLabel)
            sendRawOrWrappedControl(
                transport,
                JSONObject().apply {
                    put("type", "HELLO_CAPS")
                    put("maxChunkSize", negotiatedChunkBytes)
                }
            )
            startE2eeHandshake(transport, code)
        }

        override fun onControlMessage(rawJson: String) {
            val transport = activeTransport ?: return
            if (transportState != "p2p") return
            val payload = try { JSONObject(rawJson) } catch (_: Exception) { return }
            handleIncomingControlPayload(transport, payload)
        }

        override fun onBinaryChunk(bytes: ByteArray) {
            val transport = activeTransport ?: return
            if (transportState != "p2p") return
            handleBinaryChunk(transport, bytes)
        }

        override fun onRouteLabelUpdated(routeLabel: String) {
            if (currentRoomCode == code && transportState == "p2p") {
                listener.onTransportRouteChanged("p2p", routeLabel)
            }
        }

        override fun onBackpressureDrained() {}

        override fun onP2pFailed(reason: String) {
            if (currentRoomCode != code) return
            val canRecover = transportState == "connecting" ||
                (transportState == "p2p" && e2eeSession?.isEstablished != true)
            if (!canRecover) return
            if (signaling != null) {
                switchToWsRelay(signaling, code, reason)
            } else {
                p2pTimeoutJob?.cancel()
                p2pTimeoutJob = null
                activeWebRtcBridge?.close()
                activeWebRtcBridge = null
                transportState = "idle"
                currentRoomCode = null
                listener.onRoomError("Direct P2P blocked on carrier firewall ($reason). Tap 'Use 6-Digit Cloud Relay' below to transfer via Cloudflare across any network!")
            }
        }
    }

    private fun switchToWsRelay(
        signaling: PeerTransport,
        code: String,
        reason: String,
        notifyPeer: Boolean = true
    ) {
        synchronized(rtcSignalLock) {
            val canSwitch = currentRoomCode == code && (
                transportState == "connecting" ||
                    (transportState == "p2p" && e2eeSession?.isEstablished != true)
                )
            if (!canSwitch) return
            transportState = "relay"
            e2eeSession = null
        }
        p2pTimeoutJob?.cancel()
        p2pTimeoutJob = null
        val oldBridge = activeWebRtcBridge
        activeWebRtcBridge = null
        try { oldBridge?.close() } catch (_: Throwable) {}
        clearPendingRtcSignals()

        activeTransport = signaling
        negotiatedChunkBytes = signaling.maxChunkBytes
        if (notifyPeer) {
            sendJson(signaling, JSONObject().apply {
                put("type", "transport-mode")
                put("mode", "relay")
                put("reason", reason)
            })
        }
        listener.onTransportRouteChanged("relay", "Encrypted Cloud Relay")
        startE2eeHandshake(signaling, code)
    }

    private fun fetchIceServersAsync(): List<IceServerSpec> {
        val base = remoteServerHttpBase ?: return WebRtcPeerEngine.defaultIceServers()
        return try {
            val req = Request.Builder()
                .url("$base/api/ice-config")
                .get()
                .build()
            iceFetchClient.newCall(req).execute().use { resp ->
                val body = if (resp.isSuccessful) resp.body?.string() else null
                if (body.isNullOrBlank()) WebRtcPeerEngine.defaultIceServers()
                else WebRtcPeerEngine.parseIceServersFromApiJson(body)
            }
        } catch (_: Exception) {
            WebRtcPeerEngine.defaultIceServers()
        }
    }

    private fun startE2eeHandshake(transport: PeerTransport, code: String) {
        val session = PeerE2eeSession(code)
        e2eeSession = session
        val (pubB64, nonceB64) = session.createHelloPayload()
        val helloInner = JSONObject().apply {
            put("type", "E2EE_HELLO")
            put("v", 1)
            put("pubKey", pubB64)
            put("nonce", nonceB64)
        }
        sendRawOrWrappedControl(transport, helloInner)

        // Apply buffered E2EE_HELLO if the peer switched slightly earlier than us
        val buffered = pendingRemoteE2eeHello
        pendingRemoteE2eeHello = null
        if (buffered != null) {
            try {
                val safety = session.establishWithPeer(buffered.first, buffered.second)
                e2eeTimeoutJob?.cancel()
                listener.onE2eeEstablished(safety)
                flushPreQueuedBatch()
            } catch (_: Exception) {}
        }

        // Enforce mandatory E2EE: fail session cleanly if peer does not respond to key exchange
        e2eeTimeoutJob?.cancel()
        e2eeTimeoutJob = scope.launch {
            delay(15_000)
            if (e2eeSession === session && !session.isEstablished) {
                listener.onRoomError("Secure E2EE handshake timed out — update both apps to latest version.")
                disconnect(preserveQueuedSends = true)
            }
        }
    }

    private fun sendRawOrWrappedControl(transport: PeerTransport, inner: JSONObject) {
        if (transport.usesRawControlJson) {
            sendJson(transport, inner)
        } else {
            sendJson(transport, JSONObject().apply {
                put("type", "relay-control")
                put("payload", inner)
            })
        }
    }

    private fun handleSignalingJson(transport: PeerTransport, raw: String) {
        val msg = try { JSONObject(raw) } catch (_: Exception) { return }
        when (msg.optString("type")) {
            "trusted-challenge" -> {
                val nonce = msg.optString("nonce", "")
                val auth = pendingTrustedAuth ?: return
                if (nonce.isBlank()) return
                val proof = PeerE2eeSession.computeTrustProofHex(auth.trustToken, nonce)
                sendJson(transport, JSONObject().apply {
                    put("type", "trusted-connect-proof")
                    put("deviceId", auth.deviceId)
                    put("deviceName", auth.deviceName)
                    put("os", auth.os)
                    put("proof", proof)
                })
            }
            "trusted-awaiting-host" -> {
                val code = msg.optString("code", "")
                if (code.length == 6) {
                    currentRoomCode = code
                }
            }
            "room-created" -> {
                val code = msg.optString("code")
                currentRoomCode = code
                listener.onRoomCreated(code)
            }
            "room-joined", "peer-joined" -> {
                val code = msg.optString("code", currentRoomCode ?: "").ifEmpty { currentRoomCode ?: "" }
                currentRoomCode = code
                val peerName = msg.optJSONObject("peerDevice")?.optString("name")
                    ?.takeIf { it.isNotBlank() && it != "null null" } ?: "Connected Device"
                val isLocalGuest = msg.optString("clientId") == "local-guest" ||
                    activeLanClient != null ||
                    remoteServerHttpBase == null && webRtcBridgeFactory == null
                if (isLocalGuest) {
                    transportState = "local"
                    activeTransport = transport
                    negotiatedChunkBytes = transport.maxChunkBytes
                    listener.onTransportRouteChanged("local", transport.transportLabel)
                    sendJson(transport, JSONObject().apply {
                        put("type", "transport-mode")
                        put("mode", "relay")
                        put("reason", "local-direct")
                    })
                    startE2eeHandshake(transport, code)
                    listener.onPeerConnected(code, peerName)
                } else {
                    val isInitiator = if (msg.has("isInitiator")) {
                        msg.optBoolean("isInitiator", false)
                    } else {
                        msg.optString("type") == "peer-joined"
                    }
                    listener.onPeerConnected(code, peerName)
                    startRemoteWebRtcNegotiation(transport, code, isInitiator)
                }
            }
            "rtc-offer" -> {
                val sdp = msg.optJSONObject("sdp") ?: return
                val bridge = activeWebRtcBridge
                if (bridge != null) {
                    bridge.handleRemoteOffer(sdp)
                } else if (transportState == "connecting") {
                    synchronized(rtcSignalLock) { pendingRemoteOffer = sdp }
                }
            }
            "rtc-answer" -> {
                val sdp = msg.optJSONObject("sdp") ?: return
                val bridge = activeWebRtcBridge
                if (bridge != null) {
                    bridge.handleRemoteAnswer(sdp)
                } else if (transportState == "connecting") {
                    synchronized(rtcSignalLock) { pendingRemoteAnswer = sdp }
                }
            }
            "ice-candidate" -> {
                val cand = msg.optJSONObject("candidate") ?: return
                val bridge = activeWebRtcBridge
                if (bridge != null) {
                    bridge.handleRemoteIce(cand)
                } else if (transportState == "connecting") {
                    synchronized(rtcSignalLock) { pendingRemoteIceCandidates.add(cand) }
                }
            }
            "transport-mode" -> {
                val allowConverge = transportState == "connecting" ||
                    (transportState == "p2p" && e2eeSession?.isEstablished != true)
                if (msg.optString("mode") == "relay" && allowConverge) {
                    val code = currentRoomCode ?: return
                    switchToWsRelay(
                        signaling = transport,
                        code = code,
                        reason = msg.optString("reason", "peer-requested-relay"),
                        notifyPeer = false
                    )
                }
            }
            "room-error" -> {
                listener.onRoomError(msg.optString("message", "Unable to join room"))
            }
            "peer-left", "leave-room" -> {
                currentRoomCode = null
                transportState = "idle"
                p2pTimeoutJob?.cancel()
                activeWebRtcBridge?.close()
                activeWebRtcBridge = null
                activeTransport = null
                clearPendingRtcSignals()
                e2eeSession = null
                failPendingWaiters()
                listener.onPeerDisconnected()
            }
            "relay-backpressure" -> {
                relayPaused.set(msg.optBoolean("pause", false))
            }
            "relay-control" -> {
                val payload = msg.optJSONObject("payload") ?: return
                val code = currentRoomCode
                val allowConverge = transportState == "connecting" ||
                    (transportState == "p2p" && e2eeSession?.isEstablished != true)
                if (allowConverge && code != null) {
                    switchToWsRelay(transport, code, "peer-legacy-relay", notifyPeer = false)
                }
                val ctrlTransport = activeTransport ?: transport
                handleIncomingControlPayload(ctrlTransport, payload)
            }
            "bubble:hover", "bubble:heartbeat", "bubble:cancel",
            "bubble:commit", "bubble:complete", "bubble:error",
            "bubble:drag-hover", "bubble:drag-cancel", "bubble:drop-commit" -> {
                emitIncomingBubbleSignal(msg.optString("type"), msg)
            }
        }
    }

    private fun emitIncomingBubbleSignal(rawType: String, msg: JSONObject) {
        val canonical = BubbleStateEngine.normalizeEventType(rawType)
        val eventId = msg.optString("eventId", "")
        if (eventId.isNotEmpty()) {
            if (!seenBubbleEventIds.add(eventId)) return
            if (seenBubbleEventIds.size > 300) seenBubbleEventIds.clear()
        }
        val rawPreview = msg.optString("previewDataUrl", "")
            .ifEmpty { msg.optString("tinyPreviewBase64", "") }
        val safePreview = if (rawPreview.length <= 16_000) rawPreview else ""
        val batchId = msg.optString("batchId", "").takeIf { it.isNotBlank() }
        if (canonical == "bubble:commit" && batchId != null) {
            pendingBubbleBatches.add(batchId)
            if (bubbleAutoReceivePaired && pendingOffers.containsKey(batchId)) {
                pendingBubbleBatches.remove(batchId)
                acceptOffer(batchId)
            }
        }
        val verified = if (msg.has("sha256Verified") && !msg.isNull("sha256Verified")) {
            msg.optBoolean("sha256Verified")
        } else {
            null
        }
        listener.onBubbleSignal(
            BubbleSignalEvent(
                type = canonical,
                transferId = msg.optString("transferId", "").takeIf { it.isNotBlank() } ?: batchId,
                fileName = sanitizeSafeFileName(msg.optString("fileName", "").ifBlank { "Shared File" }),
                fileSize = msg.optLong("fileSize", 0L).coerceAtLeast(0L),
                fileType = msg.optString("fileType", "application/octet-stream").take(100),
                previewDataUrl = safePreview,
                edge = if (msg.optString("edge") == "left") "left" else "right",
                itemCount = msg.optInt("itemCount", 1).coerceAtLeast(1),
                totalSize = msg.optLong("totalSize", msg.optLong("fileSize", 0L)).coerceAtLeast(0L),
                batchId = batchId,
                sha256 = msg.optString("sha256", "").take(64),
                sha256Verified = verified,
                reason = msg.optString("reason", "").take(160)
            )
        )
    }

    private fun handleIncomingControlPayload(transport: PeerTransport, payload: JSONObject) {
        if (payload.optString("type") == "E2EE_CTRL") {
            val session = e2eeSession ?: return
            if (!session.isEstablished) return
            val seq = payload.optLong("seq", -1L)
            val ct = payload.optString("ct", "")
            if (seq <= 0L || ct.isEmpty()) return
            val decrypted = try {
                JSONObject(session.decryptControlJson(seq, ct))
            } catch (_: Exception) {
                return
            }
            handlePeerControl(transport, decrypted)
        } else {
            handlePeerControl(transport, payload)
        }
    }

    private fun handlePeerControl(transport: PeerTransport, msg: JSONObject) {
        when (msg.optString("type")) {
            "HELLO_CAPS" -> {
                val remoteCap = msg.optInt("maxChunkSize", 0)
                if (remoteCap > 0) {
                    negotiatedChunkBytes = minOf(remoteCap, transport.maxChunkBytes).coerceIn(16_384, 1_048_576)
                    activeWebRtcBridge?.negotiateMaxChunkBytes(remoteCap)
                }
            }
            "TRUST_GRANT" -> {
                val token = msg.optString("token", "")
                val name = msg.optString("deviceName", "")
                if (token.isNotBlank() && name.isNotBlank()) {
                    listener.onTrustGrantReceived(
                        deviceId = msg.optString("deviceId", ""),
                        name = name,
                        os = msg.optString("os", "Windows"),
                        token = token
                    )
                }
            }
            "E2EE_HELLO" -> {
                val pubKey = msg.optString("pubKey", "")
                val nonce = msg.optString("nonce", "")
                if (pubKey.isBlank() || nonce.isBlank()) return
                val session = e2eeSession
                if (session == null) {
                    pendingRemoteE2eeHello = pubKey to nonce
                    return
                }
                try {
                    val safety = session.establishWithPeer(pubKey, nonce)
                    e2eeTimeoutJob?.cancel()
                    listener.onE2eeEstablished(safety)
                    flushPreQueuedBatch()
                } catch (_: Exception) {}
            }
            "BUBBLE_SIGNAL" -> {
                val bType = msg.optString("bubbleType", "")
                if (bType.isNotBlank()) {
                    emitIncomingBubbleSignal(bType, msg)
                }
            }
            "OFFER_BATCH" -> {
                val batchId = msg.optString("batchId")
                val isBubble = msg.optBoolean("bubbleCommit", false) || pendingBubbleBatches.remove(batchId)
                val arr = msg.optJSONArray("files") ?: JSONArray()
                val files = mutableListOf<TransferItemMetadata>()
                var total = 0L
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val sz = obj.optLong("size", 0L).coerceAtLeast(0L)
                    total += sz
                    val name = sanitizeSafeFileName(obj.optString("name", "file"))
                    val mime = normalizeMimeType(name, obj.optString("mimeType", "application/octet-stream"))
                    files.add(
                        TransferItemMetadata(
                            id = obj.optString("id"),
                            name = name,
                            size = sz,
                            mimeType = mime
                        )
                    )
                }
                val offer = IncomingBatchOffer(batchId, files, total)
                val senderName = peerNameProvider()?.trim().orEmpty()
                val senderTrusted = senderName.isNotEmpty() && trustedPeerNames.any { it.equals(senderName, ignoreCase = true) }

                when (receivePolicy) {
                    ReceivePolicy.OFF -> {
                        files.forEach { f ->
                            sendPeerControl(transport, JSONObject().apply {
                                put("type", "FILE_DECLINED")
                                put("fileId", f.id)
                            })
                        }
                        listener.onRoomError("Incoming transfer blocked (Receiving is turned off in Settings).")
                    }
                    ReceivePolicy.PAIRED_ONLY -> {
                        if (!senderTrusted) {
                            files.forEach { f ->
                                sendPeerControl(transport, JSONObject().apply {
                                    put("type", "FILE_DECLINED")
                                    put("fileId", f.id)
                                })
                            }
                            listener.onRoomError("Blocked transfer from untrusted device '${senderName.ifEmpty { "Unknown" }}' (Paired devices only).")
                        } else {
                            pendingOffers[batchId] = offer
                            if (isBubble && bubbleAutoReceivePaired && currentRoomCode != null) {
                                acceptOffer(batchId)
                            } else {
                                listener.onIncomingOffer(offer)
                            }
                        }
                    }
                    ReceivePolicy.ASK_EVERY_TIME, ReceivePolicy.LOCAL_NETWORK -> {
                        pendingOffers[batchId] = offer
                        if (isBubble && senderTrusted && bubbleAutoReceivePaired && currentRoomCode != null) {
                            acceptOffer(batchId)
                        } else {
                            listener.onIncomingOffer(offer)
                        }
                    }
                }
            }
            "BATCH_ACCEPTED" -> {
                val ids = msg.optJSONArray("fileIds") ?: return
                val orderedIds = (0 until ids.length()).map { ids.getString(it) }
                startSendingBatch(transport, orderedIds)
            }
            "FILE_SINK_READY" -> {
                val fileId = msg.optString("fileId")
                sinkReadyWaiters.remove(fileId)?.complete(true)
            }
            "FILE_DECLINED" -> {
                val fileId = msg.optString("fileId")
                val wasMidTransfer = cancelledFileIds.add(fileId)
                pendingOutgoing.remove(fileId)
                synchronized(queueLock) { unsentQueuedIds.removeAll { it == fileId } }
                val hadWaiter = sinkReadyWaiters.remove(fileId)?.complete(false) == true ||
                    ackWaiters.remove(fileId)?.complete(false) == true
                if (!hadWaiter && wasMidTransfer) {
                    listener.onFileCancelled(fileId, "send")
                }
            }
            "FILE_CANCELLED", "FILE_CANCEL" -> {
                val fileId = msg.optString("fileId")
                cancelledFileIds.add(fileId)
                pendingOutgoing.remove(fileId)
                synchronized(queueLock) { unsentQueuedIds.removeAll { it == fileId } }
                sinkReadyWaiters.remove(fileId)?.complete(false)
                ackWaiters.remove(fileId)?.complete(false)
                val dl = activeDownload
                if (dl != null && dl.fileId == fileId) {
                    abortActiveDownload()
                    listener.onFileCancelled(fileId, "receive")
                } else {
                    listener.onFileCancelled(fileId, "receive")
                }
            }
            "FILE_ACK" -> {
                val fileId = msg.optString("fileId")
                ackWaiters.remove(fileId)?.complete(true)
            }
            "FILE_START" -> {
                val bridge = fileBridge ?: return
                val fileId = msg.optString("fileId")
                if (cancelledFileIds.contains(fileId)) {
                    sendPeerControl(transport, JSONObject().apply {
                        put("type", "FILE_DECLINED")
                        put("fileId", fileId)
                    })
                    return
                }
                val name = sanitizeSafeFileName(msg.optString("name", "download.bin"))
                val size = msg.optLong("size", 0L).coerceAtLeast(0L)
                val mime = normalizeMimeType(name, msg.optString("mimeType", "application/octet-stream"))
                try {
                    abortActiveDownload()
                    val sink = bridge.createDownloadSink(name, mime)
                    val dl = ActiveDownload(fileId, name, size, sink)
                    activeDownload = dl
                    dl.writerJob = launchDownloadWriter(transport, dl)
                    sendPeerControl(transport, JSONObject().apply {
                        put("type", "FILE_SINK_READY")
                        put("fileId", fileId)
                        put("offset", 0)
                    })
                } catch (e: Exception) {
                    listener.onFileFailed(fileId, "receive", e.message ?: "Storage error")
                    sendPeerControl(transport, JSONObject().apply {
                        put("type", "FILE_DECLINED")
                        put("fileId", fileId)
                    })
                }
            }
            "FILE_END" -> {
                val dl = activeDownload ?: return
                if (dl.fileId == msg.optString("fileId")) {
                    val actualTotal = msg.optLong("totalBytes", dl.totalSize).coerceAtLeast(0L)
                    dl.totalSize = actualTotal
                    dl.expectedSha256 = msg.optString("sha256", "")
                    dl.endSignalled = true
                    dl.chunkQueue.close()
                }
            }
            "FLOW_PAUSE" -> remoteFlowPaused.set(true)
            "FLOW_RESUME" -> remoteFlowPaused.set(false)
            "RX_PROGRESS" -> {
                val fid = msg.optString("fileId")
                val rxBytes = msg.optLong("receivedBytes", 0L).coerceAtLeast(0L)
                val rxSpeed = msg.optLong("speedBps", 0L).coerceAtLeast(0L)
                if (fid.isNotEmpty()) {
                    peerRxProgressBytes.merge(fid, rxBytes) { prev, next -> maxOf(prev, next) }
                    if (rxSpeed > 0L) peerRxSpeedBps[fid] = rxSpeed
                }
            }
        }
    }

    private fun launchDownloadWriter(transport: PeerTransport, dl: ActiveDownload): Job {
        return scope.launch {
            try {
                for (raw in dl.chunkQueue) {
                    if (dl.cancelled.get()) break
                    val session = e2eeSession
                    val plainBytes = if (PeerE2eeSession.isEncryptedFrame(raw)) {
                        session?.decryptBinaryChunk(raw, dl.fileId)
                            ?: throw SecurityException("Encrypted frame received before E2EE handshake completed")
                    } else {
                        throw SecurityException("Unencrypted binary frame rejected")
                    }

                    dl.sink.write(plainBytes)
                    dl.digest.update(plainBytes)
                    dl.receivedBytes += plainBytes.size
                    dl.speedWindowBytes += plainBytes.size
                    val now = System.currentTimeMillis()
                    val windowElapsed = (now - dl.speedWindowStartMs).coerceAtLeast(1L)
                    if (windowElapsed >= 250L) {
                        val instant = (dl.speedWindowBytes * 1000L) / windowElapsed
                        dl.smoothedSpeedBps = if (dl.smoothedSpeedBps == 0L) instant else (dl.smoothedSpeedBps * 2 + instant) / 3
                        dl.speedWindowBytes = 0L
                        dl.speedWindowStartMs = now
                    }
                    val totalElapsed = (now - dl.startedAtMs).coerceAtLeast(1L)
                    val fallbackRate = (dl.receivedBytes * 1000L) / totalElapsed
                    val liveSpeed = when {
                        dl.smoothedSpeedBps > 0L -> dl.smoothedSpeedBps
                        dl.speedWindowBytes > 0L && windowElapsed >= 40L -> (dl.speedWindowBytes * 1000L) / windowElapsed
                        else -> fallbackRate
                    }

                    if ((dl.totalSize > 0L && dl.receivedBytes >= dl.totalSize) || now - dl.lastProgressEmitMs >= 110L) {
                        dl.lastProgressEmitMs = now
                        listener.onFileProgress(
                            dl.fileId,
                            "receive",
                            dl.receivedBytes,
                            dl.totalSize.coerceAtLeast(dl.receivedBytes),
                            liveSpeed
                        )
                    }
                    if ((dl.totalSize > 0L && dl.receivedBytes >= dl.totalSize) || now - dl.lastRxReportMs >= 180L) {
                        dl.lastRxReportMs = now
                        sendPeerControl(transport, JSONObject().apply {
                            put("type", "RX_PROGRESS")
                            put("fileId", dl.fileId)
                            put("receivedBytes", dl.receivedBytes)
                            put("speedBps", liveSpeed)
                        })
                    }
                }
                if (dl.cancelled.get()) {
                    try { dl.sink.abort() } catch (_: Exception) {}
                    if (activeDownload === dl) activeDownload = null
                    return@launch
                }
                if (dl.endSignalled && dl.receivedBytes >= dl.totalSize) {
                    completeDownload(transport, dl)
                } else if (dl.endSignalled) {
                    dl.sink.abort()
                    if (activeDownload === dl) activeDownload = null
                    listener.onFileFailed(dl.fileId, "receive", "Transfer ended incomplete")
                }
            } catch (e: Exception) {
                if (dl.cancelled.get()) {
                    try { dl.sink.abort() } catch (_: Exception) {}
                    if (activeDownload === dl) activeDownload = null
                    return@launch
                }
                dl.cancelled.set(true)
                dl.chunkQueue.cancel()
                try { dl.sink.abort() } catch (_: Exception) {}
                if (activeDownload === dl) activeDownload = null
                listener.onFileFailed(dl.fileId, "receive", e.message ?: "Write / Decryption error")
                sendPeerControl(transport, JSONObject().apply {
                    put("type", "FILE_DECLINED")
                    put("fileId", dl.fileId)
                })
            }
        }
    }

    private fun handleBinaryChunk(transport: PeerTransport, raw: ByteArray) {
        val dl = activeDownload ?: return
        if (dl.cancelled.get()) return
        val res = dl.chunkQueue.trySend(raw)
        if (res.isFailure && !res.isClosed && !dl.cancelled.get()) {
            runBlocking {
                try { dl.chunkQueue.send(raw) } catch (_: Exception) {}
            }
        }
    }

    private fun completeDownload(transport: PeerTransport, dl: ActiveDownload) {
        val actualHash = PeerE2eeSession.sha256Hex(dl.digest)
        val shaVerified: Boolean? = if (dl.expectedSha256.isNotEmpty()) {
            actualHash.equals(dl.expectedSha256, ignoreCase = true)
        } else {
            null
        }
        if (shaVerified == false) {
            dl.sink.abort()
            if (activeDownload === dl) activeDownload = null
            listener.onFileFailed(dl.fileId, "receive", "File integrity verification failed (SHA-256 mismatch)")
            sendBubbleSignal(
                bubbleType = "bubble:error",
                transferId = dl.fileId,
                fileName = dl.name,
                reason = "SHA-256 mismatch"
            )
            sendPeerControl(transport, JSONObject().apply {
                put("type", "FILE_DECLINED")
                put("fileId", dl.fileId)
            })
            return
        }
        dl.sink.finish()
        if (activeDownload === dl) activeDownload = null
        val totalElapsed = (System.currentTimeMillis() - dl.startedAtMs).coerceAtLeast(1L)
        val finalSpeed = dl.smoothedSpeedBps.takeIf { it > 0L } ?: ((dl.receivedBytes * 1000L) / totalElapsed)
        sendPeerControl(transport, JSONObject().apply {
            put("type", "RX_PROGRESS")
            put("fileId", dl.fileId)
            put("receivedBytes", dl.receivedBytes)
            put("speedBps", finalSpeed)
        })
        sendPeerControl(transport, JSONObject().apply {
            put("type", "FILE_ACK")
            put("fileId", dl.fileId)
        })
        sendBubbleSignal(
            bubbleType = "bubble:complete",
            transferId = dl.fileId,
            fileName = dl.name,
            fileSize = dl.totalSize,
            sha256 = actualHash,
            sha256Verified = shaVerified
        )
        listener.onFileCompleted(dl.fileId, "receive", dl.name, dl.sink.savedUriString)
    }

    private fun readFullyUpTo(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun startSendingBatch(transport: PeerTransport, fileIds: List<String>) {
        if (fileIds.isEmpty()) return
        outgoingBatchChannel.trySend(fileIds)
        if (sendLoopJob?.isActive == true) return
        val channel = outgoingBatchChannel
        sendLoopJob = scope.launch {
            for (batch in channel) {
                for (fileId in batch) {
                    if (cancelledFileIds.contains(fileId)) continue
                    val job = pendingOutgoing[fileId] ?: continue
                    val current = activeTransport ?: break
                    peerRxProgressBytes.remove(fileId)
                    peerRxSpeedBps.remove(fileId)
                    val sinkDeferred = CompletableDeferred<Boolean>()
                    sinkReadyWaiters[fileId] = sinkDeferred

                    sendPeerControl(current, JSONObject().apply {
                        put("type", "FILE_START")
                        put("fileId", fileId)
                        put("name", job.meta.name)
                        put("size", job.meta.size)
                        put("mimeType", job.meta.mimeType)
                        put("offset", 0)
                    })

                    val accepted = withTimeoutOrNull(60_000L) { sinkDeferred.await() } ?: false
                    sinkReadyWaiters.remove(fileId)
                    if (cancelledFileIds.contains(fileId)) {
                        listener.onFileCancelled(fileId, "send")
                        continue
                    }
                    if (!accepted) {
                        listener.onFileFailed(fileId, "send", "Receiver did not respond or connection lost")
                        continue
                    }

                    val chunkCap = minOf(negotiatedChunkBytes, current.maxChunkBytes).coerceIn(16_384, 1_048_576)
                    val chunkPipe = Channel<PreparedChunk>(capacity = 12)
                    val shaDeferred = CompletableDeferred<String>()
                    val activeSession = e2eeSession
                    val producerJob = scope.launch {
                        try {
                            val active = activeSession
                                ?: throw SecurityException("E2EE session required for file transfer")
                            if (!active.isEstablished) {
                                throw SecurityException("E2EE key agreement incomplete")
                            }
                            val buffer = ByteArray(chunkCap)
                            val digest = MessageDigest.getInstance("SHA-256")
                            val inputStream = when (val src = job.source) {
                                is OutgoingSource.ContentUri -> fileBridge?.openInputStream(src.uri)
                                is OutgoingSource.LocalFile -> FileInputStream(src.file)
                            } ?: throw IllegalStateException("Cannot open selected item")

                            inputStream.use { input ->
                                while (!cancelledFileIds.contains(fileId)) {
                                    val read = readFullyUpTo(input, buffer)
                                    if (read <= 0) break
                                    digest.update(buffer, 0, read)
                                    val encrypted = active.encryptBinaryChunk(buffer, 0, read, fileId)
                                    chunkPipe.send(PreparedChunk(encrypted, read))
                                }
                            }
                            shaDeferred.complete(PeerE2eeSession.sha256Hex(digest))
                            chunkPipe.close()
                        } catch (t: Throwable) {
                            shaDeferred.completeExceptionally(t)
                            chunkPipe.close(t)
                        }
                    }

                    val sentBytesAtomic = AtomicLong(0L)
                    val startedAtMs = System.currentTimeMillis()
                    var progressTickerJob: Job? = null
                    try {
                        var lastDisplayBytes = 0L
                        var lastSpeedSampleBytes = 0L
                        var lastSpeedSampleMs = startedAtMs
                        var smoothedBps = 0L

                        progressTickerJob = scope.launch {
                            while (isActive && !cancelledFileIds.contains(fileId)) {
                                delay(130)
                                val now = System.currentTimeMillis()
                                val enqueued = sentBytesAtomic.get()
                                val reportedTotal = job.meta.size.coerceAtLeast(enqueued)
                                if (reportedTotal <= 0L) continue
                                val wireEstimate = (enqueued - current.queuedBytes().coerceAtLeast(0L)).coerceIn(0L, reportedTotal)
                                val rxConfirmed = peerRxProgressBytes[fileId] ?: -1L
                                val syncedBytes = if (rxConfirmed >= 0L) {
                                    minOf(reportedTotal, rxConfirmed)
                                } else {
                                    minOf(reportedTotal, wireEstimate)
                                }
                                if (syncedBytes > lastDisplayBytes) {
                                    lastDisplayBytes = syncedBytes
                                }
                                val sampleElapsed = (now - lastSpeedSampleMs).coerceAtLeast(1L)
                                if (sampleElapsed >= 280L) {
                                    val delta = (lastDisplayBytes - lastSpeedSampleBytes).coerceAtLeast(0L)
                                    if (delta > 0L) {
                                        val inst = (delta * 1000L) / sampleElapsed
                                        smoothedBps = if (smoothedBps == 0L) inst else (smoothedBps * 2 + inst) / 3
                                    }
                                    lastSpeedSampleBytes = lastDisplayBytes
                                    lastSpeedSampleMs = now
                                }
                                val rxSpeed = peerRxSpeedBps[fileId] ?: 0L
                                val totalElapsed = (now - startedAtMs).coerceAtLeast(1L)
                                val liveSpeed = when {
                                    rxSpeed > 0L && smoothedBps > 0L -> (rxSpeed + smoothedBps) / 2
                                    rxSpeed > 0L -> rxSpeed
                                    smoothedBps > 0L -> smoothedBps
                                    lastDisplayBytes > 0L -> (lastDisplayBytes * 1000L) / totalElapsed
                                    else -> 0L
                                }
                                if (lastDisplayBytes > 0L || liveSpeed > 0L) {
                                    listener.onFileProgress(fileId, "send", lastDisplayBytes, reportedTotal, liveSpeed)
                                }
                            }
                        }

                        var sent = 0L
                        for (chunk in chunkPipe) {
                            if (cancelledFileIds.contains(fileId)) {
                                producerJob.cancel()
                                break
                            }
                            val queueLimitBytes = if (current is OkHttpPeerTransport) 5_242_880L else 8_388_608L
                            while (relayPaused.get() || remoteFlowPaused.get() || current.queuedBytes() > queueLimitBytes) {
                                if (cancelledFileIds.contains(fileId)) break
                                delay(5)
                            }
                            if (cancelledFileIds.contains(fileId)) {
                                producerJob.cancel()
                                break
                            }
                            lastBinarySendMs = System.currentTimeMillis()
                            val ok = current.sendBinary(chunk.encrypted, 0, chunk.encrypted.size, inPlaceMaskAllowed = true)
                            if (!ok) throw IllegalStateException("Connection lost while sending")
                            sent += chunk.plainLen
                            sentBytesAtomic.set(sent)
                        }

                        if (cancelledFileIds.contains(fileId)) {
                            progressTickerJob.cancel()
                            producerJob.cancel()
                            pendingOutgoing.remove(fileId)
                            peerRxProgressBytes.remove(fileId)
                            peerRxSpeedBps.remove(fileId)
                            listener.onFileCancelled(fileId, "send")
                            continue
                        }

                        val shaHex = shaDeferred.await()
                        val ackDeferred = CompletableDeferred<Boolean>()
                        ackWaiters[fileId] = ackDeferred
                        sendPeerControl(current, JSONObject().apply {
                            put("type", "FILE_END")
                            put("fileId", fileId)
                            put("totalBytes", sent)
                            put("sha256", shaHex)
                        })
                        val acked = withTimeoutOrNull(60_000L) { ackDeferred.await() } ?: false
                        progressTickerJob.cancel()
                        ackWaiters.remove(fileId)
                        pendingOutgoing.remove(fileId)
                        peerRxProgressBytes.remove(fileId)
                        val finalRxSpeed = peerRxSpeedBps.remove(fileId) ?: smoothedBps
                        if (cancelledFileIds.contains(fileId)) {
                            listener.onFileCancelled(fileId, "send")
                        } else if (acked) {
                            if (sent > 0L) {
                                listener.onFileProgress(fileId, "send", sent, sent, finalRxSpeed)
                            }
                            listener.onFileCompleted(fileId, "send", job.meta.name, null)
                        } else {
                            listener.onFileFailed(fileId, "send", "Transfer acknowledgment timed out")
                        }
                    } catch (e: Exception) {
                        progressTickerJob?.cancel()
                        producerJob.cancel()
                        pendingOutgoing.remove(fileId)
                        peerRxProgressBytes.remove(fileId)
                        peerRxSpeedBps.remove(fileId)
                        if (cancelledFileIds.contains(fileId)) {
                            listener.onFileCancelled(fileId, "send")
                        } else {
                            listener.onFileFailed(fileId, "send", e.message ?: "Send failed")
                        }
                    }
                }
            }
        }
    }

    private fun failPendingWaiters() {
        sinkReadyWaiters.values.forEach { it.complete(false) }
        sinkReadyWaiters.clear()
        ackWaiters.values.forEach { it.complete(false) }
        ackWaiters.clear()
    }

    private fun sendPeerControl(transport: PeerTransport, payload: JSONObject) {
        val session = e2eeSession
        val outbound = if (session != null && session.isEstablished) {
            val (seq, ct) = session.encryptControlJson(payload.toString())
            JSONObject().apply {
                put("type", "E2EE_CTRL")
                put("seq", seq)
                put("ct", ct)
            }
        } else {
            payload
        }
        sendRawOrWrappedControl(transport, outbound)
    }

    private fun deriveHttpBaseUrl(wsUrl: String): String? {
        return try {
            val parsed = URI(wsUrl)
            val httpScheme = when (parsed.scheme?.lowercase()) {
                "wss", "https" -> "https"
                "ws", "http" -> "http"
                else -> return null
            }
            val authority = parsed.rawAuthority ?: return null
            "$httpScheme://$authority"
        } catch (_: Exception) {
            null
        }
    }

    private fun sendJson(transport: PeerTransport, obj: JSONObject) {
        transport.sendText(obj.toString())
    }

    private fun deviceMeta(): JSONObject {
        val deviceName = localNameProvider()?.trim().takeUnless { it.isNullOrEmpty() }
            ?: listOfNotNull(Build.MANUFACTURER, Build.MODEL)
                .joinToString(" ")
                .trim()
                .ifEmpty { "Android Device" }
        return JSONObject().apply {
            put("name", deviceName)
            put("os", "Android")
            put("browser", "FILE TRANSFER App")
        }
    }

    private class OkHttpPeerTransport(private val ws: WebSocket) : PeerTransport {
        // 512 KB per WSS frame (+ 28B FTE1 framing = ~512 KB, comfortably below Cloudflare's 1 MiB cap)
        // keeps 500+ km cellular pipelines full for maximum throughput.
        override val maxChunkBytes: Int
            get() = 524_288
        override val transportLabel: String
            get() = "Encrypted Cloud Relay"
        override fun sendText(text: String): Boolean = ws.send(text)
        override fun sendBinary(
            bytes: ByteArray,
            offset: Int,
            length: Int,
            inPlaceMaskAllowed: Boolean
        ): Boolean {
            return ws.send(bytes.toByteString(offset, length))
        }
        override fun queuedBytes(): Long = ws.queueSize()
        override fun close() {
            ws.close(1000, "Session closed")
        }
    }

    companion object {
        fun sanitizeSafeFileName(raw: String): String {
            val baseOnly = raw
                .replace('\\', '/')
                .substringAfterLast('/')
                .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\u0000]"), "_")
                .replace("..", "_")
                .trim()
                .trimStart('.')
                .take(180)
            return baseOnly.ifEmpty { "file_${System.currentTimeMillis()}.bin" }
        }

        fun normalizeMimeType(fileName: String, rawMime: String): String {
            return when {
                fileName.endsWith(".apk", ignoreCase = true) ->
                    "application/vnd.android.package-archive"
                rawMime.isBlank() -> "application/octet-stream"
                else -> rawMime
            }
        }

        fun normalizeWebSocketUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            return when {
                trimmed.startsWith("wss://", ignoreCase = true) -> trimmed
                trimmed.startsWith("ws://", ignoreCase = true) -> {
                    if (LanWebSocketClient.isPrivateWebSocketUrl(trimmed)) trimmed
                    else "wss://" + trimmed.removePrefix("ws://").removePrefix("WS://")
                }
                trimmed.startsWith("https://", ignoreCase = true) -> "wss://" + trimmed.substring(8)
                trimmed.startsWith("http://", ignoreCase = true) -> {
                    val afterProto = trimmed.substring(7)
                    val hostOnly = afterProto.substringBefore('/').substringBefore(':')
                    if (LanWebSocketClient.isPrivateLanHost(hostOnly)) "ws://$afterProto" else "wss://$afterProto"
                }
                else -> {
                    val hostOnly = trimmed.substringBefore('/').substringBefore(':')
                    if (LanWebSocketClient.isPrivateLanHost(hostOnly)) "ws://$trimmed" else "wss://$trimmed"
                }
            }
        }
    }
}
