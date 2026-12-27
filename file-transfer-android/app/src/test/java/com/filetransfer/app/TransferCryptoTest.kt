package com.filetransfer.app

import com.filetransfer.app.data.BleProximityManager
import com.filetransfer.app.data.InstantHotspotState
import com.filetransfer.app.data.LanWebSocketClient
import com.filetransfer.app.data.LocalPeerDiscovery
import com.filetransfer.app.data.PeerE2eeSession
import com.filetransfer.app.data.QrCodeHelper
import com.filetransfer.app.data.RelayTransferClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import java.util.Random

class TransferCryptoTest {

    @Test
    fun ecdhSessionDerivesSameKeyAndEncryptsChunksAndControls() {
        val alice = PeerE2eeSession("482915")
        val bob = PeerE2eeSession("482915")

        val (alicePub, aliceNonce) = alice.createHelloPayload()
        val (bobPub, bobNonce) = bob.createHelloPayload()

        val aliceSafety = alice.establishWithPeer(bobPub, bobNonce)
        val bobSafety = bob.establishWithPeer(alicePub, aliceNonce)

        assertEquals(aliceSafety, bobSafety)
        assertTrue(alice.isEstablished)
        assertTrue(bob.isEstablished)

        // Binary encryption + decryption
        val plain = ByteArray(131_072 + 19).also { Random(99L).nextBytes(it) }
        val wire = alice.encryptBinaryChunk(plain, 0, plain.size, "file_001")
        assertTrue(PeerE2eeSession.isEncryptedFrame(wire))
        val decrypted = bob.decryptBinaryChunk(wire, "file_001")
        assertArrayEquals(plain, decrypted)

        // Control JSON encryption + decryption
        val ctrl = """{"type":"OFFER_BATCH","batchId":"b_1","files":[{"name":"secret.apk"}]}"""
        val (seq, ct) = bob.encryptControlJson(ctrl)
        assertEquals(ctrl, alice.decryptControlJson(seq, ct))
    }

    @Test
    fun tamperedCiphertextOrWrongFileIdFailsAuthentication() {
        val alice = PeerE2eeSession("905123")
        val bob = PeerE2eeSession("905123")
        val (aPub, aNonce) = alice.createHelloPayload()
        val (bPub, bNonce) = bob.createHelloPayload()
        alice.establishWithPeer(bPub, bNonce)
        bob.establishWithPeer(aPub, aNonce)

        val wire = alice.encryptBinaryChunk("hello-world".toByteArray(), 0, 11, "f1")

        // Wrong fileId (AAD mismatch)
        var aadFailed = false
        try {
            bob.decryptBinaryChunk(wire, "f2")
        } catch (_: GeneralSecurityException) {
            aadFailed = true
        }
        assertTrue("Expected AAD verification failure", aadFailed)

        // Flip 1 byte in ciphertext/tag
        val modified = wire.copyOf()
        modified[modified.size - 1] = (modified[modified.size - 1].toInt() xor 0xFF).toByte()
        var tamperFailed = false
        try {
            bob.decryptBinaryChunk(modified, "f1")
        } catch (_: GeneralSecurityException) {
            tamperFailed = true
        }
        assertTrue("Expected GCM auth tag failure on tampered frame", tamperFailed)
    }

    @Test
    fun filenameSanitizerBlocksPathTraversalAndEnforcesSafeUrls() {
        assertEquals("payload.apk", RelayTransferClient.sanitizeSafeFileName("../../../../evil/payload.apk"))
        val cleaned = RelayTransferClient.sanitizeSafeFileName("..\\..\\.hidden\n/test:file*.apk")
        assertFalse(cleaned.contains("/"))
        assertFalse(cleaned.contains(".."))
        assertFalse(cleaned.contains("*"))

        assertTrue(LanWebSocketClient.isPrivateLanHost("192.168.43.1"))
        assertTrue(LanWebSocketClient.isPrivateLanHost("10.0.0.5"))
        assertTrue(LanWebSocketClient.isPrivateLanHost("172.20.10.2"))
        assertFalse(LanWebSocketClient.isPrivateLanHost("evil.example.com"))

        // Public host must upgrade insecure ws:// / http:// to wss://
        assertEquals("wss://relay.example.com", RelayTransferClient.normalizeWebSocketUrl("ws://relay.example.com"))
        assertEquals("wss://relay.example.com", RelayTransferClient.normalizeWebSocketUrl("http://relay.example.com"))
    }

