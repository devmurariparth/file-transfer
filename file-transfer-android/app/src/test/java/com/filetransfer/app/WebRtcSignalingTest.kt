package com.filetransfer.app

import android.net.Uri
import com.filetransfer.app.data.AndroidFileBridge
import com.filetransfer.app.data.DownloadSink
import com.filetransfer.app.data.IceServerSpec
import com.filetransfer.app.data.IncomingBatchOffer
import com.filetransfer.app.data.LocalFileSpec
import com.filetransfer.app.data.PeerTransport
import com.filetransfer.app.data.RelayListener
import com.filetransfer.app.data.RelayTransferClient
import com.filetransfer.app.data.ServerlessRtcCodec
import com.filetransfer.app.data.ServerlessRtcSignalBundle
import com.filetransfer.app.data.TransferItemMetadata
import com.filetransfer.app.data.WebRtcBridge
import com.filetransfer.app.data.WebRtcBridgeCallbacks
import com.filetransfer.app.data.WebRtcPeerEngine
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class WebRtcSignalingTest {

    @Test
    fun parseIceServersHandlesStunTurnAndFallbackDefaults() {
        val raw = """
            {
              "iceServers": [
                { "urls": "stun:stun.l.google.com:19302" },
                {
                  "urls": ["turn:turn.example.com:3478?transport=udp", "turns:turn.example.com:5349"],
                  "username": "u_demo",
                  "credential": "p_secret"
                }
              ]
            }
        """.trimIndent()
        val parsed = WebRtcPeerEngine.parseIceServersFromApiJson(raw)
        assertEquals(2, parsed.size)
        assertEquals(listOf("stun:stun.l.google.com:19302"), parsed[0].urls)
        assertEquals(2, parsed[1].urls.size)
        assertEquals("u_demo", parsed[1].username)
        assertEquals("p_secret", parsed[1].credential)

        val fallback = WebRtcPeerEngine.parseIceServersFromApiJson("{broken")
        assertTrue("Expected default STUN servers on malformed JSON", fallback.isNotEmpty())
        assertTrue(fallback.first().urls.first().startsWith("stun:"))
    }

    @Test
    fun remoteWebRtcP2pNegotiatesSdpIceE2eeAndTransfersMultiChunkFile() {
        val executor = Executors.newSingleThreadExecutor()
        val signalingLog = CopyOnWriteArrayList<String>()

        val p2pReadyLatch = CountDownLatch(2)
        val e2eeLatch = CountDownLatch(2)
        val receiveCompletedLatch = CountDownLatch(1)
        val sendCompletedLatch = CountDownLatch(1)

        var senderRoute = ""
        var receiverRoute = ""
        var senderSafety = ""
        var receiverSafety = ""
        val receivedOut = ByteArrayOutputStream()
        val dcBinaryChunksCount = AtomicInteger(0)

        var senderCallbacks: WebRtcBridgeCallbacks? = null
        var receiverCallbacks: WebRtcBridgeCallbacks? = null
        lateinit var senderClient: RelayTransferClient
        lateinit var receiverClient: RelayTransferClient
        lateinit var senderSig: PeerTransport
        lateinit var receiverSig: PeerTransport

        senderSig = object : PeerTransport {
            override fun sendText(text: String): Boolean {
                val obj = JSONObject(text)
                signalingLog.add("S->sig:${obj.optString("type")}")
                executor.execute {
                    receiverClient.deliverSignalingTextForTest(receiverSig, text)
                }
                return true
            }

            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean = false
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        receiverSig = object : PeerTransport {
            override fun sendText(text: String): Boolean {
                val obj = JSONObject(text)
                signalingLog.add("R->sig:${obj.optString("type")}")
                executor.execute {
                    senderClient.deliverSignalingTextForTest(senderSig, text)
                }
                return true
            }

            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean = false
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        fun makeDataTransport(
            targetCallbacks: () -> WebRtcBridgeCallbacks?,
            countBinary: Boolean
        ): PeerTransport = object : PeerTransport {
            override val maxChunkBytes: Int = WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES
            override val usesRawControlJson: Boolean = true
            override val transportLabel: String = "WebRTC Direct P2P (STUN)"

            override fun sendText(text: String): Boolean {
                executor.execute { targetCallbacks()?.onControlMessage(text) }
                return true
            }

            override fun sendBinary(
                bytes: ByteArray,
                offset: Int,
                length: Int,
                inPlaceMaskAllowed: Boolean
            ): Boolean {
                if (countBinary) dcBinaryChunksCount.incrementAndGet()
                val copy = bytes.copyOfRange(offset, offset + length)
                executor.execute { targetCallbacks()?.onBinaryChunk(copy) }
                return true
            }

            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        fun makeBridge(isSenderSide: Boolean, cb: WebRtcBridgeCallbacks): WebRtcBridge {
            if (isSenderSide) senderCallbacks = cb else receiverCallbacks = cb
            return object : WebRtcBridge {
                private val connected = AtomicBoolean(false)

                override fun start(iceServers: List<IceServerSpec>, isInitiator: Boolean) {
                    assertTrue(iceServers.isNotEmpty())
                    if (isInitiator) {
                        executor.execute {
                            cb.onLocalOffer(JSONObject().put("type", "offer").put("sdp", "v=0-offer"))
                            cb.onLocalIceCandidate(
                                JSONObject()
                                    .put("candidate", "candidate:1 1 udp 2122260223 198.51.100.2 50000 typ srflx")
                                    .put("sdpMid", "0")
                                    .put("sdpMLineIndex", 0)
                            )
                        }
                    }
                }

                override fun handleRemoteOffer(sdpJson: JSONObject) {
                    executor.execute {
                        cb.onLocalAnswer(JSONObject().put("type", "answer").put("sdp", "v=0-answer"))
                    }
                }

                override fun handleRemoteAnswer(sdpJson: JSONObject) {
                    if (connected.compareAndSet(false, true)) {
                        executor.execute {
                            cb.onP2pConnected(
                                makeDataTransport({ receiverCallbacks }, countBinary = true),
                                WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES,
                                "WebRTC Direct P2P (STUN)"
                            )
                            receiverCallbacks?.onP2pConnected(
                                makeDataTransport({ senderCallbacks }, countBinary = false),
                                WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES,
                                "WebRTC Direct P2P (STUN)"
                            )
                        }
                    }
                }

                override fun handleRemoteIce(candidateJson: JSONObject) {}
                override fun negotiateMaxChunkBytes(remoteMaxChunkBytes: Int) {}
                override fun close() {}
            }
        }

        senderClient = RelayTransferClient(
            fileBridge = null,
            webRtcBridgeFactory = { cb -> makeBridge(true, cb) },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onTransportRouteChanged(mode: String, routeLabel: String) {
                    senderRoute = "$mode:$routeLabel"
                    if (mode == "p2p") p2pReadyLatch.countDown()
                }
                override fun onE2eeEstablished(safetyCode: String) {
                    senderSafety = safetyCode
                    e2eeLatch.countDown()
                }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {}
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {
                    if (direction == "send") sendCompletedLatch.countDown()
                }
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val bridge = object : AndroidFileBridge {
            override fun inspectFile(uri: Uri): TransferItemMetadata =
                TransferItemMetadata("tmp", "tmp.bin", 0L, "application/octet-stream")
            override fun openInputStream(uri: Uri): InputStream? = null
            override fun createDownloadSink(fileName: String, mimeType: String): DownloadSink {
                return object : DownloadSink {
                    override val savedUriString: String = "content://downloads/p2p/$fileName"
                    override fun write(bytes: ByteArray) {
                        receivedOut.write(bytes)
                    }
                    override fun finish() {}
                    override fun abort() {}
                }
            }
        }

        receiverClient = RelayTransferClient(
            fileBridge = bridge,
            webRtcBridgeFactory = { cb -> makeBridge(false, cb) },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onTransportRouteChanged(mode: String, routeLabel: String) {
                    receiverRoute = "$mode:$routeLabel"
                    if (mode == "p2p") p2pReadyLatch.countDown()
                }
                override fun onE2eeEstablished(safetyCode: String) {
                    receiverSafety = safetyCode
                    e2eeLatch.countDown()
                }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {
                    receiverClient.acceptOffer(offer.batchId)
                }
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {
                    if (direction == "receive") receiveCompletedLatch.countDown()
                }
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val tempFile = File.createTempFile("webrtc_p2p_test_", ".bin")
        try {
            val payload = ByteArray(520 * 1024) // > 2 x 224 KB WebRTC SCTP chunks
            Random(99).nextBytes(payload)
            tempFile.writeBytes(payload)

            senderClient.attachRemoteSignalingForTest(senderSig, null)
            receiverClient.attachRemoteSignalingForTest(receiverSig, null)

            // Trigger server-equivalent room-joined & peer-joined events
            senderClient.deliverSignalingTextForTest(
                senderSig,
                JSONObject().apply {
                    put("type", "peer-joined")
                    put("code", "904215")
                    put("isInitiator", true)
                    put("peerDevice", JSONObject().put("name", "Remote Pixel"))
                }.toString()
            )
            receiverClient.deliverSignalingTextForTest(
                receiverSig,
                JSONObject().apply {
                    put("type", "room-joined")
                    put("code", "904215")
                    put("isInitiator", false)
                    put("peerDevice", JSONObject().put("name", "Sender Phone"))
                }.toString()
            )

            assertTrue("Both peers should establish WebRTC DataChannels", p2pReadyLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Both peers should complete E2EE key agreement", e2eeLatch.await(5, TimeUnit.SECONDS))
            assertEquals("p2p:WebRTC Direct P2P (STUN)", senderRoute)
            assertEquals("p2p:WebRTC Direct P2P (STUN)", receiverRoute)
            assertTrue(senderSafety.isNotBlank())
            assertEquals("Safety keys must match over WebRTC P2P", senderSafety, receiverSafety)
            assertTrue(signalingLog.any { it.contains("rtc-offer") })
            assertTrue(signalingLog.any { it.contains("rtc-answer") })
            assertTrue(signalingLog.any { it.contains("ice-candidate") })

            senderClient.sendLocalFiles(
                listOf(LocalFileSpec(tempFile, "remote_sample.mp4", "video/mp4"))
            )

            assertTrue("Receive should finish over WebRTC P2P", receiveCompletedLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Send should finish over WebRTC P2P", sendCompletedLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Expected multi-chunk 224 KB DataChannel transfer (>= 3 chunks)", dcBinaryChunksCount.get() >= 3)
            assertArrayEquals(payload, receivedOut.toByteArray())
        } finally {
            senderClient.disconnect()
            receiverClient.disconnect()
            tempFile.delete()
            executor.shutdownNow()
        }
    }

    @Test
    fun p2pFailureAutomaticallyFallsBackToEncryptedRelayAndCompletesTransfer() {
        val executor = Executors.newSingleThreadExecutor()
        val relayReadyLatch = CountDownLatch(2)
        val e2eeLatch = CountDownLatch(2)
        val receiveCompletedLatch = CountDownLatch(1)

        var senderRouteMode = ""
        var receiverRouteMode = ""
        val receivedOut = ByteArrayOutputStream()

        lateinit var senderClient: RelayTransferClient
        lateinit var receiverClient: RelayTransferClient

        lateinit var senderSig: PeerTransport
        lateinit var receiverSig: PeerTransport

        senderSig = object : PeerTransport {
            override fun sendText(text: String): Boolean {
                executor.execute { receiverClient.deliverSignalingTextForTest(receiverSig, text) }
                return true
            }
            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean {
                val copy = bytes.copyOfRange(offset, offset + length)
                executor.execute { receiverClient.deliverSignalingBinaryForTest(receiverSig, copy) }
                return true
            }
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        receiverSig = object : PeerTransport {
            override fun sendText(text: String): Boolean {
                executor.execute { senderClient.deliverSignalingTextForTest(senderSig, text) }
                return true
            }
            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean {
                val copy = bytes.copyOfRange(offset, offset + length)
                executor.execute { senderClient.deliverSignalingBinaryForTest(senderSig, copy) }
                return true
            }
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        fun failingBridge(cb: WebRtcBridgeCallbacks): WebRtcBridge = object : WebRtcBridge {
            override fun start(iceServers: List<IceServerSpec>, isInitiator: Boolean) {
                executor.execute { cb.onP2pFailed("Symmetric CGNAT blocked UDP") }
            }
            override fun handleRemoteOffer(sdpJson: JSONObject) {}
            override fun handleRemoteAnswer(sdpJson: JSONObject) {}
            override fun handleRemoteIce(candidateJson: JSONObject) {}
            override fun negotiateMaxChunkBytes(remoteMaxChunkBytes: Int) {}
            override fun close() {}
        }

        senderClient = RelayTransferClient(
            fileBridge = null,
            webRtcBridgeFactory = { cb -> failingBridge(cb) },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onTransportRouteChanged(mode: String, routeLabel: String) {
                    senderRouteMode = mode
                    if (mode == "relay") relayReadyLatch.countDown()
                }
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {}
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {}
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val bridge = object : AndroidFileBridge {
            override fun inspectFile(uri: Uri): TransferItemMetadata =
                TransferItemMetadata("tmp", "tmp.bin", 0L, "application/octet-stream")
            override fun openInputStream(uri: Uri): InputStream? = null
            override fun createDownloadSink(fileName: String, mimeType: String): DownloadSink {
                return object : DownloadSink {
                    override val savedUriString: String = "content://downloads/relay/$fileName"
                    override fun write(bytes: ByteArray) {
                        receivedOut.write(bytes)
                    }
                    override fun finish() {}
                    override fun abort() {}
                }
            }
        }

        receiverClient = RelayTransferClient(
            fileBridge = bridge,
            webRtcBridgeFactory = { cb -> failingBridge(cb) },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onTransportRouteChanged(mode: String, routeLabel: String) {
                    receiverRouteMode = mode
                    if (mode == "relay") relayReadyLatch.countDown()
                }
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {
                    receiverClient.acceptOffer(offer.batchId)
                }
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {
                    if (direction == "receive") receiveCompletedLatch.countDown()
                }
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val tempFile = File.createTempFile("webrtc_fallback_test_", ".bin")
        try {
            val payload = ByteArray(180 * 1024)
            Random(42).nextBytes(payload)
            tempFile.writeBytes(payload)

            senderClient.attachRemoteSignalingForTest(senderSig, null)
            receiverClient.attachRemoteSignalingForTest(receiverSig, null)

            senderClient.deliverSignalingTextForTest(
                senderSig,
                JSONObject().apply {
                    put("type", "peer-joined")
                    put("code", "771234")
                    put("isInitiator", true)
                }.toString()
            )
            receiverClient.deliverSignalingTextForTest(
                receiverSig,
                JSONObject().apply {
                    put("type", "room-joined")
                    put("code", "771234")
                    put("isInitiator", false)
                }.toString()
            )

            assertTrue("Both peers should fall back to relay", relayReadyLatch.await(5, TimeUnit.SECONDS))
            assertTrue("E2EE should complete on fallback relay", e2eeLatch.await(5, TimeUnit.SECONDS))
            assertEquals("relay", senderRouteMode)
            assertEquals("relay", receiverRouteMode)

            senderClient.sendLocalFiles(
                listOf(LocalFileSpec(tempFile, "fallback_app.apk", "application/vnd.android.package-archive"))
            )

            assertTrue("File should complete over encrypted relay fallback", receiveCompletedLatch.await(5, TimeUnit.SECONDS))
            assertArrayEquals(payload, receivedOut.toByteArray())
        } finally {
            senderClient.disconnect()
            receiverClient.disconnect()
            tempFile.delete()
            executor.shutdownNow()
        }
    }

    @Test
    fun serverlessCodecRoundTripsCompactOfferAnswerFromWhatsAppAndDeepLinks() {
        val sampleSdp = """
            v=0
            o=- 123456789 2 IN IP4 127.0.0.1
            s=-
            t=0 0
            a=group:BUNDLE 0
            m=application 9 UDP/DTLS/SCTP webrtc-datachannel
            c=IN IP4 0.0.0.0
            a=ice-ufrag:abcd
            a=ice-pwd:supersecretpassword123456
            a=fingerprint:sha-256 AA:BB:CC:DD:EE:FF
            a=setup:actpass
            a=mid:0
            a=sctp-port:5000
        """.trimIndent()
        val offerBundle = ServerlessRtcSignalBundle(
            kind = "offer",
            code = "518492",
            senderName = "Parth Pixel 8",
            sdp = sampleSdp,
            candidates = listOf(
                JSONObject()
                    .put("sdpMid", "0")
                    .put("sdpMLineIndex", 0)
                    .put("candidate", "candidate:1 1 udp 2122260223 203.0.113.10 54321 typ srflx raddr 192.168.1.5 rport 54321")
            )
        )

        val (shareText, token, deepLink) = ServerlessRtcCodec.buildShareMessages(offerBundle)
        assertTrue(token.startsWith(ServerlessRtcCodec.PREFIX))
        assertTrue(deepLink.startsWith("filetransfer://pair?rtc="))
        assertTrue("Encoded serverless token should be compact (< 900 chars): ${token.length}", token.length < 900)

        val noisyWhatsAppCopy = "Aa file transfer mate link open karo!\n$shareText\nThanks!"
        val decodedFromMsg = ServerlessRtcCodec.decodeToken(noisyWhatsAppCopy)
        val decodedFromUri = ServerlessRtcCodec.decodeToken(deepLink)
        assertEquals(offerBundle.kind, decodedFromMsg?.kind)
        assertEquals("518492", decodedFromMsg?.code)
        assertEquals("Parth Pixel 8", decodedFromMsg?.senderName)
        assertEquals(sampleSdp, decodedFromMsg?.sdp)
        assertEquals(1, decodedFromMsg?.candidates?.size)
        assertEquals(decodedFromMsg?.sdp, decodedFromUri?.sdp)

        assertEquals(null, ServerlessRtcCodec.decodeToken("random text without token"))
    }

    @Test
    fun serverlessWhatsAppOfferAnswerFlowConnectsDirectlyWithZeroServerAndTransfersFile() {
        val executor = Executors.newSingleThreadExecutor()
        val offerReadyLatch = CountDownLatch(1)
        val answerReadyLatch = CountDownLatch(1)
        val p2pConnectedLatch = CountDownLatch(2)
        val e2eeLatch = CountDownLatch(2)
        val receiveCompletedLatch = CountDownLatch(1)

        var offerShareText = ""
        var answerShareText = ""
        var senderRoute = ""
        var receiverRoute = ""
        val receivedOut = ByteArrayOutputStream()

        var senderCallbacks: WebRtcBridgeCallbacks? = null
        var receiverCallbacks: WebRtcBridgeCallbacks? = null
        lateinit var senderClient: RelayTransferClient
        lateinit var receiverClient: RelayTransferClient

        fun makeDataTransport(targetCallbacks: () -> WebRtcBridgeCallbacks?): PeerTransport = object : PeerTransport {
            override val maxChunkBytes: Int = WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES
            override val usesRawControlJson: Boolean = true
            override val transportLabel: String = "WebRTC Direct P2P (STUN)"
            override fun sendText(text: String): Boolean {
                executor.execute { targetCallbacks()?.onControlMessage(text) }
                return true
            }
            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean {
                val copy = bytes.copyOfRange(offset, offset + length)
                executor.execute { targetCallbacks()?.onBinaryChunk(copy) }
                return true
            }
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        fun makeServerlessBridge(isSender: Boolean, cb: WebRtcBridgeCallbacks): WebRtcBridge {
            if (isSender) senderCallbacks = cb else receiverCallbacks = cb
            return object : WebRtcBridge {
                override fun start(iceServers: List<IceServerSpec>, isInitiator: Boolean) {}
                override fun handleRemoteOffer(sdpJson: JSONObject) {}
                override fun handleRemoteAnswer(sdpJson: JSONObject) {}
                override fun handleRemoteIce(candidateJson: JSONObject) {}
                override fun negotiateMaxChunkBytes(remoteMaxChunkBytes: Int) {}
                override fun close() {}

                override fun startServerlessOffer(iceServers: List<IceServerSpec>) {
                    assertTrue(iceServers.isNotEmpty())
                    executor.execute {
                        cb.onFullLocalSignalReady(
                            "offer",
                            JSONObject().put("type", "offer").put("sdp", "v=0-serverless-offer"),
                            listOf(
                                JSONObject()
                                    .put("candidate", "candidate:1 1 udp 2122260223 198.51.100.10 50001 typ srflx")
                                    .put("sdpMid", "0")
                                    .put("sdpMLineIndex", 0)
                            )
                        )
                    }
                }

                override fun acceptServerlessOffer(
                    iceServers: List<IceServerSpec>,
                    remoteSdpJson: JSONObject,
                    remoteCandidates: List<JSONObject>
                ) {
                    assertEquals("v=0-serverless-offer", remoteSdpJson.optString("sdp"))
                    assertEquals(1, remoteCandidates.size)
                    executor.execute {
                        cb.onFullLocalSignalReady(
                            "answer",
                            JSONObject().put("type", "answer").put("sdp", "v=0-serverless-answer"),
                            listOf(
                                JSONObject()
                                    .put("candidate", "candidate:2 1 udp 2122260223 203.0.113.20 50002 typ srflx")
                                    .put("sdpMid", "0")
                                    .put("sdpMLineIndex", 0)
                            )
                        )
                    }
                }

                override fun applyServerlessAnswer(remoteSdpJson: JSONObject, remoteCandidates: List<JSONObject>) {
                    assertEquals("v=0-serverless-answer", remoteSdpJson.optString("sdp"))
                    assertEquals(1, remoteCandidates.size)
                    executor.execute {
                        senderCallbacks?.onP2pConnected(
                            makeDataTransport { receiverCallbacks },
                            WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES,
                            "WebRTC Direct P2P (STUN)"
                        )
                        receiverCallbacks?.onP2pConnected(
                            makeDataTransport { senderCallbacks },
                            WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES,
                            "WebRTC Direct P2P (STUN)"
                        )
                    }
                }
            }
        }

        senderClient = RelayTransferClient(
            fileBridge = null,
            webRtcBridgeFactory = { cb -> makeServerlessBridge(true, cb) },
            localNameProvider = { "Sender Gujarat" },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onTransportRouteChanged(mode: String, routeLabel: String) {
                    senderRoute = "$mode:$routeLabel"
                    if (mode == "p2p") p2pConnectedLatch.countDown()
                }
                override fun onServerlessSignalReady(kind: String, code: String, shareText: String, token: String, deepLink: String) {
                    if (kind == "offer") {
                        offerShareText = shareText
                        offerReadyLatch.countDown()
                    }
                }
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {}
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {}
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val bridge = object : AndroidFileBridge {
            override fun inspectFile(uri: Uri): TransferItemMetadata =
                TransferItemMetadata("tmp", "tmp.bin", 0L, "application/octet-stream")
            override fun openInputStream(uri: Uri): InputStream? = null
            override fun createDownloadSink(fileName: String, mimeType: String): DownloadSink {
                return object : DownloadSink {
                    override val savedUriString: String = "content://downloads/serverless/$fileName"
                    override fun write(bytes: ByteArray) { receivedOut.write(bytes) }
                    override fun finish() {}
                    override fun abort() {}
                }
            }
        }

        receiverClient = RelayTransferClient(
            fileBridge = bridge,
            webRtcBridgeFactory = { cb -> makeServerlessBridge(false, cb) },
            localNameProvider = { "Receiver Surat" },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onTransportRouteChanged(mode: String, routeLabel: String) {
                    receiverRoute = "$mode:$routeLabel"
                    if (mode == "p2p") p2pConnectedLatch.countDown()
                }
                override fun onServerlessSignalReady(kind: String, code: String, shareText: String, token: String, deepLink: String) {
                    if (kind == "answer") {
                        answerShareText = shareText
                        answerReadyLatch.countDown()
                    }
                }
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {
                    receiverClient.acceptOffer(offer.batchId)
                }
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {
                    if (direction == "receive") receiveCompletedLatch.countDown()
                }
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val tempFile = File.createTempFile("serverless_p2p_", ".bin")
        try {
            val payload = ByteArray(280 * 1024)
            Random(2026).nextBytes(payload)
            tempFile.writeBytes(payload)

            senderClient.startServerlessWebRtcOffer("518492")
            assertTrue("Offer should become ready", offerReadyLatch.await(5, TimeUnit.SECONDS))

            val parsedOffer = ServerlessRtcCodec.decodeToken(offerShareText)
            assertEquals("offer", parsedOffer?.kind)
            receiverClient.acceptServerlessWebRtcOffer(parsedOffer!!)
            assertTrue("Answer should become ready", answerReadyLatch.await(5, TimeUnit.SECONDS))

            val parsedAnswer = ServerlessRtcCodec.decodeToken(answerShareText)
            assertEquals("answer", parsedAnswer?.kind)
            assertTrue(senderClient.applyServerlessWebRtcAnswer(parsedAnswer!!))

            assertTrue("Both peers must connect direct P2P with zero server", p2pConnectedLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Both peers must complete E2EE handshake", e2eeLatch.await(5, TimeUnit.SECONDS))
            assertEquals("p2p:WebRTC Direct P2P (STUN)", senderRoute)
            assertEquals("p2p:WebRTC Direct P2P (STUN)", receiverRoute)

            senderClient.sendLocalFiles(
                listOf(LocalFileSpec(tempFile, "surat_to_ahd.mp4", "video/mp4"))
            )
            assertTrue("File transfer must succeed over zero-server P2P", receiveCompletedLatch.await(5, TimeUnit.SECONDS))
            assertArrayEquals(payload, receivedOut.toByteArray())
        } finally {
            senderClient.disconnect()
            receiverClient.disconnect()
            tempFile.delete()
            executor.shutdownNow()
        }
    }

    @Test
    fun webrtcInitFailureFallsBackToEncryptedCloudRelayWithoutCrashing() {
        val executor = Executors.newSingleThreadExecutor()
        val e2eeLatch = CountDownLatch(2)
        val relayModeLatch = CountDownLatch(2)
        val receiveCompletedLatch = CountDownLatch(1)
        val receivedOut = ByteArrayOutputStream()

        lateinit var senderClient: RelayTransferClient
        lateinit var receiverClient: RelayTransferClient
        lateinit var senderSig: PeerTransport
        lateinit var receiverSig: PeerTransport

        senderSig = object : PeerTransport {
            override val maxChunkBytes: Int = 262_144
            override fun sendText(text: String): Boolean {
                executor.execute { receiverClient.deliverSignalingTextForTest(receiverSig, text) }
                return true
            }
            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean {
                val copy = bytes.copyOfRange(offset, offset + length)
                executor.execute { receiverClient.deliverSignalingBinaryForTest(receiverSig, copy) }
                return true
            }
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        receiverSig = object : PeerTransport {
            override val maxChunkBytes: Int = 262_144
            override fun sendText(text: String): Boolean {
                executor.execute { senderClient.deliverSignalingTextForTest(senderSig, text) }
                return true
            }
            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean {
                val copy = bytes.copyOfRange(offset, offset + length)
                executor.execute { senderClient.deliverSignalingBinaryForTest(senderSig, copy) }
                return true
            }
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        fun failingWebRtcBridge(): WebRtcBridge = object : WebRtcBridge {
            override fun start(iceServers: List<IceServerSpec>, isInitiator: Boolean) {
                throw UnsatisfiedLinkError("Simulated stripped ABI load error")
            }
            override fun handleRemoteOffer(sdpJson: JSONObject) {}
            override fun handleRemoteAnswer(sdpJson: JSONObject) {}
            override fun handleRemoteIce(candidateJson: JSONObject) {}
            override fun negotiateMaxChunkBytes(remoteMaxChunkBytes: Int) {}
            override fun close() {}
        }

        senderClient = RelayTransferClient(
            fileBridge = null,
            webRtcBridgeFactory = { _ -> failingWebRtcBridge() },
            localNameProvider = { "Sender 500km" },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onTransportRouteChanged(mode: String, routeLabel: String) {
                    if (mode == "relay") relayModeLatch.countDown()
                }
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {}
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {}
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val bridge = object : AndroidFileBridge {
            override fun inspectFile(uri: Uri): TransferItemMetadata =
                TransferItemMetadata("tmp", "tmp.bin", 0L, "application/octet-stream")
            override fun openInputStream(uri: Uri): InputStream? = null
            override fun createDownloadSink(fileName: String, mimeType: String): DownloadSink {
                return object : DownloadSink {
                    override val savedUriString: String = "content://downloads/relay/$fileName"
                    override fun write(bytes: ByteArray) { receivedOut.write(bytes) }
                    override fun finish() {}
                    override fun abort() {}
                }
            }
        }

        receiverClient = RelayTransferClient(
            fileBridge = bridge,
            webRtcBridgeFactory = { _ -> failingWebRtcBridge() },
            localNameProvider = { "Receiver 500km" },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onTransportRouteChanged(mode: String, routeLabel: String) {
                    if (mode == "relay") relayModeLatch.countDown()
                }
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {
                    receiverClient.acceptOffer(offer.batchId)
                }
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {
                    if (direction == "receive") receiveCompletedLatch.countDown()
                }
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val tempFile = File.createTempFile("relay_failover_", ".bin")
        try {
            val payload = ByteArray(600 * 1024)
            Random(9001).nextBytes(payload)
            tempFile.writeBytes(payload)

            senderClient.attachRemoteSignalingForTest(senderSig, "https://file-transfer-webrtc.devmurariparth410.workers.dev")
            receiverClient.attachRemoteSignalingForTest(receiverSig, "https://file-transfer-webrtc.devmurariparth410.workers.dev")

            senderClient.deliverSignalingTextForTest(
                senderSig,
                """{"type":"peer-joined","code":"774120","isInitiator":true,"peerDevice":{"name":"Receiver 500km"}}"""
            )
            receiverClient.deliverSignalingTextForTest(
                receiverSig,
                """{"type":"room-joined","code":"774120","isInitiator":false,"peerDevice":{"name":"Sender 500km"}}"""
            )

            assertTrue("Both sides must fail over to encrypted relay cleanly", relayModeLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Both sides must establish E2EE over relay", e2eeLatch.await(5, TimeUnit.SECONDS))

            senderClient.sendLocalFiles(listOf(LocalFileSpec(tempFile, "remote_500km.zip", "application/zip")))
            assertTrue("Multi-chunk E2EE file transfer must finish cleanly via relay", receiveCompletedLatch.await(5, TimeUnit.SECONDS))
            assertArrayEquals(payload, receivedOut.toByteArray())
        } finally {
            senderClient.disconnect()
            receiverClient.disconnect()
            tempFile.delete()
            executor.shutdownNow()
        }
    }

    @Test
    fun splitBrainP2pToRelayConvergesWhenPeerSwitchesBeforeE2eeCompletes() {
        val executor = Executors.newSingleThreadExecutor()
        val e2eeLatch = CountDownLatch(2)
        val relayModeLatch = CountDownLatch(2)
        val receiveCompletedLatch = CountDownLatch(1)
        val receivedOut = ByteArrayOutputStream()

        lateinit var senderClient: RelayTransferClient
        lateinit var receiverClient: RelayTransferClient
        lateinit var senderSig: PeerTransport
        lateinit var receiverSig: PeerTransport

        senderSig = object : PeerTransport {
            override val maxChunkBytes: Int = 262_144
            override fun sendText(text: String): Boolean {
                executor.execute { receiverClient.deliverSignalingTextForTest(receiverSig, text) }
                return true
            }
            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean {
                val copy = bytes.copyOfRange(offset, offset + length)
                executor.execute { receiverClient.deliverSignalingBinaryForTest(receiverSig, copy) }
                return true
            }
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        receiverSig = object : PeerTransport {
            override val maxChunkBytes: Int = 262_144
            override fun sendText(text: String): Boolean {
                executor.execute { senderClient.deliverSignalingTextForTest(senderSig, text) }
                return true
            }
            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean {
                val copy = bytes.copyOfRange(offset, offset + length)
                executor.execute { senderClient.deliverSignalingBinaryForTest(senderSig, copy) }
                return true
            }
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        val deadP2pTransport = object : PeerTransport {
            override val maxChunkBytes: Int = 131_072
            override val usesRawControlJson: Boolean = true
            override fun sendText(text: String): Boolean = true // blackholed before E2EE establishes
            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean = true
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        senderClient = RelayTransferClient(
            fileBridge = null,
            webRtcBridgeFactory = { cb ->
                object : WebRtcBridge {
                    override fun start(iceServers: List<IceServerSpec>, isInitiator: Boolean) {
                        executor.execute {
                            Thread.sleep(60)
                            cb.onP2pFailed("Simulated CGNAT ICE timeout")
                        }
                    }
                    override fun handleRemoteOffer(sdpJson: JSONObject) {}
                    override fun handleRemoteAnswer(sdpJson: JSONObject) {}
                    override fun handleRemoteIce(candidateJson: JSONObject) {}
                    override fun negotiateMaxChunkBytes(remoteMaxChunkBytes: Int) {}
                    override fun close() {}
                }
            },
            localNameProvider = { "Sender Split" },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onTransportRouteChanged(mode: String, routeLabel: String) {
                    if (mode == "relay") relayModeLatch.countDown()
                }
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {}
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {}
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val bridge = object : AndroidFileBridge {
            override fun inspectFile(uri: Uri): TransferItemMetadata =
                TransferItemMetadata("tmp", "tmp.bin", 0L, "application/octet-stream")
            override fun openInputStream(uri: Uri): InputStream? = null
            override fun createDownloadSink(fileName: String, mimeType: String): DownloadSink {
                return object : DownloadSink {
                    override val savedUriString: String = "content://downloads/relay/$fileName"
                    override fun write(bytes: ByteArray) { receivedOut.write(bytes) }
                    override fun finish() {}
                    override fun abort() {}
                }
            }
        }

        receiverClient = RelayTransferClient(
            fileBridge = bridge,
            webRtcBridgeFactory = { cb ->
                object : WebRtcBridge {
                    override fun start(iceServers: List<IceServerSpec>, isInitiator: Boolean) {
                        // Receiver enters "p2p" slightly BEFORE sender fails over to "relay"
                        executor.execute {
                            cb.onP2pConnected(deadP2pTransport, 131_072, "WebRTC Direct P2P")
                        }
                    }
                    override fun handleRemoteOffer(sdpJson: JSONObject) {}
                    override fun handleRemoteAnswer(sdpJson: JSONObject) {}
                    override fun handleRemoteIce(candidateJson: JSONObject) {}
                    override fun negotiateMaxChunkBytes(remoteMaxChunkBytes: Int) {}
                    override fun close() {}
                }
            },
            localNameProvider = { "Receiver Split" },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onTransportRouteChanged(mode: String, routeLabel: String) {
                    if (mode == "relay") relayModeLatch.countDown()
                }
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {
                    receiverClient.acceptOffer(offer.batchId)
                }
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {
                    if (direction == "receive") receiveCompletedLatch.countDown()
                }
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val tempFile = File.createTempFile("split_brain_", ".bin")
        try {
            val payload = ByteArray(260 * 1024)
            Random(4242).nextBytes(payload)
            tempFile.writeBytes(payload)

            senderClient.attachRemoteSignalingForTest(senderSig, "https://file-transfer-webrtc.devmurariparth410.workers.dev")
            receiverClient.attachRemoteSignalingForTest(receiverSig, "https://file-transfer-webrtc.devmurariparth410.workers.dev")

            senderClient.deliverSignalingTextForTest(
                senderSig,
                """{"type":"peer-joined","code":"885511","isInitiator":true,"peerDevice":{"name":"Receiver Split"}}"""
            )
            receiverClient.deliverSignalingTextForTest(
                receiverSig,
                """{"type":"room-joined","code":"885511","isInitiator":false,"peerDevice":{"name":"Sender Split"}}"""
            )

            assertTrue("Both peers must converge onto Encrypted Cloud Relay", relayModeLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Both peers must complete E2EE handshake after converging", e2eeLatch.await(5, TimeUnit.SECONDS))

            senderClient.sendLocalFiles(listOf(LocalFileSpec(tempFile, "split_recovered.mp4", "video/mp4")))
            assertTrue("File transfer must succeed after split-brain convergence", receiveCompletedLatch.await(5, TimeUnit.SECONDS))
            assertArrayEquals(payload, receivedOut.toByteArray())
        } finally {
            senderClient.disconnect()
            receiverClient.disconnect()
            tempFile.delete()
            executor.shutdownNow()
        }
    }

    @Test
    fun highThroughputRelaySyncsRealTimeProgressAndReportsSpeed() {
        val executor = Executors.newSingleThreadExecutor()
        val e2eeLatch = CountDownLatch(2)
        val receiveCompletedLatch = CountDownLatch(1)
        val sendCompletedLatch = CountDownLatch(1)
        val receivedOut = ByteArrayOutputStream()
        val senderProgressUpdates = CopyOnWriteArrayList<Pair<Long, Long>>()
        val receiverProgressUpdates = CopyOnWriteArrayList<Pair<Long, Long>>()

        lateinit var senderClient: RelayTransferClient
        lateinit var receiverClient: RelayTransferClient
        lateinit var senderSig: PeerTransport
        lateinit var receiverSig: PeerTransport

        senderSig = object : PeerTransport {
            override val maxChunkBytes: Int = 524_288
            override fun sendText(text: String): Boolean {
                executor.execute { receiverClient.deliverSignalingTextForTest(receiverSig, text) }
                return true
            }
            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean {
                val copy = bytes.copyOfRange(offset, offset + length)
                executor.execute {
                    Thread.sleep(25) // Simulate 500+ km RTT so progress & speed ticks run cleanly
                    receiverClient.deliverSignalingBinaryForTest(receiverSig, copy)
                }
                return true
            }
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        receiverSig = object : PeerTransport {
            override val maxChunkBytes: Int = 524_288
            override fun sendText(text: String): Boolean {
                executor.execute { senderClient.deliverSignalingTextForTest(senderSig, text) }
                return true
            }
            override fun sendBinary(bytes: ByteArray, offset: Int, length: Int, inPlaceMaskAllowed: Boolean): Boolean {
                val copy = bytes.copyOfRange(offset, offset + length)
                executor.execute { senderClient.deliverSignalingBinaryForTest(senderSig, copy) }
                return true
            }
            override fun queuedBytes(): Long = 0L
            override fun close() {}
        }

        senderClient = RelayTransferClient(
            fileBridge = null,
            webRtcBridgeFactory = { cb ->
                object : WebRtcBridge {
                    override fun start(iceServers: List<IceServerSpec>, isInitiator: Boolean) {
                        executor.execute { cb.onP2pFailed("force relay") }
                    }
                    override fun handleRemoteOffer(sdpJson: JSONObject) {}
                    override fun handleRemoteAnswer(sdpJson: JSONObject) {}
                    override fun handleRemoteIce(candidateJson: JSONObject) {}
                    override fun negotiateMaxChunkBytes(remoteMaxChunkBytes: Int) {}
                    override fun close() {}
                }
            },
            localNameProvider = { "Sender Sync" },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {}
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {
                    senderProgressUpdates.add(bytesTransferred to speedBytesPerSec)
                }
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {
                    if (direction == "send") sendCompletedLatch.countDown()
                }
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val bridge = object : AndroidFileBridge {
            override fun inspectFile(uri: Uri): TransferItemMetadata =
                TransferItemMetadata("tmp", "tmp.bin", 0L, "application/octet-stream")
            override fun openInputStream(uri: Uri): InputStream? = null
            override fun createDownloadSink(fileName: String, mimeType: String): DownloadSink {
                return object : DownloadSink {
                    override val savedUriString: String = "content://downloads/relay/$fileName"
                    override fun write(bytes: ByteArray) { receivedOut.write(bytes) }
                    override fun finish() {}
                    override fun abort() {}
                }
            }
        }

        receiverClient = RelayTransferClient(
            fileBridge = bridge,
            webRtcBridgeFactory = { cb ->
                object : WebRtcBridge {
                    override fun start(iceServers: List<IceServerSpec>, isInitiator: Boolean) {}
                    override fun handleRemoteOffer(sdpJson: JSONObject) {}
                    override fun handleRemoteAnswer(sdpJson: JSONObject) {}
                    override fun handleRemoteIce(candidateJson: JSONObject) {}
                    override fun negotiateMaxChunkBytes(remoteMaxChunkBytes: Int) {}
                    override fun close() {}
                }
            },
            localNameProvider = { "Receiver Sync" },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {
                    receiverClient.acceptOffer(offer.batchId)
                }
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {
                    receiverProgressUpdates.add(bytesTransferred to speedBytesPerSec)
                }
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {
                    if (direction == "receive") receiveCompletedLatch.countDown()
                }
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val tempFile = File.createTempFile("sync_speed_", ".bin")
        try {
            val payload = ByteArray(2 * 1024 * 1024) // 2 MB = multiple 512 KB chunks
            Random(7777).nextBytes(payload)
            tempFile.writeBytes(payload)

            senderClient.attachRemoteSignalingForTest(senderSig, "https://file-transfer-webrtc.devmurariparth410.workers.dev")
            receiverClient.attachRemoteSignalingForTest(receiverSig, "https://file-transfer-webrtc.devmurariparth410.workers.dev")

            senderClient.deliverSignalingTextForTest(
                senderSig,
                """{"type":"peer-joined","code":"991122","isInitiator":true,"peerDevice":{"name":"Receiver Sync"}}"""
            )
            receiverClient.deliverSignalingTextForTest(
                receiverSig,
                """{"type":"room-joined","code":"991122","isInitiator":false,"peerDevice":{"name":"Sender Sync"}}"""
            )

            assertTrue(e2eeLatch.await(5, TimeUnit.SECONDS))
            senderClient.sendLocalFiles(listOf(LocalFileSpec(tempFile, "fast_500km_video.mp4", "video/mp4")))
            assertTrue("Receiver must complete transfer", receiveCompletedLatch.await(8, TimeUnit.SECONDS))
            assertTrue("Sender must complete after ACK", sendCompletedLatch.await(8, TimeUnit.SECONDS))
            assertArrayEquals(payload, receivedOut.toByteArray())
            assertTrue("Sender must receive real-time speed updates > 0", senderProgressUpdates.any { it.second > 0L })
            assertTrue("Receiver must emit real-time speed updates > 0", receiverProgressUpdates.any { it.second > 0L })
            assertEquals(payload.size.toLong(), senderProgressUpdates.last().first)
        } finally {
            senderClient.disconnect()
            receiverClient.disconnect()
            tempFile.delete()
            executor.shutdownNow()
        }
    }

    @Test
    fun cloudflareTurnIceConfigParsesCleanlyAndP2pChunkBudgetFitsSctp() {
        assertEquals(229_376, WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES)
        // Even with 28-byte FTE1 encryption overhead, 224 KB fits safely inside 256 KB SCTP limit
        assertTrue(WebRtcPeerEngine.P2P_DEFAULT_CHUNK_BYTES + 28 < 262_144)

        val apiJson = """
            {
              "turnEnabled": true,
              "iceServers": [
                {
                  "urls": [
                    "turn:turn.cloudflare.com:3478?transport=udp",
                    "turns:turn.cloudflare.com:443?transport=tcp"
                  ],
                  "username": "cf-turn-user",
                  "credential": "cf-turn-pass"
                },
                {
                  "urls": "stun:stun.cloudflare.com:3478"
                }
              ]
            }
        """.trimIndent()
        val parsed = WebRtcPeerEngine.parseIceServersFromApiJson(apiJson)
        assertEquals(2, parsed.size)
        assertEquals("cf-turn-user", parsed[0].username)
        assertEquals("cf-turn-pass", parsed[0].credential)
        assertEquals(2, parsed[0].urls.size)
        assertEquals(listOf("stun:stun.cloudflare.com:3478"), parsed[1].urls)
    }
}
