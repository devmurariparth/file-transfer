package com.filetransfer.app

import android.Manifest
import android.accounts.AccountManager
import android.app.Activity
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.filetransfer.app.data.DeviceStorageRepository
import com.filetransfer.app.service.FloatingBubbleService
import com.filetransfer.app.ui.FileTransferScreen
import com.filetransfer.app.ui.theme.FileTransferTheme
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val deepLinkUriFlow = MutableStateFlow<Uri?>(null)
    private val sharedUrisFlow = MutableStateFlow<List<Uri>>(emptyList())
    private val openBubbleFlow = MutableStateFlow(false)
    private val openReceiveFlow = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            dispatchIncomingIntent(intent)
        }
        enableEdgeToEdge()
        setContent {
            val systemDark = isSystemInDarkTheme()
            var darkThemeOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
            val isDark = darkThemeOverride ?: systemDark

            LaunchedEffect(isDark) {
                try {
                    enableEdgeToEdge(
                        statusBarStyle = if (isDark) {
                            SystemBarStyle.dark(Color.TRANSPARENT)
                        } else {
                            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                        },
                        navigationBarStyle = if (isDark) {
                            SystemBarStyle.dark(Color.TRANSPARENT)
                        } else {
                            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                        }
                    )
                } catch (_: Throwable) {}
            }

            FileTransferTheme(darkTheme = isDark) {
                val transferViewModel: FileTransferViewModel = viewModel()
                val context = LocalContext.current
                val lifecycleOwner = LocalLifecycleOwner.current

                LaunchedEffect(transferViewModel) {
                    transferViewModel.attachAndroidPlatform(context)
                    launch {
                        deepLinkUriFlow.collect { incomingUri ->
                            if (incomingUri != null) {
                                transferViewModel.onIncomingDeepLink(incomingUri)
                                deepLinkUriFlow.value = null
                            }
                        }
                    }
                    launch {
                        sharedUrisFlow.collect { uris ->
                            if (uris.isNotEmpty()) {
                                transferViewModel.onShareIntentFiles(uris)
                                sharedUrisFlow.value = emptyList()
                            }
                        }
                    }
                    launch {
                        openBubbleFlow.collect { shouldOpen ->
                            if (shouldOpen) {
                                transferViewModel.onOpenBubbleShareScreen()
                                openBubbleFlow.value = false
                            }
                        }
                    }
                    launch {
                        openReceiveFlow.collect { shouldOpen ->
                            if (shouldOpen) {
                                transferViewModel.onOpenQuickConnect(0)
                                openReceiveFlow.value = false
                            }
                        }
                    }
                }

                // Refresh live OS device storage stats whenever user returns to the app
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            transferViewModel.refreshStorageStats()
                            transferViewModel.refreshProximityCapabilities()
                            transferViewModel.onBubbleRefreshOverlayPermission()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                val uiState by transferViewModel.uiState.collectAsStateWithLifecycle()
                val snackbarHostState = remember { SnackbarHostState() }
                val uiScope = rememberCoroutineScope()

                val photoPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.PickMultipleVisualMedia()
                ) { uris ->
                    if (uris.isNotEmpty()) transferViewModel.onSendFilesPicked(uris)
                }

                val videoPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.PickMultipleVisualMedia()
                ) { uris ->
                    if (uris.isNotEmpty()) transferViewModel.onSendFilesPicked(uris)
                }

                val filePickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenMultipleDocuments()
                ) { uris ->
                    if (uris.isNotEmpty()) {
                        if (uiState.currentScreen == AppDestination.BUBBLE_SHARE) {
                            transferViewModel.onBubbleFilesAdded(uris)
                        } else {
                            transferViewModel.onSendFilesPicked(uris)
                        }
                    }
                }

                val folderPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocumentTree()
                ) { treeUri ->
                    if (treeUri != null) {
                        transferViewModel.onBubbleFolderPicked(treeUri)
                    }
                }

                val audioPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenMultipleDocuments()
                ) { uris ->
                    if (uris.isNotEmpty()) transferViewModel.onSendFilesPicked(uris)
                }

                val backupRestoreLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) transferViewModel.onRestoreVaultBackupUri(uri)
                }

                val mediaPermLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    transferViewModel.onMediaPermissionResult()
                }

                val proximityPermLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    transferViewModel.onProximityPermissionsResult()
                }

                var pendingCredentialAction by remember { mutableStateOf("export") }

                val googleAccountLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    if (result.resultCode == Activity.RESULT_OK) {
                        val name = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
                        if (!name.isNullOrBlank()) {
                            transferViewModel.onGoogleAccountChosenFromSystem(name)
                        } else {
                            val deviceEmails = readDeviceGoogleEmails(context)
                            transferViewModel.onDeviceGoogleAccountsFound(deviceEmails)
                            if (deviceEmails.size == 1) {
                                transferViewModel.onGoogleAccountChosenFromSystem(deviceEmails.first())
                            } else {
                                Toast.makeText(
                                    context,
                                    "Pick an account chip or enter your email below.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    } else {
                        val deviceEmails = readDeviceGoogleEmails(context)
                        transferViewModel.onDeviceGoogleAccountsFound(deviceEmails)
                    }
                }

                fun launchSystemAccountChooserOrInline() {
                    val deviceEmails = readDeviceGoogleEmails(context)
                    transferViewModel.onDeviceGoogleAccountsFound(deviceEmails)
                    val launched = try {
                        val pickIntent = AccountManager.newChooseAccountIntent(
                            null,
                            null,
                            arrayOf("com.google"),
                            "Choose your Google account for FILE TRANSFER",
                            null,
                            null,
                            null
                        )
                        googleAccountLauncher.launch(pickIntent)
                        true
                    } catch (_: Throwable) {
                        false
                    }
                    if (!launched) {
                        if (deviceEmails.size == 1) {
                            transferViewModel.onGoogleAccountChosenFromSystem(deviceEmails.first())
                        } else if (deviceEmails.isEmpty()) {
                            try {
                                val fallbackIntent = AccountManager.newChooseAccountIntent(
                                    null,
                                    null,
                                    null,
                                    "Choose an email account on this phone",
                                    null,
                                    null,
                                    null
                                )
                                googleAccountLauncher.launch(fallbackIntent)
                            } catch (_: Throwable) {
                                Toast.makeText(
                                    context,
                                    "System Google picker unavailable — enter your Name & Gmail below.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }

                val googleAccountsPermLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) {
                    launchSystemAccountChooserOrInline()
                }

                val deviceCredentialLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    if (result.resultCode == Activity.RESULT_OK) {
                        if (pendingCredentialAction == "unlock") {
                            transferViewModel.onUnlockAppSuccess()
                        } else {
                            transferViewModel.performVaultExport()
                        }
                    }
                }

                fun safeRunLauncher(fallbackMessage: String, block: () -> Unit) {
                    try {
                        block()
                    } catch (_: Throwable) {
                        Toast.makeText(context, fallbackMessage, Toast.LENGTH_SHORT).show()
                    }
                }

                LaunchedEffect(transferViewModel) {
                    var snackbarJob: Job? = null
                    transferViewModel.events.collect { event ->
                        when (event) {
                            is UiEvent.ShowToastAndSnackbar -> {
                                try {
                                    Toast.makeText(
                                        context,
                                        event.message,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } catch (_: Throwable) {}
                                snackbarJob?.cancel()
                                snackbarJob = launch {
                                    try {
                                        snackbarHostState.currentSnackbarData?.dismiss()
                                        snackbarHostState.showSnackbar(
                                            message = event.message,
                                            duration = SnackbarDuration.Short
                                        )
                                    } catch (_: Throwable) {}
                                }
                            }
                            UiEvent.RequestBackupRestoreFile -> {
                                safeRunLauncher("File picker unavailable on this device") {
                                    backupRestoreLauncher.launch(arrayOf("application/json", "*/*"))
                                }
                            }
                            UiEvent.LaunchSystemGoogleAccountPicker -> {
                                val deviceEmails = readDeviceGoogleEmails(context)
                                transferViewModel.onDeviceGoogleAccountsFound(deviceEmails)
                                val webClientId = try {
                                    context.getString(R.string.default_web_client_id).trim()
                                } catch (_: Throwable) {
                                    ""
                                }
                                val hostActivity = findHostActivity(context)
                                if (webClientId.isNotEmpty() && hostActivity != null) {
                                    uiScope.launch {
                                        val ok = try {
                                            val credentialManager = CredentialManager.create(context)
                                            val googleOption = GetGoogleIdOption.Builder()
                                                .setFilterByAuthorizedAccounts(false)
                                                .setServerClientId(webClientId)
                                                .setAutoSelectEnabled(false)
                                                .build()
                                            val req = GetCredentialRequest.Builder()
                                                .addCredentialOption(googleOption)
                                                .build()
                                            val res = credentialManager.getCredential(hostActivity, req)
                                            val cred = res.credential
                                            if (cred is CustomCredential &&
                                                cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                                            ) {
                                                val googleCred = GoogleIdTokenCredential.createFrom(cred.data)
                                                transferViewModel.onGoogleAccountChosenFromSystem(
                                                    email = googleCred.id,
                                                    displayNameOverride = googleCred.displayName,
                                                    verifiedByOAuth = true
                                                )
                                                true
                                            } else {
                                                false
                                            }
                                        } catch (_: Throwable) {
                                            false
                                        }
                                        if (!ok) {
                                            if (ContextCompat.checkSelfPermission(
                                                    context,
                                                    Manifest.permission.GET_ACCOUNTS
                                                ) != PackageManager.PERMISSION_GRANTED &&
                                                deviceEmails.isEmpty()
                                            ) {
                                                googleAccountsPermLauncher.launch(Manifest.permission.GET_ACCOUNTS)
                                            } else {
                                                launchSystemAccountChooserOrInline()
                                            }
                                        }
                                    }
                                } else {
                                    if (ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.GET_ACCOUNTS
                                        ) != PackageManager.PERMISSION_GRANTED &&
                                        deviceEmails.isEmpty()
                                    ) {
                                        googleAccountsPermLauncher.launch(Manifest.permission.GET_ACCOUNTS)
                                    } else {
                                        launchSystemAccountChooserOrInline()
                                    }
                                }
                            }
                            is UiEvent.RequestDeviceCredentialConfirm -> {
                                pendingCredentialAction = event.actionTag
                                val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                                val title = if (event.actionTag == "unlock") "Unlock FILE TRANSFER" else "Verify Device Lock"
                                val desc = if (event.actionTag == "unlock") {
                                    "Unlock to access your encrypted transfer vault"
                                } else {
                                    "Unlock to export encrypted transfer vault backup"
                                }
                                @Suppress("DEPRECATION")
                                val confirmIntent = try {
                                    km?.createConfirmDeviceCredentialIntent(title, desc)
                                } catch (_: Throwable) {
                                    null
                                }
                                val launchedCred = if (confirmIntent != null) {
                                    try {
                                        deviceCredentialLauncher.launch(confirmIntent)
                                        true
                                    } catch (_: Throwable) {
                                        false
                                    }
                                } else {
                                    false
                                }
                                if (!launchedCred) {
                                    if (event.actionTag == "unlock") {
                                        transferViewModel.onUnlockAppSuccess()
                                    } else {
                                        transferViewModel.performVaultExport()
                                    }
                                }
                            }
                            UiEvent.RequestMediaPermissions -> {
                                safeRunLauncher("Permission dialog unavailable") {
                                    mediaPermLauncher.launch(DeviceStorageRepository.requiredMediaPermissions())
                                }
                            }
                            UiEvent.RequestProximityPermissions -> {
                                safeRunLauncher("Nearby permission dialog unavailable") {
                                    proximityPermLauncher.launch(requiredProximityPermissions())
                                }
                            }
                            UiEvent.RequestOverlayPermission -> {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                    try {
                                        val ovIntent = Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        context.startActivity(ovIntent)
                                    } catch (_: Throwable) {
                                        Toast.makeText(context, "Open Settings -> Display over other apps", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            is UiEvent.ShareSavedFile -> {
                                try {
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = event.mimeType.ifBlank { "*/*" }
                                        putExtra(Intent.EXTRA_STREAM, Uri.parse(event.uriString))
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "Share ${event.fileName}"))
                                } catch (_: Throwable) {
                                    Toast.makeText(context, "Unable to share file", Toast.LENGTH_SHORT).show()
                                }
                            }
                            is UiEvent.OpenSavedFile -> {
                                openReceivedFile(context, event.item)
                            }
                            is UiEvent.ShareConnectionText -> {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, event.shareText)
                                }
                                try {
                                    context.startActivity(Intent.createChooser(shareIntent, "Share FILE TRANSFER Code"))
                                } catch (_: Throwable) {
                                    try {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        clipboard?.setPrimaryClip(ClipData.newPlainText("FILE TRANSFER Invite", event.shareText))
                                        Toast.makeText(context, "Invite link copied to clipboard", Toast.LENGTH_SHORT).show()
                                    } catch (_: Throwable) {}
                                }
                            }
                        }
                    }
                }

                FileTransferScreen(
                    uiState = uiState,
                    snackbarHostState = snackbarHostState,
                    isDarkTheme = isDark,
                    onToggleTheme = { darkThemeOverride = !isDark },
                    onSelectHomeTab = transferViewModel::onSelectHomeTab,
                    onNavigate = transferViewModel::navigateTo,
                    onRefreshStorage = transferViewModel::refreshStorageStats,
                    onRequestMediaPermission = transferViewModel::onRequestMediaPermissions,
                    onCleanAppCache = transferViewModel::onCleanAppCache,
                    onOpenAccountDialog = transferViewModel::onOpenAccountDialog,
                    onCloseAccountDialog = transferViewModel::onCloseAccountDialog,
                    onRequestSystemGoogleSignIn = transferViewModel::onRequestSystemGoogleSignIn,
                    onSelectDeviceGoogleEmail = { email ->
                        transferViewModel.onGoogleAccountChosenFromSystem(email)
                    },
                    onCompleteAccountLogin = transferViewModel::onCompleteAccountLogin,
                    onUpdateAvatar = transferViewModel::onUpdateAvatar,
                    onExportVaultBackup = transferViewModel::onExportVaultBackup,
                    onRequestRestoreVaultBackup = transferViewModel::onRequestRestoreVaultBackup,
                    onSignOut = transferViewModel::onSignOut,
                    onOpenSecurityDialog = transferViewModel::onOpenSecurityDialog,
                    onCloseSecurityDialog = transferViewModel::onCloseSecurityDialog,
                    onToggleAppLock = transferViewModel::onSetAppLockEnabled,
                    onRequestSystemUnlock = {
                        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                        pendingCredentialAction = "unlock"
                        @Suppress("DEPRECATION")
                        val intentLock = try {
                            km?.createConfirmDeviceCredentialIntent(
                                "Unlock FILE TRANSFER",
                                "Verify device PIN or Fingerprint"
                            )
                        } catch (_: Throwable) {
                            null
                        }
                        val ok = if (intentLock != null) {
                            try {
                                deviceCredentialLauncher.launch(intentLock)
                                true
                            } catch (_: Throwable) {
                                false
                            }
                        } else {
                            false
                        }
                        if (!ok) {
                            transferViewModel.onUnlockAppSuccess()
                        }
                    },
                    onVerifyPinUnlock = transferViewModel::onVerifyVaultPinUnlock,
                    onWipePrivacyData = transferViewModel::onWipeAllPrivacyData,
                    onOpenServerDialog = transferViewModel::onOpenServerDialog,
                    onCloseServerDialog = transferViewModel::onCloseServerDialog,
                    onTestServerConnection = transferViewModel::onTestServerConnection,
                    onSaveServerUrl = transferViewModel::onSaveServerUrl,
                    onSelectOfflineWifi = transferViewModel::onSelectOfflineWifi,
                    onSelectConnectionPreference = transferViewModel::onSelectConnectionPreference,
                    onOpenServerlessDialog = transferViewModel::onOpenServerlessDialog,
                    onCloseServerlessDialog = transferViewModel::onCloseServerlessDialog,
                    onStartServerlessSend = transferViewModel::onStartServerlessSendClicked,
                    onShareServerlessSignal = transferViewModel::onShareServerlessSignalClicked,
                    onSubmitServerlessSignalText = transferViewModel::onSubmitServerlessSignalText,
                    onSwitchFromServerlessToCloud = transferViewModel::onSwitchFromServerlessToCloud,
                    onOpenShareToPcDialog = transferViewModel::onOpenShareToPcDialog,
                    onCloseShareToPcDialog = transferViewModel::onCloseShareToPcDialog,
                    onOpenQuickConnect = { tab -> transferViewModel.onOpenQuickConnect(tab) },
                    onCloseQuickConnect = transferViewModel::onCloseQuickConnect,
                    onConnectToNearbyPeer = transferViewModel::onConnectToNearbyPeer,
                    onRequestProximityPermissions = transferViewModel::onRequestProximityPermissions,
                    onRefreshNearbyScan = transferViewModel::onRefreshNearbyScan,
                    onToggleInstantHotspot = transferViewModel::onToggleInstantHotspot,
                    onConnectDirectEndpoint = transferViewModel::onConnectDirectEndpoint,
                    onQrScanned = transferViewModel::onQrScanned,
                    onConnectionCodeChanged = transferViewModel::onConnectionCodeChanged,
                    onClearCodeInput = transferViewModel::onClearCodeInput,
                    onSendClicked = transferViewModel::onSendClicked,
                    onReceiveClicked = transferViewModel::onReceiveClicked,
                    onShareConnectionInvite = transferViewModel::onShareConnectionInvite,
                    onPickPhotosToSend = {
                        safeRunLauncher("Photo picker unavailable — try 'Files & APKs'") {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                    },
                    onPickVideosToSend = {
                        safeRunLauncher("Video picker unavailable — try 'Files & APKs'") {
                            videoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                            )
                        }
                    },
                    onPickAudioToSend = {
                        safeRunLauncher("Audio picker unavailable on this device") {
                            audioPickerLauncher.launch(arrayOf("audio/*"))
                        }
                    },
                    onOpenAppsPicker = transferViewModel::onOpenAppsPicker,
                    onCloseAppsPicker = transferViewModel::onCloseAppsPicker,
                    onAppSearchQueryChanged = transferViewModel::onAppSearchQueryChanged,
                    onSendSelectedApps = transferViewModel::onSendSelectedApps,
                    onPickFilesToSend = {
                        safeRunLauncher("Document file picker unavailable on this device") {
                            filePickerLauncher.launch(arrayOf("*/*"))
                        }
                    },
                    onAcceptIncomingOffer = transferViewModel::onAcceptIncomingOffer,
                    onDeclineIncomingOffer = transferViewModel::onDeclineIncomingOffer,
                    onCancelTransferItem = transferViewModel::onCancelTransferItem,
                    onCancelAllTransfers = transferViewModel::onCancelAllTransfers,
                    onOpenReceivedItem = { item -> openReceivedFile(context, item) },
                    onCopyCodeClicked = { code ->
                        try {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("Connection Code", code))
                        } catch (_: Throwable) {}
                        transferViewModel.onCodeCopied(code)
                    },
                    onResetSessionClicked = transferViewModel::onResetSession,
                    onOpenBubbleShare = transferViewModel::onOpenBubbleShareScreen,
                    onBubbleRefreshMedia = transferViewModel::refreshBubbleMedia,
                    onBubbleSelectCategory = transferViewModel::onBubbleSelectCategory,
                    onBubbleToggleMultiSelect = transferViewModel::onBubbleToggleMultiSelect,
                    onBubbleToggleItemSelection = transferViewModel::onBubbleToggleItemSelection,
                    onBubblePickFolder = {
                        safeRunLauncher("Folder picker unavailable on this device") {
                            folderPickerLauncher.launch(null)
                        }
                    },
                    onBubbleUpdateSettings = transferViewModel::onBubbleUpdateSettings,
                    onBubbleToggleSystemOverlay = transferViewModel::onBubbleToggleSystemOverlay,
                    onBubbleEmitHover = transferViewModel::onBubbleEmitHover,
                    onBubbleEmitHeartbeat = transferViewModel::onBubbleEmitHeartbeat,
                    onBubbleEmitCancel = transferViewModel::onBubbleEmitCancel,
                    onBubbleCommitSend = transferViewModel::onBubbleCommitSend,
                    onBubbleDroppedUris = { uris -> transferViewModel.onBubbleFilesAdded(uris) },
                    onBubbleDismissOverlay = transferViewModel::onBubbleDismissOverlay,
                    onBubbleOpenReceived = transferViewModel::onBubbleOpenReceived,
                    onBubbleShareReceived = transferViewModel::onBubbleShareReceived
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchIncomingIntent(intent)
    }

    private fun dispatchIncomingIntent(incoming: Intent?) {
        if (incoming == null) return
        if ((incoming.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return

        if (incoming.getBooleanExtra(FloatingBubbleService.OPEN_BUBBLE_EXTRA, false)) {
            openBubbleFlow.value = true
            incoming.removeExtra(FloatingBubbleService.OPEN_BUBBLE_EXTRA)
        }
        if (incoming.getBooleanExtra(FloatingBubbleService.OPEN_RECEIVE_EXTRA, false)) {
            openReceiveFlow.value = true
            incoming.removeExtra(FloatingBubbleService.OPEN_RECEIVE_EXTRA)
        }

        when (incoming.action) {
            Intent.ACTION_SEND -> {
                val uris = LinkedHashSet<Uri>()
                val extra = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    incoming.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    incoming.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (extra != null) uris.add(extra)
                incoming.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i).uri?.let { uris.add(it) }
                    }
                }
                if (uris.isNotEmpty()) {
                    sharedUrisFlow.value = uris.toList()
                    incoming.action = null
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = LinkedHashSet<Uri>()
                val extras = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    incoming.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    incoming.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                extras?.forEach { uris.add(it) }
                incoming.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i).uri?.let { uris.add(it) }
                    }
                }
                if (uris.isNotEmpty()) {
                    sharedUrisFlow.value = uris.toList()
                    incoming.action = null
                }
            }
            else -> {
                incoming.data?.let {
                    deepLinkUriFlow.value = it
                    incoming.data = null
                }
            }
        }
    }

    private fun openReceivedFile(context: Context, item: TransferProgressItem) {
        val uriString = item.localUriString ?: return
        val uri = Uri.parse(uriString)
        val isApk = item.name.endsWith(".apk", ignoreCase = true)
        if (isApk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            Toast.makeText(
                context,
                "Allow 'Install unknown apps' for FILE TRANSFER only if you trust this sender.",
                Toast.LENGTH_LONG
            ).show()
            try {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(permIntent)
            } catch (_: Exception) {}
            return
        }

        val mime = if (isApk) {
            "application/vnd.android.package-archive"
        } else {
            item.mimeType.ifBlank { "*/*" }
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(
                context,
                "Saved in Downloads/FILE_TRANSFER/${item.name}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun findHostActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    private fun requiredProximityPermissions(): Array<String> {
        val list = mutableListOf(Manifest.permission.CHANGE_WIFI_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            list.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list.add(Manifest.permission.BLUETOOTH_SCAN)
            list.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        return list.toTypedArray()
    }

    private fun readDeviceGoogleEmails(context: Context): List<String> {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.GET_ACCOUNTS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }
        return try {
            val am = AccountManager.get(context)
            val googleOnly = am.getAccountsByType("com.google")
                .mapNotNull { it.name.trim().takeIf { n -> n.contains('@') } }
            if (googleOnly.isNotEmpty()) {
                googleOnly.distinct()
            } else {
                am.accounts
                    .mapNotNull { it.name.trim().takeIf { n -> n.contains('@') } }
                    .distinct()
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
