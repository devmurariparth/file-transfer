package com.filetransfer.app.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class BubbleStage {
    IDLE,
    LIFTED,
    EDGE_HOVER,
    TRANSFERRING,
    COMPLETED,
    CANCELLED,
    ERROR
}

enum class BubbleMediaCategory {
    PHOTOS,
    FILES,
    FOLDERS
}

data class BubbleMediaItem(
    val id: String,
    val uri: Uri,
    val name: String,
    val size: Long,
    val mimeType: String,
    val category: BubbleMediaCategory,
    val isVideo: Boolean = false
)

data class BubbleSettings(
    val enabled: Boolean = true,
    val showInAppBubble: Boolean = true,
    val systemOverlayEnabled: Boolean = false,
    val snapSide: String = "right", // "left" | "right"
    val bubbleSizeDp: Int = 58,     // 48 | 58 | 68
    val animationsEnabled: Boolean = true,
    val autoReceivePaired: Boolean = false,
    val notificationsEnabled: Boolean = true
)

data class BubbleSignalEvent(
    val type: String,
    val transferId: String? = null,
    val fileName: String = "",
    val fileSize: Long = 0L,
    val fileType: String = "application/octet-stream",
    val previewDataUrl: String = "",
    val edge: String = "right",
    val itemCount: Int = 1,
    val totalSize: Long = 0L,
    val batchId: String? = null,
    val sha256: String = "",
    val sha256Verified: Boolean? = null,
    val reason: String = ""
)

data class BubbleOverlayUiState(
    val stage: BubbleStage = BubbleStage.IDLE,
    val transferId: String? = null,
    val fileName: String = "",
    val fileSize: Long = 0L,
    val fileType: String = "application/octet-stream",
    val previewDataUrl: String = "",
    val edge: String = "right",
    val itemCount: Int = 1,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val sha256Verified: Boolean? = null,
    val savedUriString: String? = null,
    val errorReason: String? = null,
    val lastHoverTouchMs: Long = 0L
)

/**
 * Pure deterministic 5-stage state machine shared by UI, ViewModel, and JUnit tests.
 * Prevents stuck overlays and enforces 16% enter / 22% pull-back cancel hysteresis.
 */
object BubbleStateEngine {
    const val HOVER_EDGE_RATIO = 0.16f
    const val CANCEL_EDGE_RATIO = 0.22f
    const val HOVER_HEARTBEAT_MS = 1000L
    const val HOVER_WATCHDOG_MS = 3000L
    const val MAX_SIGNAL_BYTES = 15 * 1024
    const val MAX_PREVIEW_CHARS = 12 * 1024

    private val allowed: Map<BubbleStage, Set<BubbleStage>> = mapOf(
        BubbleStage.IDLE to setOf(BubbleStage.LIFTED, BubbleStage.EDGE_HOVER, BubbleStage.TRANSFERRING, BubbleStage.ERROR),
        BubbleStage.LIFTED to setOf(BubbleStage.EDGE_HOVER, BubbleStage.CANCELLED, BubbleStage.IDLE, BubbleStage.ERROR),
        BubbleStage.EDGE_HOVER to setOf(BubbleStage.LIFTED, BubbleStage.TRANSFERRING, BubbleStage.CANCELLED, BubbleStage.ERROR, BubbleStage.IDLE),
        BubbleStage.TRANSFERRING to setOf(BubbleStage.COMPLETED, BubbleStage.CANCELLED, BubbleStage.ERROR, BubbleStage.IDLE),
        BubbleStage.COMPLETED to setOf(BubbleStage.IDLE, BubbleStage.LIFTED, BubbleStage.EDGE_HOVER, BubbleStage.TRANSFERRING),
        BubbleStage.CANCELLED to setOf(BubbleStage.IDLE, BubbleStage.LIFTED, BubbleStage.EDGE_HOVER),
        BubbleStage.ERROR to setOf(BubbleStage.IDLE, BubbleStage.LIFTED, BubbleStage.EDGE_HOVER)
    )

    fun canTransition(from: BubbleStage, to: BubbleStage): Boolean {
        if (from == to) return true
        return allowed[from]?.contains(to) == true
    }

