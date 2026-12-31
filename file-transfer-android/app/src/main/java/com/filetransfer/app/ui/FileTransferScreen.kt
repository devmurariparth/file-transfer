package com.filetransfer.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.filetransfer.app.AppDestination
import com.filetransfer.app.ConnectionPreference
import com.filetransfer.app.FileTransferUiState
import com.filetransfer.app.FileTransferViewModel
import com.filetransfer.app.R
import com.filetransfer.app.TransferMode
import com.filetransfer.app.TransferProgressItem
import com.filetransfer.app.data.AvatarChoice
import com.filetransfer.app.data.DiscoveredNearbyPeer
import com.filetransfer.app.data.InstalledAppInfo
import com.filetransfer.app.data.ParsedQrPayload
import com.filetransfer.app.data.QrCodeHelper
import com.filetransfer.app.ui.components.AccountLoginDialog
import com.filetransfer.app.ui.components.AnimatedAvatarLogo
import com.filetransfer.app.ui.components.BubbleReceiverOverlay
import com.filetransfer.app.ui.components.BubbleShareScreen
import com.filetransfer.app.ui.components.ConnectionCodeInput
import com.filetransfer.app.ui.components.InstalledAppsDialog
import com.filetransfer.app.ui.components.ManageStorageView
import com.filetransfer.app.ui.components.OpaqueModalContainer
import com.filetransfer.app.ui.components.QuickConnectDialog
import com.filetransfer.app.ui.components.SecurityShieldDialog
import com.filetransfer.app.ui.components.ServerlessP2pDialog
import com.filetransfer.app.ui.components.StorageGaugeRing
import com.filetransfer.app.ui.components.TransferProcessView
import com.filetransfer.app.ui.theme.MintTeal
import com.filetransfer.app.ui.theme.PrimaryBlue
import com.filetransfer.app.ui.theme.PrimaryBlueDeep
import com.filetransfer.app.ui.theme.SecondaryEmerald
import com.filetransfer.app.ui.theme.SuccessGreen
import com.filetransfer.app.ui.theme.VioletAccent
import com.filetransfer.app.ui.theme.WarmCoral
import com.filetransfer.app.ui.theme.WarningAmber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun FileTransferScreen(
    uiState: FileTransferUiState,
    snackbarHostState: SnackbarHostState,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onSelectHomeTab: (Int) -> Unit = {},
    onNavigate: (AppDestination) -> Unit,
    onRefreshStorage: () -> Unit,
    onRequestMediaPermission: () -> Unit,
    onCleanAppCache: () -> Unit,
    onOpenAccountDialog: () -> Unit,
    onCloseAccountDialog: () -> Unit,
    onRequestSystemGoogleSignIn: () -> Unit,
    onSelectDeviceGoogleEmail: (String) -> Unit = {},
    onCompleteAccountLogin: (String, String, AvatarChoice, String) -> Unit,
    onUpdateAvatar: (AvatarChoice) -> Unit,
    onExportVaultBackup: () -> Unit,
    onRequestRestoreVaultBackup: () -> Unit,
    onSignOut: () -> Unit,
    onOpenSecurityDialog: () -> Unit,
    onCloseSecurityDialog: () -> Unit,
    onToggleAppLock: (Boolean) -> Unit,
    onRequestSystemUnlock: () -> Unit,
    onVerifyPinUnlock: (String) -> Unit,
    onWipePrivacyData: () -> Unit,
    onOpenServerDialog: () -> Unit,
    onCloseServerDialog: () -> Unit,
    onTestServerConnection: (String) -> Unit,
    onSaveServerUrl: (String) -> Unit,
    onSelectOfflineWifi: () -> Unit,
    onSelectConnectionPreference: (ConnectionPreference) -> Unit,
    onOpenServerlessDialog: () -> Unit,
    onCloseServerlessDialog: () -> Unit,
    onStartServerlessSend: () -> Unit,
    onShareServerlessSignal: () -> Unit,
    onSubmitServerlessSignalText: (String) -> Boolean,
    onSwitchFromServerlessToCloud: () -> Unit,
    onOpenShareToPcDialog: () -> Unit,
    onCloseShareToPcDialog: () -> Unit,
    onOpenQuickConnect: (Int) -> Unit,
    onCloseQuickConnect: () -> Unit,
    onConnectToNearbyPeer: (DiscoveredNearbyPeer) -> Unit,
    onConnectDirectEndpoint: (String, String) -> Unit,
    onQrScanned: (ParsedQrPayload) -> Unit,
    onConnectionCodeChanged: (String) -> Unit,
    onClearCodeInput: () -> Unit,
    onSendClicked: () -> Unit,
    onReceiveClicked: () -> Unit,
    onShareConnectionInvite: () -> Unit,
    onPickPhotosToSend: () -> Unit,
    onPickVideosToSend: () -> Unit,
    onPickAudioToSend: () -> Unit,
    onOpenAppsPicker: () -> Unit,
    onCloseAppsPicker: () -> Unit,
    onAppSearchQueryChanged: (String) -> Unit,
    onSendSelectedApps: (List<InstalledAppInfo>) -> Unit,
    onPickFilesToSend: () -> Unit,
    onAcceptIncomingOffer: () -> Unit,
    onDeclineIncomingOffer: () -> Unit,
    onCancelTransferItem: (String) -> Unit,
    onCancelAllTransfers: () -> Unit,
    onOpenReceivedItem: (TransferProgressItem) -> Unit,
    onCopyCodeClicked: (String) -> Unit,
    onResetSessionClicked: () -> Unit,
    onRequestProximityPermissions: () -> Unit = {},
    onRefreshNearbyScan: () -> Unit = {},
    onToggleInstantHotspot: () -> Unit = {},
    onOpenBubbleShare: () -> Unit = {},
    onBubbleRefreshMedia: () -> Unit = {},
    onBubbleSelectCategory: (com.filetransfer.app.data.BubbleMediaCategory) -> Unit = {},
    onBubbleToggleMultiSelect: () -> Unit = {},
    onBubbleToggleItemSelection: (String) -> Unit = {},
    onBubblePickFolder: () -> Unit = {},
    onBubbleUpdateSettings: (com.filetransfer.app.data.BubbleSettings) -> Unit = {},
    onBubbleToggleSystemOverlay: (Boolean) -> Unit = {},
    onBubbleEmitHover: (String, com.filetransfer.app.data.BubbleMediaItem, String, Int, Long) -> Unit = { _, _, _, _, _ -> },
    onBubbleEmitHeartbeat: (String) -> Unit = {},
    onBubbleEmitCancel: (String) -> Unit = {},
    onBubbleCommitSend: (String, List<com.filetransfer.app.data.BubbleMediaItem>, String) -> Unit = { _, _, _ -> },
    onBubbleDroppedUris: (List<android.net.Uri>) -> Unit = {},
    onBubbleDismissOverlay: () -> Unit = {},
    onBubbleOpenReceived: () -> Unit = {},
    onBubbleShareReceived: () -> Unit = {}
) {
    val bgColor = MaterialTheme.colorScheme.background

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onBackground,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (uiState.currentScreen == AppDestination.HOME && !uiState.isAppLocked) {
                    MinimalCapsuleBottomBar(
                        selectedTab = uiState.selectedHomeTab,
                        nearbyCount = uiState.nearbyPeers.size,
                        activeTransfers = uiState.activeTransferCount,
                        onSelectTab = onSelectHomeTab,
                        onOpenLiveTransfer = {
                            if (uiState.isPeerConnected || uiState.transfers.isNotEmpty() || uiState.generatedCode != null) {
                                onNavigate(AppDestination.TRANSFER_PROCESS)
                            } else {
                                onOpenQuickConnect(0)
                            }
                        }
                    )
                }
            }
        ) { innerPadding ->
            AnimatedContent(
                targetState = uiState.currentScreen,
                transitionSpec = {
                    fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                },
                label = "rootScreenTransition",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) { destination ->
                when (destination) {
                    AppDestination.HOME -> {
                        HomeTabbedWorkspace(
                            uiState = uiState,
                            isDarkTheme = isDarkTheme,
                            onToggleTheme = onToggleTheme,
                            onSelectHomeTab = onSelectHomeTab,
                            onNavigate = onNavigate,
                            onRefreshStorage = onRefreshStorage,
                            onCleanAppCache = onCleanAppCache,
                            onOpenAccountDialog = onOpenAccountDialog,
                            onOpenSecurityDialog = onOpenSecurityDialog,
                            onOpenServerDialog = onOpenServerDialog,
                            onSelectConnectionPreference = onSelectConnectionPreference,
                            onSelectOfflineWifi = onSelectOfflineWifi,
                            onOpenServerlessDialog = onOpenServerlessDialog,
                            onOpenShareToPcDialog = onOpenShareToPcDialog,
                            onOpenQuickConnect = onOpenQuickConnect,
                            onConnectToNearbyPeer = onConnectToNearbyPeer,
                            onConnectionCodeChanged = onConnectionCodeChanged,
                            onClearCodeInput = onClearCodeInput,
                            onSendClicked = onSendClicked,
                            onReceiveClicked = onReceiveClicked,
                            onShareConnectionInvite = onShareConnectionInvite,
                            onCopyCodeClicked = onCopyCodeClicked,
                            onResetSessionClicked = onResetSessionClicked,
                            onPickPhotosToSend = onPickPhotosToSend,
                            onPickVideosToSend = onPickVideosToSend,
                            onPickAudioToSend = onPickAudioToSend,
                            onOpenAppsPicker = onOpenAppsPicker,
                            onPickFilesToSend = onPickFilesToSend,
                            onRequestProximityPermissions = onRequestProximityPermissions,
                            onRefreshNearbyScan = onRefreshNearbyScan,
                            onToggleInstantHotspot = onToggleInstantHotspot,
                            onOpenBubbleShare = onOpenBubbleShare
                        )
                    }

                    AppDestination.MANAGE_STORAGE -> {
                        ManageStorageView(
                            storageStats = uiState.storageStats,
                            mediaBreakdown = uiState.mediaBreakdown,
                            accountProfile = uiState.accountProfile,
                            isHardwareVaultEncrypted = uiState.isHardwareVaultEncrypted,
                            installedAppsCount = uiState.installedApps.size,
                            recentActivityCount = uiState.recentActivities.size,
                            onBack = { onNavigate(AppDestination.HOME) },
                            onRefreshStorage = onRefreshStorage,
                            onRequestMediaPermission = onRequestMediaPermission,
                            onCleanAppCache = onCleanAppCache,
                            onOpenAccountDialog = onOpenAccountDialog,
                            onPickPhotos = onPickPhotosToSend,
                            onPickVideos = onPickVideosToSend,
                            onPickAudio = onPickAudioToSend,
                            onOpenAppsPicker = onOpenAppsPicker,
                            onPickFilesAndApks = onPickFilesToSend
                        )
                    }

                    AppDestination.TRANSFER_PROCESS -> {
                        TransferProcessView(
                            avatar = uiState.selectedAvatar,
                            localProfileName = uiState.accountProfile?.displayName,
                            connectedPeerName = uiState.connectedPeerName,
                            generatedCode = uiState.generatedCode,
                            transportRouteMode = uiState.transportRouteMode,
                            transportRouteLabel = uiState.transportRouteLabel,
                            isE2eeActive = uiState.isE2eeActive,
                            e2eeSafetyCode = uiState.e2eeSafetyCode,
                            transfers = uiState.transfers,
                            incomingOffer = uiState.incomingOffer,
                            currentSpeedBytesPerSec = uiState.currentSpeedBytesPerSec,
                            onCloseToHome = { onNavigate(AppDestination.HOME) },
                            onDisconnect = onResetSessionClicked,
                            onPickPhotos = onPickPhotosToSend,
                            onPickVideos = onPickVideosToSend,
                            onOpenAppsPicker = onOpenAppsPicker,
                            onPickFiles = onPickFilesToSend,
                            onAcceptIncomingOffer = onAcceptIncomingOffer,
                            onDeclineIncomingOffer = onDeclineIncomingOffer,
                            onCancelItem = onCancelTransferItem,
                            onCancelAll = onCancelAllTransfers,
                            onOpenReceivedItem = onOpenReceivedItem
                        )
                    }

                    AppDestination.BUBBLE_SHARE -> {
                        BubbleShareScreen(
                            connectedPeerName = uiState.connectedPeerName,
                            e2eeSafetyCode = uiState.e2eeSafetyCode,
                            isCurrentPeerTrusted = uiState.connectedPeerName?.let { peer ->
                                uiState.bubbleSettings.trustedPeerNames.any { it.equals(peer, ignoreCase = true) }
                            } ?: false,
                            hasMediaPermission = uiState.mediaBreakdown.hasMediaPermission,
                            settings = uiState.bubbleSettings,
                            activeCategory = uiState.bubbleCategory,
                            items = uiState.bubbleItems,
                            selectedIds = uiState.bubbleSelectedIds,
                            multiSelect = uiState.bubbleMultiSelect,
                            hasSystemOverlayPermission = uiState.hasSystemOverlayPermission,
                            recentActivities = uiState.recentActivities,
                            onBack = { onNavigate(AppDestination.HOME) },
                            onOpenPairDevices = { onOpenQuickConnect(0) },
                            onDisconnectPeer = onResetSessionClicked,
                            onToggleTrustCurrentPeer = {
                                val peer = uiState.connectedPeerName ?: return@BubbleShareScreen
                                val nextTrusted = uiState.bubbleSettings.trustedPeerNames.toMutableSet()
                                val existing = nextTrusted.firstOrNull { it.equals(peer, ignoreCase = true) }
                                if (existing != null) nextTrusted.remove(existing) else nextTrusted.add(peer)
                                onBubbleUpdateSettings(uiState.bubbleSettings.copy(trustedPeerNames = nextTrusted))
                            },
                            onRefreshMedia = onBubbleRefreshMedia,
                            onRequestMediaPermission = onRequestMediaPermission,
                            onSelectCategory = onBubbleSelectCategory,
                            onToggleMultiSelect = onBubbleToggleMultiSelect,
                            onToggleItemSelection = onBubbleToggleItemSelection,
                            onSelectAllVisible = { ids ->
                                ids.forEach { id -> if (id !in uiState.bubbleSelectedIds) onBubbleToggleItemSelection(id) }
                            },
                            onClearSelection = {
                                uiState.bubbleSelectedIds.toList().forEach { onBubbleToggleItemSelection(it) }
                            },
                            onPickPhotos = onPickPhotosToSend,
                            onPickFiles = onPickFilesToSend,
                            onPickFolder = onBubblePickFolder,
                            onQuickReceive = { onOpenQuickConnect(0) },
                            onUpdateSettings = onBubbleUpdateSettings,
                            onToggleSystemOverlay = onBubbleToggleSystemOverlay,
                            onEmitHover = onBubbleEmitHover,
                            onEmitHeartbeat = onBubbleEmitHeartbeat,
                            onEmitCancel = onBubbleEmitCancel,
                            onCommitSend = onBubbleCommitSend,
                            onDroppedUris = onBubbleDroppedUris
                        )
                    }
                }
            }
        }

        // Unwanted always-on Fly Mini Share corner bubble removed; Bubble Share opens cleanly via top bar or system overlay opt-in.

        // Full-screen Bubble Share receiver overlay (blue tint, 3D glossy bubbles, Center Preview Card, Top-Center Pill w/ Accept/Reject)
        if (!uiState.isAppLocked) {
            BubbleReceiverOverlay(
                overlayState = uiState.bubbleOverlayState,
                animationsEnabled = uiState.bubbleSettings.animationsEnabled,
                incomingOffer = if (uiState.currentScreen != AppDestination.TRANSFER_PROCESS) uiState.incomingOffer else null,
                senderName = uiState.connectedPeerName,
                onAcceptOffer = onAcceptIncomingOffer,
                onDeclineOffer = onDeclineIncomingOffer,
                onCancelTransfer = onCancelAllTransfers,
                onDismiss = onBubbleDismissOverlay,
                onOpenFile = onBubbleOpenReceived,
                onShareFile = onBubbleShareReceived
            )
        }

        if (uiState.isAccountDialogOpen) {
            AccountLoginDialog(
                currentProfile = uiState.accountProfile,
                selectedAvatar = uiState.selectedAvatar,
                pendingGoogleEmail = uiState.pendingGoogleEmail,
                pendingGoogleSuggestedName = uiState.pendingGoogleSuggestedName,
                deviceGoogleAccounts = uiState.deviceGoogleAccounts,
                onSelectDeviceGoogleEmail = onSelectDeviceGoogleEmail,
                isHardwareVaultEncrypted = uiState.isHardwareVaultEncrypted,
                isDeviceLockProtected = uiState.isDeviceSecureLockAvailable,
                savedActivityCount = uiState.recentActivities.size,
                onDismiss = onCloseAccountDialog,
                onRequestSystemGoogleSignIn = onRequestSystemGoogleSignIn,
                onCompleteAccountLogin = onCompleteAccountLogin,
                onUpdateAvatarOnly = onUpdateAvatar,
                onExportVaultBackup = onExportVaultBackup,
                onRestoreVaultBackup = onRequestRestoreVaultBackup,
                onSignOut = onSignOut
            )
        }

        if (uiState.isSecurityDialogOpen) {
            SecurityShieldDialog(
                isHardwareVaultEncrypted = uiState.isHardwareVaultEncrypted,
                isDeviceSecureLockAvailable = uiState.isDeviceSecureLockAvailable,
                isAppLockEnabled = uiState.isAppLockEnabled,
                isE2eeActive = uiState.isE2eeActive,
                e2eeSafetyCode = uiState.e2eeSafetyCode,
                hasPinSet = uiState.accountProfile?.pinVerifier != null,
                onToggleAppLock = onToggleAppLock,
                onWipePrivacyData = onWipePrivacyData,
                onDismiss = onCloseSecurityDialog
            )
        }

        if (uiState.isServerDialogOpen) {
            ServerConfigDialog(
                currentUrl = uiState.serverUrl,
                isTesting = uiState.isTestingServer,
                healthResult = uiState.serverHealthResult,
                onTest = onTestServerConnection,
                onSave = onSaveServerUrl,
                onUseOfflineWifi = onSelectOfflineWifi,
                onDismiss = onCloseServerDialog
            )
        }

        if (uiState.isServerlessSheetOpen) {
            ServerlessP2pDialog(
                stage = uiState.serverlessSignalStage,
                seedCode = uiState.generatedCode,
                shareText = uiState.serverlessShareText,
                token = uiState.serverlessToken,
                errorMessage = uiState.serverlessError,
                onCreateOffer = onStartServerlessSend,
                onShareSignalText = onShareServerlessSignal,
                onSubmitSignalText = onSubmitServerlessSignalText,
                onSwitchToCloudRelay = onSwitchFromServerlessToCloud,
                onCancelSession = onResetSessionClicked,
                onDismiss = onCloseServerlessDialog
            )
        }

        if (uiState.isShareToPcDialogOpen) {
            ShareToPcDialog(
                localEndpoint = uiState.localEndpointHint,
                generatedCode = uiState.generatedCode,
                onStartHostSession = onSendClicked,
                onDismiss = onCloseShareToPcDialog
            )
        }

        if (uiState.isQuickConnectOpen) {
            QuickConnectDialog(
                generatedCode = uiState.generatedCode,
                localEndpointHint = uiState.localEndpointHint,
                serverUrl = uiState.serverUrl,
                nearbyPeers = uiState.nearbyPeers,
                savedFriends = uiState.savedFriends,
                initialTab = uiState.quickConnectInitialTab,
                onConnectToNearbyPeer = onConnectToNearbyPeer,
                onConnectDirectEndpoint = onConnectDirectEndpoint,
                onQrScanned = onQrScanned,
                onGenerateHostCode = onSendClicked,
                onShareInvite = onShareConnectionInvite,
                onOpenServerSettings = onOpenServerDialog,
                onDismiss = onCloseQuickConnect
            )
        }

        if (uiState.isAppsPickerOpen) {
            InstalledAppsDialog(
                apps = uiState.installedApps,
                isLoading = uiState.isLoadingApps,
                searchQuery = uiState.appSearchQuery,
                onSearchQueryChanged = onAppSearchQueryChanged,
                onDismiss = onCloseAppsPicker,
                onSendSelected = onSendSelectedApps
            )
        }

        if (uiState.isAppLocked) {
            AppLockScreenOverlay(
                hasPinSet = uiState.accountProfile?.pinVerifier != null,
                isDeviceLockAvailable = uiState.isDeviceSecureLockAvailable,
                onRequestSystemUnlock = onRequestSystemUnlock,
                onVerifyPinUnlock = onVerifyPinUnlock
            )
        }
    }
}

