package com.filetransfer.app

import android.app.KeyguardManager
import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.ViewModel
import com.filetransfer.app.data.AccountVaultRepository
import com.filetransfer.app.data.AuthProvider
import com.filetransfer.app.data.AvatarChoice
import com.filetransfer.app.data.BleProximityManager
import com.filetransfer.app.data.BubbleMediaCategory
import com.filetransfer.app.data.BubbleMediaItem
import com.filetransfer.app.data.BubbleMediaRepository
import com.filetransfer.app.data.BubbleOverlayUiState
import com.filetransfer.app.data.BubbleSettings
import com.filetransfer.app.data.BubbleSettingsStore
import com.filetransfer.app.data.BubbleSignalEvent
import com.filetransfer.app.data.BubbleStage
import com.filetransfer.app.data.BubbleStateEngine
import com.filetransfer.app.data.DeviceStorageRepository
import com.filetransfer.app.data.FloatingBubbleSnapshot
import com.filetransfer.app.data.FloatingBubbleStateBus
import com.filetransfer.app.service.FloatingBubbleService
import com.filetransfer.app.data.DeviceStorageStats
import com.filetransfer.app.data.DiscoveredNearbyPeer
import com.filetransfer.app.data.IncomingBatchOffer
import com.filetransfer.app.data.InstalledAppInfo
import com.filetransfer.app.data.InstalledAppsRepository
import com.filetransfer.app.data.InstantHotspotState
import com.filetransfer.app.data.LanWebSocketClient
import com.filetransfer.app.data.LocalFileSpec
import com.filetransfer.app.data.LocalPeerDiscovery
import com.filetransfer.app.data.LocalRelayServer
import com.filetransfer.app.data.MediaStoreFileBridge
import com.filetransfer.app.data.ParsedQrPayload
import com.filetransfer.app.data.RelayListener
import com.filetransfer.app.data.RelayTransferClient
import com.filetransfer.app.data.ServerlessRtcCodec
import com.filetransfer.app.data.TransferActivityEntry
import com.filetransfer.app.data.TransferItemMetadata
import com.filetransfer.app.data.UserAccountProfile
import com.filetransfer.app.data.VaultJsonCodec
import com.filetransfer.app.data.WebRtcPeerEngine
import com.filetransfer.app.data.WifiDirectHotspotManager
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class FileTransferViewModel(
    private val codeGenerator: ConnectionCodeGenerator = ConnectionCodeGenerator()
) : ViewModel() {

    private val _uiState = MutableStateFlow(FileTransferUiState())
    val uiState: StateFlow<FileTransferUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 24)
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()

    private var appContext: Context? = null
    private var relayClient: RelayTransferClient? = null
    private var localRelayServer: LocalRelayServer? = null
    private var peerDiscovery: LocalPeerDiscovery? = null
    private var bleProximity: BleProximityManager? = null
    private var hotspotManager: WifiDirectHotspotManager? = null
    private var accountVault: AccountVaultRepository? = null
    private var ioScope: CoroutineScope? = null
    private var discoveryJob: Job? = null
    private var radarJob: Job? = null
    private var bubbleWatchdogJob: Job? = null
    private var pickedBubbleFolderUri: Uri? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    fun attachAndroidPlatform(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        val ioExceptionHandler = CoroutineExceptionHandler { _, throwable ->
            _events.tryEmit(
                UiEvent.ShowToastAndSnackbar(
                    throwable.message?.take(100) ?: "Operation interrupted safely"
                )
            )
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + ioExceptionHandler)
        ioScope = scope
        peerDiscovery = LocalPeerDiscovery(app)
        bleProximity = BleProximityManager(app)
        hotspotManager = WifiDirectHotspotManager(app)
        val vault = AccountVaultRepository(app)
        accountVault = vault
        refreshProximityCapabilities()

        val prefs = try {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        }
        val migratedV121 = prefs?.getBoolean(KEY_CLOUD_MIGRATED_V121, false) ?: false
        val userClearedServer = if (!migratedV121) {
            prefs?.edit()?.putBoolean(KEY_CLOUD_MIGRATED_V121, true)?.putBoolean(KEY_USER_CLEARED_SERVER, false)?.apply()
            false
        } else {
            prefs.getBoolean(KEY_USER_CLEARED_SERVER, false)
        }
        val rawSavedServer = prefs?.getString(KEY_SERVER_URL, "") ?: ""
        val savedServer = if (rawSavedServer.isNotBlank()) {
            rawSavedServer
        } else if (!userClearedServer) {
            DEFAULT_REMOTE_SIGNALING_URL
        } else {
            ""
        }
        val savedPref = when (prefs?.getString(KEY_CONNECTION_PREF, null)) {
            ConnectionPreference.REMOTE_WEBRTC_P2P.name -> ConnectionPreference.REMOTE_WEBRTC_P2P
            ConnectionPreference.AUTO_WIFI.name -> ConnectionPreference.AUTO_WIFI
            else -> ConnectionPreference.AUTO_WIFI
        }
        val guestAvatar = AvatarChoice.fromId(prefs?.getString(KEY_GUEST_AVATAR, null))
        val loadedBubbleSettings = BubbleSettingsStore.load(app)
        val hasOverlayPerm = canDrawOverlaysCompat(app)

        _uiState.update {
            it.copy(
                serverUrl = savedServer,
                connectionPreference = savedPref,
                selectedAvatar = guestAvatar,
                bubbleSettings = loadedBubbleSettings,
                hasSystemOverlayPermission = hasOverlayPerm
            )
        }
        if (loadedBubbleSettings.systemOverlayEnabled && hasOverlayPerm) {
            FloatingBubbleService.start(app)
        }
        refreshBubbleMedia()

        // Load hardware Keystore, private vault profile/history, and OS storage stats off UI Main thread
        scope.launch {
            val savedProfile = try { vault.loadActiveProfile() } catch (_: Throwable) { null }
            val avatar = savedProfile?.avatar ?: guestAvatar
            val activities = try { vault.loadActivities(savedProfile?.uid) } catch (_: Throwable) { emptyList() }
            val friends = try { vault.loadFriends() } catch (_: Throwable) { emptyList() }
            val hardwareEncrypted = try { vault.isHardwareEncrypted } catch (_: Throwable) { false }
            val appLockOn = try { vault.isAppLockEnabled() } catch (_: Throwable) { false }
            val km = try { app.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager } catch (_: Throwable) { null }
            val deviceSecure = try { km?.isDeviceSecure == true } catch (_: Throwable) { false }
            val shouldLockOnStart = appLockOn && (deviceSecure || savedProfile?.pinVerifier != null)
            val stats = try {
                DeviceStorageRepository.readExactDeviceStorage(app)
            } catch (_: Throwable) {
                try { DeviceStorageRepository.readStatFsFallback() } catch (_: Throwable) { _uiState.value.storageStats }
            }
            val media = try {
                DeviceStorageRepository.scanMediaBreakdown(app)
            } catch (_: Throwable) {
                _uiState.value.mediaBreakdown
            }

            _uiState.update { state ->
                state.copy(
                    accountProfile = savedProfile,
                    selectedAvatar = avatar,
                    recentActivities = activities,
                    savedFriends = friends,
                    storageStats = stats,
                    mediaBreakdown = media,
                    isHardwareVaultEncrypted = hardwareEncrypted,
                    isDeviceSecureLockAvailable = deviceSecure,
                    isAppLockEnabled = appLockOn,
                    isAppLocked = shouldLockOnStart
                )
            }
        }

        relayClient = RelayTransferClient(
            fileBridge = MediaStoreFileBridge(app),
            localNameProvider = { _uiState.value.accountProfile?.displayName },
            context = app,
            listener = object : RelayListener {
                override fun onRoomCreated(code: String) {
                    val formatted = formatConnectionCode(code)
                    _uiState.update { state ->
                        state.copy(
                            generatedCode = code,
                            activeReceiveCode = null,
                            mode = TransferMode.SENDING,
                            inputError = null,
                            isCodeCopied = false,
                            connectedPeerName = null,
                            e2eeSafetyCode = null,
                            isE2eeActive = false,
                            localEndpointHint = null,
                            isDiscoveringLocal = false,
                            statusBannerMessage = "Live internet code ready: $formatted",
                            generatedTimestampMs = System.currentTimeMillis()
                        )
                    }
                    _events.tryEmit(UiEvent.ShowToastAndSnackbar("Unique 6-digit connection code: $code"))
                }

                override fun onPeerConnected(code: String, peerName: String) {
                    discoveryJob?.cancel()
                    discoveryJob = null
                    stopRadarScan()
                    acquireTransferLocks()
                    val refreshedFriends = try {
                        vault.upsertFriend(peerName)
                        vault.loadFriends()
                    } catch (_: Throwable) {
                        _uiState.value.savedFriends
                    }
                    _uiState.update { state ->
                        state.copy(
                            connectedPeerName = peerName,
                            isDiscoveringLocal = false,
                            isConnectSheetExpanded = false,
                            isQuickConnectOpen = false,
                            isServerlessSheetOpen = false,
                            serverlessSignalStage = null,
                            serverlessShareText = null,
                            serverlessToken = null,
                            serverlessDeepLink = null,
                            serverlessError = null,
                            inputError = null,
                            savedFriends = refreshedFriends,
                            currentScreen = AppDestination.TRANSFER_PROCESS,
                            statusBannerMessage = "Connected with $peerName"
                        )
                    }
                    _events.tryEmit(UiEvent.ShowToastAndSnackbar("Connected to $peerName"))
                }

                override fun onServerlessSignalReady(
                    kind: String,
                    code: String,
                    shareText: String,
                    token: String,
                    deepLink: String
                ) {
                    _uiState.update { state ->
                        state.copy(
                            generatedCode = if (kind == "offer") code else state.generatedCode,
                            activeReceiveCode = if (kind == "answer") code else state.activeReceiveCode,
                            isServerlessSheetOpen = true,
                            serverlessSignalStage = if (kind == "offer") "offer_ready" else "answer_ready",
                            serverlessShareText = shareText,
                            serverlessToken = token,
                            serverlessDeepLink = deepLink,
                            serverlessError = null,
                            statusBannerMessage = if (kind == "offer") {
                                "P2P Invite ready! Share on WhatsApp (no server needed)."
                            } else {
                                "P2P Reply Answer ready! Send back to Sender on WhatsApp."
                            }
                        )
                    }
                    val toast = if (kind == "offer") {
                        "Offer ready! Share on WhatsApp to connect."
                    } else {
                        "Reply Answer ready! Send back to Sender."
                    }
                    _events.tryEmit(UiEvent.ShowToastAndSnackbar(toast))
                }

                override fun onE2eeEstablished(safetyCode: String) {
                    _uiState.update { state ->
                        val routePrefix = state.transportRouteLabel?.let { "$it • " } ?: ""
                        state.copy(
                            isE2eeActive = true,
                            e2eeSafetyCode = safetyCode,
                            statusBannerMessage = "${routePrefix}E2EE Verified • Key $safetyCode"
                        )
                    }
                }

                override fun onTransportRouteChanged(mode: String, routeLabel: String) {
                    _uiState.update { state ->
                        val banner = when (mode) {
                            "connecting" -> "Negotiating WebRTC P2P with ${state.connectedPeerName ?: "Peer"}..."
                            "p2p" -> "$routeLabel • E2EE Key ${state.e2eeSafetyCode ?: "..."}"
                            "relay" -> "$routeLabel • E2EE Active"
                            else -> state.statusBannerMessage
                        }
                        state.copy(
                            transportRouteMode = mode,
                            transportRouteLabel = routeLabel,
                            statusBannerMessage = banner
                        )
                    }
                }

                override fun onRoomError(message: String) {
                    stopLocalHosting()
                    releaseTransferLocks()
                    _uiState.update { state ->
                        state.copy(
                            mode = TransferMode.IDLE,
                            activeReceiveCode = null,
                            isDiscoveringLocal = false,
                            transportRouteMode = null,
                            transportRouteLabel = null,
                            serverlessSignalStage = if (state.isServerlessSheetOpen) null else state.serverlessSignalStage,
                            serverlessError = if (state.isServerlessSheetOpen) message else null,
                            e2eeSafetyCode = null,
                            isE2eeActive = false,
                            inputError = message,
                            statusBannerMessage = null
                        )
                    }
                    _events.tryEmit(UiEvent.ShowToastAndSnackbar(message))
                }

                override fun onPeerDisconnected() {
                    bubbleWatchdogJob?.cancel()
                    stopLocalHosting()
                    releaseTransferLocks()
                    _uiState.update { state ->
                        state.copy(
                            connectedPeerName = null,
                            incomingOffer = null,
                            mode = TransferMode.IDLE,
                            generatedCode = null,
                            activeReceiveCode = null,
                            localEndpointHint = null,
                            transportRouteMode = null,
                            transportRouteLabel = null,
                            isServerlessSheetOpen = false,
                            serverlessSignalStage = null,
                            serverlessShareText = null,
                            serverlessToken = null,
                            serverlessDeepLink = null,
                            serverlessPeerName = null,
                            serverlessError = null,
                            e2eeSafetyCode = null,
                            isE2eeActive = false,
                            isDiscoveringLocal = false,
                            currentSpeedBytesPerSec = 0L,
                            bubbleOverlayState = BubbleOverlayUiState(stage = BubbleStage.IDLE),
                            currentScreen = if (state.transfers.isNotEmpty()) state.currentScreen else AppDestination.HOME,
                            statusBannerMessage = "Peer disconnected"
                        )
                    }
                    syncFloatingBubbleBus()
                    _events.tryEmit(UiEvent.ShowToastAndSnackbar("Connected device disconnected"))
                }

                override fun onServerUnavailable(error: String) {
                    val currentState = _uiState.value
                    val isReceiveAttempt = currentState.mode == TransferMode.RECEIVING
                    if (!isReceiveAttempt) {
                        val activeClient = relayClient
                        val hadInternetServer = currentState.serverUrl.isNotBlank() &&
                            currentState.connectionPreference != ConnectionPreference.REMOTE_WEBRTC_P2P
                        if (activeClient != null && hadInternetServer) {
                            // Fall back to REAL local Wi-Fi/Hotspot server in Auto Wi-Fi mode
                            val fallbackCode = codeGenerator.nextUniqueCode()
                            val formatted = formatConnectionCode(fallbackCode)
                            startLocalSendHost(
                                client = activeClient,
                                code = fallbackCode,
                                formattedCode = formatted,
                                bannerOverride = "Internet server unreachable — Wi-Fi/Hotspot Code $formatted"
                            )
                            _events.tryEmit(
                                UiEvent.ShowToastAndSnackbar("Server unreachable ($error). Switched to local Wi-Fi/Hotspot.")
                            )
                        } else {
                            hotspotManager?.leaveTemporaryHotspot()
                            LanWebSocketClient.overrideWifiNetwork = null
                            releaseTransferLocks()
                            _uiState.update {
                                it.copy(
                                    mode = TransferMode.IDLE,
                                    generatedCode = null,
                                    isDiscoveringLocal = false,
                                    transportRouteMode = null,
                                    transportRouteLabel = null,
                                    inputError = "Signaling server unreachable: $error"
                                )
                            }
                            _events.tryEmit(UiEvent.ShowToastAndSnackbar("Server unreachable: $error"))
                        }
                    } else {
                        hotspotManager?.leaveTemporaryHotspot()
                        LanWebSocketClient.overrideWifiNetwork = null
                        releaseTransferLocks()
                        val friendlyMsg = when {
                            error.contains("Mobile Data", ignoreCase = true) || error.contains("10.", ignoreCase = true) -> {
                                "બંને ફોન એક જ Wi-Fi / Hotspot પર નથી! (Phone is on Mobile Data). Connect both phones to the same Wi-Fi or turn ON Hotspot on the sender phone."
                            }
                            error.contains("AP isolation", ignoreCase = true) || error.contains("cannot reach", ignoreCase = true) -> {
                                "Wi-Fi router isolating devices. Turn ON Hotspot on one phone and connect the other phone to it."
                            }
                            else -> "Unable to connect: $error"
                        }
                        _uiState.update {
                            it.copy(
                                mode = TransferMode.IDLE,
                                activeReceiveCode = null,
                                isDiscoveringLocal = false,
                                inputError = friendlyMsg,
                                statusBannerMessage = friendlyMsg
                            )
                        }
                        _events.tryEmit(UiEvent.ShowToastAndSnackbar(friendlyMsg))
                    }
                }

                override fun onIncomingOffer(offer: IncomingBatchOffer) {
                    _uiState.update { state ->
                        val newItems = offer.files.map { f ->
                            TransferProgressItem(
                                id = f.id,
                                name = f.name,
                                direction = "receive",
                                bytesTransferred = 0L,
                                totalBytes = f.size,
                                status = ItemTransferStatus.QUEUED,
                                mimeType = f.mimeType
                            )
                        }
                        state.copy(
                            incomingOffer = offer,
                            transfers = state.transfers + newItems,
                            currentScreen = AppDestination.TRANSFER_PROCESS
                        )
                    }
                    _events.tryEmit(
                        UiEvent.ShowToastAndSnackbar("Incoming ${offer.files.size} file(s) ready to save")
                    )
                }

                override fun onFileProgress(
                    fileId: String,
                    direction: String,
                    bytesTransferred: Long,
                    totalBytes: Long,
                    speedBytesPerSec: Long
                ) {
                    _uiState.update { state ->
                        val updated = state.transfers.map { item ->
                            if (item.id == fileId) {
                                item.copy(
                                    bytesTransferred = bytesTransferred,
                                    totalBytes = totalBytes.coerceAtLeast(bytesTransferred),
                                    status = ItemTransferStatus.ACTIVE
                                )
                            } else {
                                item
                            }
                        }
                        state.copy(
                            transfers = updated,
                            currentSpeedBytesPerSec = if (speedBytesPerSec > 0L) speedBytesPerSec else state.currentSpeedBytesPerSec,
                            bubbleOverlayState = if (direction == "receive" && state.bubbleOverlayState.stage == BubbleStage.TRANSFERRING) {
                                state.bubbleOverlayState.copy(
                                    bytesTransferred = bytesTransferred,
                                    totalBytes = totalBytes.coerceAtLeast(bytesTransferred),
                                    speedBytesPerSec = if (speedBytesPerSec > 0L) speedBytesPerSec else state.bubbleOverlayState.speedBytesPerSec
                                )
                            } else {
                                state.bubbleOverlayState
                            }
                        )
                    }
                    syncFloatingBubbleBus()
                }

                override fun onFileCompleted(
                    fileId: String,
                    direction: String,
                    fileName: String,
                    savedUriString: String?
                ) {
                    var completedBytes = 0L
                    val peer = _uiState.value.connectedPeerName ?: "Connected Device"
                    val uid = _uiState.value.accountProfile?.uid ?: "guest"

                    _uiState.update { state ->
                        val updated = state.transfers.map { item ->
                            if (item.id == fileId) {
                                completedBytes = item.totalBytes.coerceAtLeast(item.bytesTransferred)
                                item.copy(
                                    bytesTransferred = completedBytes,
                                    status = ItemTransferStatus.COMPLETED,
                                    localUriString = savedUriString ?: item.localUriString
                                )
                            } else {
                                item
                            }
                        }
                        val hasRemaining = updated.any {
                            it.status == ItemTransferStatus.ACTIVE || it.status == ItemTransferStatus.QUEUED
                        }
                        state.copy(
                            transfers = updated,
                            currentSpeedBytesPerSec = if (hasRemaining) state.currentSpeedBytesPerSec else 0L
                        )
                    }

                    val entry = TransferActivityEntry(
                        id = "act_${UUID.randomUUID().toString().take(8)}",
                        fileName = fileName,
                        peerName = peer,
                        direction = direction,
                        fileCount = 1,
                        totalBytes = completedBytes,
                        timestampMs = System.currentTimeMillis(),
                        status = if (direction == "receive") "Saved" else "Sent",
                        accountUid = uid
                    )
                    try {
                        vault.appendActivity(entry)
                        val refreshed = vault.loadActivities(uid)
                        _uiState.update { it.copy(recentActivities = refreshed) }
                    } catch (_: Throwable) {}
                    refreshStorageStats()

                    val note = if (direction == "receive") "Saved: $fileName" else "Sent: $fileName"
                    _events.tryEmit(UiEvent.ShowToastAndSnackbar(note))
                    if (direction == "receive") {
                        _uiState.update { s ->
                            if (s.bubbleOverlayState.stage == BubbleStage.TRANSFERRING || s.bubbleOverlayState.stage == BubbleStage.EDGE_HOVER) {
                                s.copy(
                                    bubbleOverlayState = s.bubbleOverlayState.copy(
                                        stage = BubbleStage.COMPLETED,
                                        fileName = fileName,
                                        bytesTransferred = completedBytes,
                                        totalBytes = completedBytes,
                                        savedUriString = savedUriString,
                                        sha256Verified = s.bubbleOverlayState.sha256Verified
                                    )
                                )
                            } else s
                        }
                    }
                    syncFloatingBubbleBus()
                }

                override fun onBubbleSignal(event: BubbleSignalEvent) {
                    handleIncomingBubbleSignal(event)
                }

                override fun onFileFailed(fileId: String, direction: String, error: String) {
                    bubbleWatchdogJob?.cancel()
                    _uiState.update { state ->
                        val updated = state.transfers.map { item ->
                            if (item.id == fileId) {
                                item.copy(status = ItemTransferStatus.FAILED, error = error)
                            } else {
                                item
                            }
                        }
                        val hasRemaining = updated.any {
                            it.status == ItemTransferStatus.ACTIVE || it.status == ItemTransferStatus.QUEUED
                        }
                        state.copy(
                            transfers = updated,
                            currentSpeedBytesPerSec = if (hasRemaining) state.currentSpeedBytesPerSec else 0L,
                            bubbleOverlayState = if (direction == "receive" && !hasRemaining) {
                                BubbleOverlayUiState(stage = BubbleStage.IDLE, errorReason = error)
                            } else state.bubbleOverlayState
                        )
                    }
                    syncFloatingBubbleBus()
                }

                override fun onFileCancelled(fileId: String, direction: String) {
                    bubbleWatchdogJob?.cancel()
                    var cancelledName: String? = null
                    _uiState.update { state ->
                        val updated = state.transfers.map { item ->
                            if (item.id == fileId &&
                                item.status != ItemTransferStatus.COMPLETED &&
                                item.status != ItemTransferStatus.CANCELLED
                            ) {
                                cancelledName = item.name
                                item.copy(status = ItemTransferStatus.CANCELLED, error = "Cancelled")
                            } else {
                                item
                            }
                        }
                        val hasRemaining = updated.any {
                            it.status == ItemTransferStatus.ACTIVE || it.status == ItemTransferStatus.QUEUED
                        }
                        state.copy(
                            transfers = updated,
                            currentSpeedBytesPerSec = if (hasRemaining) state.currentSpeedBytesPerSec else 0L,
                            bubbleOverlayState = if (!hasRemaining && state.bubbleOverlayState.stage == BubbleStage.TRANSFERRING) {
                                BubbleOverlayUiState(stage = BubbleStage.IDLE)
                            } else state.bubbleOverlayState
                        )
                    }
                    syncFloatingBubbleBus()
                    cancelledName?.let {
                        _events.tryEmit(UiEvent.ShowToastAndSnackbar("Cancelled: $it"))
                    }
                }

                override fun onTrustGrantReceived(deviceId: String, name: String, os: String, token: String) {
                    val app = appContext ?: return
                    val cur = _uiState.value.bubbleSettings
                    val id = deviceId.ifBlank { "${os}_$name".lowercase().replace(Regex("[^a-z0-9]+"), "_") }
                    val updatedList = buildList {
                        add(
                            com.filetransfer.app.data.TrustedDeviceRecord(
                                id = id,
                                name = name,
                                os = os,
                                trustToken = token,
                                favorite = cur.trustedDevices.firstOrNull { it.id == id }?.favorite ?: false,
                                lastSeenAt = System.currentTimeMillis()
                            )
                        )
                        addAll(cur.trustedDevices.filterNot { it.id == id || it.name.equals(name, ignoreCase = true) })
                    }.take(20)
                    val nextNames = cur.trustedPeerNames + name
                    val nextSettings = cur.copy(trustedPeerNames = nextNames, trustedDevices = updatedList)
                    BubbleSettingsStore.save(app, nextSettings)
                    relayClient?.trustedPeerNames = nextNames
                    _uiState.update { it.copy(bubbleSettings = nextSettings) }
                    _events.tryEmit(UiEvent.ShowToastAndSnackbar("One-time pairing saved for $name"))
                }
            }
        )
        relayClient?.bubbleAutoReceivePaired = loadedBubbleSettings.autoReceivePaired
        relayClient?.receivePolicy = loadedBubbleSettings.receivePolicy
        relayClient?.trustedPeerNames = loadedBubbleSettings.trustedPeerNames
        relayClient?.peerNameProvider = { _uiState.value.connectedPeerName }

        // Keep ViewModel synced when user taps "Hide" on the system floating bubble
        scope.launch {
            var lastHandled = 0L
            FloatingBubbleStateBus.overlayHiddenEvents.collect { ts ->
                if (ts > lastHandled) {
                    lastHandled = ts
                    _uiState.update { s ->
                        s.copy(bubbleSettings = s.bubbleSettings.copy(systemOverlayEnabled = false))
                    }
                }
            }
        }
    }

    fun navigateTo(destination: AppDestination) {
        if (destination == AppDestination.MANAGE_STORAGE || destination == AppDestination.HOME) {
            refreshStorageStats()
        }
        if (destination == AppDestination.MANAGE_STORAGE) {
            preloadInstalledAppsIfEmpty()
        }
        _uiState.update { it.copy(currentScreen = destination) }
    }

    fun refreshStorageStats() {
        val app = appContext ?: return
        val scope = ioScope ?: return
        scope.launch {
            try {
                val stats = DeviceStorageRepository.readExactDeviceStorage(app)
                val media = DeviceStorageRepository.scanMediaBreakdown(app)
                _uiState.update { it.copy(storageStats = stats, mediaBreakdown = media) }
            } catch (_: Throwable) {}
        }
    }

    fun onRequestMediaPermissions() {
        _events.tryEmit(UiEvent.RequestMediaPermissions)
    }

    fun onMediaPermissionResult() {
        refreshStorageStats()
        refreshBubbleMedia()
    }

    fun onCleanAppCache() {
        val app = appContext ?: return
        ioScope?.launch {
            try {
                val freed = DeviceStorageRepository.clearAppCache(app)
                refreshStorageStats()
                _events.tryEmit(
                    UiEvent.ShowToastAndSnackbar("Cleaned ${formatBytes(freed)} app temporary cache")
                )
            } catch (_: Throwable) {
                _events.tryEmit(UiEvent.ShowToastAndSnackbar("Unable to clean cache right now"))
            }
        }
    }

    private fun preloadInstalledAppsIfEmpty() {
        val app = appContext ?: return
        if (_uiState.value.installedApps.isEmpty() && !_uiState.value.isLoadingApps) {
            _uiState.update { it.copy(isLoadingApps = true) }
            ioScope?.launch {
                val loaded = try {
                    InstalledAppsRepository.loadInstalledApps(app)
                } catch (_: Throwable) {
                    emptyList()
                }
                _uiState.update { it.copy(installedApps = loaded, isLoadingApps = false) }
            }
        }
    }

    fun onSelectHomeTab(tabIndex: Int) {
        val clamped = tabIndex.coerceIn(0, 2)
        _uiState.update { it.copy(selectedHomeTab = clamped) }
        if (clamped == 1) {
            startRadarScan()
        } else {
            stopRadarScan()
        }
        if (clamped == 2) {
            refreshStorageStats()
        }
    }

    fun onOpenAccountDialog() {
        _uiState.update { it.copy(isAccountDialogOpen = true, pendingOAuthNoticeProvider = null) }
    }

    fun onCloseAccountDialog() {
        _uiState.update {
            it.copy(
                isAccountDialogOpen = false,
                pendingOAuthNoticeProvider = null,
                pendingGoogleEmail = null,
                pendingGoogleSuggestedName = null
            )
        }
    }

    fun onRequestSystemGoogleSignIn() {
        if (appContext != null) {
            _events.tryEmit(UiEvent.LaunchSystemGoogleAccountPicker)
        }
    }

    fun onDeviceGoogleAccountsFound(emails: List<String>) {
        val clean = emails.map { it.trim() }.filter { it.contains('@') }.distinct()
        _uiState.update { it.copy(deviceGoogleAccounts = clean) }
    }

    fun onGoogleAccountChosenFromSystem(
        email: String,
        displayNameOverride: String? = null,
        verifiedByOAuth: Boolean = false
    ) {
        val cleanEmail = email.trim()
        if (cleanEmail.isEmpty()) return
        val derivedName = displayNameOverride?.trim()?.takeIf { it.isNotBlank() }
            ?: cleanEmail.substringBefore('@')
                .replace('.', ' ')
                .replace('_', ' ')
                .split(' ')
                .filter { it.isNotBlank() }
                .joinToString(" ") { w -> w.replaceFirstChar { c -> c.titlecase(Locale.US) } }
                .ifEmpty { "Google User" }
        _uiState.update {
            it.copy(
                pendingGoogleEmail = cleanEmail,
                pendingGoogleSuggestedName = derivedName,
                pendingOAuthNoticeProvider = if (verifiedByOAuth) "google_oauth" else null
            )
        }
        // Complete sign-in immediately in 1 tap so user doesn't get stuck on an extra confirmation step
        onCompleteAccountLogin(
            displayName = derivedName,
            emailInput = cleanEmail,
            avatar = _uiState.value.selectedAvatar,
            pinOptional = ""
        )
    }

    fun onCompleteAccountLogin(
        displayName: String,
        emailInput: String,
        avatar: AvatarChoice,
        pinOptional: String
    ) {
        val existingProfile = _uiState.value.accountProfile
        val pendingGoogle = _uiState.value.pendingGoogleEmail
        val cleanEmail = (pendingGoogle ?: emailInput).trim().ifEmpty {
            if (existingProfile?.provider == AuthProvider.GOOGLE) existingProfile.email else ""
        }
        val cleanName = displayName.trim().ifEmpty {
            cleanEmail.substringBefore('@').takeIf { it.isNotBlank() } ?: "My Device"
        }
        val provider = when {
            pendingGoogle != null -> AuthProvider.GOOGLE
            existingProfile?.provider == AuthProvider.GOOGLE &&
                cleanEmail.equals(existingProfile.email, ignoreCase = true) -> AuthProvider.GOOGLE
            else -> AuthProvider.DEVICE_LOCK
        }
        val existingPinVerifier = _uiState.value.accountProfile?.pinVerifier
        val cleanPin = pinOptional.filter { it.isDigit() }
        val verifier = when {
            cleanPin.length >= 4 -> VaultJsonCodec.hashVaultPin(cleanPin)
            else -> existingPinVerifier
        }
        val uid = VaultJsonCodec.deterministicAccountUid(provider, cleanEmail, cleanName)
        val profile = UserAccountProfile(
            uid = uid,
            displayName = cleanName,
            email = cleanEmail.ifEmpty { "Hardware Keystore Encrypted" },
            provider = provider,
            avatar = avatar,
            verifiedBySystem = pendingGoogle != null,
            cloudSyncEnabled = false,
            pinVerifier = verifier,
            savedAtMs = System.currentTimeMillis()
        )
        accountVault?.saveActiveProfile(profile)
        val loadedActivities = accountVault?.loadActivities(uid) ?: _uiState.value.recentActivities
        _uiState.update {
            it.copy(
                accountProfile = profile,
                selectedAvatar = avatar,
                recentActivities = loadedActivities,
                pendingGoogleEmail = null,
                pendingGoogleSuggestedName = null,
                pendingOAuthNoticeProvider = null,
                isAccountDialogOpen = false
            )
        }
        val statusMsg = if (provider == AuthProvider.GOOGLE) {
            "Signed in as $cleanName ($cleanEmail)"
        } else {
            "Logged in safely as $cleanName"
        }
        _events.tryEmit(UiEvent.ShowToastAndSnackbar(statusMsg))
    }

    fun onProviderNotConfiguredClicked(providerLabel: String) {
        _uiState.update { it.copy(pendingOAuthNoticeProvider = providerLabel) }
    }

    fun onCreateLocalVaultProfile(displayName: String, avatar: AvatarChoice) {
        onCompleteAccountLogin(displayName, "", avatar, "")
    }

    fun onSignInWithProvider(
        provider: AuthProvider,
        displayName: String,
        email: String,
        avatar: AvatarChoice
    ) {
        val cleanName = displayName.trim().ifEmpty { "${provider.displayLabel} User" }
        val cleanEmail = email.trim().ifEmpty {
            cleanName.lowercase(Locale.US).replace(" ", "") + "@filetransfer.app"
        }
        val uid = VaultJsonCodec.deterministicAccountUid(provider, cleanEmail, cleanName)
        val profile = UserAccountProfile(
            uid = uid,
            displayName = cleanName,
            email = cleanEmail,
            provider = provider,
            avatar = avatar,
            savedAtMs = System.currentTimeMillis()
        )
        accountVault?.saveActiveProfile(profile)
        val loadedActivities = accountVault?.loadActivities(uid) ?: _uiState.value.recentActivities
        _uiState.update {
            it.copy(
                accountProfile = profile,
                selectedAvatar = avatar,
                recentActivities = loadedActivities,
                isAccountDialogOpen = false
            )
        }
        _events.tryEmit(
            UiEvent.ShowToastAndSnackbar("Saved ${provider.displayLabel} profile to encrypted vault")
        )
    }

    fun onUpdateAvatar(avatar: AvatarChoice) {
        val current = _uiState.value.accountProfile
        if (current != null) {
            val updated = current.copy(avatar = avatar, savedAtMs = System.currentTimeMillis())
            accountVault?.saveActiveProfile(updated)
            _uiState.update { it.copy(accountProfile = updated, selectedAvatar = avatar) }
        } else {
            appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.edit()
                ?.putString(KEY_GUEST_AVATAR, avatar.id)
                ?.apply()
            _uiState.update { it.copy(selectedAvatar = avatar) }
        }
        _events.tryEmit(UiEvent.ShowToastAndSnackbar("Avatar updated to ${avatar.label}"))
    }

    fun onExportVaultBackup() {
        if (_uiState.value.isDeviceSecureLockAvailable && appContext != null) {
            _events.tryEmit(UiEvent.RequestDeviceCredentialConfirm("export"))
            return
        }
        performVaultExport()
    }

    fun performVaultExport() {
        val vault = accountVault ?: return
        ioScope?.launch {
            val path = vault.exportVaultBackupToDownloads(
                _uiState.value.accountProfile,
                _uiState.value.recentActivities
            )
            val msg = if (path != null) {
                "Backup saved to $path"
            } else {
                "Unable to export backup JSON"
            }
            _events.tryEmit(UiEvent.ShowToastAndSnackbar(msg))
        }
    }

    fun onRequestRestoreVaultBackup() {
        _events.tryEmit(UiEvent.RequestBackupRestoreFile)
    }

    fun onRestoreVaultBackupUri(uri: Uri) {
        val vault = accountVault ?: return
        ioScope?.launch {
            try {
                val (profile, activities) = vault.importVaultBackup(uri)
                val friends = vault.loadFriends()
                _uiState.update { state ->
                    state.copy(
                        accountProfile = profile ?: state.accountProfile,
                        selectedAvatar = profile?.avatar ?: state.selectedAvatar,
                        recentActivities = if (activities.isNotEmpty()) activities else state.recentActivities,
                        savedFriends = friends,
                        isAccountDialogOpen = false
                    )
                }
                _events.tryEmit(UiEvent.ShowToastAndSnackbar("Account & history restored safely"))
            } catch (_: Exception) {
                _events.tryEmit(UiEvent.ShowToastAndSnackbar("Invalid backup JSON file"))
            }
        }
    }

    fun onSignOut() {
        accountVault?.saveActiveProfile(null)
        val guestActivities = accountVault?.loadActivities("guest") ?: emptyList()
        _uiState.update {
            it.copy(
                accountProfile = null,
                recentActivities = guestActivities,
                isAccountDialogOpen = false
            )
        }
        _events.tryEmit(UiEvent.ShowToastAndSnackbar("Signed out from account profile"))
    }

    fun onOpenQuickConnect(initialTab: Int = 0) {
        _uiState.update {
            it.copy(
                isQuickConnectOpen = true,
                quickConnectInitialTab = initialTab.coerceIn(0, 2)
            )
        }
        startRadarScan()
    }

    fun onOpenSecurityDialog() {
        _uiState.update { it.copy(isSecurityDialogOpen = true) }
    }

    fun onCloseSecurityDialog() {
        _uiState.update { it.copy(isSecurityDialogOpen = false) }
    }

    fun onSetAppLockEnabled(enabled: Boolean) {
        accountVault?.setAppLockEnabled(enabled)
        _uiState.update { it.copy(isAppLockEnabled = enabled) }
        val msg = if (enabled) {
            "App Security Lock enabled for launch"
        } else {
            "App Security Lock disabled"
        }
        _events.tryEmit(UiEvent.ShowToastAndSnackbar(msg))
    }

    fun onUnlockAppSuccess() {
        _uiState.update { it.copy(isAppLocked = false) }
    }

    fun onVerifyVaultPinUnlock(pin: String): Boolean {
        val verifier = _uiState.value.accountProfile?.pinVerifier ?: return true
        val ok = VaultJsonCodec.verifyVaultPin(pin.filter { it.isDigit() }, verifier)
        if (ok) {
            _uiState.update { it.copy(isAppLocked = false) }
        }
        return ok
    }

    fun onWipeAllPrivacyData() {
        accountVault?.clearAllVaultData()
        _uiState.update {
            it.copy(
                accountProfile = null,
                recentActivities = emptyList(),
                savedFriends = emptyList(),
                isAppLockEnabled = false,
                isAppLocked = false,
                isSecurityDialogOpen = false
            )
        }
        _events.tryEmit(UiEvent.ShowToastAndSnackbar("Cleared all local transfer logs, friends & saved profile"))
    }

    fun onCancelTransferItem(fileId: String) {
        val target = _uiState.value.transfers.firstOrNull { it.id == fileId } ?: return
        if (target.status == ItemTransferStatus.COMPLETED || target.status == ItemTransferStatus.CANCELLED) return
        relayClient?.cancelFile(fileId, target.direction)
        _uiState.update { state ->
            val updated = state.transfers.map { item ->
                if (item.id == fileId) {
                    item.copy(status = ItemTransferStatus.CANCELLED, error = "Cancelled")
                } else {
                    item
                }
            }
            val hasRemaining = updated.any {
                it.status == ItemTransferStatus.ACTIVE || it.status == ItemTransferStatus.QUEUED
            }
            state.copy(
                transfers = updated,
                currentSpeedBytesPerSec = if (hasRemaining) state.currentSpeedBytesPerSec else 0L
            )
        }
    }

    fun onCancelAllTransfers() {
        relayClient?.cancelAllTransfers()
        _uiState.update { state ->
            val updated = state.transfers.map { item ->
                if (item.status == ItemTransferStatus.ACTIVE || item.status == ItemTransferStatus.QUEUED) {
                    item.copy(status = ItemTransferStatus.CANCELLED, error = "Cancelled")
                } else {
                    item
                }
            }
            state.copy(transfers = updated, currentSpeedBytesPerSec = 0L)
        }
        _events.tryEmit(UiEvent.ShowToastAndSnackbar("All active transfers cancelled"))
    }

    fun onShareConnectionInvite() {
        val state = _uiState.value
        val code = state.generatedCode ?: return
        val formatted = formatConnectionCode(code)
        val params = mutableListOf("code=$code")
        state.localEndpointHint?.takeIf { it.isNotBlank() }?.let { ep ->
            params.add("ep=${Uri.encode(ep)}")
        }
        state.serverUrl.takeIf { it.isNotBlank() }?.let { srv ->
            params.add("srv=${Uri.encode(srv)}")
        }
        val deepLink = "filetransfer://pair?${params.joinToString("&")}"
        val webLink = state.serverUrl.trim().takeIf { it.startsWith("https://", ignoreCase = true) }
            ?.let { "${it.trimEnd('/')}/?code=$code" }
        val text = buildString {
            append("Connect with me on FILE TRANSFER!\n")
            append("6-Digit Code: $formatted\n")
            if (!state.localEndpointHint.isNullOrBlank()) {
                append("Same Wi-Fi/Hotspot: ${state.localEndpointHint}\n")
            }
            if (!webLink.isNullOrBlank()) {
                append("Tap link (500+ km Cloud): $webLink\n")
            }
            append("Direct app link: $deepLink")
        }
        _events.tryEmit(UiEvent.ShareConnectionText(text))
    }

    fun onIncomingDeepLink(uri: Uri) {
        val rtcParam = uri.getQueryParameter("rtc")?.trim()?.ifBlank { null }
        if (!rtcParam.isNullOrBlank()) {
            onSubmitServerlessSignalText("filetransfer://pair?rtc=$rtcParam")
            return
        }
        val code = uri.getQueryParameter("code")?.filter { it.isDigit() }?.take(6) ?: return
        if (code.length != 6) return
        val ep = uri.getQueryParameter("ep")?.trim()?.ifBlank { null }
        val srv = uri.getQueryParameter("srv")?.trim()?.ifBlank { null }
        onConnectionCodeChanged(code)
        if (!srv.isNullOrBlank() && ep.isNullOrBlank()) {
            appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.edit()
                ?.putString(KEY_SERVER_URL, srv)
                ?.putString(KEY_CONNECTION_PREF, ConnectionPreference.REMOTE_WEBRTC_P2P.name)
                ?.apply()
            _uiState.update {
                it.copy(
                    serverUrl = srv,
                    connectionPreference = ConnectionPreference.REMOTE_WEBRTC_P2P
                )
            }
        }
        val target = ep ?: srv
        if (!target.isNullOrBlank()) {
            connectDirectlyWithEndpoint(code, target)
        } else {
            onReceiveClicked()
        }
    }

    fun onSelectConnectionPreference(pref: ConnectionPreference) {
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putString(KEY_CONNECTION_PREF, pref.name)
            ?.apply()
        _uiState.update {
            it.copy(
                connectionPreference = pref,
                inputError = null
            )
        }
        val msg = when {
            pref == ConnectionPreference.AUTO_WIFI ->
                "Switched to Offline Wi-Fi / Hotspot Direct mode"
            _uiState.value.serverUrl.isBlank() ->
                "Remote 500+ km P2P ready (Free WhatsApp Link mode — zero server needed!)"
            else ->
                "Switched to Remote WebRTC P2P Server mode"
        }
        _events.tryEmit(UiEvent.ShowToastAndSnackbar(msg))
    }

    fun onOpenServerlessDialog() {
        _uiState.update {
            it.copy(
                isServerlessSheetOpen = true,
                serverlessError = null
            )
        }
    }

    fun onCloseServerlessDialog() {
        _uiState.update { it.copy(isServerlessSheetOpen = false, serverlessError = null) }
    }

    fun onSelectOfflineWifi() {
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putString(KEY_CONNECTION_PREF, ConnectionPreference.AUTO_WIFI.name)
            ?.apply()
        _uiState.update {
            it.copy(
                connectionPreference = ConnectionPreference.AUTO_WIFI,
                isServerDialogOpen = false,
                serverHealthResult = null,
                inputError = null
            )
        }
        _events.tryEmit(UiEvent.ShowToastAndSnackbar("Switched to Offline Wi-Fi / Hotspot Direct mode"))
    }

    fun onSwitchFromServerlessToCloud() {
        val stateBefore = _uiState.value
        val wasSending = stateBefore.mode == TransferMode.SENDING ||
            stateBefore.transfers.any { it.direction == "send" }
        val cloudUrl = stateBefore.serverUrl.trim().ifBlank { DEFAULT_REMOTE_SIGNALING_URL }
        relayClient?.disconnect(preserveQueuedSends = true)
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putString(KEY_SERVER_URL, cloudUrl)
            ?.putBoolean(KEY_USER_CLEARED_SERVER, false)
            ?.putString(KEY_CONNECTION_PREF, ConnectionPreference.REMOTE_WEBRTC_P2P.name)
            ?.apply()
        _uiState.update {
            it.copy(
                serverUrl = cloudUrl,
                connectionPreference = ConnectionPreference.REMOTE_WEBRTC_P2P,
                isServerlessSheetOpen = false,
                serverlessSignalStage = null,
                serverlessShareText = null,
                serverlessToken = null,
                serverlessDeepLink = null,
                serverlessPeerName = null,
                serverlessError = null,
                mode = TransferMode.IDLE,
                generatedCode = null,
                activeReceiveCode = null,
                inputError = null,
                statusBannerMessage = "500+ km Cloud WebRTC + Relay active ✓"
            )
        }
        if (wasSending) {
            onSendClicked()
        } else {
            _events.tryEmit(
                UiEvent.ShowToastAndSnackbar("Switched to 6-Digit Cloud Relay — enter code or tap Send!")
            )
        }
    }

    fun onStartServerlessSendClicked() {
        discoveryJob?.cancel()
        discoveryJob = null
        stopLocalHosting()
        val seedCode = codeGenerator.nextUniqueCode()
        acquireTransferLocks()
        _uiState.update {
            it.copy(
                generatedCode = seedCode,
                activeReceiveCode = null,
                mode = TransferMode.SENDING,
                inputError = null,
                connectedPeerName = null,
                localEndpointHint = null,
                isDiscoveringLocal = false,
                isServerlessSheetOpen = true,
                serverlessSignalStage = "gathering_offer",
                serverlessShareText = null,
                serverlessToken = null,
                serverlessDeepLink = null,
                serverlessError = null,
                statusBannerMessage = "Creating zero-server P2P Offer..."
            )
        }
        relayClient?.startServerlessWebRtcOffer(seedCode)
    }

    fun onShareServerlessSignalClicked() {
        val text = _uiState.value.serverlessShareText ?: _uiState.value.serverlessToken ?: return
        _events.tryEmit(UiEvent.ShareConnectionText(text))
    }

    fun onSubmitServerlessSignalText(rawText: String): Boolean {
        val bundle = ServerlessRtcCodec.decodeToken(rawText)
        if (bundle == null) {
            _uiState.update {
                it.copy(
                    isServerlessSheetOpen = true,
                    serverlessError = "Invalid P2P Offer/Answer link. Copy the complete message containing FT_RTC_1:... or filetransfer://pair?rtc=..."
                )
            }
            _events.tryEmit(UiEvent.ShowToastAndSnackbar("Invalid WebRTC P2P link/text"))
            return false
        }

        if (bundle.kind == "offer") {
            discoveryJob?.cancel()
            discoveryJob = null
            stopLocalHosting()
            acquireTransferLocks()
            _uiState.update {
                it.copy(
                    connectionPreference = ConnectionPreference.REMOTE_WEBRTC_P2P,
                    mode = TransferMode.RECEIVING,
                    activeReceiveCode = bundle.code,
                    generatedCode = null,
                    inputError = null,
                    isServerlessSheetOpen = true,
                    serverlessSignalStage = "gathering_answer",
                    serverlessShareText = null,
                    serverlessToken = null,
                    serverlessDeepLink = null,
                    serverlessPeerName = bundle.senderName,
                    serverlessError = null,
                    statusBannerMessage = "Creating P2P Answer for ${bundle.senderName}..."
                )
            }
            relayClient?.acceptServerlessWebRtcOffer(bundle)
            return true
        } else {
            val currentStage = _uiState.value.serverlessSignalStage
            _uiState.update {
                it.copy(
                    isServerlessSheetOpen = true,
                    serverlessSignalStage = "connecting_answer",
                    serverlessPeerName = bundle.senderName,
                    serverlessError = null,
                    statusBannerMessage = "Applying reply Answer from ${bundle.senderName}..."
                )
            }
            val applied = relayClient?.applyServerlessWebRtcAnswer(bundle) == true
            if (!applied) {
                _uiState.update {
                    it.copy(
                        serverlessSignalStage = if (it.serverlessToken != null) "offer_ready" else currentStage,
                        serverlessError = "No matching Offer (Code ${bundle.code}) is waiting. First tap Send -> Create P2P Offer Link, then paste your friend's Answer!"
                    )
                }
                return false
            }
            return true
        }
    }

    fun onCloseQuickConnect() {
        stopRadarScan()
        _uiState.update { it.copy(isQuickConnectOpen = false) }
    }

    fun onRequestProximityPermissions() {
        _events.tryEmit(UiEvent.RequestProximityPermissions)
    }

    fun onProximityPermissionsResult() {
        refreshProximityCapabilities()
        if (_uiState.value.selectedHomeTab == 1 || _uiState.value.isQuickConnectOpen) {
            startRadarScan()
        }
    }

    fun refreshProximityCapabilities() {
        val ble = bleProximity
        val hs = hotspotManager
        val hasPerm = (ble?.hasScanPermission() == true) || (hs?.hasHotspotPermission() == true)
        val btOn = ble?.isBluetoothReady() ?: true
        val legacyLocNeeded = ble?.needsLocationServiceEnabled() ?: false
        _uiState.update {
            it.copy(
                hasProximityPermissions = hasPerm,
                bleProximityActive = (ble?.hasScanPermission() == true && btOn),
                isBluetoothEnabled = btOn,
                needsLegacyLocationToggle = legacyLocNeeded
            )
        }
    }

    fun onRefreshNearbyScan() {
        refreshProximityCapabilities()
        startRadarScan()
    }

    fun onToggleInstantHotspot() {
        val hs = hotspotManager ?: return
        val scope = ioScope ?: return
        val current = _uiState.value.hotspotState
        if (current.isActive) {
            hs.stopLocalHotspot()
            _uiState.update { it.copy(hotspotState = InstantHotspotState()) }
            _events.tryEmit(UiEvent.ShowToastAndSnackbar("Instant Offline Hotspot turned off"))
            return
        }
        if (!hs.hasHotspotPermission()) {
            _events.tryEmit(UiEvent.RequestProximityPermissions)
            return
        }
        _uiState.update { it.copy(hotspotState = current.copy(isStarting = true, error = null)) }
        scope.launch {
            val result = hs.startLocalHotspot()
            _uiState.update { it.copy(hotspotState = result) }
            if (result.isActive && !result.ssid.isNullOrBlank()) {
                delay(350)
                val firstProbe = peerDiscovery?.getHotspotInterfaceIps()?.firstOrNull()
                if (firstProbe.isNullOrBlank()) delay(650)
                val client = relayClient
                val rawHsIp = peerDiscovery?.getHotspotInterfaceIps()?.firstOrNull()
                    ?: peerDiscovery?.getLocalIpSummary()?.split(",")?.firstOrNull()?.trim().orEmpty()
                val hsIp = if (rawHsIp.isBlank() && result.ssid.startsWith("DIRECT-")) "192.168.49.1" else rawHsIp
                if (_uiState.value.generatedCode == null && client != null) {
                    val code = codeGenerator.nextUniqueCode()
                    startLocalSendHost(client, code, formatConnectionCode(code), "Instant Hotspot Ready • Code ${formatConnectionCode(code)}")
                } else {
                    val stateNow = _uiState.value
                    val code = stateNow.generatedCode
                    val ep = stateNow.localEndpointHint
                    val port = ep?.substringAfterLast(':')?.toIntOrNull() ?: localRelayServer?.listeningPort ?: 0
                    val ip = hsIp.ifBlank { ep?.substringBefore(':').orEmpty() }
                    if (code != null && port > 0) {
                        val name = stateNow.accountProfile?.displayName ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                        peerDiscovery?.startAdvertising(code, port, name, stateNow.selectedAvatar)
                        bleProximity?.startAdvertising(code, ip, port, name, stateNow.selectedAvatar.id, result.ssid, result.passphrase)
                        if (ip.isNotBlank()) {
                            _uiState.update { it.copy(localEndpointHint = "$ip:$port") }
                        }
                    }
                }
                _events.tryEmit(UiEvent.ShowToastAndSnackbar("Instant Hotspot ${result.ssid} ready — nearby devices can join offline"))
            } else if (!result.error.isNullOrBlank()) {
                _events.tryEmit(UiEvent.ShowToastAndSnackbar(result.error))
            }
        }
    }

    private fun startRadarScan() {
        radarJob?.cancel()
        val discovery = peerDiscovery ?: return
        val ble = bleProximity
        val scope = ioScope ?: return
        val wifiPeers = ConcurrentHashMap<String, DiscoveredNearbyPeer>()
        val blePeers = ConcurrentHashMap<String, DiscoveredNearbyPeer>()

        fun publishMergedPeers() {
            val merged = LinkedHashMap<String, DiscoveredNearbyPeer>()
            wifiPeers.values.forEach { wp -> merged[wp.code] = wp }
            blePeers.values.forEach { bp ->
                val existing = merged[bp.code]
                if (existing != null) {
                    merged[bp.code] = existing.copy(
                        rssi = bp.rssi ?: existing.rssi,
                        source = "BLE + Wi-Fi",
                        hotspotSsid = bp.hotspotSsid ?: existing.hotspotSsid,
                        hotspotPassphrase = bp.hotspotPassphrase ?: existing.hotspotPassphrase
                    )
                } else {
                    merged[bp.code] = bp
                }
            }
            val sorted = merged.values.sortedWith(
                compareByDescending<DiscoveredNearbyPeer> { it.rssi ?: -999 }
                    .thenByDescending { it.lastSeenMs }
            )
            _uiState.update { it.copy(nearbyPeers = sorted) }
        }

        _uiState.update {
            val btOn = ble?.isBluetoothReady() ?: true
            it.copy(
                bleProximityActive = (ble?.hasScanPermission() == true && btOn),
                isBluetoothEnabled = btOn,
                needsLegacyLocationToggle = ble?.needsLocationServiceEnabled() ?: false
            )
        }

        radarJob = scope.launch {
            launch {
                discovery.scanNearbySenders().collect { foundList ->
                    wifiPeers.clear()
                    foundList.forEach { wifiPeers[it.code] = it }
                    publishMergedPeers()
                }
            }
            if (ble != null) {
                launch {
                    ble.scanNearbyBlePeers().collect { bleList ->
                        blePeers.clear()
                        bleList.forEach { blePeers[it.code] = it }
                        publishMergedPeers()
                    }
                }
            }
        }
    }

    private fun stopRadarScan() {
        radarJob?.cancel()
        radarJob = null
    }

    fun onConnectToNearbyPeer(peer: DiscoveredNearbyPeer) {
        onCloseQuickConnect()
        if (peer.isStandby) {
            val trustedRec = _uiState.value.bubbleSettings.trustedDevices.firstOrNull {
                it.trustToken.isNotBlank() && it.name.equals(peer.name, ignoreCase = true)
            }
            val client = relayClient
            if (trustedRec != null && client != null && peer.ip.isNotBlank() && peer.port > 0) {
                discoveryJob?.cancel()
                discoveryJob = null
                stopLocalHosting(preserveJoinedHotspot = false)
                acquireTransferLocks()
                val myName = _uiState.value.accountProfile?.displayName
                    ?.takeIf { it.isNotBlank() }
                    ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifEmpty { "Android Device" }
                _uiState.update {
                    it.copy(
                        activeReceiveCode = null,
                        generatedCode = null,
                        mode = TransferMode.RECEIVING,
                        inputError = null,
                        isDiscoveringLocal = false,
                        statusBannerMessage = "One-tap trusted reconnect to ${peer.name}..."
                    )
                }
                client.connectTrustedStandby(
                    wsUrl = peer.wsUrl,
                    deviceId = trustedRec.id,
                    deviceName = myName,
                    os = "Android",
                    trustToken = trustedRec.trustToken
                )
                return
            } else {
                _events.tryEmit(
                    UiEvent.ShowToastAndSnackbar(
                        "Pair once with QR or 6-digit code on ${peer.name} to enable one-tap reconnect."
                    )
                )
                onOpenQuickConnect(0)
                return
            }
        }
        onConnectionCodeChanged(peer.code)
        val ssid = peer.hotspotSsid
        val pass = peer.hotspotPassphrase
        val hs = hotspotManager
        val scope = ioScope
        val onSameLan = (peer.source.contains("Wi-Fi", ignoreCase = true) ||
            peer.source.contains("Desktop", ignoreCase = true)) && peer.ip.isNotBlank()
        if (!ssid.isNullOrBlank() && !pass.isNullOrBlank() && hs != null && scope != null && (!onSameLan || peer.ip.isBlank())) {
            scope.launch {
                _uiState.update { it.copy(statusBannerMessage = "Joining sender's offline hotspot ($ssid)...") }
                val conn = hs.joinTemporaryHotspot(ssid, pass)
                LanWebSocketClient.overrideWifiNetwork = conn?.network
                val resolvedIp = conn?.gatewayIp?.takeIf { it.isNotBlank() }
                    ?: peer.ip.takeIf { it.isNotBlank() }
                    ?: "192.168.43.1"
                if (conn != null && peer.port > 0) {
                    connectDirectlyWithEndpoint(
                        code = peer.code,
                        rawEndpoint = "ws://$resolvedIp:${peer.port}",
                        preserveJoinedHotspot = true
                    )
                } else if (peer.ip.isNotBlank() && peer.port > 0) {
                    connectDirectlyWithEndpoint(peer.code, peer.wsUrl)
                } else {
                    onReceiveClicked()
                }
            }
        } else if (peer.ip.isNotBlank() && peer.port > 0) {
            connectDirectlyWithEndpoint(peer.code, peer.wsUrl)
        } else {
            onReceiveClicked()
        }
    }

    fun onConnectDirectEndpoint(code: String, endpointOrUrl: String) {
        val cleanCode = code.filter { it.isDigit() }.take(6)
        if (cleanCode.length != 6) {
            _events.tryEmit(UiEvent.ShowToastAndSnackbar("Enter all 6 digits first"))
            return
        }
        onCloseQuickConnect()
        onConnectionCodeChanged(cleanCode)
        connectDirectlyWithEndpoint(cleanCode, endpointOrUrl)
    }

    fun onQrScanned(parsed: ParsedQrPayload) {
        onCloseQuickConnect()
        val cleanCode = parsed.code.filter { it.isDigit() }
        if (cleanCode.length != 6) {
            _events.tryEmit(UiEvent.ShowToastAndSnackbar("Invalid QR pairing code."))
            return
        }
        parsed.serverlessRtcPayload?.let { rtcToken ->
            onSubmitServerlessSignalText(rtcToken)
            return
        }
        onConnectionCodeChanged(cleanCode)
        val rawEndpoint = parsed.directEndpoint ?: parsed.serverUrl?.takeIf { it.isNotBlank() }
        if (!rawEndpoint.isNullOrBlank()) {
            if (!com.filetransfer.app.data.QrCodeHelper.isValidEndpointUrl(rawEndpoint)) {
                _events.tryEmit(UiEvent.ShowToastAndSnackbar("Blocked unsafe QR address. Enter pairing code manually."))
                return
            }
            connectDirectlyWithEndpoint(cleanCode, rawEndpoint)
        } else {
            onReceiveClicked()
        }
    }

    private fun connectDirectlyWithEndpoint(
        code: String,
        rawEndpoint: String,
        preserveJoinedHotspot: Boolean = false
    ) {
        val client = relayClient ?: return
        discoveryJob?.cancel()
        discoveryJob = null
        stopLocalHosting(preserveJoinedHotspot = preserveJoinedHotspot)
        acquireTransferLocks()

        val wsUrl = RelayTransferClient.normalizeWebSocketUrl(rawEndpoint)
        _uiState.update {
            it.copy(
                activeReceiveCode = code,
                generatedCode = null,
                mode = TransferMode.RECEIVING,
                inputError = null,
                isDiscoveringLocal = false,
                statusBannerMessage = "Connecting directly to $wsUrl..."
            )
        }
        client.connectAndJoinRoom(wsUrl, code)
    }

    fun onConnectionCodeChanged(rawInput: String) {
        val digitsOnly = rawInput.filter { it.isDigit() }.take(6)
        _uiState.update { state ->
            state.copy(
                connectionCodeInput = digitsOnly,
                inputError = null
            )
        }
    }

    fun onClearCodeInput() {
        _uiState.update {
            it.copy(
                connectionCodeInput = "",
                inputError = null
            )
        }
    }

    fun onSendClicked() {
        val stateNow = _uiState.value
        val server = stateNow.serverUrl.trim()
        val client = relayClient

        discoveryJob?.cancel()
        discoveryJob = null

        if (stateNow.connectionPreference == ConnectionPreference.REMOTE_WEBRTC_P2P) {
            if (server.isEmpty()) {
                onStartServerlessSendClicked()
                return
            }
            if (client != null && server.isNotEmpty()) {
                stopLocalHosting()
                acquireTransferLocks()
                _uiState.update {
                    it.copy(
                        mode = TransferMode.SENDING,
                        activeReceiveCode = null,
                        inputError = null,
                        connectedPeerName = null,
                        transportRouteMode = null,
                        transportRouteLabel = null,
                        localEndpointHint = null,
                        isDiscoveringLocal = false,
                        statusBannerMessage = "Requesting WebRTC room code from server..."
                    )
                }
                client.connectAndCreateRoom(server, preserveQueuedSends = true)
                return
            }
        }

        val uniqueCode = codeGenerator.nextUniqueCode()
        val formatted = formatConnectionCode(uniqueCode)

        if (client != null) {
            startLocalSendHost(client, uniqueCode, formatted)
        } else {
            _uiState.update { state ->
                state.copy(
                    generatedCode = uniqueCode,
                    activeReceiveCode = null,
                    mode = TransferMode.SENDING,
                    inputError = null,
                    isCodeCopied = false,
                    statusBannerMessage = "Unique 6-digit code generated: $formatted",
                    generatedTimestampMs = System.currentTimeMillis()
                )
            }
            _events.tryEmit(
                UiEvent.ShowToastAndSnackbar("Unique 6-digit connection code: $uniqueCode")
            )
        }
    }

    private fun startLocalSendHost(
        client: RelayTransferClient,
        code: String,
        formattedCode: String,
        bannerOverride: String? = null
    ) {
        stopLocalHosting()
        client.disconnect(preserveQueuedSends = true)
        acquireTransferLocks()

        try {
            val hostServer = LocalRelayServer(
                expectedCode = code,
                localNameProvider = { _uiState.value.accountProfile?.displayName },
                onClientJoined = { peerName, transport ->
                    peerDiscovery?.stopAdvertising()
                    client.attachHostedPeer(code, peerName, transport)
                },
                onClientText = { client.handleHostedText(it) },
                onClientBinary = { client.handleHostedBinary(it) },
                onClientClosed = { client.handleHostedPeerClosed() }
            )
            val port = hostServer.start()
            localRelayServer = hostServer
            val localDisplayName = _uiState.value.accountProfile?.displayName
                ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            peerDiscovery?.startAdvertising(code, port, localDisplayName, _uiState.value.selectedAvatar)

            val hsState = _uiState.value.hotspotState
            val ipSummary = peerDiscovery?.getLocalIpSummary().orEmpty()
            val hsIp = if (hsState.isActive) peerDiscovery?.getHotspotInterfaceIps()?.firstOrNull() else null
            val primaryIp = hsIp?.takeIf { it.isNotBlank() }
                ?: ipSummary.split(",").firstOrNull()?.trim().orEmpty()
            bleProximity?.startAdvertising(
                code = code,
                ip = primaryIp,
                port = port,
                deviceName = localDisplayName,
                avatarId = _uiState.value.selectedAvatar.id,
                hotspotSsid = if (hsState.isActive) hsState.ssid else null,
                hotspotPassphrase = if (hsState.isActive) hsState.passphrase else null
            )
            val endpointHint = if (primaryIp.isNotEmpty() && port > 0) "$primaryIp:$port" else null

            _uiState.update { state ->
                state.copy(
                    generatedCode = code,
                    activeReceiveCode = null,
                    mode = TransferMode.SENDING,
                    inputError = null,
                    isCodeCopied = false,
                    connectedPeerName = null,
                    transportRouteMode = null,
                    transportRouteLabel = null,
                    e2eeSafetyCode = null,
                    isE2eeActive = false,
                    localEndpointHint = endpointHint,
                    isDiscoveringLocal = false,
                    statusBannerMessage = bannerOverride ?: "Ready on Wi-Fi / Hotspot • Code $formattedCode",
                    generatedTimestampMs = System.currentTimeMillis()
                )
            }
            _events.tryEmit(
                UiEvent.ShowToastAndSnackbar("Code $code ready — share or use Quick Connect QR")
            )
        } catch (e: Exception) {
            releaseTransferLocks()
            _uiState.update { state ->
                state.copy(
                    generatedCode = null,
                    activeReceiveCode = null,
                    mode = TransferMode.IDLE,
                    inputError = "Local server error: ${e.message}",
                    statusBannerMessage = null
                )
            }
        }
    }

    fun onReceiveClicked() {
        val stateBefore = _uiState.value
        val useRemote = stateBefore.connectionPreference == ConnectionPreference.REMOTE_WEBRTC_P2P
        val server = stateBefore.serverUrl.trim()
        val entered = stateBefore.connectionCodeInput

        if (useRemote && server.isEmpty() && entered.length != 6) {
            onOpenServerlessDialog()
            return
        }

        if (entered.length != 6) {
            _uiState.update {
                it.copy(
                    inputError = "Please enter all 6 digits to connect",
                    isConnectSheetExpanded = true
                )
            }
            _events.tryEmit(
                UiEvent.ShowToastAndSnackbar("Enter a 6-digit connection code first")
            )
            return
        }

        discoveryJob?.cancel()
        discoveryJob = null
        stopLocalHosting()

        val client = relayClient
        val formatted = formatConnectionCode(entered)

        if (useRemote && server.isEmpty()) {
            onOpenServerlessDialog()
            return
        }

        _uiState.update { state ->
            state.copy(
                activeReceiveCode = entered,
                generatedCode = null,
                mode = TransferMode.RECEIVING,
                inputError = null,
                isCodeCopied = false,
                transportRouteMode = null,
                transportRouteLabel = null,
                localEndpointHint = null,
                isDiscoveringLocal = client != null && !useRemote,
                statusBannerMessage = if (useRemote) {
                    "Joining remote WebRTC room $formatted..."
                } else {
                    "Searching Wi-Fi / Hotspot for code $formatted..."
                }
            )
        }

        if (client != null && useRemote && server.isNotEmpty()) {
            acquireTransferLocks()
            client.connectAndJoinRoom(server, entered)
        } else if (client != null) {
            acquireTransferLocks()
            _events.tryEmit(
                UiEvent.ShowToastAndSnackbar("Searching Wi-Fi / Hotspot for sender $entered...")
            )
            val discovery = peerDiscovery
            val scope = ioScope
            if (discovery != null && scope != null) {
                discoveryJob = scope.launch {
                    val scanTimeout = if (server.isNotBlank()) 2_800L else 10_000L
                    val discoveredUrl = try {
                        discovery.discoverSenderUrl(entered, timeoutMs = scanTimeout)
                    } catch (_: Throwable) {
                        null
                    }
                    if (discoveredUrl != null) {
                        _uiState.update {
                            it.copy(
                                isDiscoveringLocal = false,
                                statusBannerMessage = "Sender found on Wi-Fi! Connecting to $discoveredUrl..."
                            )
                        }
                        client.connectAndJoinRoom(discoveredUrl, entered)
                    } else if (server.isNotBlank()) {
                        // Seamless 500+ km failover: if sender isn't on same Wi-Fi, automatically join via Cloudflare WebRTC server
                        _uiState.update {
                            it.copy(
                                isDiscoveringLocal = false,
                                connectionPreference = ConnectionPreference.REMOTE_WEBRTC_P2P,
                                statusBannerMessage = "Checking 500+ km WebRTC server for room $formatted..."
                            )
                        }
                        client.connectAndJoinRoom(server, entered)
                    } else {
                        releaseTransferLocks()
                        _uiState.update {
                            it.copy(
                                mode = TransferMode.IDLE,
                                activeReceiveCode = null,
                                isDiscoveringLocal = false,
                                statusBannerMessage = null,
                                inputError = "Sender $formatted not found nearby. Connect both phones to the same Wi-Fi/Hotspot, tap Quick Connect -> Scan QR / IP, or switch to Remote WebRTC P2P for 500+ km transfers."
                            )
                        }
                        _events.tryEmit(
                            UiEvent.ShowToastAndSnackbar("Sender not found nearby — check Wi-Fi or Remote mode")
                        )
                    }
                }
            }
        } else {
            _events.tryEmit(
                UiEvent.ShowToastAndSnackbar("Connecting with code: $entered")
            )
        }
    }

    fun onShareIntentFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _uiState.update { state ->
            state.copy(
                selectedHomeTab = 0,
                currentScreen = if (state.isPeerConnected) AppDestination.TRANSFER_PROCESS else AppDestination.HOME
            )
        }
        onSendFilesPicked(uris)
    }

    fun onSendFilesPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val client = relayClient ?: return
        if (!_uiState.value.isPeerConnected && _uiState.value.mode != TransferMode.SENDING) {
            onSendClicked()
        }
        val wasConnected = _uiState.value.isPeerConnected
        val scope = ioScope
        if (scope != null) {
            scope.launch {
                try {
                    val metas = client.sendFiles(uris)
                    recordOutgoingItems(metas, wasConnected)
                } catch (e: Throwable) {
                    _events.tryEmit(UiEvent.ShowToastAndSnackbar("Unable to read selected file(s): ${e.message ?: "permission denied"}"))
                }
            }
        } else {
            try {
                val metas = client.sendFiles(uris)
                recordOutgoingItems(metas, wasConnected)
            } catch (_: Throwable) {}
        }
    }

    fun onOpenAppsPicker() {
        _uiState.update { it.copy(isAppsPickerOpen = true, appSearchQuery = "") }
        preloadInstalledAppsIfEmpty()
    }

    fun onCloseAppsPicker() {
        _uiState.update { it.copy(isAppsPickerOpen = false, appSearchQuery = "") }
    }

    fun onAppSearchQueryChanged(query: String) {
        _uiState.update { it.copy(appSearchQuery = query) }
    }

    fun onSendSelectedApps(apps: List<InstalledAppInfo>) {
        _uiState.update { it.copy(isAppsPickerOpen = false) }
        if (apps.isEmpty()) return
        val client = relayClient ?: return
        if (_uiState.value.mode == TransferMode.IDLE && !_uiState.value.isPeerConnected) {
            onSendClicked()
        }
        val wasConnected = _uiState.value.isPeerConnected
        val specs = apps.map {
            LocalFileSpec(
                file = File(it.apkPath),
                displayName = it.suggestedApkFileName,
                mimeType = "application/vnd.android.package-archive"
            )
        }
        ioScope?.launch {
            try {
                val metas = client.sendLocalFiles(specs)
                recordOutgoingItems(metas, wasConnected)
            } catch (e: Throwable) {
                _events.tryEmit(UiEvent.ShowToastAndSnackbar("Unable to read selected app(s): ${e.message ?: "error"}"))
            }
        } ?: run {
            try {
                val metas = client.sendLocalFiles(specs)
                recordOutgoingItems(metas, wasConnected)
            } catch (_: Throwable) {}
        }
    }

    private fun recordOutgoingItems(metas: List<TransferItemMetadata>, wasConnected: Boolean) {
        if (metas.isEmpty()) return
        _uiState.update { state ->
            val items = metas.map { m ->
                TransferProgressItem(
                    id = m.id,
                    name = m.name,
                    direction = "send",
                    bytesTransferred = 0L,
                    totalBytes = m.size,
                    status = ItemTransferStatus.QUEUED,
                    mimeType = m.mimeType
                )
            }
            state.copy(
                transfers = state.transfers + items,
                currentScreen = if (wasConnected) AppDestination.TRANSFER_PROCESS else state.currentScreen
            )
        }
        val note = if (wasConnected) {
            "Offered ${metas.size} item(s) to connected device"
        } else {
            "Queued ${metas.size} item(s) — share the 6-digit code or QR to send"
        }
        _events.tryEmit(UiEvent.ShowToastAndSnackbar(note))
    }

    fun onAcceptIncomingOffer() {
        val offer = _uiState.value.incomingOffer ?: return
        _uiState.update {
            it.copy(
                incomingOffer = null,
                currentScreen = AppDestination.TRANSFER_PROCESS
            )
        }
        relayClient?.acceptOffer(offer.batchId)
    }

    fun onDeclineIncomingOffer() {
        val offer = _uiState.value.incomingOffer ?: return
        _uiState.update { state ->
            val ids = offer.files.map { it.id }.toSet()
            state.copy(
                incomingOffer = null,
                transfers = state.transfers.filterNot { it.id in ids }
            )
        }
        relayClient?.declineOffer(offer.batchId)
    }

    fun onOpenServerDialog() {
        _uiState.update { it.copy(isServerDialogOpen = true, serverHealthResult = null) }
    }

    fun onCloseServerDialog() {
        _uiState.update { it.copy(isServerDialogOpen = false, serverHealthResult = null, isTestingServer = false) }
    }

    fun onOpenShareToPcDialog() {
        _uiState.update { it.copy(isShareToPcDialogOpen = true) }
    }

    fun onCloseShareToPcDialog() {
        _uiState.update { it.copy(isShareToPcDialogOpen = false) }
    }

    fun onTestServerConnection(rawUrl: String) {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(serverHealthResult = "Wi-Fi / Hotspot direct mode requires no Server URL.") }
            return
        }
        _uiState.update { it.copy(isTestingServer = true, serverHealthResult = null) }
        ioScope?.launch {
            val result = try {
                val httpBase = when {
                    trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                    trimmed.startsWith("wss://", ignoreCase = true) -> "https://" + trimmed.substring(6)
                    trimmed.startsWith("http://", ignoreCase = true) -> {
                        val host = trimmed.substring(7).substringBefore('/').substringBefore(':')
                        if (com.filetransfer.app.data.LanWebSocketClient.isPrivateLanHost(host)) trimmed
                        else "https://" + trimmed.substring(7)
                    }
                    trimmed.startsWith("ws://", ignoreCase = true) -> {
                        val host = trimmed.substring(5).substringBefore('/').substringBefore(':')
                        if (com.filetransfer.app.data.LanWebSocketClient.isPrivateLanHost(host)) "http://" + trimmed.substring(5)
                        else "https://" + trimmed.substring(5)
                    }
                    else -> {
                        val host = trimmed.substringBefore('/').substringBefore(':')
                        if (com.filetransfer.app.data.LanWebSocketClient.isPrivateLanHost(host)) "http://$trimmed"
                        else "https://$trimmed"
                    }
                }
                if (httpBase.startsWith("https://")) {
                    val client = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).build()
                    val req = Request.Builder().url("$httpBase/api/health").build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use "HTTP ${resp.code}"
                        val iceReq = Request.Builder().url("$httpBase/api/ice-config").build()
                        val iceDetail = try {
                            client.newCall(iceReq).execute().use { iceResp ->
                                val iceJson = if (iceResp.isSuccessful) iceResp.body?.string() else null
                                if (iceJson.isNullOrBlank()) {
                                    "Default STUN ready"
                                } else {
                                    val specs = WebRtcPeerEngine.parseIceServersFromApiJson(iceJson)
                                    val hasTurn = specs.any { s ->
                                        s.urls.any { u ->
                                            u.startsWith("turn:", ignoreCase = true) ||
                                                u.startsWith("turns:", ignoreCase = true)
                                        }
                                    }
                                    if (hasTurn) "${specs.size} STUN+TURN servers ready"
                                    else "${specs.size} STUN servers ready (Relay fallback active)"
                                }
                            }
                        } catch (_: Exception) {
                            "STUN ready"
                        }
                        "Online (WSS + WebRTC • $iceDetail)"
                    }
                } else {
                    "LAN / Hotspot Address Ready"
                }
            } catch (e: Exception) {
                "Unreachable: ${e.message}"
            }
            _uiState.update { it.copy(isTestingServer = false, serverHealthResult = result) }
        }
    }

    fun onSaveServerUrl(newUrl: String) {
        val cleaned = newUrl.trim()
        val nextPref = if (cleaned.isEmpty()) {
            ConnectionPreference.AUTO_WIFI
        } else {
            ConnectionPreference.REMOTE_WEBRTC_P2P
        }
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putString(KEY_SERVER_URL, cleaned)
            ?.putBoolean(KEY_USER_CLEARED_SERVER, cleaned.isEmpty())
            ?.putString(KEY_CONNECTION_PREF, nextPref.name)
            ?.apply()
        _uiState.update {
            it.copy(
                serverUrl = cleaned,
                connectionPreference = nextPref,
                isServerDialogOpen = false,
                serverHealthResult = null
            )
        }
        val msg = if (cleaned.isEmpty()) {
            "Switched to Offline Wi-Fi / Hotspot Direct mode"
        } else {
            "Remote WebRTC Signaling Server saved & enabled"
        }
        _events.tryEmit(UiEvent.ShowToastAndSnackbar(msg))
    }

    fun onCodeCopied(code: String) {
        _uiState.update { it.copy(isCodeCopied = true) }
        _events.tryEmit(
            UiEvent.ShowToastAndSnackbar("Code $code copied to clipboard")
        )
    }

    fun onResetSession() {
        discoveryJob?.cancel()
        discoveryJob = null
        stopRadarScan()
        stopLocalHosting()
        hotspotManager?.stopLocalHotspot()
        releaseTransferLocks()
        relayClient?.disconnect(preserveQueuedSends = false)
        _uiState.update {
            it.copy(
                generatedCode = null,
                activeReceiveCode = null,
                mode = TransferMode.IDLE,
                hotspotState = InstantHotspotState(),
                inputError = null,
                isCodeCopied = false,
                connectedPeerName = null,
                transportRouteMode = null,
                transportRouteLabel = null,
                isServerlessSheetOpen = false,
                serverlessSignalStage = null,
                serverlessShareText = null,
                serverlessToken = null,
                serverlessDeepLink = null,
                serverlessPeerName = null,
                serverlessError = null,
                e2eeSafetyCode = null,
                isE2eeActive = false,
                incomingOffer = null,
                transfers = emptyList(),
                currentSpeedBytesPerSec = 0L,
                localEndpointHint = null,
                isDiscoveringLocal = false,
                currentScreen = AppDestination.HOME,
                statusBannerMessage = null
            )
        }
    }

    private fun acquireTransferLocks() {
        val app = appContext ?: return
        try {
            if (wakeLock == null) {
                val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FileTransfer::TransferWake")
                    ?.apply { setReferenceCounted(false) }
            }
            if (wakeLock?.isHeld == false) wakeLock?.acquire(30 * 60 * 1000L)

            if (wifiLock == null) {
                val wm = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "FileTransfer::HighPerfWifi")
                    ?.apply { setReferenceCounted(false) }
            }
            if (wifiLock?.isHeld == false) wifiLock?.acquire()

            val state = _uiState.value
            val title = when {
                state.activeTransferCount > 0 -> "Transferring Files (Encrypted)"
                state.connectedPeerName != null -> "Connected to ${state.connectedPeerName}"
                else -> "FILE TRANSFER Active"
            }
            val detail = state.statusBannerMessage?.takeIf { it.isNotBlank() }
                ?: "Keeping encrypted Wi-Fi & 500+ km session alive"
            com.filetransfer.app.service.TransferKeepAliveService.startOrUpdate(app, title, detail)
        } catch (_: Exception) {}
    }

    private fun releaseTransferLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {}
        if (!_uiState.value.bubbleSettings.backgroundReceiving) {
            appContext?.let { com.filetransfer.app.service.TransferKeepAliveService.stop(it) }
        }
    }

    private fun stopLocalHosting(preserveJoinedHotspot: Boolean = false) {
        peerDiscovery?.stopAdvertising()
        bleProximity?.stopAdvertising()
        if (!preserveJoinedHotspot) {
            hotspotManager?.leaveTemporaryHotspot()
            LanWebSocketClient.overrideWifiNetwork = null
        }
        localRelayServer?.stop()
        localRelayServer = null
    }

    private fun canDrawOverlaysCompat(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            android.provider.Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    private fun syncFloatingBubbleBus() {
        val s = _uiState.value
        val active = s.transfers.firstOrNull { it.status == ItemTransferStatus.ACTIVE }
        val pct = if (active != null && active.totalBytes > 0L) {
            ((active.bytesTransferred * 100L) / active.totalBytes).toInt().coerceIn(0, 100)
        } else 0
        FloatingBubbleStateBus.update(
            FloatingBubbleSnapshot(
                running = s.bubbleSettings.systemOverlayEnabled && s.hasSystemOverlayPermission,
                peerName = s.connectedPeerName,
                isTransferring = active != null,
                progressPct = pct,
                speedBytesPerSec = if (active != null) s.currentSpeedBytesPerSec else 0L,
                activeCount = s.activeTransferCount,
                recentCount = s.recentActivities.size,
                activeFileName = active?.name ?: "",
                statusLine = when {
                    active != null -> "${active.name} • $pct%"
                    s.connectedPeerName != null -> "Connected • Ready to share"
                    else -> "Tap to pair & share"
                }
            )
        )
    }

    private fun handleIncomingBubbleSignal(event: BubbleSignalEvent) {
        when (event.type) {
            "bubble:hover" -> {
                val now = System.currentTimeMillis()
                _uiState.update { s ->
                    s.copy(
                        bubbleOverlayState = BubbleOverlayUiState(
                            stage = BubbleStage.EDGE_HOVER,
                            transferId = event.transferId,
                            fileName = event.fileName,
                            fileSize = event.fileSize,
                            fileType = event.fileType,
                            previewDataUrl = event.previewDataUrl,
                            edge = event.edge,
                            itemCount = event.itemCount,
                            totalBytes = event.totalSize.coerceAtLeast(event.fileSize),
                            lastHoverTouchMs = now
                        )
                    )
                }
                startBubbleHoverWatchdog(event.transferId)
            }
            "bubble:heartbeat" -> {
                val now = System.currentTimeMillis()
                _uiState.update { s ->
                    if (s.bubbleOverlayState.stage == BubbleStage.EDGE_HOVER) {
                        s.copy(bubbleOverlayState = s.bubbleOverlayState.copy(lastHoverTouchMs = now))
                    } else s
                }
            }
            "bubble:cancel" -> {
                bubbleWatchdogJob?.cancel()
                _uiState.update { s ->
                    if (s.bubbleOverlayState.stage == BubbleStage.EDGE_HOVER) {
                        s.copy(bubbleOverlayState = BubbleOverlayUiState(stage = BubbleStage.IDLE))
                    } else s
                }
            }
            "bubble:commit" -> {
                bubbleWatchdogJob?.cancel()
                _uiState.update { s ->
                    s.copy(
                        bubbleOverlayState = s.bubbleOverlayState.copy(
                            stage = BubbleStage.TRANSFERRING,
                            transferId = event.transferId ?: s.bubbleOverlayState.transferId,
                            fileName = event.fileName.ifBlank { s.bubbleOverlayState.fileName },
                            fileSize = event.fileSize.takeIf { it > 0L } ?: s.bubbleOverlayState.fileSize,
                            fileType = event.fileType.ifBlank { s.bubbleOverlayState.fileType },
                            previewDataUrl = event.previewDataUrl.ifEmpty { s.bubbleOverlayState.previewDataUrl },
                            itemCount = event.itemCount,
                            totalBytes = event.totalSize.coerceAtLeast(event.fileSize),
                            bytesTransferred = 0L,
                            speedBytesPerSec = 0L
                        )
                    )
                }
            }
            "bubble:complete" -> {
                bubbleWatchdogJob?.cancel()
                _uiState.update { s ->
                    s.copy(
                        bubbleOverlayState = s.bubbleOverlayState.copy(
                            sha256Verified = event.sha256Verified
                        )
                    )
                }
            }
            "bubble:error" -> {
                bubbleWatchdogJob?.cancel()
                _uiState.update { s ->
                    s.copy(
                        bubbleOverlayState = s.bubbleOverlayState.copy(
                            stage = BubbleStage.IDLE,
                            errorReason = event.reason
                        )
                    )
                }
                if (event.reason.isNotBlank()) {
                    _events.tryEmit(UiEvent.ShowToastAndSnackbar(event.reason))
                }
            }
        }
    }

    private fun startBubbleHoverWatchdog(transferId: String?) {
        bubbleWatchdogJob?.cancel()
        val scope = ioScope ?: return
        bubbleWatchdogJob = scope.launch {
            while (true) {
                delay(500L)
                val cur = _uiState.value.bubbleOverlayState
                if (cur.stage != BubbleStage.EDGE_HOVER) break
                if (transferId != null && cur.transferId != null && cur.transferId != transferId) break
                if (BubbleStateEngine.isHoverExpired(cur, System.currentTimeMillis())) {
                    _uiState.update { s ->
                        s.copy(bubbleOverlayState = BubbleOverlayUiState(stage = BubbleStage.IDLE))
                    }
                    break
                }
            }
        }
    }

    fun onOpenBubbleShareScreen() {
        _uiState.update { it.copy(currentScreen = AppDestination.BUBBLE_SHARE) }
        refreshBubbleMedia()
    }

    fun onBubbleRefreshOverlayPermission() {
        val app = appContext ?: return
        val allowed = canDrawOverlaysCompat(app)
        _uiState.update { it.copy(hasSystemOverlayPermission = allowed) }
        if (allowed && _uiState.value.bubbleSettings.systemOverlayEnabled) {
            FloatingBubbleService.start(app)
        }
        syncFloatingBubbleBus()
    }

    fun refreshBubbleMedia() {
        val app = appContext ?: return
        val scope = ioScope ?: return
        scope.launch {
            val photos = BubbleMediaRepository.loadRecentPhotos(app, limit = 60)
            val files = BubbleMediaRepository.loadRecentFiles(app, limit = 50)
            val folderItems = pickedBubbleFolderUri?.let {
                BubbleMediaRepository.loadTreeFolderItems(app, it, limit = 80)
            } ?: emptyList()
            val manualItems = _uiState.value.bubbleItems.filter { it.id.startsWith("pick_") }
            val merged = (manualItems + photos + files + folderItems).distinctBy { it.id }
            _uiState.update { it.copy(bubbleItems = merged) }
        }
    }

    fun onBubbleSelectCategory(category: BubbleMediaCategory) {
        _uiState.update { it.copy(bubbleCategory = category) }
    }

    fun onBubbleToggleMultiSelect() {
        _uiState.update { s ->
            val next = !s.bubbleMultiSelect
            s.copy(
                bubbleMultiSelect = next,
                bubbleSelectedIds = if (!next) emptySet() else s.bubbleSelectedIds
            )
        }
    }

    fun onBubbleToggleItemSelection(id: String) {
        _uiState.update { s ->
            val next = s.bubbleSelectedIds.toMutableSet()
            if (!next.add(id)) next.remove(id)
            s.copy(bubbleSelectedIds = next)
        }
    }

    fun onBubbleFolderPicked(treeUri: Uri) {
        val app = appContext ?: return
        pickedBubbleFolderUri = treeUri
        try {
            app.contentResolver.takePersistableUriPermission(
                treeUri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Throwable) {}
        _uiState.update { it.copy(bubbleCategory = BubbleMediaCategory.FOLDERS) }
        refreshBubbleMedia()
    }

    fun onBubbleFilesAdded(uris: List<Uri>, categoryHint: BubbleMediaCategory = _uiState.value.bubbleCategory) {
        val app = appContext ?: return
        val scope = ioScope ?: return
        if (uris.isEmpty()) return
        scope.launch {
            val inspected = uris.mapNotNull { BubbleMediaRepository.inspectUriToItem(app, it, categoryHint) }
            if (inspected.isNotEmpty()) {
                _uiState.update { s ->
                    s.copy(bubbleItems = (inspected + s.bubbleItems).distinctBy { it.id })
                }
            }
        }
    }

    fun onBubbleUpdateSettings(settings: BubbleSettings) {
        val app = appContext ?: return
        val prev = _uiState.value.bubbleSettings
        var finalSettings = settings
        val activePeer = _uiState.value.connectedPeerName
        if (!activePeer.isNullOrBlank()) {
            val wasTrusted = prev.trustedPeerNames.any { it.equals(activePeer, ignoreCase = true) }
            val nowTrusted = settings.trustedPeerNames.any { it.equals(activePeer, ignoreCase = true) }
            if (!wasTrusted && nowTrusted) {
                val token = com.filetransfer.app.data.PeerE2eeSession.generateTrustTokenHex()
                val myName = _uiState.value.accountProfile?.displayName
                    ?.takeIf { it.isNotBlank() }
                    ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifEmpty { "Android Device" }
                val peerId = "android_${activePeer}".lowercase().replace(Regex("[^a-z0-9]+"), "_").take(64)
                relayClient?.sendTrustGrant(peerId, myName, "Android", token)
                val rec = com.filetransfer.app.data.TrustedDeviceRecord(
                    id = peerId,
                    name = activePeer,
                    os = "Windows",
                    trustToken = token,
                    lastSeenAt = System.currentTimeMillis()
                )
                finalSettings = settings.copy(
                    trustedDevices = (listOf(rec) + settings.trustedDevices.filterNot { it.name.equals(activePeer, ignoreCase = true) }).take(20)
                )
            } else if (wasTrusted && !nowTrusted) {
                finalSettings = settings.copy(
                    trustedDevices = settings.trustedDevices.filterNot { it.name.equals(activePeer, ignoreCase = true) }
                )
            }
        }
        BubbleSettingsStore.save(app, finalSettings)
        relayClient?.bubbleAutoReceivePaired = finalSettings.autoReceivePaired
        relayClient?.receivePolicy = finalSettings.receivePolicy
        relayClient?.trustedPeerNames = finalSettings.trustedPeerNames
        _uiState.update { it.copy(bubbleSettings = finalSettings) }
        if (!finalSettings.enabled || !finalSettings.systemOverlayEnabled) {
            FloatingBubbleService.stop(app)
        } else if (finalSettings.systemOverlayEnabled && canDrawOverlaysCompat(app)) {
            FloatingBubbleService.start(app)
        }
        if (finalSettings.backgroundReceiving) {
            com.filetransfer.app.service.TransferKeepAliveService.startOrUpdate(
                app,
                "FILE TRANSFER Ready",
                "Background receiving enabled (${finalSettings.receivePolicy.label})"
            )
        } else if (_uiState.value.activeTransferCount == 0 && _uiState.value.connectedPeerName == null) {
            com.filetransfer.app.service.TransferKeepAliveService.stop(app)
        }
        syncFloatingBubbleBus()
    }

    fun onBubbleToggleSystemOverlay(enable: Boolean) {
        val app = appContext ?: return
        if (enable && !canDrawOverlaysCompat(app)) {
            onBubbleUpdateSettings(_uiState.value.bubbleSettings.copy(systemOverlayEnabled = true))
            _events.tryEmit(UiEvent.RequestOverlayPermission)
            return
        }
        val next = _uiState.value.bubbleSettings.copy(systemOverlayEnabled = enable)
        onBubbleUpdateSettings(next)
        if (enable) {
            val started = FloatingBubbleService.start(app)
            _events.tryEmit(
                UiEvent.ShowToastAndSnackbar(
                    if (started) "Floating Bubble enabled over other apps" else "Grant overlay permission to show Floating Bubble"
                )
            )
        } else {
            FloatingBubbleService.stop(app)
            _events.tryEmit(UiEvent.ShowToastAndSnackbar("Floating Bubble hidden"))
        }
    }

    fun onBubbleEmitHover(transferId: String, item: BubbleMediaItem, edge: String, itemCount: Int, totalSize: Long) {
        val app = appContext ?: return
        val client = relayClient ?: return
        val scope = ioScope ?: return
        scope.launch {
            val thumb = BubbleMediaRepository.getOrBuildTinyPreviewDataUrl(app, item)
            client.sendBubbleSignal(
                bubbleType = "bubble:hover",
                transferId = transferId,
                fileName = item.name,
                fileSize = item.size,
                fileType = item.mimeType,
                previewDataUrl = thumb,
                edge = edge,
                itemCount = itemCount,
                totalSize = totalSize
            )
        }
    }

    fun onBubbleEmitHeartbeat(transferId: String) {
        relayClient?.sendBubbleSignal(bubbleType = "bubble:heartbeat", transferId = transferId)
    }

    fun onBubbleEmitCancel(transferId: String) {
        relayClient?.sendBubbleSignal(bubbleType = "bubble:cancel", transferId = transferId)
    }

    fun onBubbleCommitSend(transferId: String, items: List<BubbleMediaItem>, edge: String) {
        val app = appContext ?: return
        val client = relayClient ?: return
        val scope = ioScope ?: return
        if (items.isEmpty()) return
        val uris = items.map { it.uri }
        val wasConnected = _uiState.value.isPeerConnected
        if (!wasConnected && _uiState.value.mode != TransferMode.SENDING) {
            onSendClicked()
        }
        scope.launch {
            val thumb = BubbleMediaRepository.getOrBuildTinyPreviewDataUrl(app, items.first())
            val metas = client.sendBubbleFiles(uris, transferId, edge, thumb)
            recordOutgoingItems(metas, wasConnected)
            _uiState.update { it.copy(bubbleSelectedIds = emptySet()) }
        }
    }

    fun onBubbleDismissOverlay() {
        bubbleWatchdogJob?.cancel()
        _uiState.update { it.copy(bubbleOverlayState = BubbleOverlayUiState(stage = BubbleStage.IDLE)) }
    }

    fun onBubbleOpenReceived() {
        val st = _uiState.value.bubbleOverlayState
        val uri = st.savedUriString ?: return
        val item = TransferProgressItem(
            id = st.transferId ?: "bubble",
            name = st.fileName.ifBlank { "Shared File" },
            direction = "receive",
            bytesTransferred = st.totalBytes,
            totalBytes = st.totalBytes,
            status = ItemTransferStatus.COMPLETED,
            localUriString = uri,
            mimeType = st.fileType
        )
        _events.tryEmit(UiEvent.OpenSavedFile(item))
    }

    fun onBubbleShareReceived() {
        val st = _uiState.value.bubbleOverlayState
        val uri = st.savedUriString ?: return
        _events.tryEmit(UiEvent.ShareSavedFile(uri, st.fileType, st.fileName))
    }

    override fun onCleared() {
        bubbleWatchdogJob?.cancel()
        discoveryJob?.cancel()
        stopRadarScan()
        stopLocalHosting()
        hotspotManager?.release()
        releaseTransferLocks()
        relayClient?.disconnect(preserveQueuedSends = false)
        ioScope?.cancel()
        super.onCleared()
    }

    companion object {
        const val DEFAULT_REMOTE_SIGNALING_URL = "https://file-transfer-webrtc.devmurariparth410.workers.dev"
        private const val PREFS_NAME = "file_transfer_prefs"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_USER_CLEARED_SERVER = "user_cleared_server"
        private const val KEY_CLOUD_MIGRATED_V121 = "cloud_migrated_v121"
        private const val KEY_CONNECTION_PREF = "connection_preference"
        private const val KEY_GUEST_AVATAR = "guest_avatar"

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 B"
            val units = arrayOf("B", "KB", "MB", "GB", "TB")
            var value = bytes.toDouble()
            var idx = 0
            while (value >= 1024.0 && idx < units.lastIndex) {
                value /= 1024.0
                idx++
            }
            return if (idx == 0) {
                "$bytes B"
            } else {
                String.format(Locale.US, "%.1f %s", value, units[idx])
            }
        }

        fun formatSpeed(bytesPerSec: Long): String {
            if (bytesPerSec <= 0L) return "-- MB/s"
            return "${formatBytes(bytesPerSec)}/s"
        }
    }
}
