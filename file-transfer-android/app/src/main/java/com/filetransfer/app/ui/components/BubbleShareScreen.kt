package com.filetransfer.app.ui.components

import android.content.ClipData
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.filetransfer.app.FileTransferViewModel
import com.filetransfer.app.R
import com.filetransfer.app.data.BubbleMediaCategory
import com.filetransfer.app.data.BubbleMediaItem
import com.filetransfer.app.data.BubbleMediaRepository
import com.filetransfer.app.data.BubbleOverlayUiState
import com.filetransfer.app.data.BubbleSettings
import com.filetransfer.app.data.BubbleStage
import com.filetransfer.app.data.BubbleStateEngine
import com.filetransfer.app.data.IncomingBatchOffer
import com.filetransfer.app.data.MyStuffFilter
import com.filetransfer.app.data.ReceivePolicy
import com.filetransfer.app.data.TransferActivityEntry
import com.filetransfer.app.ui.theme.PrimaryBlue
import com.filetransfer.app.ui.theme.SecondaryEmerald
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Completely redesigned Android Bubble Share experience:
 * - Fixes drag coordinate offset bug by subtracting rootOriginX/rootOriginY from positionInRoot().
 * - Eliminates fake "Sent to device" toast when disconnected (honestly queues & opens pairing).
 * - Full "My Shelf" filter bar (All, Images, Videos, Audio, Documents, Downloads, Other, Folders) + search + Select All.
 * - Multi-select counter + total selected size + recent transfers strip + security code verification.
 * - Scroll-safe long-press drag-to-edge with 16%/22% hysteresis, glowing auras, haptics & 1s heartbeat.
 * - Supports Android split-screen Drag & Drop via Modifier.dragAndDropTarget.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BubbleShareScreen(
    connectedPeerName: String?,
    e2eeSafetyCode: String? = null,
    isCurrentPeerTrusted: Boolean = false,
    hasMediaPermission: Boolean,
    settings: BubbleSettings,
    activeCategory: BubbleMediaCategory,
    items: List<BubbleMediaItem>,
    selectedIds: Set<String>,
    multiSelect: Boolean,
    hasSystemOverlayPermission: Boolean,
    recentActivities: List<TransferActivityEntry> = emptyList(),
    onBack: () -> Unit,
    onOpenPairDevices: () -> Unit,
    onDisconnectPeer: () -> Unit = {},
    onToggleTrustCurrentPeer: () -> Unit = {},
    onRefreshMedia: () -> Unit,
    onRequestMediaPermission: () -> Unit,
    onSelectCategory: (BubbleMediaCategory) -> Unit,
    onToggleMultiSelect: () -> Unit,
    onToggleItemSelection: (String) -> Unit,
    onSelectAllVisible: (List<String>) -> Unit = {},
    onClearSelection: () -> Unit = {},
    onPickPhotos: () -> Unit,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onQuickReceive: () -> Unit,
    onUpdateSettings: (BubbleSettings) -> Unit,
    onToggleSystemOverlay: (Boolean) -> Unit,
    onEmitHover: (transferId: String, item: BubbleMediaItem, edge: String, itemCount: Int, totalSize: Long) -> Unit,
    onEmitHeartbeat: (transferId: String) -> Unit,
    onEmitCancel: (transferId: String) -> Unit,
    onCommitSend: (transferId: String, items: List<BubbleMediaItem>, edge: String) -> Unit,
    onDroppedUris: (List<Uri>) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var showSettings by remember { mutableStateOf(false) }
    var isDropTargeted by remember { mutableStateOf(false) }
    var toastText by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(MyStuffFilter.ALL) }
    var sortMode by remember { mutableStateOf("newest") } // newest | name | size

    // Drag gesture state — rootOrigin fixes status bar / Scaffold offset bug
    var draggedItem by remember { mutableStateOf<BubbleMediaItem?>(null) }
    var draggedBatch by remember { mutableStateOf<List<BubbleMediaItem>>(emptyList()) }
    var dragFingerX by remember { mutableFloatStateOf(0f) }
    var dragFingerY by remember { mutableFloatStateOf(0f) }
    var currentEdge by remember { mutableStateOf<String?>(null) }
    var activeTransferId by remember { mutableStateOf<String?>(null) }
    var heartbeatJob by remember { mutableStateOf<Job?>(null) }
    var rootWidthPx by remember { mutableFloatStateOf(1f) }
    var rootOriginX by remember { mutableFloatStateOf(0f) }
    var rootOriginY by remember { mutableFloatStateOf(0f) }

    val filteredItems = remember(items, activeFilter, searchQuery, sortMode) {
        val q = searchQuery.trim().lowercase(Locale.US)
        val matched = items.filter { item ->
            val matchFilter = activeFilter == MyStuffFilter.ALL || item.filterTag == activeFilter
            val matchSearch = q.isEmpty() || item.name.lowercase(Locale.US).contains(q)
            matchFilter && matchSearch
        }
        when (sortMode) {
            "name" -> matched.sortedBy { it.name.lowercase(Locale.US) }
            "size" -> matched.sortedByDescending { it.size }
            else -> matched
        }
    }

    val selectedTotalSize = remember(items, selectedIds) {
        items.filter { it.id in selectedIds }.sumOf { it.size }
    }

    fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    DisposableEffect(Unit) {
        onDispose { stopHeartbeat() }
    }

    val dragTarget = remember(connectedPeerName) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) {
                isDropTargeted = true
            }

            override fun onExited(event: DragAndDropEvent) {
                isDropTargeted = false
            }

            override fun onEnded(event: DragAndDropEvent) {
                isDropTargeted = false
            }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                isDropTargeted = false
                val dragEvent = event.toAndroidDragEvent()
                val clip: ClipData = dragEvent.clipData ?: return false
                val uris = mutableListOf<Uri>()
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i).uri?.let { uris.add(it) }
                }
                if (uris.isEmpty()) return false
                onDroppedUris(uris)
                toastText = "Added ${uris.size} item${if (uris.size == 1) "" else "s"} to My Shelf"
                return true
            }
        }
    }

    LaunchedEffect(toastText) {
        if (toastText != null) {
            delay(2800L)
            toastText = null
        }
    }

    fun handleSendBatch(tid: String, batch: List<BubbleMediaItem>, edge: String) {
        if (batch.isEmpty()) return
        onCommitSend(tid, batch, edge)
        if (connectedPeerName != null) {
            toastText = "Sending ${batch.size} item${if (batch.size == 1) "" else "s"} to $connectedPeerName"
        } else {
            toastText = "Queued ${batch.size} item${if (batch.size == 1) "" else "s"} — pair a device to send"
            onOpenPairDevices()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                rootWidthPx = coords.size.width.toFloat().coerceAtLeast(1f)
                val origin = coords.positionInRoot()
                rootOriginX = origin.x
                rootOriginY = origin.y
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            // Premium Glass Top Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_arrow_back),
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Bubble Share",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Android ↔ Windows • Wi-Fi & 500+ km",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        onClick = onRefreshMedia,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_refresh),
                                contentDescription = "Refresh",
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Surface(
                        onClick = { showSettings = true },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_settings),
                                contentDescription = "Bubble Share Settings",
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Active Device Glass Card
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                border = BorderStroke(
                    1.2.dp,
                    if (connectedPeerName != null) SecondaryEmerald.copy(alpha = 0.55f)
                    else MaterialTheme.colorScheme.outlineVariant
                ),
                shadowElevation = 4.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenPairDevices)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(15.dp))
                            .background(
                                Brush.linearGradient(
                                    if (connectedPeerName != null) listOf(SecondaryEmerald.copy(alpha = 0.25f), PrimaryBlue.copy(alpha = 0.16f))
                                    else listOf(PrimaryBlue.copy(alpha = 0.18f), Color(0xFF0EA5E9).copy(alpha = 0.12f))
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_laptop),
                            contentDescription = null,
                            tint = if (connectedPeerName != null) SecondaryEmerald else PrimaryBlue,
                            modifier = Modifier.size(23.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (connectedPeerName != null) SecondaryEmerald else Color(0xFFF59E0B))
                            )
                            Text(
                                text = connectedPeerName ?: "No device connected",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = if (connectedPeerName != null) {
                                "Ready • Hold & drag any item to either edge"
                            } else {
                                "Tap to pair Windows PC or Android (QR / Wi-Fi / Code)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.5.sp
                        )
                    }
                    Text(
                        text = if (connectedPeerName != null) "Switch" else "Pair",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (connectedPeerName != null) SecondaryEmerald else PrimaryBlue,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background((if (connectedPeerName != null) SecondaryEmerald else PrimaryBlue).copy(alpha = 0.14f))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            // Security Verification Code & Trusted Device card (shown when paired & E2EE established)
            if (connectedPeerName != null && !e2eeSafetyCode.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = SecondaryEmerald.copy(alpha = 0.1f),
                    border = BorderStroke(1.dp, SecondaryEmerald.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Security Verification Code",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SecondaryEmerald
                                )
                                Text(
                                    text = "Confirm this code matches on your PC before trusting.",
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = e2eeSafetyCode,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 1.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surface)
                                    .border(1.dp, SecondaryEmerald.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (isCurrentPeerTrusted) SecondaryEmerald.copy(alpha = 0.22f) else PrimaryBlue,
                                border = if (isCurrentPeerTrusted) BorderStroke(1.dp, SecondaryEmerald) else null,
                                modifier = Modifier
                                    .weight(1.3f)
                                    .clickable(onClick = onToggleTrustCurrentPeer)
                            ) {
                                Text(
                                    text = if (isCurrentPeerTrusted) "Trusted • Revoke" else "Remember This Device",
                                    color = if (isCurrentPeerTrusted) SecondaryEmerald else Color.White,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(vertical = 7.dp, horizontal = 10.dp)
                                )
                            }
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, Color(0x55EF4444)),
                                modifier = Modifier
                                    .weight(0.8f)
                                    .clickable(onClick = onDisconnectPeer)
                            ) {
                                Text(
                                    text = "Disconnect",
                                    color = Color(0xFFFCA5A5),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(vertical = 7.dp, horizontal = 8.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Quick Send / Receive / Connect a PC / Floating Bubble controls (2 clean rows, no clipping)
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = PrimaryBlue,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                when (activeFilter) {
                                    MyStuffFilter.IMAGES, MyStuffFilter.VIDEOS -> onPickPhotos()
                                    MyStuffFilter.FOLDERS -> onPickFolder()
                                    else -> onPickFiles()
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_upload),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Quick Send", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .clickable(onClick = onQuickReceive)
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_download),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Receive", fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .weight(1f)
                            .clickable(onClick = onOpenPairDevices)
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_laptop),
                                contentDescription = null,
                                tint = PrimaryBlue,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Connect a PC", color = PrimaryBlue, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                    Surface(
                        shape = CircleShape,
                        color = if (settings.systemOverlayEnabled && hasSystemOverlayPermission) {
                            SecondaryEmerald.copy(alpha = 0.2f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        border = if (settings.systemOverlayEnabled && hasSystemOverlayPermission) {
                            BorderStroke(1.dp, SecondaryEmerald)
                        } else null,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                onToggleSystemOverlay(!(settings.systemOverlayEnabled && hasSystemOverlayPermission))
                            }
                    ) {
                        Text(
                            text = if (settings.systemOverlayEnabled && hasSystemOverlayPermission) "Floating Bubble ON" else "Floating Bubble",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            textAlign = TextAlign.Center,
                            color = if (settings.systemOverlayEnabled && hasSystemOverlayPermission) SecondaryEmerald else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Drag here, Drop there zone
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (isDropTargeted) PrimaryBlue.copy(alpha = 0.18f) else PrimaryBlue.copy(alpha = 0.07f),
                border = BorderStroke(
                    1.5.dp,
                    if (isDropTargeted) Color(0xFF38BDF8) else PrimaryBlue.copy(alpha = 0.35f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .dragAndDropTarget(
                        shouldStartDragAndDrop = { event -> event.mimeTypes().isNotEmpty() },
                        target = dragTarget
                    )
                    .clickable(onClick = onPickFiles)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(PrimaryBlue.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_upload),
                            contentDescription = null,
                            tint = PrimaryBlue,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isDropTargeted) "Drop now to queue!" else "Drag here, Drop there",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = PrimaryBlue
                        )
                        Text(
                            text = "Drop from split-screen Files/Gallery or tap to pick items.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // My Shelf header + Select All / Deselect All + selection summary (count + total size)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("My Shelf", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
                    Text(
                        text = "${filteredItems.size}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = PrimaryBlue,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(PrimaryBlue.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (filteredItems.isNotEmpty()) {
                        val allVisibleSelected = filteredItems.all { it.id in selectedIds }
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.clickable {
                                if (allVisibleSelected) onClearSelection()
                                else onSelectAllVisible(filteredItems.map { it.id })
                            }
                        ) {
                            Text(
                                text = if (allVisibleSelected) "Deselect All" else "Select All",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                    Surface(
                        shape = CircleShape,
                        color = if (multiSelect) PrimaryBlue.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.clickable(onClick = onToggleMultiSelect)
                    ) {
                        Text(
                            text = if (multiSelect) "Done" else "Select",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (multiSelect) PrimaryBlue else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            if (selectedIds.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = PrimaryBlue.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${selectedIds.size} selected • ${FileTransferViewModel.formatBytes(selectedTotalSize)}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Clear",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable(onClick = onClearSelection)
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                            Text(
                                text = "Send",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(PrimaryBlue)
                                    .clickable {
                                        val batch = items.filter { it.id in selectedIds }
                                        handleSendBatch("tr_${System.currentTimeMillis()}", batch, "right")
                                    }
                                    .padding(horizontal = 13.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Wrapping Category Filter Chips (no horizontal clipping on compact phones!)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MyStuffFilter.entries.forEach { filter ->
                    val active = filter == activeFilter
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (active) PrimaryBlue else MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(
                            1.dp,
                            if (active) PrimaryBlue else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier.clickable {
                            activeFilter = filter
                            when (filter) {
                                MyStuffFilter.IMAGES, MyStuffFilter.VIDEOS -> onSelectCategory(BubbleMediaCategory.PHOTOS)
                                MyStuffFilter.FOLDERS -> onSelectCategory(BubbleMediaCategory.FOLDERS)
                                MyStuffFilter.ALL -> {}
                                else -> onSelectCategory(BubbleMediaCategory.FILES)
                            }
                        }
                    ) {
                        Text(
                            text = filter.label,
                            fontSize = 11.5.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Search & Sort row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search files...", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .height(50.dp)
                        .clickable {
                            sortMode = when (sortMode) {
                                "newest" -> "name"
                                "name" -> "size"
                                else -> "newest"
                            }
                        }
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    ) {
                        Text(
                            text = when (sortMode) {
                                "name" -> "A–Z"
                                "size" -> "Size"
                                else -> "New"
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Media permission callout when needed
            if (!hasMediaPermission && activeFilter != MyStuffFilter.FOLDERS) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = PrimaryBlue.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Allow media access to load Photos, Videos, Audio & Downloads.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRequestMediaPermission) {
                            Text("Allow", fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            }

            // Recent Transfers Mini-Strip (when available)
            if (recentActivities.isNotEmpty() && searchQuery.isEmpty() && draggedItem == null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    recentActivities.take(4).forEach { act ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = if (act.direction == "send") "↑" else "↓",
                                    color = if (act.direction == "send") PrimaryBlue else SecondaryEmerald,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.sp
                                )
                                Text(
                                    text = act.fileName,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.width(105.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Responsive Media Grid (2 readable cards on compact phones, 3-4 on tablets/landscape)
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 140.dp),
                contentPadding = PaddingValues(bottom = 104.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .alpha(if (draggedItem != null) 0.55f else 1f)
            ) {
                item(key = "add_tile") {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = PrimaryBlue.copy(alpha = 0.08f),
                        border = BorderStroke(1.2.dp, PrimaryBlue.copy(alpha = 0.38f)),
                        modifier = Modifier
                            .aspectRatio(0.9f)
                            .clickable {
                                when (activeFilter) {
                                    MyStuffFilter.IMAGES, MyStuffFilter.VIDEOS -> onPickPhotos()
                                    MyStuffFilter.FOLDERS -> onPickFolder()
                                    else -> onPickFiles()
                                }
                            }
                    ) {
                        Column(
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(8.dp)
                        ) {
                            Text("+", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = PrimaryBlue)
                            Text(
                                text = when (activeFilter) {
                                    MyStuffFilter.IMAGES, MyStuffFilter.VIDEOS -> "Add Media"
                                    MyStuffFilter.FOLDERS -> "Pick Folder"
                                    else -> "Add Files"
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryBlue,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                if (filteredItems.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "empty_msg") {
                        Text(
                            text = if (activeFilter == MyStuffFilter.FOLDERS) {
                                "Tap 'Pick Folder' to browse any folder recursively."
                            } else if (searchQuery.isNotBlank()) {
                                "No files match \"$searchQuery\"."
                            } else {
                                "No items found here yet. Tap Add above or grant media permission."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 22.dp, horizontal = 12.dp)
                        )
                    }
                }

                items(filteredItems, key = { it.id }) { item ->
                    val isSelected = item.id in selectedIds
                    var tileOriginX by remember { mutableFloatStateOf(0f) }
                    var tileOriginY by remember { mutableFloatStateOf(0f) }

                    BubbleMediaTile(
                        item = item,
                        multiSelect = multiSelect || selectedIds.isNotEmpty(),
                        selected = isSelected,
                        onTap = {
                            if (multiSelect || selectedIds.isNotEmpty()) {
                                onToggleItemSelection(item.id)
                            } else {
                                // Single tap toggles selection cleanly so tapping is always responsive!
                                onToggleItemSelection(item.id)
                            }
                        },
                        modifier = Modifier
                            .onGloballyPositioned { coords ->
                                val pos = coords.positionInRoot()
                                tileOriginX = pos.x - rootOriginX
                                tileOriginY = pos.y - rootOriginY
                            }
                            .pointerInputLongPressDrag(
                                key = item.id,
                                onDragStart = { localOffset ->
                                    val tid = "tr_${System.currentTimeMillis()}_${item.id.takeLast(4)}"
                                    val batch = if (isSelected && selectedIds.size > 1) {
                                        items.filter { it.id in selectedIds }
                                    } else {
                                        listOf(item)
                                    }
                                    activeTransferId = tid
                                    draggedItem = item
                                    draggedBatch = batch
                                    dragFingerX = tileOriginX + localOffset.x
                                    dragFingerY = tileOriginY + localOffset.y
                                    currentEdge = null
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                },
                                onDrag = { change ->
                                    dragFingerX += change.x
                                    dragFingerY += change.y
                                    val nextEdge = BubbleStateEngine.detectEdgeZone(dragFingerX, rootWidthPx, currentEdge)
                                    if (nextEdge != null && nextEdge != currentEdge) {
                                        currentEdge = nextEdge
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        val tid = activeTransferId ?: return@pointerInputLongPressDrag
                                        val totalBytes = draggedBatch.sumOf { it.size }
                                        onEmitHover(tid, item, nextEdge, draggedBatch.size, totalBytes)
                                        stopHeartbeat()
                                        heartbeatJob = scope.launch {
                                            while (isActive) {
                                                delay(BubbleStateEngine.HOVER_HEARTBEAT_MS)
                                                onEmitHeartbeat(tid)
                                            }
                                        }
                                    } else if (nextEdge == null && currentEdge != null) {
                                        currentEdge = null
                                        stopHeartbeat()
                                        activeTransferId?.let(onEmitCancel)
                                    }
                                },
                                onDragEnd = {
                                    stopHeartbeat()
                                    val tid = activeTransferId
                                    val releaseEdge = currentEdge
                                    val batch = draggedBatch
                                    draggedItem = null
                                    draggedBatch = emptyList()
                                    currentEdge = null
                                    activeTransferId = null

                                    if (tid != null && releaseEdge != null && batch.isNotEmpty()) {
                                        handleSendBatch(tid, batch, releaseEdge)
                                    } else if (tid != null) {
                                        onEmitCancel(tid)
                                    }
                                },
                                onDragCancel = {
                                    stopHeartbeat()
                                    activeTransferId?.let(onEmitCancel)
                                    draggedItem = null
                                    draggedBatch = emptyList()
                                    currentEdge = null
                                    activeTransferId = null
                                }
                            )
                    )
                }
            }
        }

        // Left & Right Glowing Cyan Edge Auras during drag
        if (draggedItem != null) {
            EdgeAuraBar(
                isLeft = true,
                armed = currentEdge == "left",
                peerLabel = connectedPeerName ?: "Pair",
                modifier = Modifier.align(Alignment.CenterStart)
            )
            EdgeAuraBar(
                isLeft = false,
                armed = currentEdge == "right",
                peerLabel = connectedPeerName ?: "Pair",
                modifier = Modifier.align(Alignment.CenterEnd)
            )

            val bubbleSize = 96.dp
            val halfPx = with(LocalDensity.current) { (bubbleSize / 2).toPx() }
            FloatingDragPreviewBubble(
                item = draggedItem!!,
                count = draggedBatch.size,
                armed = currentEdge != null,
                modifier = Modifier
                    .size(bubbleSize)
                    .graphicsLayer {
                        translationX = dragFingerX - halfPx
                        translationY = dragFingerY - halfPx
                        val s = if (currentEdge != null) 1.12f else 1f
                        scaleX = s
                        scaleY = s
                    }
            )

            Surface(
                shape = CircleShape,
                color = if (currentEdge != null) SecondaryEmerald else PrimaryBlue.copy(alpha = 0.94f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.5f)),
                shadowElevation = 10.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 26.dp)
            ) {
                Text(
                    text = if (currentEdge != null) {
                        "Release to send to ${connectedPeerName ?: "paired device"}"
                    } else {
                        "Drag to left or right edge"
                    },
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 11.dp)
                )
            }
        }

        // Honest toast feedback
        AnimatedVisibility(
            visible = toastText != null && draggedItem == null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 24.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = Color(0xF00B1220),
                border = BorderStroke(1.dp, Color(0x6638BDF8)),
                shadowElevation = 10.dp
            ) {
                Text(
                    text = toastText ?: "",
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                )
            }
        }

        if (showSettings) {
            BubbleSettingsDialog(
                settings = settings,
                hasOverlayPermission = hasSystemOverlayPermission,
                onDismiss = { showSettings = false },
                onUpdateSettings = onUpdateSettings,
                onToggleSystemOverlay = onToggleSystemOverlay,
                onManageDevices = {
                    showSettings = false
                    onOpenPairDevices()
                }
            )
        }
    }
}

private fun Modifier.pointerInputLongPressDrag(
    key: Any,
    onDragStart: (Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit
): Modifier = this.then(
    Modifier.pointerInput(key) {
        detectDragGesturesAfterLongPress(
            onDragStart = onDragStart,
            onDragEnd = onDragEnd,
            onDragCancel = onDragCancel,
            onDrag = { change, dragAmount ->
                change.consume()
                onDrag(dragAmount)
            }
        )
    }
)

@Composable
private fun BubbleMediaTile(
    item: BubbleMediaItem,
    multiSelect: Boolean,
    selected: Boolean,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var thumb by remember(item.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(item.id) {
        if (item.mimeType.startsWith("image/") || item.mimeType.startsWith("video/")) {
            thumb = withContext(Dispatchers.IO) {
                BubbleMediaRepository.getOrLoadThumbnailBitmap(context, item, 400)
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            if (selected) 2.dp else 1.dp,
            if (selected) PrimaryBlue else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = modifier
            .aspectRatio(0.9f)
            .clickable(onClick = onTap)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize().padding(6.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(11.dp))
                        .background(PrimaryBlue.copy(alpha = 0.1f)),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = thumb
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = item.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            painter = painterResource(
                                id = when {
                                    item.isVideo -> R.drawable.ic_videocam
                                    item.filterTag == MyStuffFilter.AUDIO -> R.drawable.ic_music
                                    item.category == BubbleMediaCategory.FOLDERS -> R.drawable.ic_folder_open
                                    else -> R.drawable.ic_attach_file
                                }
                            ),
                            contentDescription = null,
                            tint = PrimaryBlue,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    if (item.isVideo) {
                        Text(
                            text = "VIDEO",
                            color = Color.White,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(4.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xAA0B1220))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = item.name,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${FileTransferViewModel.formatBytes(item.size)} • ${item.filterTag.label}",
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (multiSelect) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(9.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (selected) PrimaryBlue else Color(0x880F172A))
                        .border(1.5.dp, Color.White, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        Text("✓", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingDragPreviewBubble(
    item: BubbleMediaItem,
    count: Int,
    armed: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var thumb by remember(item.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.id) {
        thumb = withContext(Dispatchers.IO) {
            BubbleMediaRepository.getOrLoadThumbnailBitmap(context, item, 420)
        }
    }
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0xE6FFFFFF), Color(0x8038BDF8), Color(0x992563EB))
                    )
                )
                .border(
                    width = if (armed) 3.dp else 1.5.dp,
                    color = if (armed) SecondaryEmerald else Color.White.copy(alpha = 0.9f),
                    shape = CircleShape
                )
                .padding(6.dp)
                .clip(CircleShape),
            contentAlignment = Alignment.Center
        ) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    painter = painterResource(
                        id = when {
                            item.isVideo -> R.drawable.ic_videocam
                            item.filterTag == MyStuffFilter.AUDIO -> R.drawable.ic_music
                            else -> R.drawable.ic_attach_file
                        }
                    ),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(34.dp)
                )
            }
        }
        if (count > 1) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(PrimaryBlue)
                    .border(1.5.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text("$count", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}

@Composable
private fun EdgeAuraBar(
    isLeft: Boolean,
    armed: Boolean,
    peerLabel: String,
    modifier: Modifier = Modifier
) {
    val brush = if (isLeft) {
        Brush.horizontalGradient(
            listOf(Color(if (armed) 0xCC10B981 else 0x660EA5E9), Color.Transparent)
        )
    } else {
        Brush.horizontalGradient(
            listOf(Color.Transparent, Color(if (armed) 0xCC10B981 else 0x660EA5E9))
        )
    }
    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(if (armed) 78.dp else 44.dp)
            .background(brush),
        contentAlignment = Alignment.Center
    ) {
        if (armed) {
            Surface(
                shape = CircleShape,
                color = Color(0xEB0B1220),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.6f))
            ) {
                Text(
                    text = peerLabel.take(8),
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
                )
            }
        }
    }
}

/**
 * Redesigned Full-Screen Receiver Overlay:
 * - Translucent blue glass tint + 60fps 3D glossy soap bubbles.
 * - Center Floating Preview Card + dark frosted status pill with live %, MB/s speed & ETA.
 * - Top-Center Dynamic Island Pill with .statusBarsPadding() (never overlaps clock/notch!),
 *   supporting Accept/Reject for incoming offers, Cancel during transfer, and Share/Preview/Open when done.
 */
@Composable
fun BubbleReceiverOverlay(
    overlayState: BubbleOverlayUiState,
    animationsEnabled: Boolean,
    incomingOffer: IncomingBatchOffer? = null,
    senderName: String? = null,
    onAcceptOffer: () -> Unit = {},
    onDeclineOffer: () -> Unit = {},
    onCancelTransfer: () -> Unit = {},
    onDismiss: () -> Unit,
    onOpenFile: () -> Unit,
    onShareFile: () -> Unit
) {
    val showStage = overlayState.stage == BubbleStage.EDGE_HOVER || overlayState.stage == BubbleStage.TRANSFERRING
    val showIsland = overlayState.stage == BubbleStage.TRANSFERRING ||
        overlayState.stage == BubbleStage.COMPLETED ||
        incomingOffer != null

    if (!showStage && !showIsland) return

    val previewBmp = remember(overlayState.previewDataUrl) {
        BubbleMediaRepository.decodePreviewDataUrl(overlayState.previewDataUrl)
    }

    val bubbleSeed = remember {
        val rng = Random(42)
        List(20) { idx ->
            Triple(rng.nextFloat(), rng.nextFloat(), 16f + rng.nextFloat() * 34f) to (0.4f + (idx % 5) * 0.14f)
        }
    }

    val infinite = rememberInfiniteTransition(label = "bubbleFloat")
    val progressPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(7500, easing = LinearEasing), RepeatMode.Restart),
        label = "phase"
    )
    val dotPulse by infinite.animateFloat(
        initialValue = 0.7f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "dotPulse"
    )

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(visible = showStage, enter = fadeIn(tween(220)), exit = fadeOut(tween(300))) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x2E0F5FDC))
            ) {
                if (animationsEnabled) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val w = size.width
                        val h = size.height
                        for ((idx, pair) in bubbleSeed.withIndex()) {
                            val (triple, speed) = pair
                            val baseX = triple.first * w
                            val r = triple.third
                            val yNorm = (triple.second - progressPhase * speed + 2f) % 1.25f
                            val cy = (yNorm - 0.12f) * h
                            val cx = baseX + sin(progressPhase * 2.0 * PI + idx * 0.7).toFloat() * 22f
                            val alpha = 0.28f

                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = alpha * 1.4f),
                                        Color(0xFFBAE6FD).copy(alpha = alpha * 0.3f),
                                        Color(if (idx % 2 == 0) 0xFF7DD3FC else 0xFFC4B5FD).copy(alpha = alpha * 0.45f),
                                        Color.White.copy(alpha = alpha * 0.85f)
                                    ),
                                    center = Offset(cx - r * 0.3f, cy - r * 0.3f),
                                    radius = r
                                ),
                                radius = r,
                                center = Offset(cx, cy)
                            )
                            drawCircle(
                                color = Color.White.copy(alpha = alpha * 1.15f),
                                radius = r,
                                center = Offset(cx, cy),
                                style = Stroke(width = 1.4f)
                            )
                            drawArc(
                                color = Color.White.copy(alpha = alpha * 1.6f),
                                startAngle = 195f,
                                sweepAngle = 62f,
                                useCenter = false,
                                topLeft = Offset(cx - r * 0.72f, cy - r * 0.72f),
                                size = Size(r * 1.44f, r * 1.44f),
                                style = Stroke(width = (r * 0.11f).coerceAtLeast(2f), cap = StrokeCap.Round)
                            )
                        }
                    }
                }
            }
        }

        // Center Floating Preview Card
        AnimatedVisibility(
            visible = showStage && incomingOffer == null,
            enter = fadeIn(tween(220)) + scaleIn(spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(tween(250)) + scaleOut(tween(250), targetScale = 0.82f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = Color(0xCC0F172A),
                    border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.55f)),
                    shadowElevation = 18.dp,
                    modifier = Modifier.size(144.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(PrimaryBlue.copy(alpha = 0.25f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (previewBmp != null) {
                            Image(
                                bitmap = previewBmp.asImageBitmap(),
                                contentDescription = overlayState.fileName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(108.dp).clip(RoundedCornerShape(14.dp))
                            )
                        } else {
                            Icon(
                                painter = painterResource(
                                    id = if (overlayState.fileType.startsWith("video/")) R.drawable.ic_videocam else R.drawable.ic_attach_file
                                ),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(48.dp)
                            )
                        }
                    }
                }

                val pct = if (overlayState.totalBytes > 0L) {
                    ((overlayState.bytesTransferred * 100L) / overlayState.totalBytes).toInt().coerceIn(0, 100)
                } else 0
                val etaText = if (overlayState.speedBytesPerSec > 0L && overlayState.totalBytes > overlayState.bytesTransferred) {
                    val sec = ((overlayState.totalBytes - overlayState.bytesTransferred) / overlayState.speedBytesPerSec).coerceAtLeast(1L)
                    if (sec < 60L) " • ${sec}s left" else " • ${sec / 60L}m ${sec % 60L}s"
                } else ""

                Surface(
                    shape = CircleShape,
                    color = Color(0xE00C121E),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                    shadowElevation = 10.dp
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .scale(if (animationsEnabled) dotPulse else 1f)
                                    .clip(CircleShape)
                                    .background(Color(0xFF22D3EE))
                            )
                            Text(
                                text = if (overlayState.stage == BubbleStage.TRANSFERRING) "Receiving" else "Preview",
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 12.5.sp
                            )
                            Text(
                                text = overlayState.fileName.ifBlank { "Shared File" },
                                color = Color(0xFFE2E8F0),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (overlayState.stage == BubbleStage.TRANSFERRING) {
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { pct / 100f },
                                color = Color(0xFF22D3EE),
                                trackColor = Color.White.copy(alpha = 0.16f),
                                modifier = Modifier.width(190.dp).height(4.dp).clip(CircleShape)
                            )
                            val mbps = overlayState.speedBytesPerSec / (1024f * 1024f)
                            Text(
                                text = "$pct% • ${String.format(Locale.US, "%.1f MB/s", mbps)}$etaText",
                                color = Color(0xFF7DD3FC),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // Top-Center Dynamic Island Liquid Glass Pill (safe below status bar/cutout!)
        AnimatedVisibility(
            visible = showIsland,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 10.dp, start = 14.dp, end = 14.dp)
        ) {
            val done = overlayState.stage == BubbleStage.COMPLETED && incomingOffer == null
            val pct = if (overlayState.totalBytes > 0L) {
                ((overlayState.bytesTransferred * 100L) / overlayState.totalBytes).toInt().coerceIn(0, 100)
            } else if (done) 100 else 0

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xF00B1220),
                border = BorderStroke(
                    1.dp,
                    if (done) SecondaryEmerald.copy(alpha = 0.7f) else Color(0xFF38BDF8).copy(alpha = 0.5f)
                ),
                shadowElevation = 18.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    if (incomingOffer != null) {
                        Text(
                            text = "Incoming from ${senderName ?: "Device"}",
                            color = Color.White,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "${incomingOffer.files.size} file${if (incomingOffer.files.size == 1) "" else "s"} • ${FileTransferViewModel.formatBytes(incomingOffer.totalSize)}",
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.5.sp
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = onDeclineOffer,
                                border = BorderStroke(1.dp, Color(0x66EF4444)),
                                shape = CircleShape,
                                modifier = Modifier.weight(1f).height(36.dp),
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Text("Reject", color = Color(0xFFFCA5A5), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            Button(
                                onClick = onAcceptOffer,
                                colors = ButtonDefaults.buttonColors(containerColor = SecondaryEmerald),
                                shape = CircleShape,
                                modifier = Modifier.weight(1.3f).height(36.dp),
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Text("Accept & Save", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(if (done) SecondaryEmerald else PrimaryBlue),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (done) "✓" else "$pct%",
                                    color = Color.White,
                                    fontSize = if (done) 16.sp else 10.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = overlayState.fileName.ifBlank { "Shared File" },
                                    color = Color.White,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val verified = if (overlayState.sha256Verified == true) " • SHA-256 OK" else ""
                                Text(
                                    text = if (done) {
                                        "Received • Just now$verified"
                                    } else {
                                        "${FileTransferViewModel.formatBytes(overlayState.bytesTransferred)} / ${FileTransferViewModel.formatBytes(overlayState.totalBytes)}"
                                    },
                                    color = Color(0xFFCBD5E1),
                                    fontSize = 11.5.sp
                                )
                            }
                            IconButton(onClick = if (done) onDismiss else onCancelTransfer, modifier = Modifier.size(30.dp)) {
                                Text("×", color = Color.White, fontSize = 20.sp)
                            }
                        }

                        if (!done) {
                            Spacer(modifier = Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { pct / 100f },
                                color = Color(0xFF2DD4BF),
                                trackColor = Color.White.copy(alpha = 0.16f),
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape)
                            )
                        } else {
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = onShareFile,
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                                    shape = CircleShape,
                                    modifier = Modifier.weight(1f).height(36.dp),
                                    contentPadding = PaddingValues(0.dp)
                                ) {
                                    Text("Share", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = onOpenFile,
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                                    shape = CircleShape,
                                    modifier = Modifier.weight(1f).height(36.dp),
                                    contentPadding = PaddingValues(0.dp)
                                ) {
                                    Text("Preview", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                Button(
                                    onClick = onOpenFile,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF0F172A)),
                                    shape = CircleShape,
                                    modifier = Modifier.weight(1f).height(36.dp),
                                    contentPadding = PaddingValues(0.dp)
                                ) {
                                    Text("Open", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BubbleSettingsDialog(
    settings: BubbleSettings,
    hasOverlayPermission: Boolean,
    onDismiss: () -> Unit,
    onUpdateSettings: (BubbleSettings) -> Unit,
    onToggleSystemOverlay: (Boolean) -> Unit,
    onManageDevices: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Bubble Share Settings", fontWeight = FontWeight.ExtraBold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SettingSwitchRow("Enable Bubble Share", settings.enabled) {
                    onUpdateSettings(settings.copy(enabled = it))
                }
                SettingSwitchRow(
                    if (hasOverlayPermission) "System-Wide Floating Bubble" else "System Overlay (needs permission)",
                    settings.systemOverlayEnabled && hasOverlayPermission
                ) {
                    onToggleSystemOverlay(it)
                }
                SettingSwitchRow("3D Bubble Animations", settings.animationsEnabled) {
                    onUpdateSettings(settings.copy(animationsEnabled = it))
                }
                SettingSwitchRow("Auto-Receive (Trusted Paired Only)", settings.autoReceivePaired) {
                    onUpdateSettings(settings.copy(autoReceivePaired = it))
                }
                SettingSwitchRow("Auto-Connect Trusted Devices", settings.autoConnectTrusted) {
                    onUpdateSettings(settings.copy(autoConnectTrusted = it))
                }
                SettingSwitchRow("Transfer Notifications", settings.notificationsEnabled) {
                    onUpdateSettings(settings.copy(notificationsEnabled = it))
                }

                // Receive Preferences Section
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(11.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Receive Preferences",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ReceivePolicy.entries.forEach { policy ->
                                val active = settings.receivePolicy == policy
                                Text(
                                    text = policy.label,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (active) Color.White else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (active) PrimaryBlue else MaterialTheme.colorScheme.surface)
                                        .border(
                                            1.dp,
                                            if (active) PrimaryBlue else MaterialTheme.colorScheme.outlineVariant,
                                            CircleShape
                                        )
                                        .clickable { onUpdateSettings(settings.copy(receivePolicy = policy)) }
                                        .padding(horizontal = 11.dp, vertical = 6.dp)
                                )
                            }
                        }
                        Text(
                            text = settings.receivePolicy.summary,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (settings.receivePolicy == ReceivePolicy.LOCAL_NETWORK) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0x26F59E0B),
                                border = BorderStroke(1.dp, Color(0x66F59E0B))
                            ) {
                                Text(
                                    text = "Privacy note: Only use on trusted Wi-Fi or your hotspot. Unknown senders still require your Accept approval.",
                                    fontSize = 10.5.sp,
                                    color = Color(0xFFFDE68A),
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                        SettingSwitchRow("Background receiving", settings.backgroundReceiving) {
                            onUpdateSettings(settings.copy(backgroundReceiving = it))
                        }
                        Text(
                            text = "Keeps a foreground notification active so incoming transfers stay reachable in the background.",
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Snap Edge", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("left" to "Left", "right" to "Right").forEach { (side, label) ->
                            val active = settings.snapSide == side
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (active) Color.White else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (active) PrimaryBlue else MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { onUpdateSettings(settings.copy(snapSide = side)) }
                                    .padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Bubble Size", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(56 to "S", 64 to "M", 74 to "L").forEach { (dpVal, label) ->
                            val active = settings.bubbleSizeDp == dpVal
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (active) Color.White else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (active) PrimaryBlue else MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { onUpdateSettings(settings.copy(bubbleSizeDp = dpVal)) }
                                    .padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
                Column {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Transparency", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("${(settings.bubbleOpacity * 100).roundToInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = PrimaryBlue)
                    }
                    Slider(
                        value = settings.bubbleOpacity,
                        onValueChange = { onUpdateSettings(settings.copy(bubbleOpacity = it)) },
                        valueRange = 0.65f..1.0f
                    )
                }
                OutlinedButton(onClick = onManageDevices, modifier = Modifier.fillMaxWidth()) {
                    Text("Manage Paired & Nearby Devices")
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
private fun SettingSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
