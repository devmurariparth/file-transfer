package com.filetransfer.app.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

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

enum class MyStuffFilter(val label: String) {
    ALL("All"),
    IMAGES("Images"),
    VIDEOS("Videos"),
    AUDIO("Audio"),
    DOCUMENTS("Documents"),
    DOWNLOADS("Downloads"),
    OTHER("Other"),
    FOLDERS("Folders")
}

enum class ReceivePolicy(val label: String, val summary: String) {
    ASK_EVERY_TIME("Ask every time", "Always show Accept/Reject before receiving files."),
    PAIRED_ONLY("Paired devices only", "Only accept offers from remembered trusted devices."),
    LOCAL_NETWORK("Local network", "Allow incoming requests from devices on this Wi-Fi/hotspot."),
    OFF("Receiving off", "Reject all incoming transfer requests automatically.");

    companion object {
        fun fromName(raw: String?): ReceivePolicy {
            return entries.firstOrNull { it.name == raw } ?: ASK_EVERY_TIME
        }
    }
}

data class BubbleMediaItem(
    val id: String,
    val uri: Uri,
    val name: String,
    val size: Long,
    val mimeType: String,
    val category: BubbleMediaCategory,
    val isVideo: Boolean = false,
    val filterTag: MyStuffFilter = if (isVideo) MyStuffFilter.VIDEOS else if (category == BubbleMediaCategory.FOLDERS) MyStuffFilter.FOLDERS else if (mimeType.startsWith("image/")) MyStuffFilter.IMAGES else MyStuffFilter.OTHER
)

data class TrustedDeviceRecord(
    val id: String,
    val name: String,
    val os: String = "Windows",
    val lastIp: String = "",
    val lastPort: Int = 0,
    val trustToken: String = "",
    val favorite: Boolean = false,
    val lastSeenAt: Long = System.currentTimeMillis()
)

