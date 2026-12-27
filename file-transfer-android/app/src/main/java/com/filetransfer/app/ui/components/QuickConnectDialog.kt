package com.filetransfer.app.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface as AndroidSurface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.filetransfer.app.R
import com.filetransfer.app.data.AvatarChoice
import com.filetransfer.app.data.DiscoveredNearbyPeer
import com.filetransfer.app.data.ParsedQrPayload
import com.filetransfer.app.data.QrCodeHelper
import com.filetransfer.app.data.SavedFriendPeer
import com.filetransfer.app.ui.theme.MintTeal
import com.filetransfer.app.ui.theme.MintTealDeep
import com.filetransfer.app.ui.theme.PrimaryBlue
import com.filetransfer.app.ui.theme.SecondaryEmerald
import com.filetransfer.app.ui.theme.SkyAzure
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun QuickConnectDialog(
    generatedCode: String?,
    localEndpointHint: String?,
    serverUrl: String,
    nearbyPeers: List<DiscoveredNearbyPeer>,
    savedFriends: List<SavedFriendPeer> = emptyList(),
    initialTab: Int = 0,
    onConnectToNearbyPeer: (DiscoveredNearbyPeer) -> Unit,
    onConnectDirectEndpoint: (code: String, endpointOrUrl: String) -> Unit,
    onQrScanned: (ParsedQrPayload) -> Unit,
    onGenerateHostCode: () -> Unit,
    onShareInvite: () -> Unit,
    onOpenServerSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var activeTab by remember { mutableIntStateOf(initialTab.coerceIn(0, 2)) }
    var directCode by remember { mutableStateOf("") }
    var directIpPort by remember { mutableStateOf("") }
    var scanError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(initialTab) {
        activeTab = initialTab.coerceIn(0, 2)
    }

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
        if (!granted) scanError = "Camera permission needed to scan QR live, or pick a QR screenshot below."
    }

    LaunchedEffect(activeTab, hasCameraPerm) {
        if (activeTab == 2 && !hasCameraPerm) {
            try {
                cameraPermLauncher.launch(Manifest.permission.CAMERA)
            } catch (_: Throwable) {}
        }
    }

    val galleryQrLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            val raw = QrCodeHelper.decodeFromImageUri(context, uri)
            val parsed = raw?.let { QrCodeHelper.parsePayload(it) }
            if (parsed != null) {
                scanError = null
                onQrScanned(parsed)
            } else {
                scanError = "No valid FILE TRANSFER QR code found in that image."
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        LiquidGlassSurface(
            shape = RoundedCornerShape(28.dp),
            accentTint = PrimaryBlue,
            elevation = 16.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 14.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LiquidGlassSurface(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        accentTint = MintTeal,
                        elevation = 3.dp,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Icon(
                                painter = painterResource(R.drawable.ic_arrow_back),
                                contentDescription = "Back",
                                tint = MintTealDeep,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (activeTab == 0) "Nearby Devices" else if (activeTab == 1) "My Share QR" else "Scan QR Code",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MintTealDeep
                        )
                        Text(
                            text = if (activeTab == 0) "Tap orbiting peer to connect" else "Instant 1-second device pairing",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    LiquidGlassSurface(
                        onClick = {
                            activeTab = if (activeTab == 2) 0 else 2
                            if (activeTab == 2 && !hasCameraPerm) {
                                try { cameraPermLauncher.launch(Manifest.permission.CAMERA) } catch (_: Throwable) {}
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        accentTint = SkyAzure,
                        elevation = 3.dp,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Icon(
                                painter = painterResource(R.drawable.ic_qr_scan),
                                contentDescription = "Toggle QR Scanner",
                                tint = SkyAzure,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // 3-Mode Selector Pills
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = activeTab == 0,
                        onClick = { activeTab = 0 },
                        label = { Text("Nearby (${nearbyPeers.size})", maxLines = 1) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = activeTab == 1,
                        onClick = {
                            if (generatedCode == null) onGenerateHostCode()
                            activeTab = 1
                        },
                        label = { Text("My QR", maxLines = 1) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = activeTab == 2,
                        onClick = {
                            activeTab = 2
                            if (!hasCameraPerm) {
                                try { cameraPermLauncher.launch(Manifest.permission.CAMERA) } catch (_: Throwable) {}
                            }
                        },
                        label = { Text("Scan QR", maxLines = 1) },
                        modifier = Modifier.weight(1f)
                    )
                }

                when (activeTab) {
                    0 -> {
                        var showManualEntry by remember { mutableStateOf(false) }

                        // Signature 5-Ring Orbital Radar from Mockup Screen 2
                        OrbitalNearbyRadarCanvas(
                            nearbyPeers = nearbyPeers,
                            savedFriends = savedFriends,
                            onPeerTap = onConnectToNearbyPeer
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (nearbyPeers.isNotEmpty()) "Live Nearby (${nearbyPeers.size})" else "Recent",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            TextButton(onClick = { showManualEntry = !showManualEntry }) {
                                Text(
                                    text = if (showManualEntry) "Hide Manual IP" else "Manual IP / Cloud",
                                    color = MintTealDeep,
                                    fontSize = 12.sp
                                )
                            }
                        }

                        if (nearbyPeers.isNotEmpty() || savedFriends.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                nearbyPeers.forEach { peer ->
                                    NearbyRecentPeerCard(
                                        name = peer.name,
                                        subtitle = "Code ${peer.code}",
                                        avatar = peer.avatar,
                                        isLive = true,
                                        onConnect = { onConnectToNearbyPeer(peer) }
                                    )
                                }
                                savedFriends.take(5).forEach { friend ->
                                    val matchingPeer = nearbyPeers.firstOrNull {
                                        it.name.equals(friend.name, ignoreCase = true)
                                    }
                                    NearbyRecentPeerCard(
                                        name = friend.name,
                                        subtitle = if (matchingPeer != null) "Ready • ${matchingPeer.code}" else "Tap 500+km or Send",
                                        avatar = friend.avatar,
                                        isLive = matchingPeer != null,
                                        onConnect = {
                                            if (matchingPeer != null) {
                                                onConnectToNearbyPeer(matchingPeer)
                                            } else {
                                                onOpenServerSettings()
                                            }
                                        }
                                    )
                                }
                            }
                        } else {
                            LiquidGlassSurface(
                                shape = RoundedCornerShape(18.dp),
                                accentTint = MintTeal,
                                elevation = 3.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.5.dp,
                                        color = MintTealDeep,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "Searching Wi-Fi & Hotspot… Or switch to 500+ km Cloud WebRTC to transfer over mobile data anywhere.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        if (showManualEntry) {
                            HorizontalDivider()
                            OutlinedTextField(
                                value = directIpPort,
                                onValueChange = { directIpPort = it },
                                label = { Text("Sender Wi-Fi Address (IP:Port)") },
                                placeholder = { Text("e.g. 192.168.43.1:41234") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = directCode,
                                onValueChange = { raw -> directCode = raw.filter { it.isDigit() }.take(6) },
                                label = { Text("6-Digit Code") },
                                placeholder = { Text("e.g. 482915") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { onConnectDirectEndpoint(directCode, directIpPort.trim()) },
                                    enabled = directCode.length == 6 && directIpPort.isNotBlank(),
                                    colors = ButtonDefaults.buttonColors(containerColor = MintTealDeep),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Connect Direct", color = Color.White)
                                }
                                OutlinedButton(
                                    onClick = onOpenServerSettings,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("500+ km Cloud")
                                }
                            }
                        }
                    }

                    1 -> {
                        val code = generatedCode
                        val payload = code?.let { QrCodeHelper.buildPayload(it, localEndpointHint, serverUrl) }
                        val qrImg = remember(payload) {
                            payload?.let { QrCodeHelper.generateQrBitmap(it, 640) }
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (qrImg != null && code != null) {
                                Surface(
                                    shape = RoundedCornerShape(22.dp),
                                    color = Color.White,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.padding(4.dp)
                                ) {
                                    Image(
                                        bitmap = qrImg,
                                        contentDescription = "Quick Connect QR Code",
                                        modifier = Modifier
                                            .size(260.dp)
                                            .padding(14.dp)
                                    )
                                }
                                Text(
                                    text = "Code: ${code.chunked(3).joinToString(" ")}",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = PrimaryBlue
                                )
                                if (!localEndpointHint.isNullOrBlank()) {
                                    Text(
                                        text = "Wi-Fi Address: $localEndpointHint",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Button(
                                    onClick = onShareInvite,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Share Code & Auto-Connect Link")
                                }
                                Text(
                                    text = "On the other phone, open Quick Connect -> Scan QR to pair in 1 second.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 12.sp,
                                    textAlign = TextAlign.Center,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Button(onClick = onGenerateHostCode) {
                                    Text("Generate Live Code & QR")
                                }
                            }
                        }
                    }

                    2 -> {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (hasCameraPerm) {
                                Camera2QrScannerPreview(
                                    onDecoded = { rawText ->
                                        val parsed = QrCodeHelper.parsePayload(rawText)
                                        if (parsed != null) {
                                            scanError = null
                                            onQrScanned(parsed)
                                        }
                                    },
                                    onCameraError = { err -> scanError = err }
                                )
                            } else {
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(300.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(18.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            text = "Camera permission needed to scan QR codes",
                                            textAlign = TextAlign.Center,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Button(onClick = { cameraPermLauncher.launch(Manifest.permission.CAMERA) }) {
                                            Text("Allow Camera")
                                        }
                                    }
                                }
                            }

                            if (scanError != null) {
                                Text(
                                    text = scanError.orEmpty(),
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }

                            OutlinedButton(
                                onClick = {
                                    galleryQrLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Or Scan QR from Screenshot / Gallery Image")
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Close")
                    }
                }
            }
        }
    }
}

@Composable
private fun Camera2QrScannerPreview(
    onDecoded: (String) -> Unit,
    onCameraError: (String) -> Unit
) {
    val context = LocalContext.current
    val surfaceView = remember { SurfaceView(context) }
    val decodedOnce = remember { AtomicBoolean(false) }

    val scanTransition = rememberInfiniteTransition(label = "qrLaser")
    val laserProgress by scanTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "laserY"
    )

    DisposableEffect(surfaceView) {
        val bgThread = HandlerThread("ft-qr-camera").apply { start() }
        val bgHandler = Handler(bgThread.looper)
        val disposed = AtomicBoolean(false)
        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null
        var imageReader: ImageReader? = null
        var lastScanMs = 0L

        fun startCamera(previewSurface: AndroidSurface) {
            if (disposed.get() || !previewSurface.isValid) return
            try {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    onCameraError("Camera permission missing")
                    return
                }
                val mgr = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                if (mgr == null) {
                    onCameraError("Camera service unavailable")
                    return
                }
                val backCam = mgr.cameraIdList.firstOrNull { id ->
                    mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                        CameraCharacteristics.LENS_FACING_BACK
                } ?: mgr.cameraIdList.firstOrNull()
                if (backCam == null) {
                    onCameraError("No camera available on this device")
                    return
                }

                val reader = try {
                    ImageReader.newInstance(1280, 720, ImageFormat.YUV_420_888, 2)
                } catch (_: Exception) {
                    ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
                }
                imageReader = reader
                reader.setOnImageAvailableListener({ r ->
                    if (disposed.get()) return@setOnImageAvailableListener
                    val img = try { r.acquireLatestImage() } catch (_: Exception) { null }
                        ?: return@setOnImageAvailableListener
                    try {
                        val now = System.currentTimeMillis()
                        if (now - lastScanMs < 140L || decodedOnce.get() || img.planes.isEmpty()) return@setOnImageAvailableListener
                        lastScanMs = now
                        val yPlane = img.planes[0]
                        val buf = yPlane.buffer
                        val bytes = ByteArray(buf.remaining())
                        buf.get(bytes)
                        val decoded = QrCodeHelper.decodeFromYuvPlane(bytes, img.width, img.height, yPlane.rowStride)
                        if (decoded != null && decodedOnce.compareAndSet(false, true)) {
                            onDecoded(decoded)
                        }
                    } catch (_: Throwable) {
                    } finally {
                        try { img.close() } catch (_: Exception) {}
                    }
                }, bgHandler)

                mgr.openCamera(backCam, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (disposed.get() || !previewSurface.isValid) {
                            try { camera.close() } catch (_: Exception) {}
                            return
                        }
                        cameraDevice = camera
                        try {
                            @Suppress("DEPRECATION")
                            camera.createCaptureSession(
                                listOf(previewSurface, reader.surface),
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(session: CameraCaptureSession) {
                                        if (disposed.get()) {
                                            try { session.close() } catch (_: Exception) {}
                                            return
                                        }
                                        captureSession = session
                                        try {
                                            val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                addTarget(previewSurface)
                                                addTarget(reader.surface)
                                                set(
                                                    CaptureRequest.CONTROL_AF_MODE,
                                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                                                )
                                                set(
                                                    CaptureRequest.CONTROL_AE_MODE,
                                                    CaptureRequest.CONTROL_AE_MODE_ON
                                                )
                                            }.build()
                                            session.setRepeatingRequest(req, null, bgHandler)
                                        } catch (_: Exception) {}
                                    }
                                    override fun onConfigureFailed(session: CameraCaptureSession) {
                                        if (!disposed.get()) {
                                            onCameraError("Camera preview configuration failed")
                                        }
                                    }
                                },
                                bgHandler
                            )
                        } catch (e: Exception) {
                            if (!disposed.get()) {
                                onCameraError("Camera session error: ${e.message}")
                            }
                        }
                    }
                    override fun onDisconnected(camera: CameraDevice) {
                        try { camera.close() } catch (_: Exception) {}
                    }
                    override fun onError(camera: CameraDevice, error: Int) {
                        try { camera.close() } catch (_: Exception) {}
                        if (!disposed.get()) {
                            onCameraError("Camera unavailable (error $error)")
                        }
                    }
                }, bgHandler)
            } catch (e: Throwable) {
                if (!disposed.get()) {
                    onCameraError("Camera error: ${e.message}")
                }
            }
        }

        val callback = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                startCamera(holder.surface)
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                disposed.set(true)
            }
        }
        surfaceView.holder.addCallback(callback)
        if (surfaceView.holder.surface?.isValid == true) {
            startCamera(surfaceView.holder.surface)
        }

        onDispose {
            disposed.set(true)
            surfaceView.holder.removeCallback(callback)
            try { captureSession?.close() } catch (_: Exception) {}
            try { cameraDevice?.close() } catch (_: Exception) {}
            try { imageReader?.close() } catch (_: Exception) {}
            bgThread.quitSafely()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(360.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            factory = { surfaceView },
            modifier = Modifier
                .fillMaxWidth()
                .height(360.dp)
        )

        // Glowing corner targeting viewfinder + moving laser beam
        Canvas(modifier = Modifier.fillMaxSize()) {
            val boxSide = minOf(size.width, size.height) * 0.68f
            val left = (size.width - boxSide) / 2f
            val top = (size.height - boxSide) / 2f
            val right = left + boxSide
            val bottom = top + boxSide
            val corner = 32.dp.toPx()
            val stroke = 4.dp.toPx()
            val bracketColor = SecondaryEmerald

            // Top-left
            drawLine(bracketColor, Offset(left, top), Offset(left + corner, top), stroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(left, top), Offset(left, top + corner), stroke, StrokeCap.Round)
            // Top-right
            drawLine(bracketColor, Offset(right - corner, top), Offset(right, top), stroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(right, top), Offset(right, top + corner), stroke, StrokeCap.Round)
            // Bottom-left
            drawLine(bracketColor, Offset(left, bottom - corner), Offset(left, bottom), stroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(left, bottom), Offset(left + corner, bottom), stroke, StrokeCap.Round)
            // Bottom-right
            drawLine(bracketColor, Offset(right - corner, bottom), Offset(right, bottom), stroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(right, bottom - corner), Offset(right, bottom), stroke, StrokeCap.Round)

            // Animated horizontal laser line
            val laserY = top + 12f + (boxSide - 24f) * laserProgress
            drawLine(
                color = PrimaryBlue.copy(alpha = 0.85f),
                start = Offset(left + 12f, laserY),
                end = Offset(right - 12f, laserY),
                strokeWidth = 2.5.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        Surface(
            shape = RoundedCornerShape(999.dp),
            color = Color.Black.copy(alpha = 0.60f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp)
        ) {
            Text(
                text = "Align sender's QR inside the green box",
                color = Color.White,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun OrbitalNearbyRadarCanvas(
    nearbyPeers: List<DiscoveredNearbyPeer>,
    savedFriends: List<SavedFriendPeer>,
    onPeerTap: (DiscoveredNearbyPeer) -> Unit
) {
    val radarAnim = rememberInfiniteTransition(label = "nearbyOrbitRadar")
    val pulse by radarAnim.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulseWave"
    )

    data class OrbitPin(
        val name: String,
        val avatar: AvatarChoice,
        val isLive: Boolean,
        val peer: DiscoveredNearbyPeer?,
        val ringFraction: Float,
        val angleDeg: Double
    )

    val ringFractions = listOf(0.42f, 0.58f, 0.74f, 0.88f, 0.52f)
    val anglesDeg = listOf(-120.0, 22.0, 145.0, -45.0, 88.0)

    val pins = buildList {
        nearbyPeers.take(5).forEachIndexed { idx, p ->
            add(
                OrbitPin(
                    name = p.name,
                    avatar = p.avatar,
                    isLive = true,
                    peer = p,
                    ringFraction = ringFractions[idx % ringFractions.size],
                    angleDeg = anglesDeg[idx % anglesDeg.size]
                )
            )
        }
        val remaining = (4 - size).coerceAtLeast(0)
        savedFriends.filter { f -> nearbyPeers.none { it.name.equals(f.name, ignoreCase = true) } }
            .take(remaining)
            .forEach { friend ->
                val idx = size
                add(
                    OrbitPin(
                        name = friend.name,
                        avatar = friend.avatar,
                        isLive = false,
                        peer = null,
                        ringFraction = ringFractions[idx % ringFractions.size],
                        angleDeg = anglesDeg[idx % anglesDeg.size]
                    )
                )
            }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(236.dp),
        contentAlignment = Alignment.Center
    ) {
        val sideDp = minOf(maxWidth, 236.dp)
        Canvas(modifier = Modifier.size(sideDp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxR = size.minDimension * 0.47f
            val radii = listOf(0.38f, 0.54f, 0.70f, 0.85f, 1.0f)
            radii.forEachIndexed { idx, f ->
                drawCircle(
                    color = MintTeal.copy(alpha = 0.24f - idx * 0.03f),
                    radius = maxR * f,
                    center = center,
                    style = Stroke(width = 1.4.dp.toPx())
                )
            }
            drawCircle(
                color = SkyAzure.copy(alpha = (1f - pulse) * 0.45f),
                radius = maxR * (0.28f + 0.70f * pulse),
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )
        }

        // Center Glowing Transfer Orb
        Surface(
            shape = CircleShape,
            color = Color.Transparent,
            shadowElevation = 10.dp,
            border = BorderStroke(2.dp, Color.White),
            modifier = Modifier.size(60.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.linearGradient(listOf(SkyAzure, MintTeal)))
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_swap_horiz),
                    contentDescription = "Radar Center",
                    tint = Color.White,
                    modifier = Modifier.size(26.dp)
                )
            }
        }

        // Orbiting Avatar Pins
        val maxOrbitDp = sideDp * 0.43f
        pins.forEach { pin ->
            val rad = Math.toRadians(pin.angleDeg)
            val xOff = (maxOrbitDp.value * pin.ringFraction * cos(rad)).dp
            val yOff = (maxOrbitDp.value * pin.ringFraction * sin(rad)).dp
            Surface(
                shape = CircleShape,
                color = Color.White,
                shadowElevation = 6.dp,
                border = BorderStroke(
                    1.8.dp,
                    if (pin.isLive) MintTeal else Color.White
                ),
                modifier = Modifier
                    .offset(x = xOff, y = yOff)
                    .size(40.dp)
                    .then(
                        if (pin.peer != null) {
                            Modifier.clickable { onPeerTap(pin.peer) }
                        } else {
                            Modifier
                        }
                    )
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(2.dp)) {
                    AnimatedAvatarLogo(
                        avatar = pin.avatar,
                        size = 34.dp,
                        animateRing = pin.isLive
                    )
                }
            }
        }
    }
}

@Composable
private fun NearbyRecentPeerCard(
    name: String,
    subtitle: String,
    avatar: AvatarChoice,
    isLive: Boolean,
    onConnect: () -> Unit
) {
    LiquidGlassSurface(
        shape = RoundedCornerShape(20.dp),
        accentTint = if (isLive) MintTeal else SkyAzure,
        elevation = 5.dp,
        modifier = Modifier.width(126.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AnimatedAvatarLogo(
                avatar = avatar,
                size = 44.dp,
                animateRing = isLive
            )
            Text(
                text = name,
                style = MaterialTheme.typography.labelLarge,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Button(
                onClick = onConnect,
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isLive) MintTeal else SkyAzure,
                    contentColor = Color.White
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(30.dp)
            ) {
                Text("Connect", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
