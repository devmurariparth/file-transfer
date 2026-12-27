package com.filetransfer.app

import android.net.Uri
import com.filetransfer.app.data.AndroidFileBridge
import com.filetransfer.app.data.DownloadSink
import com.filetransfer.app.data.IncomingBatchOffer
import com.filetransfer.app.data.LocalFileSpec
import com.filetransfer.app.data.LocalRelayServer
import com.filetransfer.app.data.RelayListener
import com.filetransfer.app.data.RelayTransferClient
import com.filetransfer.app.data.TransferItemMetadata
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LocalRelayServerTest {

    @Test
    fun wrongCodeReturnsRoomErrorWithoutDroppingHost() {
        val errorLatch = CountDownLatch(1)
        var receivedError = ""
        var unexpectedJoin = false

        val server = LocalRelayServer(
            expectedCode = "482915",
            onClientJoined = { _, _ -> unexpectedJoin = true },
            onClientText = {},
            onClientBinary = {},
            onClientClosed = {}
        )
        val port = server.start()
        val guest = RelayTransferClient(
            fileBridge = null,
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onRoomError(message: String) {
                    receivedError = message
                    errorLatch.countDown()
                }
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {}
                override fun onFileProgress(
                    fileId: String,
                    direction: String,
                    bytesTransferred: Long,
                    totalBytes: Long,
                    speedBytesPerSec: Long
                ) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {}
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        try {
            guest.connectAndJoinRoom("http://127.0.0.1:$port", "111111")
            assertTrue("Expected room-error for mismatched code", errorLatch.await(5, TimeUnit.SECONDS))
            assertTrue(receivedError.contains("does not match"))
            assertEquals(false, unexpectedJoin)
        } finally {
            guest.disconnect()
            server.stop()
        }
    }

    @Test
    fun wrongCodeRateLimitsAfterFiveAttempts() {
        val rateLimitedLatch = CountDownLatch(1)
        var lastErr = ""

        val server = LocalRelayServer(
            expectedCode = "482915",
            onClientJoined = { _, _ -> },
            onClientText = {},
            onClientBinary = {},
            onClientClosed = {}
        )
        val port = server.start()
        var attemptLatch = CountDownLatch(1)
        val attacker = RelayTransferClient(
            fileBridge = null,
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onRoomError(message: String) {
                    lastErr = message
                    attemptLatch.countDown()
                    if (message.contains("Too many wrong codes")) {
                        rateLimitedLatch.countDown()
                    }
                }
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {}
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {}
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        try {
            repeat(6) {
                attemptLatch = CountDownLatch(1)
                attacker.connectAndJoinRoom("http://127.0.0.1:$port", "00000$it")
                assertTrue("Expected server room-error response on attempt #$it", attemptLatch.await(5, TimeUnit.SECONDS))
            }
            assertTrue("Expected brute-force lockout after 5 failures, got '$lastErr'", rateLimitedLatch.await(5, TimeUnit.SECONDS))
        } finally {
            attacker.disconnect()
            server.stop()
        }
    }

    @Test
    fun preQueuedApkStreamsByteForByteOverLocalRelayServer() {
        val sourceBytes = ByteArray(1_200_000 + 321).also { Random(42L).nextBytes(it) }
        val tempFile = File.createTempFile("sample_app_", ".apk").apply {
            writeBytes(sourceBytes)
            deleteOnExit()
        }

        val hostConnected = CountDownLatch(1)
        val guestConnected = CountDownLatch(1)
        val e2eeLocked = CountDownLatch(2)
        var hostSafety = ""
        var guestSafety = ""
        val transferCompleted = CountDownLatch(2) // 1 send + 1 receive
        val receivedOut = ByteArrayOutputStream()
        var savedUriSeen: String? = null
        var receivedFileName = ""

        lateinit var hostClient: RelayTransferClient
        lateinit var guestClient: RelayTransferClient

        val server = LocalRelayServer(
            expectedCode = "905123",
            onClientJoined = { peerName, transport ->
                hostClient.attachHostedPeer("905123", peerName, transport)
            },
            onClientText = { hostClient.handleHostedText(it) },
            onClientBinary = { hostClient.handleHostedBinary(it) },
            onClientClosed = { hostClient.handleHostedPeerClosed() }
        )

        hostClient = RelayTransferClient(
            fileBridge = null,
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) { hostConnected.countDown() }
                override fun onE2eeEstablished(safetyCode: String) {
                    hostSafety = safetyCode
                    e2eeLocked.countDown()
                }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {}
                override fun onFileProgress(
                    fileId: String,
                    direction: String,
                    bytesTransferred: Long,
                    totalBytes: Long,
                    speedBytesPerSec: Long
                ) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {
                    if (direction == "send") transferCompleted.countDown()
                }
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        guestClient = RelayTransferClient(
            fileBridge = object : AndroidFileBridge {
                override fun inspectFile(uri: Uri): TransferItemMetadata =
                    TransferItemMetadata("unused", "unused", 0L, "application/octet-stream")
                override fun openInputStream(uri: Uri): InputStream? = null
                override fun createDownloadSink(fileName: String, mimeType: String): DownloadSink {
                    assertEquals("application/vnd.android.package-archive", mimeType)
                    return object : DownloadSink {
                        override val savedUriString: String = "content://downloads/test/$fileName"
                        override fun write(bytes: ByteArray) = receivedOut.write(bytes)
                        override fun finish() {}
                        override fun abort() {}
                    }
                }
            },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) { guestConnected.countDown() }
                override fun onE2eeEstablished(safetyCode: String) {
                    guestSafety = safetyCode
                    e2eeLocked.countDown()
                }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {
                    guestClient.acceptOffer(offer.batchId)
                }
                override fun onFileProgress(
                    fileId: String,
                    direction: String,
                    bytesTransferred: Long,
                    totalBytes: Long,
                    speedBytesPerSec: Long
                ) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {
                    if (direction == "receive") {
                        receivedFileName = fileName
                        savedUriSeen = savedUriString
                        transferCompleted.countDown()
                    }
                }
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val port = server.start()
        try {
            // Queue APK before receiver connects, matching picking files/apps before pairing
            val queued = hostClient.sendLocalFiles(
                listOf(LocalFileSpec(file = tempFile, displayName = "TestApp_v1.0.apk"))
            )
            assertEquals(1, queued.size)

            guestClient.connectAndJoinRoom("http://127.0.0.1:$port", "905123")
            assertTrue("Host failed to observe join", hostConnected.await(5, TimeUnit.SECONDS))
            assertTrue("Guest failed to connect", guestConnected.await(5, TimeUnit.SECONDS))
            assertTrue("E2EE key agreement did not complete", e2eeLocked.await(5, TimeUnit.SECONDS))
            assertEquals("E2EE safety code must match on both peers", hostSafety, guestSafety)
            assertTrue("File transfer did not finish in time", transferCompleted.await(15, TimeUnit.SECONDS))

            assertEquals("TestApp_v1.0.apk", receivedFileName)
            assertEquals("content://downloads/test/TestApp_v1.0.apk", savedUriSeen)
            assertArrayEquals(sourceBytes, receivedOut.toByteArray())
        } finally {
            guestClient.disconnect()
            hostClient.disconnect()
            server.stop()
            tempFile.delete()
        }
    }

    @Test
    fun cancellingOneFileInBatchCompletesRemainingFilesWithoutDroppingConnection() {
        val file1 = File.createTempFile("cancel_first", ".bin")
        val file2 = File.createTempFile("keep_second", ".bin")
        val bytes1 = ByteArray(1_600_000) { 0x11 }
        val bytes2 = ByteArray(750_000)
        Random(99).nextBytes(bytes2)
        file1.writeBytes(bytes1)
        file2.writeBytes(bytes2)

        val e2eeLatch = CountDownLatch(2)
        val cancelledLatch = CountDownLatch(1)
        val secondCompletedLatch = CountDownLatch(1)
        val recvOut1 = ByteArrayOutputStream()
        val recvOut2 = ByteArrayOutputStream()
        var abortedFirst = false
        var secondName = ""

        lateinit var hostClient: RelayTransferClient
        lateinit var guestClient: RelayTransferClient

        val server = LocalRelayServer(
            expectedCode = "774411",
            onClientJoined = { peerName, transport ->
                hostClient.attachHostedPeer("774411", peerName, transport)
            },
            onClientText = { hostClient.handleHostedText(it) },
            onClientBinary = { hostClient.handleHostedBinary(it) },
            onClientClosed = { hostClient.handleHostedPeerClosed() }
        )

        hostClient = RelayTransferClient(
            fileBridge = null,
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {}
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {}
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
                override fun onFileCancelled(fileId: String, direction: String) {
                    cancelledLatch.countDown()
                }
            }
        )

        guestClient = RelayTransferClient(
            fileBridge = object : AndroidFileBridge {
                override fun inspectFile(uri: Uri) = TransferItemMetadata("id", "f", 0L, "application/octet-stream")
                override fun openInputStream(uri: Uri): InputStream? = null
                override fun createDownloadSink(fileName: String, mimeType: String): DownloadSink {
                    val isFirst = fileName == "FirstCancel.bin"
                    val out = if (isFirst) recvOut1 else recvOut2
                    return object : DownloadSink {
                        override val savedUriString = "content://downloads/$fileName"
                        override fun write(bytes: ByteArray) = out.write(bytes)
                        override fun finish() {}
                        override fun abort() {
                            if (isFirst) abortedFirst = true
                        }
                    }
                }
            },
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {}
                override fun onPeerConnected(code: String, peerName: String) {}
                override fun onE2eeEstablished(safetyCode: String) { e2eeLatch.countDown() }
                override fun onRoomError(message: String) {}
                override fun onPeerDisconnected() {}
                override fun onServerUnavailable(error: String) {}
                override fun onIncomingOffer(offer: IncomingBatchOffer) {
                    val firstId = offer.files.firstOrNull()?.id
                    guestClient.acceptOffer(offer.batchId)
                    if (firstId != null) {
                        // Cancel first file immediately; second file must still complete intact!
                        guestClient.cancelFile(firstId, "receive")
                    }
                }
                override fun onFileProgress(fileId: String, direction: String, bytesTransferred: Long, totalBytes: Long, speedBytesPerSec: Long) {}
                override fun onFileCompleted(fileId: String, direction: String, fileName: String, savedUriString: String?) {
                    if (direction == "receive" && fileName == "SecondKeep.bin") {
                        secondName = fileName
                        secondCompletedLatch.countDown()
                    }
                }
                override fun onFileFailed(fileId: String, direction: String, error: String) {}
            }
        )

        val port = server.start()
        try {
            val queued = hostClient.sendLocalFiles(
                listOf(
                    LocalFileSpec(file1, "FirstCancel.bin", "application/octet-stream"),
                    LocalFileSpec(file2, "SecondKeep.bin", "application/octet-stream")
                )
            )
            assertEquals(2, queued.size)
            guestClient.connectAndJoinRoom("http://127.0.0.1:$port", "774411")
            assertTrue("E2EE did not complete", e2eeLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Host did not observe first file cancellation", cancelledLatch.await(10, TimeUnit.SECONDS))
            assertTrue("Second file did not complete after cancelling first", secondCompletedLatch.await(15, TimeUnit.SECONDS))
            assertEquals("SecondKeep.bin", secondName)
            assertArrayEquals(bytes2, recvOut2.toByteArray())
            // First file wasn't kept/completed
            assertEquals(true, abortedFirst || recvOut1.size() < bytes1.size)
        } finally {
            guestClient.disconnect()
            hostClient.disconnect()
            server.stop()
            file1.delete()
            file2.delete()
        }
    }
}