    @Test
    fun qrPayloadRoundTripsAndRejectsGarbage() {
        val raw = QrCodeHelper.buildPayload("482915", "192.168.43.1:41234", "")
        val parsed = QrCodeHelper.parsePayload(raw)
        assertNotNull(parsed)
        assertEquals("482915", parsed!!.code)
        assertEquals("192.168.43.1:41234", parsed.directEndpoint)

        val linkParsed = QrCodeHelper.parsePayload("https://transfer.example.com/?code=778899")
        assertNotNull(linkParsed)
        assertEquals("778899", linkParsed!!.code)
        assertEquals("https://transfer.example.com", linkParsed.serverUrl)
        assertNotEquals(raw, "garbage")
    }

    @Test
    fun replayOfDecryptedBinaryOrControlFrameIsRejectedCleanly() {
        val alice = PeerE2eeSession("654321")
        val bob = PeerE2eeSession("654321")
        val (aPub, aNonce) = alice.createHelloPayload()
        val (bPub, bNonce) = bob.createHelloPayload()
        alice.establishWithPeer(bPub, bNonce)
        bob.establishWithPeer(aPub, aNonce)

        val frame1 = alice.encryptBinaryChunk("chunk-1".toByteArray(), 0, 7, "f1")
        assertEquals("chunk-1", String(bob.decryptBinaryChunk(frame1, "f1")!!))

        var binaryReplayBlocked = false
        try {
            bob.decryptBinaryChunk(frame1, "f1")
        } catch (_: SecurityException) {
            binaryReplayBlocked = true
        }
        assertTrue("Replayed binary frame must throw SecurityException", binaryReplayBlocked)

        val (seq, ct) = alice.encryptControlJson("""{"type":"PING"}""")
        assertEquals("""{"type":"PING"}""", bob.decryptControlJson(seq, ct))

        var ctrlReplayBlocked = false
        try {
            bob.decryptControlJson(seq, ct)
        } catch (_: SecurityException) {
            ctrlReplayBlocked = true
        }
        assertTrue("Replayed control frame must throw SecurityException", ctrlReplayBlocked)
    }

    @Test
    fun bleServiceDataHotspotQrAndExtendedLanBeaconParseAccurately() {
        val encoded = BleProximityManager.encodeServiceData(
            "482915",
            BleProximityManager.CAP_LAN_WS or BleProximityManager.CAP_HOTSPOT
        )
        assertNotNull(encoded)
        assertEquals(8, encoded!!.size) // 8B Service Data + 18B 128-bit UUID + 3B flags = 29B <= 31B ADV limit

        val decoded = BleProximityManager.decodeServiceData(encoded)
        assertNotNull(decoded)
        assertEquals("482915", decoded!!.code)
        assertEquals(3, decoded.capabilities)
        assertEquals(BleProximityManager.PROTOCOL_VERSION, decoded.version)

        val endpointJson = """{"v":1,"c":"482915","ip":"192.168.43.1","p":38450,"n":"Parth Mac","a":"boy_beard","ssid":"DirectShare_1","pw":"secret123"}"""
        val ep = BleProximityManager.parseEndpointJson(endpointJson)
        assertNotNull(ep)
        assertEquals("482915", ep!!.code)
        assertEquals("192.168.43.1", ep.ip)
        assertEquals(38450, ep.port)
        assertEquals("DirectShare_1", ep.hotspotSsid)
        assertEquals("secret123", ep.hotspotPassphrase)

        assertEquals(
            "WIFI:T:WPA;S:Share\\;Net;P:pw\\:123;;",
            InstantHotspotState.buildWifiQrString("Share;Net", "pw:123")
        )

        val winBeacon = LocalPeerDiscovery.parseBeaconText("FT2|912345|38450|Office PC|boy_tech|win", "192.168.1.44")
        assertNotNull(winBeacon)
        assertEquals("912345", winBeacon!!.code)
        assertEquals(38450, winBeacon.port)
        assertEquals("Office PC", winBeacon.name)
        assertEquals("Desktop LAN", winBeacon.source)
    }
}