data class BubbleSettings(
    val enabled: Boolean = true,
    val showInAppBubble: Boolean = false, // Removed unwanted always-on Fly Mini Share corner shortcut
    val systemOverlayEnabled: Boolean = false,
    val snapSide: String = "right",      // "left" | "right"
    val bubbleSizeDp: Int = 64,          // 56 | 64 | 74
    val bubbleOpacity: Float = 0.96f,    // 0.65f..1.0f
    val bubblePosYFraction: Float = 0.42f, // 0.08f..0.84f
    val animationsEnabled: Boolean = true,
    val autoReceivePaired: Boolean = false,
    val autoConnectTrusted: Boolean = true,
    val receivePolicy: ReceivePolicy = ReceivePolicy.ASK_EVERY_TIME,
    val backgroundReceiving: Boolean = false,
    val trustedPeerNames: Set<String> = emptySet(),
    val trustedDevices: List<TrustedDeviceRecord> = emptyList(),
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
    private const val KEY_OPACITY = "bubble_opacity"
    private const val KEY_POS_Y = "bubble_pos_y"
    private const val KEY_ANIM = "animations"
    private const val KEY_AUTO_RECV = "auto_receive_paired"
    private const val KEY_AUTO_CONNECT = "auto_connect_trusted"
    private const val KEY_RECEIVE_POLICY = "receive_policy"
    private const val KEY_BG_RECEIVE = "background_receiving"
    private const val KEY_TRUSTED_PEERS = "trusted_peer_names"
    private const val KEY_TRUSTED_DEVICES = "trusted_devices_json"
    private const val KEY_NOTIF = "notifications"

    private fun parseTrustedDevices(raw: String?): List<TrustedDeviceRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name").trim()
                    if (name.isEmpty()) continue
                    add(
                        TrustedDeviceRecord(
                            id = o.optString("id").ifBlank { name.lowercase() },
                            name = name,
                            os = o.optString("os", "Windows"),
                            lastIp = o.optString("lastIp", ""),
                            lastPort = o.optInt("lastPort", 0),
                            trustToken = o.optString("trustToken", ""),
                            favorite = o.optBoolean("favorite", false),
                            lastSeenAt = o.optLong("lastSeenAt", System.currentTimeMillis())
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun serializeTrustedDevices(list: List<TrustedDeviceRecord>): String {
        val arr = JSONArray()
        list.take(20).forEach { d ->
            arr.put(JSONObject().apply {
                put("id", d.id)
                put("name", d.name)
                put("os", d.os)
                put("lastIp", d.lastIp)
                put("lastPort", d.lastPort)
                put("trustToken", d.trustToken)
                put("favorite", d.favorite)
                put("lastSeenAt", d.lastSeenAt)
            })
        }
        return arr.toString()
    }

    fun load(context: Context): BubbleSettings {
        val prefs = try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            return BubbleSettings()
        }
        return BubbleSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            showInAppBubble = false,
            systemOverlayEnabled = prefs.getBoolean(KEY_SYS_OVERLAY, false),
            snapSide = prefs.getString(KEY_SNAP_SIDE, "right")?.takeIf { it == "left" || it == "right" } ?: "right",
            bubbleSizeDp = prefs.getInt(KEY_SIZE, 64).coerceIn(56, 74),
            bubbleOpacity = prefs.getFloat(KEY_OPACITY, 0.96f).coerceIn(0.65f, 1.0f),
            bubblePosYFraction = prefs.getFloat(KEY_POS_Y, 0.42f).coerceIn(0.08f, 0.84f),
            animationsEnabled = prefs.getBoolean(KEY_ANIM, true),
            autoReceivePaired = prefs.getBoolean(KEY_AUTO_RECV, false),
            autoConnectTrusted = prefs.getBoolean(KEY_AUTO_CONNECT, true),
            receivePolicy = ReceivePolicy.fromName(prefs.getString(KEY_RECEIVE_POLICY, null)),
            backgroundReceiving = prefs.getBoolean(KEY_BG_RECEIVE, false),
            trustedPeerNames = prefs.getStringSet(KEY_TRUSTED_PEERS, emptySet())?.toSet() ?: emptySet(),
            trustedDevices = parseTrustedDevices(prefs.getString(KEY_TRUSTED_DEVICES, null)),
            notificationsEnabled = prefs.getBoolean(KEY_NOTIF, true)
        )
    }

    fun save(context: Context, settings: BubbleSettings) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ENABLED, settings.enabled)
                .putBoolean(KEY_SHOW_IN_APP, false)
                .putBoolean(KEY_SYS_OVERLAY, settings.systemOverlayEnabled)
                .putString(KEY_SNAP_SIDE, settings.snapSide)
                .putInt(KEY_SIZE, settings.bubbleSizeDp.coerceIn(56, 74))
                .putFloat(KEY_OPACITY, settings.bubbleOpacity.coerceIn(0.65f, 1.0f))
                .putFloat(KEY_POS_Y, settings.bubblePosYFraction.coerceIn(0.08f, 0.84f))
                .putBoolean(KEY_ANIM, settings.animationsEnabled)
                .putBoolean(KEY_AUTO_RECV, settings.autoReceivePaired)
                .putBoolean(KEY_AUTO_CONNECT, settings.autoConnectTrusted)
                .putString(KEY_RECEIVE_POLICY, settings.receivePolicy.name)
                .putBoolean(KEY_BG_RECEIVE, settings.backgroundReceiving)
                .putStringSet(KEY_TRUSTED_PEERS, settings.trustedPeerNames)
                .putString(KEY_TRUSTED_DEVICES, serializeTrustedDevices(settings.trustedDevices))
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
    val speedBytesPerSec: Long = 0L,
    val activeCount: Int = 0,
    val recentCount: Int = 0,
    val activeFileName: String = "",
    val statusLine: String = "Ready to share"
)

object FloatingBubbleStateBus {
    private val _snapshot = MutableStateFlow(FloatingBubbleSnapshot())
    val snapshot: StateFlow<FloatingBubbleSnapshot> = _snapshot.asStateFlow()

    private val _overlayHiddenEvents = MutableStateFlow(0L)
    val overlayHiddenEvents: StateFlow<Long> = _overlayHiddenEvents.asStateFlow()

    fun update(snapshot: FloatingBubbleSnapshot) {
        _snapshot.value = snapshot
    }

    fun notifyOverlayHiddenByUser() {
        _overlayHiddenEvents.value = System.currentTimeMillis()
    }
}