@Composable
private fun HomeTabbedWorkspace(
    uiState: FileTransferUiState,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onSelectHomeTab: (Int) -> Unit,
    onNavigate: (AppDestination) -> Unit,
    onRefreshStorage: () -> Unit,
    onCleanAppCache: () -> Unit,
    onOpenAccountDialog: () -> Unit,
    onOpenSecurityDialog: () -> Unit,
    onOpenServerDialog: () -> Unit,
    onSelectConnectionPreference: (ConnectionPreference) -> Unit,
    onSelectOfflineWifi: () -> Unit,
    onOpenServerlessDialog: () -> Unit,
    onOpenShareToPcDialog: () -> Unit,
    onOpenQuickConnect: (Int) -> Unit,
    onConnectToNearbyPeer: (DiscoveredNearbyPeer) -> Unit,
    onConnectionCodeChanged: (String) -> Unit,
    onClearCodeInput: () -> Unit,
    onSendClicked: () -> Unit,
    onReceiveClicked: () -> Unit,
    onShareConnectionInvite: () -> Unit,
    onCopyCodeClicked: (String) -> Unit,
    onResetSessionClicked: () -> Unit,
    onPickPhotosToSend: () -> Unit,
    onPickVideosToSend: () -> Unit,
    onPickAudioToSend: () -> Unit,
    onOpenAppsPicker: () -> Unit,
    onPickFilesToSend: () -> Unit,
    onRequestProximityPermissions: () -> Unit = {},
    onRefreshNearbyScan: () -> Unit = {},
    onToggleInstantHotspot: () -> Unit = {},
    onOpenBubbleShare: () -> Unit = {},
    onBubbleRefreshMedia: () -> Unit = {},
    onBubbleSelectCategory: (com.filetransfer.app.data.BubbleMediaCategory) -> Unit = {},
    onBubbleToggleMultiSelect: () -> Unit = {},
    onBubbleToggleItemSelection: (String) -> Unit = {},
    onBubblePickFolder: () -> Unit = {},
    onBubbleUpdateSettings: (com.filetransfer.app.data.BubbleSettings) -> Unit = {},
    onBubbleToggleSystemOverlay: (Boolean) -> Unit = {},
    onBubbleEmitHover: (String, com.filetransfer.app.data.BubbleMediaItem, String, Int, Long) -> Unit = { _, _, _, _, _ -> },
    onBubbleEmitHeartbeat: (String) -> Unit = {},
    onBubbleEmitCancel: (String) -> Unit = {},
    onBubbleCommitSend: (String, List<com.filetransfer.app.data.BubbleMediaItem>, String) -> Unit = { _, _, _ -> },
    onBubbleDroppedUris: (List<android.net.Uri>) -> Unit = {},
    onBubbleDismissOverlay: () -> Unit = {},
    onBubbleOpenReceived: () -> Unit = {},
    onBubbleShareReceived: () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        MinimalTopHeader(
            uiState = uiState,
            isDarkTheme = isDarkTheme,
            onToggleTheme = onToggleTheme,
            onOpenSecurityDialog = onOpenSecurityDialog,
            onOpenAccountDialog = onOpenAccountDialog,
            onOpenBubbleShare = onOpenBubbleShare
        )

        AnimatedContent(
            targetState = uiState.selectedHomeTab,
            transitionSpec = {
                fadeIn(tween(200)) togetherWith fadeOut(tween(150))
            },
            label = "homeTabContent",
            modifier = Modifier.weight(1f)
        ) { tab ->
            when (tab) {
                0 -> TransferHomeTab(
                    uiState = uiState,
                    onSelectHomeTab = onSelectHomeTab,
                    onNavigate = onNavigate,
                    onOpenServerDialog = onOpenServerDialog,
                    onSelectConnectionPreference = onSelectConnectionPreference,
                    onOpenServerlessDialog = onOpenServerlessDialog,
                    onOpenShareToPcDialog = onOpenShareToPcDialog,
                    onOpenQuickConnect = onOpenQuickConnect,
                    onConnectionCodeChanged = onConnectionCodeChanged,
                    onClearCodeInput = onClearCodeInput,
                    onSendClicked = onSendClicked,
                    onReceiveClicked = onReceiveClicked,
                    onShareConnectionInvite = onShareConnectionInvite,
                    onCopyCodeClicked = onCopyCodeClicked,
                    onResetSessionClicked = onResetSessionClicked,
                    onPickPhotosToSend = onPickPhotosToSend,
                    onPickVideosToSend = onPickVideosToSend,
                    onPickAudioToSend = onPickAudioToSend,
                    onOpenAppsPicker = onOpenAppsPicker,
                    onPickFilesToSend = onPickFilesToSend
                )

                1 -> NearbyRadarTab(
                    uiState = uiState,
                    onConnectToNearbyPeer = onConnectToNearbyPeer,
                    onOpenQuickConnect = onOpenQuickConnect,
                    onOpenServerlessDialog = onOpenServerlessDialog,
                    onOpenShareToPcDialog = onOpenShareToPcDialog,
                    onOpenServerDialog = onOpenServerDialog,
                    onRequestProximityPermissions = onRequestProximityPermissions,
                    onRefreshNearbyScan = onRefreshNearbyScan,
                    onToggleInstantHotspot = onToggleInstantHotspot
                )

                else -> SpaceAndProfileTab(
                    uiState = uiState,
                    isDarkTheme = isDarkTheme,
                    onToggleTheme = onToggleTheme,
                    onRefreshStorage = onRefreshStorage,
                    onCleanAppCache = onCleanAppCache,
                    onNavigateManageStorage = { onNavigate(AppDestination.MANAGE_STORAGE) },
                    onOpenAccountDialog = onOpenAccountDialog,
                    onOpenSecurityDialog = onOpenSecurityDialog
                )
            }
        }
    }
}