    fun transition(from: BubbleStage, to: BubbleStage): BubbleStage {
        return if (canTransition(from, to)) to else from
    }

    /**
     * Returns "left", "right", or null using 16% enter threshold and 22% exit hysteresis.
     */
    fun detectEdgeZone(pointerX: Float, width: Float, currentEdge: String?): String? {
        if (width <= 0f) return null
        val enter = width * HOVER_EDGE_RATIO
        val exit = width * CANCEL_EDGE_RATIO
        return when (currentEdge) {
            "left" -> if (pointerX > exit) null else "left"
            "right" -> if (pointerX < width - exit) null else "right"
            else -> when {
                pointerX <= enter -> "left"
                pointerX >= width - enter -> "right"
                else -> null
            }
        }
    }

    fun isHoverExpired(state: BubbleOverlayUiState, nowMs: Long): Boolean {
        return state.stage == BubbleStage.EDGE_HOVER &&
            state.lastHoverTouchMs > 0L &&
            (nowMs - state.lastHoverTouchMs) >= HOVER_WATCHDOG_MS
    }

    fun normalizeEventType(raw: String): String {
        return when (raw) {
            "bubble:drag-hover" -> "bubble:hover"
            "bubble:drag-cancel" -> "bubble:cancel"
            "bubble:drop-commit" -> "bubble:commit"
            else -> raw
        }
    }
}

object BubbleSettingsStore {
    private const val PREFS = "bubble_share_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SHOW_IN_APP = "show_in_app"
    private const val KEY_SYS_OVERLAY = "system_overlay"
    private const val KEY_SNAP_SIDE = "snap_side"
    private const val KEY_SIZE = "bubble_size_dp"
    private const val KEY_ANIM = "animations"
    private const val KEY_AUTO_RECV = "auto_receive_paired"
    private const val KEY_NOTIF = "notifications"

    fun load(context: Context): BubbleSettings {
        val prefs = try { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) } catch (_: Throwable) { return BubbleSettings() }
        return BubbleSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            showInAppBubble = prefs.getBoolean(KEY_SHOW_IN_APP, true),
            systemOverlayEnabled = prefs.getBoolean(KEY_SYS_OVERLAY, false),
            snapSide = prefs.getString(KEY_SNAP_SIDE, "right")?.takeIf { it == "left" || it == "right" } ?: "right",
            bubbleSizeDp = prefs.getInt(KEY_SIZE, 58).coerceIn(48, 68),
            animationsEnabled = prefs.getBoolean(KEY_ANIM, true),
            autoReceivePaired = prefs.getBoolean(KEY_AUTO_RECV, false),
            notificationsEnabled = prefs.getBoolean(KEY_NOTIF, true)
        )
    }

    fun save(context: Context, settings: BubbleSettings) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ENABLED, settings.enabled)
                .putBoolean(KEY_SHOW_IN_APP, settings.showInAppBubble)
                .putBoolean(KEY_SYS_OVERLAY, settings.systemOverlayEnabled)
                .putString(KEY_SNAP_SIDE, settings.snapSide)
                .putInt(KEY_SIZE, settings.bubbleSizeDp.coerceIn(48, 68))
                .putBoolean(KEY_ANIM, settings.animationsEnabled)
                .putBoolean(KEY_AUTO_RECV, settings.autoReceivePaired)
                .putBoolean(KEY_NOTIF, settings.notificationsEnabled)
                .apply()
        } catch (_: Throwable) {
        }
    }
}

data class FloatingBubbleSnapshot(
    val running: Boolean = false,
    val peerName: String? = null,
    val isTransferring: Boolean = false,
    val progressPct: Int = 0,
    val statusLine: String = "Ready to share"
)

object FloatingBubbleStateBus {
    private val _snapshot = MutableStateFlow(FloatingBubbleSnapshot())
    val snapshot: StateFlow<FloatingBubbleSnapshot> = _snapshot.asStateFlow()

    fun update(snapshot: FloatingBubbleSnapshot) {
        _snapshot.value = snapshot
    }
}
