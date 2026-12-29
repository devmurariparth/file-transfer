package com.filetransfer.app

import com.filetransfer.app.data.BubbleMediaCategory
import com.filetransfer.app.data.BubbleMediaRepository
import com.filetransfer.app.data.BubbleOverlayUiState
import com.filetransfer.app.data.BubbleStage
import com.filetransfer.app.data.BubbleStateEngine
import com.filetransfer.app.data.MyStuffFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
