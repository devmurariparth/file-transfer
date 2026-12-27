package com.filetransfer.app

import com.filetransfer.app.data.AuthProvider
import com.filetransfer.app.data.AvatarChoice
import com.filetransfer.app.data.RelayTransferClient
import com.filetransfer.app.data.TransferActivityEntry
import com.filetransfer.app.data.UserAccountProfile
import com.filetransfer.app.data.VaultJsonCodec
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTransferViewModelTest {

    @Test
    fun codeGeneratorProducesUniqueSixDigitCodes() {
        val generator = ConnectionCodeGenerator()
        val seen = HashSet<String>()
        repeat(500) {
            val code = generator.nextUniqueCode()
            assertTrue("Expected 6 numeric digits but got $code", code.matches(Regex("^\\d{6}$")))
            assertTrue("Expected unique code without collision: $code", seen.add(code))
        }
    }

    @Test
    fun sendClickGeneratesUniqueSixDigitCodeAndEmitsToastEvent() = runBlocking {
        val vm = FileTransferViewModel()
        var capturedEvent: UiEvent? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            capturedEvent = withTimeout(5_000) { vm.events.first() }
        }

        vm.onSendClicked()
        job.join()

        val firstCode = vm.uiState.value.generatedCode
        assertEquals(TransferMode.SENDING, vm.uiState.value.mode)
        assertNotNull(firstCode)
        assertTrue(firstCode!!.matches(Regex("^\\d{6}$")))
        assertNull(vm.uiState.value.inputError)
        assertFalse(vm.uiState.value.isCodeCopied)
        assertTrue(capturedEvent is UiEvent.ShowToastAndSnackbar)
        assertTrue((capturedEvent as UiEvent.ShowToastAndSnackbar).message.contains(firstCode))

        vm.onCodeCopied(firstCode)
        assertTrue(vm.uiState.value.isCodeCopied)

        vm.onSendClicked()
        val secondCode = vm.uiState.value.generatedCode
        assertNotNull(secondCode)
        assertNotEquals("Consecutive generated codes should be unique", firstCode, secondCode)
        assertFalse("New code generation should reset copied badge", vm.uiState.value.isCodeCopied)
    }

    @Test
    fun connectionCodeInputFiltersNonDigitsAndCapsAtSixDigits() {
        val vm = FileTransferViewModel()
        vm.onConnectionCodeChanged("12a-34b56789")

        assertEquals("123456", vm.uiState.value.connectionCodeInput)
        assertTrue(vm.uiState.value.isCodeInputComplete)
    }

    @Test
    fun receiveValidationRejectsShortCodeAndAcceptsSixDigits() {
        val vm = FileTransferViewModel()
        vm.onConnectionCodeChanged("123")
        vm.onReceiveClicked()

        assertEquals(TransferMode.IDLE, vm.uiState.value.mode)
        assertNotNull(vm.uiState.value.inputError)

        vm.onConnectionCodeChanged("654321")
        vm.onReceiveClicked()

        assertEquals(TransferMode.RECEIVING, vm.uiState.value.mode)
        assertEquals("654321", vm.uiState.value.activeReceiveCode)
        assertNull(vm.uiState.value.inputError)
    }

    @Test
    fun webSocketUrlNormalizationSupportsHttpHttpsAndLanAddresses() {
        assertEquals(
            "wss://file-transfer.onrender.com",
            RelayTransferClient.normalizeWebSocketUrl("https://file-transfer.onrender.com/")
        )
        assertEquals(
            "ws://192.168.1.25:3000",
            RelayTransferClient.normalizeWebSocketUrl("http://192.168.1.25:3000")
        )
        assertEquals(
            "ws://10.0.2.2:3000",
            RelayTransferClient.normalizeWebSocketUrl("10.0.2.2:3000")
        )
        assertEquals(
            "wss://my-host.fly.dev",
            RelayTransferClient.normalizeWebSocketUrl("my-host.fly.dev")
        )
        assertEquals(
            "ws://172.20.10.1:42150",
            RelayTransferClient.normalizeWebSocketUrl("172.20.10.1:42150")
        )
        assertEquals(
            "application/vnd.android.package-archive",
            RelayTransferClient.normalizeMimeType("MyApp_v2.apk", "application/octet-stream")
        )
    }

    @Test
    fun appsPickerAndServerSettingsUpdateUiStateCleanly() {
        val vm = FileTransferViewModel()
        vm.onOpenAppsPicker()
        assertTrue(vm.uiState.value.isAppsPickerOpen)

        vm.onAppSearchQueryChanged("whatsapp")
        assertEquals("whatsapp", vm.uiState.value.appSearchQuery)

        vm.onCloseAppsPicker()
        assertFalse(vm.uiState.value.isAppsPickerOpen)
        assertEquals("", vm.uiState.value.appSearchQuery)

        vm.onSaveServerUrl("  192.168.43.1:42150  ")
        assertEquals("192.168.43.1:42150", vm.uiState.value.serverUrl)
        assertFalse(vm.uiState.value.isServerDialogOpen)
    }

    @Test
    fun formatBytesDisplaysHumanReadableSizes() {
        assertEquals("0 B", FileTransferViewModel.formatBytes(0L))
        assertEquals("512 B", FileTransferViewModel.formatBytes(512L))
        assertEquals("1.5 MB", FileTransferViewModel.formatBytes(1_572_864L))
        assertEquals("4.0 GB", FileTransferViewModel.formatBytes(4L * 1024L * 1024L * 1024L))
        assertEquals("-- MB/s", FileTransferViewModel.formatSpeed(0L))
        assertEquals("64.0 MB/s", FileTransferViewModel.formatSpeed(64L * 1024L * 1024L))
    }

    @Test
    fun accountProvidersBoyGirlAvatarsAndVaultSerializationWork() {
        val vm = FileTransferViewModel()
        vm.onOpenAccountDialog()
        assertTrue(vm.uiState.value.isAccountDialogOpen)

        vm.onSignInWithProvider(
            provider = AuthProvider.APPLE,
            displayName = "Test User",
            email = "user@icloud.com",
            avatar = AvatarChoice.GIRL_STAR
        )

        val profile = vm.uiState.value.accountProfile
        assertNotNull(profile)
        assertEquals(AuthProvider.APPLE, profile!!.provider)
        assertEquals(AvatarChoice.GIRL_STAR, vm.uiState.value.selectedAvatar)
        assertFalse(vm.uiState.value.selectedAvatar.isBoy)
        assertFalse(vm.uiState.value.isAccountDialogOpen)

        vm.onUpdateAvatar(AvatarChoice.BOY_TECH)
        assertEquals(AvatarChoice.BOY_TECH, vm.uiState.value.selectedAvatar)
        assertTrue(vm.uiState.value.selectedAvatar.isBoy)
        assertEquals(AvatarChoice.BOY_TECH, vm.uiState.value.accountProfile?.avatar)

        val encoded = VaultJsonCodec.encodeProfile(vm.uiState.value.accountProfile!!)
        val decoded: UserAccountProfile = VaultJsonCodec.decodeProfile(encoded)
        assertEquals(profile.uid, decoded.uid)
        assertEquals(AuthProvider.APPLE, decoded.provider)
        assertEquals(AvatarChoice.BOY_TECH, decoded.avatar)

        val activityArr = VaultJsonCodec.encodeActivities(
            listOf(
                TransferActivityEntry(
                    id = "a1",
                    fileName = "vacation.mp4",
                    peerName = "MacBook",
                    direction = "send",
                    fileCount = 1,
                    totalBytes = 12_500_000L,
                    timestampMs = 1000L,
                    status = "Sent",
                    accountUid = profile.uid
                )
            )
        )
        val restored = VaultJsonCodec.decodeActivities(activityArr)
        assertEquals(1, restored.size)
        assertEquals("vacation.mp4", restored[0].fileName)

        vm.navigateTo(AppDestination.MANAGE_STORAGE)
        assertEquals(AppDestination.MANAGE_STORAGE, vm.uiState.value.currentScreen)

        vm.onSignOut()
        assertNull(vm.uiState.value.accountProfile)
    }

    @Test
    fun avatarLabelsContainNoHardcodedNamesAndPinLoginWorks() {
        val forbidden = listOf("Max", "Alex", "Samantha", "Diya", "John", "William")
        AvatarChoice.entries.forEach { avatar ->
            forbidden.forEach { name ->
                assertFalse("Avatar label '${avatar.label}' should not contain hardcoded name $name", avatar.label.contains(name))
            }
        }

        val vm = FileTransferViewModel()
        vm.onGoogleAccountChosenFromSystem("dev.patel@gmail.com")
        assertFalse(vm.uiState.value.isAccountDialogOpen)
        assertEquals("dev.patel@gmail.com", vm.uiState.value.accountProfile?.email)

        vm.onCompleteAccountLogin(
            displayName = "Dev Patel",
            emailInput = "",
            avatar = AvatarChoice.BOY_TECH,
            pinOptional = "4829"
        )
        val profile = vm.uiState.value.accountProfile
        assertNotNull(profile)
        assertEquals("Dev Patel", profile!!.displayName)
        assertEquals("dev.patel@gmail.com", profile.email)
        assertEquals(AvatarChoice.BOY_TECH, vm.uiState.value.selectedAvatar)
        assertFalse(vm.uiState.value.isAccountDialogOpen)
        assertNull(vm.uiState.value.pendingGoogleEmail)
        assertFalse(vm.onVerifyVaultPinUnlock("0000"))
        assertTrue(vm.onVerifyVaultPinUnlock("4829"))
    }

    @Test
    fun connectionPreferenceAndServerlessFlowUpdateStateCleanly() {
        val vm = FileTransferViewModel()
        assertEquals(ConnectionPreference.AUTO_WIFI, vm.uiState.value.connectionPreference)

        vm.onSelectConnectionPreference(ConnectionPreference.REMOTE_WEBRTC_P2P)
        assertEquals(ConnectionPreference.REMOTE_WEBRTC_P2P, vm.uiState.value.connectionPreference)
        assertFalse("Remote mode works zero-server without forcing server dialog", vm.uiState.value.isServerDialogOpen)

        vm.onSendClicked()
        assertTrue(vm.uiState.value.isServerlessSheetOpen)
        assertEquals("gathering_offer", vm.uiState.value.serverlessSignalStage)
        assertNotNull(vm.uiState.value.generatedCode)

        assertFalse(vm.onSubmitServerlessSignalText("invalid message without token"))
        assertNotNull(vm.uiState.value.serverlessError)

        vm.onSaveServerUrl("https://signal.example.com")
        assertEquals("https://signal.example.com", vm.uiState.value.serverUrl)
        assertEquals(ConnectionPreference.REMOTE_WEBRTC_P2P, vm.uiState.value.connectionPreference)
        assertFalse(vm.uiState.value.isServerDialogOpen)

        vm.onSelectConnectionPreference(ConnectionPreference.AUTO_WIFI)
        assertEquals(ConnectionPreference.AUTO_WIFI, vm.uiState.value.connectionPreference)

        vm.onSaveServerUrl("")
        assertEquals("", vm.uiState.value.serverUrl)
        assertEquals(ConnectionPreference.AUTO_WIFI, vm.uiState.value.connectionPreference)
        assertTrue(FileTransferViewModel.DEFAULT_REMOTE_SIGNALING_URL.startsWith("https://"))
        assertEquals(
            "wss://file-transfer-webrtc.devmurariparth410.workers.dev",
            RelayTransferClient.normalizeWebSocketUrl(FileTransferViewModel.DEFAULT_REMOTE_SIGNALING_URL)
        )
    }

    @Test
    fun offlineWifiSwitchPreservesServerUrlAndServerlessUpgradeRestoresCloudRelay() {
        val vm = FileTransferViewModel()
        vm.onSaveServerUrl(FileTransferViewModel.DEFAULT_REMOTE_SIGNALING_URL)
        assertEquals(ConnectionPreference.REMOTE_WEBRTC_P2P, vm.uiState.value.connectionPreference)
        assertEquals(FileTransferViewModel.DEFAULT_REMOTE_SIGNALING_URL, vm.uiState.value.serverUrl)

        // Switching to Offline Wi-Fi must preserve the saved Cloudflare Server URL
        vm.onSelectOfflineWifi()
        assertEquals(ConnectionPreference.AUTO_WIFI, vm.uiState.value.connectionPreference)
        assertEquals(FileTransferViewModel.DEFAULT_REMOTE_SIGNALING_URL, vm.uiState.value.serverUrl)

        // Switching out of a cleared/failed Serverless P2P sheet restores Cloud Relay immediately
        vm.onSaveServerUrl("")
        vm.onOpenServerlessDialog()
        assertTrue(vm.uiState.value.isServerlessSheetOpen)
        vm.onSwitchFromServerlessToCloud()

        assertFalse(vm.uiState.value.isServerlessSheetOpen)
        assertEquals(ConnectionPreference.REMOTE_WEBRTC_P2P, vm.uiState.value.connectionPreference)
        assertEquals(FileTransferViewModel.DEFAULT_REMOTE_SIGNALING_URL, vm.uiState.value.serverUrl)
        assertNull(vm.uiState.value.serverlessError)
    }

    @Test
    fun googleAccountSystemChoiceCompletesLoginImmediatelyAndSwitchesTabsCleanly() {
        val vm = FileTransferViewModel()
        vm.onOpenAccountDialog()
        assertTrue(vm.uiState.value.isAccountDialogOpen)

        vm.onDeviceGoogleAccountsFound(listOf("parth.dev@gmail.com", "invalid", "parth.dev@gmail.com"))
        assertEquals(listOf("parth.dev@gmail.com"), vm.uiState.value.deviceGoogleAccounts)

        vm.onGoogleAccountChosenFromSystem("parth.dev@gmail.com")
        val profile = vm.uiState.value.accountProfile
        assertNotNull(profile)
        assertEquals(AuthProvider.GOOGLE, profile!!.provider)
        assertEquals("Parth Dev", profile.displayName)
        assertEquals("parth.dev@gmail.com", profile.email)
        assertTrue(profile.verifiedBySystem)
        assertFalse(vm.uiState.value.isAccountDialogOpen)
        assertNull(vm.uiState.value.pendingGoogleEmail)

        vm.onSelectHomeTab(1)
        assertEquals(1, vm.uiState.value.selectedHomeTab)
        vm.onSelectHomeTab(99)
        assertEquals(2, vm.uiState.value.selectedHomeTab)
    }
}
