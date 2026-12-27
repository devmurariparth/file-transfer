package com.filetransfer.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.filetransfer.app.FileTransferViewModel
import com.filetransfer.app.ItemTransferStatus
import com.filetransfer.app.R
import com.filetransfer.app.TransferProgressItem
import com.filetransfer.app.data.AvatarChoice
import com.filetransfer.app.data.IncomingBatchOffer
import com.filetransfer.app.ui.theme.PrimaryBlue
import com.filetransfer.app.ui.theme.SecondaryEmerald
import com.filetransfer.app.ui.theme.SuccessGreen
import com.filetransfer.app.ui.theme.VioletAccent
import com.filetransfer.app.ui.theme.WarmCoral
import com.filetransfer.app.ui.theme.WarningAmber

@Composable
fun TransferProcessView(
    avatar: AvatarChoice,
    localProfileName: String?,
    connectedPeerName: String?,
    generatedCode: String?,
    transportRouteMode: String? = null,
    transportRouteLabel: String? = null,
    isE2eeActive: Boolean,
    e2eeSafetyCode: String?,
    transfers: List<TransferProgressItem>,
    incomingOffer: IncomingBatchOffer?,
    currentSpeedBytesPerSec: Long,
    onCloseToHome: () -> Unit,
    onDisconnect: () -> Unit,
    onPickPhotos: () -> Unit,
    onPickVideos: () -> Unit,
    onOpenAppsPicker: () -> Unit,
    onPickFiles: () -> Unit,
    onAcceptIncomingOffer: () -> Unit,
    onDeclineIncomingOffer: () -> Unit,
    onCancelItem: (String) -> Unit,
    onCancelAll: () -> Unit,
    onOpenReceivedItem: (TransferProgressItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val totalSize = transfers.sumOf { it.totalBytes }
    val hasActive = transfers.any { it.status == ItemTransferStatus.ACTIVE || it.status == ItemTransferStatus.QUEUED }

    val transition = rememberInfiniteTransition(label = "transferRadar")
    val radarRotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (hasActive) 2000 else 5000, easing = LinearEasing)
        ),
        label = "radarRotation"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header: X Transfer Process | End
        Row(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            LiquidGlassSurface(
                onClick = onCloseToHome,
                shape = CircleShape,
                elevation = 4.dp,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = "Minimize to Home",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            Text(
                text = "Transfer Process",
                style = MaterialTheme.typography.titleLarge,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            if (connectedPeerName != null || generatedCode != null) {
                LiquidGlassSurface(
                    onClick = onDisconnect,
                    shape = RoundedCornerShape(999.dp),
                    accentTint = WarmCoral,
                    elevation = 3.dp
                ) {
                    Text(
                        text = "End",
                        color = WarmCoral,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(44.dp))
            }
        }

        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Animated Radar Hero with User's Own Customized Name + Avatar Logo
            Box(
                modifier = Modifier.size(220.dp),
                contentAlignment = Alignment.Center
            ) {
                val trackColor = MaterialTheme.colorScheme.outlineVariant
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        color = trackColor.copy(alpha = 0.7f),
                        radius = size.minDimension * 0.34f,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawCircle(
                        color = trackColor,
                        radius = size.minDimension * 0.45f,
                        style = Stroke(width = 3.dp.toPx())
                    )
                    rotate(radarRotation) {
                        drawArc(
                            brush = Brush.sweepGradient(
                                colors = listOf(PrimaryBlue, SecondaryEmerald, Color.Transparent, PrimaryBlue)
                            ),
                            startAngle = -90f,
                            sweepAngle = 220f,
                            useCenter = false,
                            topLeft = androidx.compose.ui.geometry.Offset(
                                size.width * 0.05f,
                                size.height * 0.05f
                            ),
                            size = androidx.compose.ui.geometry.Size(
                                size.width * 0.90f,
                                size.height * 0.90f
                            ),
                            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = PrimaryBlue,
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = (-2).dp)
                        .size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(R.drawable.ic_send_plane),
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 24.dp)
                ) {
                    Text(
                        text = when {
                            connectedPeerName != null && hasActive -> "Transferring with"
                            connectedPeerName != null -> "Connected with"
                            !localProfileName.isNullOrBlank() -> localProfileName
                            else -> "Waiting for Peer"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = connectedPeerName ?: (generatedCode?.let { "Code ${it.chunked(3).joinToString(" ")}" } ?: "Ready"),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    AnimatedAvatarLogo(
                        avatar = avatar,
                        size = 78.dp,
                        animateRing = true
                    )
                    if (connectedPeerName != null && !localProfileName.isNullOrBlank()) {
                        Text(
                            text = "You: $localProfileName",
                            style = MaterialTheme.typography.labelMedium,
                            fontSize = 10.sp,
                            color = PrimaryBlue,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Live Transport Route Pill (WebRTC P2P vs Encrypted Relay vs Local Wi-Fi)
            if (!transportRouteLabel.isNullOrBlank()) {
                val routeColor = when (transportRouteMode) {
                    "p2p" -> SuccessGreen
                    "relay" -> PrimaryBlue
                    "connecting" -> WarningAmber
                    else -> SecondaryEmerald
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = routeColor.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, routeColor.copy(alpha = 0.35f))
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        if (transportRouteMode == "connecting") {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = routeColor,
                                modifier = Modifier.size(12.dp)
                            )
                        } else {
                            Surface(
                                shape = CircleShape,
                                color = routeColor,
                                modifier = Modifier.size(8.dp)
                            ) {}
                        }
                        Text(
                            text = transportRouteLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = routeColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Verified E2EE AES-256-GCM Security Pill
            if (isE2eeActive && !e2eeSafetyCode.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SuccessGreen.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.35f))
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_lock),
                            contentDescription = null,
                            tint = SuccessGreen,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "E2EE AES-256-GCM • Key $e2eeSafetyCode",
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = SuccessGreen,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            val doneBytes = transfers.sumOf { item ->
                when (item.status) {
                    ItemTransferStatus.COMPLETED -> item.totalBytes.coerceAtLeast(item.bytesTransferred)
                    ItemTransferStatus.ACTIVE -> item.bytesTransferred.coerceIn(0L, item.totalBytes.coerceAtLeast(item.bytesTransferred))
                    else -> 0L
                }
            }
            val overallPct = if (totalSize > 0L) ((doneBytes * 100L) / totalSize).toInt().coerceIn(0, 100) else 0
            val remainingBytes = (totalSize - doneBytes).coerceAtLeast(0L)
            val etaLabel = if (hasActive && currentSpeedBytesPerSec > 0L && remainingBytes > 0L) {
                val secs = (remainingBytes / currentSpeedBytesPerSec).coerceAtLeast(1L)
                if (secs < 60L) "~${secs}s left" else "~${secs / 60}m ${secs % 60}s left"
            } else null

            // 3 Telemetry Columns: Items | Size | Speed + Real-Time Synced Progress Bar
            LiquidGlassSurface(
                shape = RoundedCornerShape(22.dp),
                accentTint = PrimaryBlue,
                elevation = 8.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 15.dp, horizontal = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        StatColumn(
                            label = if (transfers.any { it.direction == "receive" }) "Receiving" else "Sending",
                            value = if (transfers.isNotEmpty()) "$overallPct% • ${transfers.size} files" else "0 files"
                        )
                        StatColumn(
                            label = "Transferred",
                            value = if (totalSize > 0L) {
                                "${FileTransferViewModel.formatBytes(doneBytes)} / ${FileTransferViewModel.formatBytes(totalSize)}"
                            } else {
                                FileTransferViewModel.formatBytes(totalSize)
                            }
                        )
                        StatColumn(
                            label = "Live Speed",
                            value = if (currentSpeedBytesPerSec > 0L) {
                                FileTransferViewModel.formatSpeed(currentSpeedBytesPerSec)
                            } else if (hasActive) {
                                "Syncing..."
                            } else if (connectedPeerName != null) {
                                "Ready"
                            } else {
                                "-- MB/s"
                            },
                            accentValue = currentSpeedBytesPerSec > 0L
                        )
                    }

                    if (transfers.isNotEmpty() && totalSize > 0L) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            LinearProgressIndicator(
                                progress = { (doneBytes.toFloat() / totalSize.toFloat()).coerceIn(0f, 1f) },
                                color = SecondaryEmerald,
                                trackColor = PrimaryBlue.copy(alpha = 0.14f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp)
                                    .clip(RoundedCornerShape(999.dp))
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (hasActive) "Real-Time Synced Progress: $overallPct%" else "Transfer Complete: $overallPct%",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontSize = 11.sp,
                                    color = if (hasActive) PrimaryBlue else SuccessGreen
                                )
                                if (etaLabel != null) {
                                    Text(
                                        text = etaLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Incoming Batch Offer Prompt with APK Safety Warning
            incomingOffer?.let { offer ->
                val hasApk = offer.files.any { it.name.endsWith(".apk", ignoreCase = true) }
                LiquidGlassSurface(
                    shape = RoundedCornerShape(22.dp),
                    accentTint = SecondaryEmerald,
                    elevation = 10.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Incoming ${offer.files.size} Item(s) • ${FileTransferViewModel.formatBytes(offer.totalSize)}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = offer.files.take(3).joinToString(", ") { it.name } +
                                if (offer.files.size > 3) " +${offer.files.size - 3} more" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (hasApk) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = WarningAmber.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Security Note: This batch includes an Android .apk app file. Only accept & install apps from someone you know.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 11.sp,
                                    color = WarningAmber,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = onAcceptIncomingOffer,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = SecondaryEmerald),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp)
                            ) {
                                Text("Accept & Save", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = onDeclineIncomingOffer,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.height(46.dp)
                            ) {
                                Text("Decline")
                            }
                        }
                    }
                }
            }

            // Quick-Add Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QuickAddChip("Photos", R.drawable.ic_image, PrimaryBlue, onPickPhotos, Modifier.weight(1f))
                QuickAddChip("Videos", R.drawable.ic_videocam, WarningAmber, onPickVideos, Modifier.weight(1f))
                QuickAddChip("Apps", R.drawable.ic_apps, VioletAccent, onOpenAppsPicker, Modifier.weight(1f))
                QuickAddChip("Files", R.drawable.ic_folder_open, SecondaryEmerald, onPickFiles, Modifier.weight(1f))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "File Details (${transfers.count { it.status == ItemTransferStatus.COMPLETED }} / ${transfers.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (hasActive) {
                    TextButton(
                        onClick = onCancelAll,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                    ) {
                        Text(
                            text = "Cancel All",
                            color = WarmCoral,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }
            }

            if (transfers.isEmpty()) {
                LiquidGlassSurface(
                    shape = RoundedCornerShape(20.dp),
                    elevation = 4.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (connectedPeerName != null) {
                            "Paired with $connectedPeerName! Tap Photos, Videos, Apps, or Files above to send."
                        } else {
                            "Tap Photos, Videos, Apps, or Files above to add items to send."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(18.dp)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    transfers.forEach { item ->
                        TransferFileDetailRow(
                            item = item,
                            onCancelItem = { onCancelItem(item.id) },
                            onOpenReceivedItem = onOpenReceivedItem
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatColumn(label: String, value: String, accentValue: Boolean = false) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.ExtraBold,
            color = if (accentValue) PrimaryBlue else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun QuickAddChip(
    label: String,
    iconRes: Int,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    LiquidGlassSurface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        accentTint = accent,
        elevation = 4.dp,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = label,
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TransferFileDetailRow(
    item: TransferProgressItem,
    onCancelItem: () -> Unit,
    onOpenReceivedItem: (TransferProgressItem) -> Unit
) {
    val lower = item.name.lowercase()
    val (iconRes, accent) = when {
        lower.endsWith(".apk") -> R.drawable.ic_apps to VioletAccent
        lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".mov") || item.mimeType.startsWith("video") ->
            R.drawable.ic_videocam to WarningAmber
        lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp") || item.mimeType.startsWith("image") ->
            R.drawable.ic_image to SecondaryEmerald
        else -> R.drawable.ic_folder_open to WarmCoral
    }

    val progress = if (item.totalBytes > 0L) {
        (item.bytesTransferred.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else if (item.status == ItemTransferStatus.COMPLETED) {
        1f
    } else {
        0f
    }

    LiquidGlassSurface(
        shape = RoundedCornerShape(20.dp),
        accentTint = if (item.status == ItemTransferStatus.ACTIVE) PrimaryBlue else null,
        elevation = 6.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = accent.copy(alpha = 0.14f),
                    modifier = Modifier.size(42.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.labelLarge,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val pct = (progress * 100).toInt().coerceIn(0, 100)
                    val sizeSubtitle = when (item.status) {
                        ItemTransferStatus.ACTIVE ->
                            "$pct% • ${FileTransferViewModel.formatBytes(item.bytesTransferred)} / ${FileTransferViewModel.formatBytes(item.totalBytes)}"
                        ItemTransferStatus.QUEUED ->
                            "Queued • ${FileTransferViewModel.formatBytes(item.totalBytes)}"
                        ItemTransferStatus.CANCELLED ->
                            "Cancelled • ${FileTransferViewModel.formatBytes(item.totalBytes)}"
                        ItemTransferStatus.FAILED ->
                            item.error?.takeIf { it.isNotBlank() } ?: "Failed"
                        ItemTransferStatus.COMPLETED ->
                            "${if (item.direction == "receive") "Saved" else "Sent"} • ${FileTransferViewModel.formatBytes(item.totalBytes)}"
                    }
                    Text(
                        text = sizeSubtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = 12.sp,
                        color = when (item.status) {
                            ItemTransferStatus.FAILED -> MaterialTheme.colorScheme.error
                            ItemTransferStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            ItemTransferStatus.ACTIVE -> PrimaryBlue
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }

                if (item.direction == "receive" &&
                    item.status == ItemTransferStatus.COMPLETED &&
                    !item.localUriString.isNullOrBlank()
                ) {
                    TextButton(
                        onClick = { onOpenReceivedItem(item) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                    ) {
                        Text(
                            text = if (lower.endsWith(".apk")) "Install" else "Open",
                            color = PrimaryBlue,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }

                when (item.status) {
                    ItemTransferStatus.COMPLETED -> {
                        Surface(
                            shape = CircleShape,
                            color = SuccessGreen.copy(alpha = 0.15f),
                            modifier = Modifier.size(28.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_check),
                                    contentDescription = "Completed",
                                    tint = SuccessGreen,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                    ItemTransferStatus.ACTIVE -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CircularProgressIndicator(
                                progress = { progress },
                                color = PrimaryBlue,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(24.dp)
                            )
                            Surface(
                                onClick = onCancelItem,
                                shape = CircleShape,
                                color = WarmCoral.copy(alpha = 0.14f),
                                modifier = Modifier.size(30.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_close),
                                        contentDescription = "Cancel transfer",
                                        tint = WarmCoral,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }
                    ItemTransferStatus.QUEUED -> {
                        Surface(
                            onClick = onCancelItem,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, WarmCoral.copy(alpha = 0.45f)),
                            modifier = Modifier.size(30.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_close),
                                    contentDescription = "Cancel queued file",
                                    tint = WarmCoral,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                    ItemTransferStatus.FAILED, ItemTransferStatus.CANCELLED -> {
                        Surface(
                            shape = CircleShape,
                            color = WarmCoral.copy(alpha = 0.12f),
                            modifier = Modifier.size(28.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_close),
                                    contentDescription = if (item.status == ItemTransferStatus.CANCELLED) "Cancelled" else "Failed",
                                    tint = WarmCoral,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (item.status == ItemTransferStatus.ACTIVE) {
                LinearProgressIndicator(
                    progress = { progress },
                    color = PrimaryBlue,
                    trackColor = PrimaryBlue.copy(alpha = 0.14f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp))
                )
            }
        }
    }
}