@Composable
private fun MinimalTopHeader(
    uiState: FileTransferUiState,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onOpenSecurityDialog: () -> Unit,
    onOpenAccountDialog: () -> Unit,
    onOpenBubbleShare: () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = PrimaryBlue.copy(alpha = 0.14f),
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_app_logo),
                        contentDescription = null,
                        tint = Color.Unspecified,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "FILE TRANSFER",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    letterSpacing = (-0.2).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    uiState.isPeerConnected || uiState.isE2eeActive -> SuccessGreen
                                    uiState.isDiscoveringLocal -> WarningAmber
                                    else -> MaterialTheme.colorScheme.primary
                                }
                            )
                    )
                    Text(
                        text = when {
                            uiState.connectedPeerName != null -> "Connected • ${uiState.connectedPeerName}"
                            uiState.isDiscoveringLocal -> "Connecting..."
                            uiState.serverUrl.isNotBlank() && uiState.connectionPreference == ConnectionPreference.REMOTE_WEBRTC_P2P -> "Cloud P2P mode"
                            else -> "Nearby Wi-Fi mode"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                onClick = onOpenBubbleShare,
                shape = RoundedCornerShape(10.dp),
                color = PrimaryBlue.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.35f)),
                modifier = Modifier.height(36.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_bubble_drop),
                        contentDescription = "Open Bubble Share",
                        tint = Color.Unspecified,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Bubble",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
            }

            Surface(
                onClick = onOpenAccountDialog,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    AnimatedAvatarLogo(
                        avatar = uiState.selectedAvatar,
                        size = 30.dp,
                        animateRing = uiState.accountProfile != null
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferHomeTab(
    uiState: FileTransferUiState,
    onSelectHomeTab: (Int) -> Unit,
    onNavigate: (AppDestination) -> Unit,
    onOpenServerDialog: () -> Unit,
    onSelectConnectionPreference: (ConnectionPreference) -> Unit,
    onOpenServerlessDialog: () -> Unit,
    onOpenShareToPcDialog: () -> Unit,
    onOpenQuickConnect: (Int) -> Unit,
    onConnectionCodeChanged: (String) -> Unit,
    onClearCodeInput: () -> Unit,
    onSendClicked: () -> Unit,
    onReceiveClicked: () -> Unit,
    onShareConnectionInvite: () -> Unit,
    onCopyCodeClicked: (String) -> Unit,
    onResetSessionClicked: () -> Unit,
    onPickPhotosToSend: () -> Unit,
    onPickVideosToSend: () -> Unit,
    onPickAudioToSend: () -> Unit,
    onOpenAppsPicker: () -> Unit,
    onPickFilesToSend: () -> Unit,
    onRequestProximityPermissions: () -> Unit = {},
    onRefreshNearbyScan: () -> Unit = {},
    onToggleInstantHotspot: () -> Unit = {},
    onOpenBubbleShare: () -> Unit = {},
    onBubbleRefreshMedia: () -> Unit = {},
    onBubbleSelectCategory: (com.filetransfer.app.data.BubbleMediaCategory) -> Unit = {},
    onBubbleToggleMultiSelect: () -> Unit = {},
    onBubbleToggleItemSelection: (String) -> Unit = {},
    onBubblePickFolder: () -> Unit = {},
    onBubbleUpdateSettings: (com.filetransfer.app.data.BubbleSettings) -> Unit = {},
    onBubbleToggleSystemOverlay: (Boolean) -> Unit = {},
    onBubbleEmitHover: (String, com.filetransfer.app.data.BubbleMediaItem, String, Int, Long) -> Unit = { _, _, _, _, _ -> },
    onBubbleEmitHeartbeat: (String) -> Unit = {},
    onBubbleEmitCancel: (String) -> Unit = {},
    onBubbleCommitSend: (String, List<com.filetransfer.app.data.BubbleMediaItem>, String) -> Unit = { _, _, _ -> },
    onBubbleDroppedUris: (List<android.net.Uri>) -> Unit = {},
    onBubbleDismissOverlay: () -> Unit = {},
    onBubbleOpenReceived: () -> Unit = {},
    onBubbleShareReceived: () -> Unit = {}
) {
    val isRemoteSelected = uiState.connectionPreference == ConnectionPreference.REMOTE_WEBRTC_P2P
    val activePairCode = uiState.generatedCode ?: uiState.activeReceiveCode
    var showAdvancedConnections by remember { mutableStateOf(false) }
    val recentFormatter = remember { SimpleDateFormat("dd MMM • hh:mm a", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Clean Connection Status & Verified Mode Toggle
        if (!uiState.statusBannerMessage.isNullOrBlank() || uiState.isPeerConnected) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (uiState.isPeerConnected) SuccessGreen.copy(alpha = 0.12f)
                else MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(
                    1.dp,
                    if (uiState.isPeerConnected) SuccessGreen.copy(alpha = 0.4f)
                    else MaterialTheme.colorScheme.outlineVariant
                ),
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (uiState.isPeerConnected) SuccessGreen else MaterialTheme.colorScheme.primary)
                    )
                    Text(
                        text = uiState.statusBannerMessage?.takeIf { it.isNotBlank() }
                            ?: "Connected to ${uiState.connectedPeerName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 2. Primary Send & Receive Actions
        Row(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HeroActionTile(
                title = if (uiState.hasQueuedOutgoing) "Send (${uiState.transfers.size})" else "Send",
                subtitle = if (uiState.isPeerConnected) "Pick files to send" else "Create pairing code",
                iconRes = R.drawable.ic_send_plane,
                accentColor = PrimaryBlue,
                isPrimary = true,
                onClick = {
                    if (uiState.isPeerConnected || uiState.hasQueuedOutgoing) {
                        onNavigate(AppDestination.TRANSFER_PROCESS)
                    } else {
                        onSendClicked()
                    }
                },
                modifier = Modifier.weight(1f)
            )
            HeroActionTile(
                title = "Receive",
                subtitle = if (uiState.isCodeInputComplete) "Connect ${uiState.connectionCodeInput}" else "Enter code or QR",
                iconRes = R.drawable.ic_download,
                accentColor = SecondaryEmerald,
                isPrimary = false,
                onClick = {
                    if (uiState.isPeerConnected || uiState.transfers.isNotEmpty()) {
                        onNavigate(AppDestination.TRANSFER_PROCESS)
                    } else if (uiState.isCodeInputComplete) {
                        onReceiveClicked()
                    } else {
                        onOpenQuickConnect(2)
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }

        // 3. Active Session Card (only shown when session or transfer exists)
        if (activePairCode != null || uiState.isPeerConnected || uiState.transfers.isNotEmpty()) {
            ActiveSessionCard(
                uiState = uiState,
                code = activePairCode,
                onCopyCode = { if (activePairCode != null) onCopyCodeClicked(activePairCode) },
                onShareInvite = onShareConnectionInvite,
                onOpenQr = { onOpenQuickConnect(1) },
                onOpenTransferView = { onNavigate(AppDestination.TRANSFER_PROCESS) },
                onResetSession = onResetSessionClicked
            )
        }

        // 4. 6-Digit Pairing Code + QR + Find Nearby + Quick Send Shortcuts
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                ConnectionCodeInput(
                    code = uiState.connectionCodeInput,
                    errorMessage = uiState.inputError,
                    onCodeChanged = onConnectionCodeChanged,
                    onClearClicked = onClearCodeInput,
                    onDoneClicked = onReceiveClicked,
                    onScanQrClicked = { onOpenQuickConnect(2) },
                    onNearbyRadarClicked = { onSelectHomeTab(1) }
                )

                if (uiState.isCodeInputComplete) {
                    Button(
                        onClick = onReceiveClicked,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text(
                            text = "Connect to ${uiState.connectionCodeInput.chunked(3).joinToString(" ")}",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Quick Send",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        QuickCategoryIcon(
                            label = "Photos",
                            iconRes = R.drawable.ic_image,
                            tint = Color(0xFF3B82F6),
                            onClick = onPickPhotosToSend
                        )
                        QuickCategoryIcon(
                            label = "Videos",
                            iconRes = R.drawable.ic_videocam,
                            tint = Color(0xFF8B5CF6),
                            onClick = onPickVideosToSend
                        )
                        QuickCategoryIcon(
                            label = "Audio",
                            iconRes = R.drawable.ic_music,
                            tint = Color(0xFFEC4899),
                            onClick = onPickAudioToSend
                        )
                        QuickCategoryIcon(
                            label = "Apps",
                            iconRes = R.drawable.ic_apps,
                            tint = Color(0xFF10B981),
                            onClick = onOpenAppsPicker
                        )
                        QuickCategoryIcon(
                            label = "Files",
                            iconRes = R.drawable.ic_attach_file,
                            tint = Color(0xFFF59E0B),
                            onClick = onPickFilesToSend
                        )
                    }
                }
            }
        }

        // 5. Compact Recent Transfers Preview
        if (uiState.recentActivities.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Recent Transfers",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        TextButton(
                            onClick = { onSelectHomeTab(2) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("View All", fontSize = 12.sp)
                        }
                    }
                    uiState.recentActivities.take(3).forEach { act ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = if (act.direction == "send") "↑" else "↓",
                                fontWeight = FontWeight.Bold,
                                color = if (act.direction == "send") MaterialTheme.colorScheme.primary else SuccessGreen
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = act.fileName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${act.peerName} • ${recentFormatter.format(Date(act.timestampMs))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = FileTransferViewModel.formatBytes(act.totalBytes),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // 6. Collapsible Advanced Connection Options (keeps Home clean & clutter-free)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showAdvancedConnections = !showAdvancedConnections }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Advanced Connection Options",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Wi-Fi, Hotspot, Direct IP, Cloud P2P & Browser",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = if (showAdvancedConnections) "Hide" else "Show",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (showAdvancedConnections) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ModePillOption(
                                label = "Wi-Fi / Local",
                                selected = !isRemoteSelected,
                                onClick = { onSelectConnectionPreference(ConnectionPreference.AUTO_WIFI) },
                                modifier = Modifier.weight(1f)
                            )
                            ModePillOption(
                                label = "Cloud P2P",
                                selected = isRemoteSelected,
                                onClick = { onSelectConnectionPreference(ConnectionPreference.REMOTE_WEBRTC_P2P) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    RouteListRow(
                        title = "Instant Offline Hotspot",
                        subtitle = "Direct Wi-Fi link with no router needed",
                        iconRes = R.drawable.ic_bolt,
                        tint = PrimaryBlue,
                        onClick = onToggleInstantHotspot
                    )
                    RouteListRow(
                        title = "Direct IP & Port",
                        subtitle = "Connect manually over same Wi-Fi",
                        iconRes = R.drawable.ic_qr_scan,
                        tint = MintTeal,
                        onClick = { onOpenQuickConnect(0) }
                    )
                    RouteListRow(
                        title = "Browser Sharing (Share to PC)",
                        subtitle = "Open transfer session on any desktop browser",
                        iconRes = R.drawable.ic_laptop,
                        tint = PrimaryBlue,
                        onClick = onOpenShareToPcDialog
                    )
                    RouteListRow(
                        title = "WhatsApp Zero-Server Link",
                        subtitle = "Exchange Offer/Answer without signaling server",
                        iconRes = R.drawable.ic_bolt,
                        tint = VioletAccent,
                        onClick = onOpenServerlessDialog
                    )
                    RouteListRow(
                        title = "Signaling Server Settings",
                        subtitle = uiState.serverUrl.ifBlank { "Not configured (Offline Wi-Fi mode)" },
                        iconRes = R.drawable.ic_settings,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = onOpenServerDialog
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}

@Composable
private fun ModePillOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
        shadowElevation = if (selected) 2.dp else 0.dp,
        modifier = modifier.height(38.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun HeroActionTile(
    title: String,
    subtitle: String,
    iconRes: Int,
    accentColor: Color,
    isPrimary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgBrush = if (isPrimary) {
        Brush.linearGradient(
            listOf(PrimaryBlue, PrimaryBlueDeep)
        )
    } else {
        null
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        color = if (isPrimary) Color.Transparent else MaterialTheme.colorScheme.surface,
        border = if (isPrimary) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = if (isPrimary) 6.dp else 2.dp,
        modifier = modifier.height(124.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (bgBrush != null) Modifier.background(bgBrush) else Modifier)
                .padding(18.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (isPrimary) Color.White.copy(alpha = 0.2f) else accentColor.copy(alpha = 0.12f),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(id = iconRes),
                            contentDescription = null,
                            tint = if (isPrimary) Color.White else accentColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (isPrimary) Color.White else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = 12.sp,
                        color = if (isPrimary) Color.White.copy(alpha = 0.85f)
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveSessionCard(
    uiState: FileTransferUiState,
    code: String?,
    onCopyCode: () -> Unit,
    onShareInvite: () -> Unit,
    onOpenQr: () -> Unit,
    onOpenTransferView: () -> Unit,
    onResetSession: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (uiState.isPeerConnected) SuccessGreen.copy(alpha = 0.45f)
            else PrimaryBlue.copy(alpha = 0.35f)
        ),
        shadowElevation = 3.dp,
        modifier = Modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (uiState.isPeerConnected) SuccessGreen else PrimaryBlue)
                    )
                    Text(
                        text = uiState.transportRouteLabel
                            ?: if (uiState.isPeerConnected) "Encrypted Session Active" else "Ready to Pair",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (uiState.isPeerConnected) SuccessGreen else PrimaryBlue
                    )
                }
                TextButton(
                    onClick = onResetSession,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "End",
                        style = MaterialTheme.typography.labelMedium,
                        color = WarmCoral
                    )
                }
            }

            if (code != null) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = code.chunked(3).joinToString("  "),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        letterSpacing = 2.sp
                    )
                    uiState.localEndpointHint?.takeIf { it.isNotBlank() }?.let { ep ->
                        Text(
                            text = "Wi-Fi Endpoint: $ep",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onCopyCode,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_content_copy),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (uiState.isCodeCopied) "Copied" else "Copy", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onShareInvite,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Share", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onOpenQr,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_qr_scan),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("QR", fontSize = 12.sp)
                    }
                }
            }

            if (uiState.isPeerConnected || uiState.transfers.isNotEmpty()) {
                Button(
                    onClick = onOpenTransferView,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                ) {
                    Text(
                        text = if (uiState.activeTransferCount > 0) {
                            "Open Live Transfer (${uiState.activeTransferCount} active)"
                        } else {
                            "Open Transfer Workspace"
                        },
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickCategoryIcon(
    label: String,
    iconRes: Int,
    tint: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Surface(
            shape = CircleShape,
            color = tint.copy(alpha = 0.11f),
            modifier = Modifier.size(44.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = label,
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun UtilityActionPill(
    label: String,
    iconRes: Int,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.height(48.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun NearbyRadarTab(
    uiState: FileTransferUiState,
    onConnectToNearbyPeer: (DiscoveredNearbyPeer) -> Unit,
    onOpenQuickConnect: (Int) -> Unit,
    onOpenServerlessDialog: () -> Unit,
    onOpenShareToPcDialog: () -> Unit,
    onOpenServerDialog: () -> Unit,
    onRequestProximityPermissions: () -> Unit = {},
    onRefreshNearbyScan: () -> Unit = {},
    onToggleInstantHotspot: () -> Unit = {},
    onOpenBubbleShare: () -> Unit = {},
    onBubbleRefreshMedia: () -> Unit = {},
    onBubbleSelectCategory: (com.filetransfer.app.data.BubbleMediaCategory) -> Unit = {},
    onBubbleToggleMultiSelect: () -> Unit = {},
    onBubbleToggleItemSelection: (String) -> Unit = {},
    onBubblePickFolder: () -> Unit = {},
    onBubbleUpdateSettings: (com.filetransfer.app.data.BubbleSettings) -> Unit = {},
    onBubbleToggleSystemOverlay: (Boolean) -> Unit = {},
    onBubbleEmitHover: (String, com.filetransfer.app.data.BubbleMediaItem, String, Int, Long) -> Unit = { _, _, _, _, _ -> },
    onBubbleEmitHeartbeat: (String) -> Unit = {},
    onBubbleEmitCancel: (String) -> Unit = {},
    onBubbleCommitSend: (String, List<com.filetransfer.app.data.BubbleMediaItem>, String) -> Unit = { _, _, _ -> },
    onBubbleDroppedUris: (List<android.net.Uri>) -> Unit = {},
    onBubbleDismissOverlay: () -> Unit = {},
    onBubbleOpenReceived: () -> Unit = {},
    onBubbleShareReceived: () -> Unit = {}
) {
    val transition = rememberInfiniteTransition(label = "nearbyOrbitalRadar")
    val sweepAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = LinearEasing)
        ),
        label = "radarSweep"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600),
            repeatMode = RepeatMode.Reverse
        ),
        label = "radarPulse"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 2.dp,
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Nearby Devices",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = when {
                                    uiState.isPeerConnected -> "Connected • ${uiState.connectedPeerName ?: "Device"}"
                                    !uiState.inputError.isNullOrBlank() -> "Connection failed"
                                    uiState.isDiscoveringLocal -> "Connecting..."
                                    uiState.nearbyPeers.isNotEmpty() -> "${uiState.nearbyPeers.size} device(s) found"
                                    uiState.bleProximityActive -> "Searching (Wi-Fi + BLE)"
                                    else -> "Searching (Wi-Fi / mDNS)"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontSize = 12.sp,
                                color = when {
                                    uiState.isPeerConnected -> SuccessGreen
                                    !uiState.inputError.isNullOrBlank() -> WarmCoral
                                    uiState.nearbyPeers.isNotEmpty() -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            onClick = onRefreshNearbyScan,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_refresh),
                                    contentDescription = "Refresh Radar",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        Surface(
                            onClick = { onOpenQuickConnect(2) },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_qr_scan),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Scan QR",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                if (!uiState.hasProximityPermissions) {
                    Surface(
                        onClick = onRequestProximityPermissions,
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Allow Bluetooth & Nearby Wi-Fi for AirDrop proximity",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "Allow",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                } else if (!uiState.isBluetoothEnabled || uiState.needsLegacyLocationToggle) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = WarningAmber.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (!uiState.isBluetoothEnabled) {
                                "Bluetooth is OFF — turn ON Bluetooth in Quick Settings for AirDrop proximity (Wi-Fi radar stays active)."
                            } else {
                                "Turn ON Location toggle in Quick Settings so Android <=12 allows Wi-Fi & BLE discovery."
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }

                // Concentric Orbital Radar
                Box(
                    modifier = Modifier
                        .size(216.dp)
                        .padding(4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val maxR = size.minDimension * 0.46f

                        listOf(0.38f, 0.68f, 1.0f).forEach { factor ->
                            drawCircle(
                                color = PrimaryBlue.copy(alpha = 0.14f),
                                radius = maxR * factor,
                                center = Offset(cx, cy),
                                style = Stroke(width = 1.4.dp.toPx())
                            )
                        }

                        rotate(sweepAngle, pivot = Offset(cx, cy)) {
                            drawArc(
                                brush = Brush.sweepGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.Transparent,
                                        PrimaryBlue.copy(alpha = 0.22f)
                                    )
                                ),
                                startAngle = 0f,
                                sweepAngle = 80f,
                                useCenter = true,
                                topLeft = Offset(cx - maxR, cy - maxR),
                                size = androidx.compose.ui.geometry.Size(maxR * 2, maxR * 2)
                            )
                            drawLine(
                                color = PrimaryBlue.copy(alpha = 0.55f),
                                start = Offset(cx, cy),
                                end = Offset(cx + maxR * cos(0f), cy + maxR * sin(0f)),
                                strokeWidth = 2.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }

                        drawCircle(
                            color = PrimaryBlue.copy(alpha = 0.14f),
                            radius = 28.dp.toPx() * pulse,
                            center = Offset(cx, cy)
                        )
                    }

                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(2.dp, PrimaryBlue),
                        shadowElevation = 4.dp,
                        modifier = Modifier.size(54.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            AnimatedAvatarLogo(
                                avatar = uiState.selectedAvatar,
                                size = 44.dp,
                                animateRing = false
                            )
                        }
                    }
                }

                if (uiState.nearbyPeers.isEmpty()) {
                    Text(
                        text = when {
                            !uiState.inputError.isNullOrBlank() -> "Connection failed: ${uiState.inputError}"
                            uiState.isPeerConnected -> "Connected to ${uiState.connectedPeerName ?: "device"}."
                            uiState.isDiscoveringLocal -> "Connecting to device..."
                            else -> "No devices found yet. Keep both devices open on Nearby or tap Send on one device."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = 12.sp,
                        color = if (!uiState.inputError.isNullOrBlank()) WarmCoral else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        uiState.nearbyPeers.forEach { peer ->
                            Surface(
                                onClick = { onConnectToNearbyPeer(peer) },
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    AnimatedAvatarLogo(avatar = peer.avatar, size = 38.dp, animateRing = false)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = peer.name,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Code ${peer.code} • ${peer.proximityLabel}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        text = "Connect",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Offline Zero-Data Hotspot Card (works across Android, iPhone, Mac & Windows with NO router)
        val hs = uiState.hotspotState
        val hsQr = remember(hs.wifiQrString) {
            hs.wifiQrString?.let { QrCodeHelper.generateQrBitmap(it, 240) }
        }
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                1.dp,
                if (hs.isActive) SuccessGreen.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant
            ),
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (hs.isActive) "Offline Hotspot Active" else "Instant Offline Hotspot",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (hs.isActive) {
                                "iPhone, Mac, Windows & Android can join with 0 internet"
                            } else {
                                "Create direct Wi-Fi link when no router is nearby"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = onToggleInstantHotspot,
                        enabled = !hs.isStarting,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (hs.isActive) WarmCoral else PrimaryBlue
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        if (hs.isStarting) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(
                                text = if (hs.isActive) "Turn Off" else "Create Hotspot",
                                color = Color.White,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
                if (hs.isActive && !hs.ssid.isNullOrBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (hsQr != null) {
                            Image(
                                bitmap = hsQr,
                                contentDescription = "Wi-Fi Hotspot QR",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .size(88.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White)
                                    .padding(4.dp)
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Wi-Fi: ${hs.ssid}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Password: ${hs.passphrase ?: "-"}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SuccessGreen,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Scan QR with iPhone/Android or auto-connect via BLE",
                                style = MaterialTheme.typography.bodyMedium,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Direct Connection Options (collapsed by default to reduce clutter)
        var showAdvancedRoutes by remember { mutableStateOf(false) }
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showAdvancedRoutes = !showAdvancedRoutes }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Advanced Connection Options",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (showAdvancedRoutes) "Hide" else "Show",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (showAdvancedRoutes) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    RouteListRow(
                        title = "WhatsApp Direct Link",
                        subtitle = "Pair with Offer/Answer link without a central server",
                        iconRes = R.drawable.ic_bolt,
                        tint = VioletAccent,
                        onClick = onOpenServerlessDialog
                    )
                    RouteListRow(
                        title = "Share to PC / Laptop Browser",
                        subtitle = "Open local transfer address on desktop browser",
                        iconRes = R.drawable.ic_laptop,
                        tint = PrimaryBlue,
                        onClick = onOpenShareToPcDialog
                    )
                    RouteListRow(
                        title = "QR & Direct IP / Port",
                        subtitle = "Show your QR code or enter peer IP manually",
                        iconRes = R.drawable.ic_qr_scan,
                        tint = MintTeal,
                        onClick = { onOpenQuickConnect(0) }
                    )
                    RouteListRow(
                        title = "Cloud Signaling Server URL",
                        subtitle = uiState.serverUrl.ifBlank { "Offline Wi-Fi mode (tap to configure)" },
                        iconRes = R.drawable.ic_settings,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = onOpenServerDialog
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}

@Composable
private fun RouteListRow(
    title: String,
    subtitle: String,
    iconRes: Int,
    tint: Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = tint.copy(alpha = 0.14f),
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(id = iconRes),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                painter = painterResource(id = R.drawable.ic_open_in_new),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun SpaceAndProfileTab(
    uiState: FileTransferUiState,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onRefreshStorage: () -> Unit,
    onCleanAppCache: () -> Unit,
    onNavigateManageStorage: () -> Unit,
    onOpenAccountDialog: () -> Unit,
    onOpenSecurityDialog: () -> Unit
) {
    val formatter = remember { SimpleDateFormat("dd MMM • hh:mm a", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Profile Card
        Surface(
            onClick = onOpenAccountDialog,
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 2.dp,
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                AnimatedAvatarLogo(
                    avatar = uiState.selectedAvatar,
                    size = 54.dp,
                    animateRing = uiState.accountProfile != null
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = uiState.accountProfile?.displayName ?: "Sign in with Google",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = uiState.accountProfile?.email
                            ?: "Tap to pick your Google account & customize avatar",
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = if (uiState.accountProfile != null) "Manage" else "Sign In",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // Storage Card
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 2.dp,
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    StorageGaugeRing(
                        percent = uiState.storageStats.usedPercent,
                        size = 76.dp,
                        strokeWidth = 9.dp
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "Device Storage",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${FileTransferViewModel.formatBytes(uiState.storageStats.usedBytes)} used of ${FileTransferViewModel.formatBytes(uiState.storageStats.totalBytes)}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${FileTransferViewModel.formatBytes(uiState.storageStats.freeBytes)} available",
                            style = MaterialTheme.typography.labelMedium,
                            color = SuccessGreen
                        )
                    }
                    IconButton(onClick = onRefreshStorage) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_refresh),
                            contentDescription = "Refresh Storage",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onCleanAppCache,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Clean Cache", fontSize = 13.sp)
                    }
                    Button(
                        onClick = onNavigateManageStorage,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Explore Files", color = Color.White, fontSize = 13.sp)
                    }
                }
            }
        }

        // Security & Appearance quick tiles
        Row(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            UtilityActionPill(
                label = if (uiState.isAppLockEnabled) "App Lock: ON" else "App Lock & Vault",
                iconRes = R.drawable.ic_security,
                tint = if (uiState.isAppLockEnabled) SuccessGreen else PrimaryBlue,
                onClick = onOpenSecurityDialog,
                modifier = Modifier.weight(1f)
            )
            UtilityActionPill(
                label = if (isDarkTheme) "Light Theme" else "Dark Theme",
                iconRes = if (isDarkTheme) R.drawable.ic_light_mode else R.drawable.ic_dark_mode,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = onToggleTheme,
                modifier = Modifier.weight(1f)
            )
        }

        // Recent Transfer History
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Recent Activity",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (uiState.recentActivities.isEmpty()) {
                    Text(
                        text = "Your recent sent and received transfers will appear here.",
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    uiState.recentActivities.take(10).forEach { act ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = (if (act.direction == "send") PrimaryBlue else SuccessGreen).copy(alpha = 0.12f),
                                modifier = Modifier.size(34.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(
                                            id = if (act.direction == "send") R.drawable.ic_send_plane else R.drawable.ic_download
                                        ),
                                        contentDescription = null,
                                        tint = if (act.direction == "send") PrimaryBlue else SuccessGreen,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = act.fileName,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${if (act.direction == "send") "Sent to" else "From"} ${act.peerName} • ${formatter.format(Date(act.timestampMs))}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = FileTransferViewModel.formatBytes(act.totalBytes),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
    }
}

@Composable
private fun MinimalCapsuleBottomBar(
    selectedTab: Int,
    nearbyCount: Int,
    activeTransfers: Int,
    onSelectTab: (Int) -> Unit,
    onOpenLiveTransfer: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 10.dp,
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .height(64.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                BottomCapsuleTabItem(
                    label = "Transfer",
                    iconRes = R.drawable.ic_home_nav,
                    badgeCount = activeTransfers,
                    selected = selectedTab == 0,
                    onClick = {
                        if (selectedTab == 0 && activeTransfers > 0) {
                            onOpenLiveTransfer()
                        } else {
                            onSelectTab(0)
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                BottomCapsuleTabItem(
                    label = "Nearby",
                    iconRes = R.drawable.ic_swap_horiz,
                    badgeCount = nearbyCount,
                    selected = selectedTab == 1,
                    onClick = { onSelectTab(1) },
                    modifier = Modifier.weight(1f)
                )
                BottomCapsuleTabItem(
                    label = "Profile",
                    iconRes = R.drawable.ic_person_nav,
                    badgeCount = 0,
                    selected = selectedTab == 2,
                    onClick = { onSelectTab(2) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun BottomCapsuleTabItem(
    label: String,
    iconRes: Int,
    badgeCount: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val activeColor = MaterialTheme.colorScheme.primary
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) activeColor.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = label,
                tint = if (selected) activeColor else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp)
            )
            Text(
                text = if (badgeCount > 0) "$label ($badgeCount)" else label,
                style = MaterialTheme.typography.labelLarge,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) activeColor else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ServerConfigDialog(
    currentUrl: String,
    isTesting: Boolean,
    healthResult: String?,
    onTest: (String) -> Unit,
    onSave: (String) -> Unit,
    onUseOfflineWifi: () -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember(currentUrl) { mutableStateOf(currentUrl) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        OpaqueModalContainer(
            shape = RoundedCornerShape(24.dp),
            accentBorder = PrimaryBlue
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "500+ km Signaling & Relay Server",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Default Cloudflare Workers + TURN server lets devices pair anywhere across cities cleanly.",
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    label = { Text("Server URL") },
                    placeholder = { Text(FileTransferViewModel.DEFAULT_REMOTE_SIGNALING_URL) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (!healthResult.isNullOrBlank()) {
                    Text(
                        text = healthResult,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            draft = FileTransferViewModel.DEFAULT_REMOTE_SIGNALING_URL
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Default Cloud", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            onUseOfflineWifi()
                            onDismiss()
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Offline Wi-Fi", fontSize = 12.sp)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    TextButton(
                        onClick = { onTest(draft) },
                        enabled = !isTesting
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Test")
                        }
                    }
                    Button(
                        onClick = { onSave(draft) },
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Save", color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShareToPcDialog(
    localEndpoint: String?,
    generatedCode: String?,
    onStartHostSession: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val qrBitmap = remember(localEndpoint, generatedCode) {
        if (!localEndpoint.isNullOrBlank() && !generatedCode.isNullOrBlank()) {
            val payload = "filetransfer://pair?code=$generatedCode&ep=$localEndpoint"
            QrCodeHelper.generateQrBitmap(payload, 360)
        } else {
            null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share to PC / Laptop Browser") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (localEndpoint.isNullOrBlank() || generatedCode.isNullOrBlank()) {
                    Text(
                        text = "Tap 'Start Session' below to host a local Wi-Fi transfer code that any browser on the same Wi-Fi can join.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap,
                            contentDescription = "PC Share QR",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .size(170.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                        )
                    }
                    Text(
                        text = "Pair Code: ${generatedCode.chunked(3).joinToString(" ")}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "WebSocket Endpoint: $localEndpoint",
                        style = MaterialTheme.typography.labelMedium,
                        color = PrimaryBlue
                    )
                }
            }
        },
        confirmButton = {
            if (localEndpoint.isNullOrBlank() || generatedCode.isNullOrBlank()) {
                Button(
                    onClick = {
                        onStartHostSession()
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue)
                ) {
                    Text("Start Session", color = Color.White)
                }
            } else {
                Button(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("PC Endpoint", localEndpoint))
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue)
                ) {
                    Text("Copy Endpoint", color = Color.White)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun AppLockScreenOverlay(
    hasPinSet: Boolean,
    isDeviceLockAvailable: Boolean,
    onRequestSystemUnlock: () -> Unit,
    onVerifyPinUnlock: (String) -> Unit
) {
    var pinDraft by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 12.dp,
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = PrimaryBlue.copy(alpha = 0.14f),
                    modifier = Modifier.size(64.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_lock),
                            contentDescription = null,
                            tint = PrimaryBlue,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
                Text(
                    text = "FILE TRANSFER Locked",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Verify your identity to open your encrypted vault and transfers.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                if (isDeviceLockAvailable) {
                    Button(
                        onClick = onRequestSystemUnlock,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text("Unlock with Fingerprint / Screen Lock", color = Color.White)
                    }
                }
                if (hasPinSet) {
                    OutlinedTextField(
                        value = pinDraft,
                        onValueChange = { ch ->
                            if (ch.length <= 6 && ch.all { it.isDigit() }) {
                                pinDraft = ch
                            }
                        },
                        singleLine = true,
                        label = { Text("Enter Vault PIN") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = { onVerifyPinUnlock(pinDraft) },
                        enabled = pinDraft.length >= 4,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Unlock with PIN")
                    }
                }
            }
        }
    }
}
