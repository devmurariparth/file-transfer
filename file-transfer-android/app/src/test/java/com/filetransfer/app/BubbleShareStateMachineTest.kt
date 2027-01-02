package com.filetransfer.app

import com.filetransfer.app.data.BubbleMediaCategory
import com.filetransfer.app.data.BubbleMediaRepository
import com.filetransfer.app.data.BubbleOverlayUiState
import com.filetransfer.app.data.BubbleStage
import com.filetransfer.app.data.BubbleStateEngine
import com.filetransfer.app.data.LocalPeerDiscovery
import com.filetransfer.app.data.MyStuffFilter
import com.filetransfer.app.data.PeerE2eeSession
import com.filetransfer.app.data.QrCodeHelper
import com.filetransfer.app.data.ReceivePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleShareStateMachineTest {

    @Test
    fun `5-stage state machine enforces valid transitions and blocks invalid jumps`() {
        assertTrue(BubbleStateEngine.canTransition(BubbleStage.IDLE, BubbleStage.LIFTED))
        assertTrue(BubbleStateEngine.canTransition(BubbleStage.LIFTED, BubbleStage.EDGE_HOVER))
        assertTrue(BubbleStateEngine.canTransition(BubbleStage.EDGE_HOVER, BubbleStage.TRANSFERRING))
        assertTrue(BubbleStateEngine.canTransition(BubbleStage.TRANSFERRING, BubbleStage.COMPLETED))
        assertTrue(BubbleStateEngine.canTransition(BubbleStage.EDGE_HOVER, BubbleStage.LIFTED))
        assertTrue(BubbleStateEngine.canTransition(BubbleStage.EDGE_HOVER, BubbleStage.CANCELLED))
        assertTrue(BubbleStateEngine.canTransition(BubbleStage.CANCELLED, BubbleStage.IDLE))

        assertFalse(BubbleStateEngine.canTransition(BubbleStage.EDGE_HOVER, BubbleStage.COMPLETED))
        assertEquals(BubbleStage.EDGE_HOVER, BubbleStateEngine.transition(BubbleStage.EDGE_HOVER, BubbleStage.COMPLETED))
    }

    @Test
    fun `edge detection enforces 16 percent enter and 22 percent hysteresis cancel`() {
        assertEquals("left", BubbleStateEngine.detectEdgeZone(0f, 1000f, null))
        assertEquals("left", BubbleStateEngine.detectEdgeZone(160f, 1000f, null))
        assertNull(BubbleStateEngine.detectEdgeZone(161f, 1000f, null))

        // Hysteresis keeps left armed until > 220px
        assertEquals("left", BubbleStateEngine.detectEdgeZone(210f, 1000f, "left"))
        assertNull(BubbleStateEngine.detectEdgeZone(221f, 1000f, "left"))

        assertEquals("right", BubbleStateEngine.detectEdgeZone(840f, 1000f, null))
        assertNull(BubbleStateEngine.detectEdgeZone(839f, 1000f, null))
        assertEquals("right", BubbleStateEngine.detectEdgeZone(790f, 1000f, "right"))
        assertNull(BubbleStateEngine.detectEdgeZone(779f, 1000f, "right"))
        assertNull(BubbleStateEngine.detectEdgeZone(50f, 0f, null))
    }

    @Test
    fun `hover watchdog expires after 3 seconds without heartbeat`() {
        val fresh = BubbleOverlayUiState(stage = BubbleStage.EDGE_HOVER, lastHoverTouchMs = 10_000L)
        assertFalse(BubbleStateEngine.isHoverExpired(fresh, 12_999L))
        assertTrue(BubbleStateEngine.isHoverExpired(fresh, 13_000L))
        assertFalse(
            BubbleStateEngine.isHoverExpired(
                fresh.copy(stage = BubbleStage.TRANSFERRING),
                20_000L
            )
        )
    }

    @Test
    fun `legacy bubble event names normalize to canonical names`() {
        assertEquals("bubble:hover", BubbleStateEngine.normalizeEventType("bubble:drag-hover"))
        assertEquals("bubble:cancel", BubbleStateEngine.normalizeEventType("bubble:drag-cancel"))
        assertEquals("bubble:commit", BubbleStateEngine.normalizeEventType("bubble:drop-commit"))
        assertEquals("bubble:heartbeat", BubbleStateEngine.normalizeEventType("bubble:heartbeat"))
    }

    @Test
    fun `MyStuffFilter classifies images, videos, audio, documents, downloads, folders, and other accurately`() {
        assertEquals(MyStuffFilter.IMAGES, BubbleMediaRepository.classifyFilter("image/jpeg", "photo.jpg"))
        assertEquals(MyStuffFilter.VIDEOS, BubbleMediaRepository.classifyFilter("video/mp4", "clip.mp4"))
        assertEquals(MyStuffFilter.AUDIO, BubbleMediaRepository.classifyFilter("audio/mpeg", "song.mp3"))
        assertEquals(MyStuffFilter.DOCUMENTS, BubbleMediaRepository.classifyFilter("application/pdf", "report.pdf"))
        assertEquals(MyStuffFilter.DOCUMENTS, BubbleMediaRepository.classifyFilter("application/octet-stream", "notes.docx"))
        assertEquals(MyStuffFilter.DOWNLOADS, BubbleMediaRepository.classifyFilter("application/zip", "bundle.zip", fromDownloads = true))
        assertEquals(MyStuffFilter.FOLDERS, BubbleMediaRepository.classifyFilter("image/png", "sub/a.png", category = BubbleMediaCategory.FOLDERS))
        assertEquals(MyStuffFilter.OTHER, BubbleMediaRepository.classifyFilter("application/octet-stream", "archive.bin"))
    }

    @Test
    fun `QrCodeHelper validates URLs strictly and rejects unsafe schemes and public plaintext http`() {
        assertTrue(QrCodeHelper.isValidEndpointUrl("wss://file-transfer-webrtc.example.workers.dev"))
        assertTrue(QrCodeHelper.isValidEndpointUrl("https://file-transfer.example.com"))
        assertTrue(QrCodeHelper.isValidEndpointUrl("ws://192.168.1.42:38450"))
        assertTrue(QrCodeHelper.isValidEndpointUrl("http://10.0.0.5:38450"))
        assertTrue(QrCodeHelper.isValidEndpointUrl("ws://172.16.0.10:41000"))

        assertFalse(QrCodeHelper.isValidEndpointUrl("javascript:alert(1)"))
        assertFalse(QrCodeHelper.isValidEndpointUrl("file:///etc/passwd"))
        assertFalse(QrCodeHelper.isValidEndpointUrl("content://media/external/images/1"))
        assertFalse(QrCodeHelper.isValidEndpointUrl("http://evil.example.com/phish"))
        assertFalse(QrCodeHelper.isValidEndpointUrl("ws://evil.example.com:80"))
        assertFalse(QrCodeHelper.isValidEndpointUrl(""))
        assertFalse(QrCodeHelper.isValidEndpointUrl(null))
    }

    @Test
    fun `QrCodeHelper parses valid pairing codes safely and rejects malformed or unsafe payloads`() {
        val ftqr = QrCodeHelper.parsePayload("FTQR|1|482910|ws://192.168.1.42:38450|https://example.com")
        assertNotNull(ftqr)
        assertEquals("482910", ftqr?.code)
        assertEquals("ws://192.168.1.42:38450", ftqr?.directEndpoint)
        assertEquals("https://example.com", ftqr?.serverUrl)

        val unsafeFtqr = QrCodeHelper.parsePayload("FTQR|1|482910|javascript:alert(1)|http://evil.example.com")
        assertNotNull(unsafeFtqr)
        assertEquals("482910", unsafeFtqr?.code)
        assertNull(unsafeFtqr?.directEndpoint)
        assertNull(unsafeFtqr?.serverUrl)

        val prefixed = QrCodeHelper.parsePayload("FILETRANSFER:654321")
        assertEquals("654321", prefixed?.code)

        val urlShare = QrCodeHelper.parsePayload("http://192.168.1.10:38450/?code=123456")
        assertEquals("123456", urlShare?.code)
        assertEquals("http://192.168.1.10:38450", urlShare?.serverUrl)

        val bare = QrCodeHelper.parsePayload("908172")
        assertEquals("908172", bare?.code)

        assertNull(QrCodeHelper.parsePayload("https://malicious.example.com/no-code"))
        assertNull(QrCodeHelper.parsePayload("12345"))
        assertNull(QrCodeHelper.parsePayload("FTQR|1|abc|ws://192.168.1.1:1"))
        assertNull(QrCodeHelper.parsePayload(""))
    }

    @Test
    fun `ReceivePolicy falls back safely to ASK_EVERY_TIME on unknown values`() {
        assertEquals(ReceivePolicy.ASK_EVERY_TIME, ReceivePolicy.fromName(null))
        assertEquals(ReceivePolicy.ASK_EVERY_TIME, ReceivePolicy.fromName("UNKNOWN_VALUE"))
        assertEquals(ReceivePolicy.PAIRED_ONLY, ReceivePolicy.fromName("PAIRED_ONLY"))
        assertEquals(ReceivePolicy.LOCAL_NETWORK, ReceivePolicy.fromName("LOCAL_NETWORK"))
        assertEquals(ReceivePolicy.OFF, ReceivePolicy.fromName("OFF"))
    }

    @Test
    fun `standby FT2 beacon parses cleanly and HMAC-SHA256 trust proofs verify deterministically`() {
        val standby = LocalPeerDiscovery.parseBeaconText("FT2|000000|38450|WIN-PC|boy_beard|win|standby", "192.168.1.10")
        assertNotNull(standby)
        assertTrue(standby?.isStandby == true)
        assertEquals("WIN-PC", standby?.name)
        assertEquals(38450, standby?.port)

        val active = LocalPeerDiscovery.parseBeaconText("FT2|482910|41000|OnePlus 12|boy_beard|1", "192.168.1.42")
        assertNotNull(active)
        assertFalse(active?.isStandby == true)

        val tok1 = PeerE2eeSession.generateTrustTokenHex()
        val tok2 = PeerE2eeSession.generateTrustTokenHex()
        assertEquals(64, tok1.length)
        assertTrue(tok1 != tok2)

        val p1 = PeerE2eeSession.computeTrustProofHex(tok1, "nonce_abc")
        val p2 = PeerE2eeSession.computeTrustProofHex(tok1, "nonce_abc")
        val pWrong = PeerE2eeSession.computeTrustProofHex(tok2, "nonce_abc")
        assertEquals(64, p1.length)
        assertEquals(p1, p2)
        assertTrue(p1 != pWrong)
    }
}
