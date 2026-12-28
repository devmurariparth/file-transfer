package com.filetransfer.app

import com.filetransfer.app.data.AvatarChoice
import com.filetransfer.app.data.BubbleMediaCategory
import com.filetransfer.app.data.BubbleMediaItem
import com.filetransfer.app.data.BubbleOverlayUiState
import com.filetransfer.app.data.BubbleSettings
import com.filetransfer.app.data.DeviceStorageStats
import com.filetransfer.app.data.DiscoveredNearbyPeer
import com.filetransfer.app.data.IncomingBatchOffer
import com.filetransfer.app.data.InstalledAppInfo
import com.filetransfer.app.data.InstantHotspotState
import com.filetransfer.app.data.MediaStorageBreakdown
import com.filetransfer.app.data.SavedFriendPeer
import com.filetransfer.app.data.TransferActivityEntry
import com.filetransfer.app.data.UserAccountProfile

enum class AppDestination {
    HOME,
    MANAGE_STORAGE,
    TRANSFER_PROCESS,
    BUBBLE_SHARE
}

enum class TransferMode {
    IDLE,
    SENDING,
    RECEIVING
}

enum class ConnectionPreference {
    AUTO_WIFI,
    REMOTE_WEBRTC_P2P
}

enum class ItemTransferStatus {
    QUEUED,
    ACTIVE,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class TransferProgressItem(
    val id: String,
    val name: String,
    val direction: String, // "send" | "receive"
    val bytesTransferred: Long,
    val totalBytes: Long,
    val status: ItemTransferStatus,
    val error: String? = null,
    val localUriString: String? = null,
    val mimeType: String = "application/octet-stream"
)

data class FileTransferUiState(
    val currentScreen: AppDestination = AppDestination.HOME,
    val selectedHomeTab: Int = 0, // 0 = Transfer | 1 = Nearby & Cloud | 2 = Files & Profile
    val connectionCodeInput: String = "",
    val generatedCode: String? = null,
    val activeReceiveCode: String? = null,
    val mode: TransferMode = TransferMode.IDLE,
    val inputError: String? = null,
    val statusBannerMessage: String? = null,
    val isCodeCopied: Boolean = false,
    val generatedTimestampMs: Long = 0L,
    val serverUrl: String = "",
    val connectionPreference: ConnectionPreference = ConnectionPreference.AUTO_WIFI,
    val transportRouteMode: String? = null, // "local" | "connecting" | "p2p" | "relay"
    val transportRouteLabel: String? = null,
    val isServerlessSheetOpen: Boolean = false,
    val serverlessSignalStage: String? = null,
    val serverlessShareText: String? = null,
    val serverlessToken: String? = null,
    val serverlessDeepLink: String? = null,
    val serverlessPeerName: String? = null,
    val serverlessError: String? = null,
    val isServerDialogOpen: Boolean = false,
    val serverHealthResult: String? = null,
    val isTestingServer: Boolean = false,
    val isShareToPcDialogOpen: Boolean = false,
    val isQuickConnectOpen: Boolean = false,
    val quickConnectInitialTab: Int = 0,
    val nearbyPeers: List<DiscoveredNearbyPeer> = emptyList(),
    val isConnectSheetExpanded: Boolean = false,
    val connectedPeerName: String? = null,
    val e2eeSafetyCode: String? = null,
    val isE2eeActive: Boolean = false,
    val isHardwareVaultEncrypted: Boolean = false,
    val isDeviceSecureLockAvailable: Boolean = false,
    val isSecurityDialogOpen: Boolean = false,
    val isAppLockEnabled: Boolean = false,
    val isAppLocked: Boolean = false,
    val incomingOffer: IncomingBatchOffer? = null,
    val transfers: List<TransferProgressItem> = emptyList(),
    val currentSpeedBytesPerSec: Long = 0L,
    val localEndpointHint: String? = null,
    val isDiscoveringLocal: Boolean = false,
    val hasProximityPermissions: Boolean = false,
    val bleProximityActive: Boolean = false,
    val isBluetoothEnabled: Boolean = true,
    val needsLegacyLocationToggle: Boolean = false,
    val hotspotState: InstantHotspotState = InstantHotspotState(),
    val isAppsPickerOpen: Boolean = false,
    val isLoadingApps: Boolean = false,
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val appSearchQuery: String = "",
    val accountProfile: UserAccountProfile? = null,
    val selectedAvatar: AvatarChoice = AvatarChoice.BOY_BEARD,
    val isAccountDialogOpen: Boolean = false,
    val pendingGoogleEmail: String? = null,
    val pendingGoogleSuggestedName: String? = null,
    val deviceGoogleAccounts: List<String> = emptyList(),
    val pendingOAuthNoticeProvider: String? = null,
    val storageStats: DeviceStorageStats = DeviceStorageStats(0L, 0L, 0L, 0),
    val mediaBreakdown: MediaStorageBreakdown = MediaStorageBreakdown(),
    val recentActivities: List<TransferActivityEntry> = emptyList(),
    val savedFriends: List<SavedFriendPeer> = emptyList(),
    val bubbleSettings: BubbleSettings = BubbleSettings(),
    val bubbleCategory: BubbleMediaCategory = BubbleMediaCategory.PHOTOS,
    val bubbleItems: List<BubbleMediaItem> = emptyList(),
    val bubbleSelectedIds: Set<String> = emptySet(),
    val bubbleMultiSelect: Boolean = false,
    val bubbleOverlayState: BubbleOverlayUiState = BubbleOverlayUiState(),
    val hasSystemOverlayPermission: Boolean = false
) {
    val isCodeInputComplete: Boolean
        get() = connectionCodeInput.length == 6

    val isPeerConnected: Boolean
        get() = connectedPeerName != null

    val hasQueuedOutgoing: Boolean
        get() = transfers.any { it.direction == "send" && it.status == ItemTransferStatus.QUEUED }

    val activeTransferCount: Int
        get() = transfers.count { it.status == ItemTransferStatus.ACTIVE || it.status == ItemTransferStatus.QUEUED }
}

sealed interface UiEvent {
    data class ShowToastAndSnackbar(val message: String) : UiEvent
    data object RequestBackupRestoreFile : UiEvent
    data object LaunchSystemGoogleAccountPicker : UiEvent
    data class RequestDeviceCredentialConfirm(val actionTag: String) : UiEvent
    data object RequestMediaPermissions : UiEvent
    data object RequestProximityPermissions : UiEvent
    data object RequestOverlayPermission : UiEvent
    data class ShareConnectionText(val shareText: String) : UiEvent
    data class ShareSavedFile(val uriString: String, val mimeType: String, val fileName: String) : UiEvent
    data class OpenSavedFile(val item: TransferProgressItem) : UiEvent
}
