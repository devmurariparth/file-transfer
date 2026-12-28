package com.filetransfer.app.ui.components

import android.content.ClipData
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import com.filetransfer.app.ui.theme.PrimaryBlue
import com.filetransfer.app.ui.theme.SecondaryEmerald
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

@Composable
fun BubbleShareScreen(
    connectedPeerName: String?,
    hasMediaPermission: Boolean,
    settings: BubbleSettings,
    activeCategory: BubbleMediaCategory,
    items: List<BubbleMediaItem>,
    selectedIds: Set<String>,
    multiSelect: Boolean,
    hasSystemOverlayPermission: Boolean,
    onBack: () -> Unit,
    onOpenPairDevices: () -> Unit,
    onRefreshMedia: () -> Unit,
    onRequestMediaPermission: () -> Unit,
    onSelectCategory: (BubbleMediaCategory) -> Unit,
    onToggleMultiSelect: () -> Unit,
    onToggleItemSelection: (String) -> Unit,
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
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var showSettings by remember { mutableStateOf(false) }
    var isDropTargeted by remember { mutableStateOf(false) }
    var toastText by remember { mutableStateOf<String?>(null) }

    // Drag gesture state
    var draggedItem by remember { mutableStateOf<BubbleMediaItem?>(null) }
    var draggedBatch by remember { mutableStateOf<List<BubbleMediaItem>>(emptyList()) }
    var dragFingerX by remember { mutableFloatStateOf(0f) }
    var dragFingerY by remember { mutableFloatStateOf(0f) }
    var currentEdge by remember { mutableStateOf<String?>(null) }
    var activeTransferId by remember { mutableStateOf<String?>(null) }
    var heartbeatJob by remember { mutableStateOf<Job?>(null) }
    var rootWidthPx by remember { mutableFloatStateOf(1f) }

    val filteredItems = remember(items, activeCategory) {
        items.filter { it.category == activeCategory }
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
                toastText = "Added ${uris.size} item${if (uris.size == 1) "" else "s"} to transfer"
                return true
            }
        }
    }

    LaunchedEffect(toastText) {
        if (toastText != null) {
            delay(2400L)
            toastText = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                rootWidthPx = coords.size.width.toFloat().coerceAtLeast(1f)
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            // Top bar: <- Bubble Share | Refresh | Settings
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_arrow_back),
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Text(
                        text = "Bubble Share",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = onRefreshMedia) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_refresh),
                            contentDescription = "Refresh",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_settings),
                            contentDescription = "Bubble Share Settings",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Active Device Card (Liquid Glass)
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
                border = BorderStroke(
                    1.dp,
                    if (connectedPeerName != null) SecondaryEmerald.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.outlineVariant
                ),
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
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(PrimaryBlue.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_laptop),
                            contentDescription = null,
                            tint = PrimaryBlue,
                            modifier = Modifier.size(22.dp)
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
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = if (connectedPeerName != null) {
                                "Ready. Drag to either edge to send."
                            } else {
                                "Tap to pair nearby Wi-Fi, QR, or 6-digit code."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = if (connectedPeerName != null) "Switch" else "Pair",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = PrimaryBlue,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(PrimaryBlue.copy(alpha = 0.12f))
                            .padding(horizontal = 11.dp, vertical = 6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Quick Send / Quick Receive / Overlay chips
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
                            when (activeCategory) {
                                BubbleMediaCategory.PHOTOS -> onPickPhotos()
                                BubbleMediaCategory.FOLDERS -> onPickFolder()
                                BubbleMediaCategory.FILES -> onPickFiles()
                            }
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 9.dp),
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
                        Text("Quick Send", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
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
                        modifier = Modifier.padding(vertical = 9.dp),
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
                        Text("Receive", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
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
                    modifier = Modifier.clickable {
                        onToggleSystemOverlay(!(settings.systemOverlayEnabled && hasSystemOverlayPermission))
                    }
                ) {
                    Text(
                        text = if (settings.systemOverlayEnabled && hasSystemOverlayPermission) "Bubble ON" else "Bubble",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (settings.systemOverlayEnabled && hasSystemOverlayPermission) SecondaryEmerald else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Drag here, Drop there zone (Android dragAndDropTarget + tap picker)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (isDropTargeted) PrimaryBlue.copy(alpha = 0.16f) else PrimaryBlue.copy(alpha = 0.07f),
                border = BorderStroke(
                    1.5.dp,
                    if (isDropTargeted) PrimaryBlue else PrimaryBlue.copy(alpha = 0.35f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .dragAndDropTarget(
                        shouldStartDragAndDrop = { event ->
                            event.mimeTypes().isNotEmpty()
                        },
                        target = dragTarget
                    )
                    .clickable(onClick = onPickFiles)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_upload),
                        contentDescription = null,
                        tint = PrimaryBlue,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isDropTargeted) "Drop now to send!" else "Drag here, Drop there",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = PrimaryBlue
                        )
                        Text(
                            text = "Drop from split-screen Files/Gallery or tap to pick multiple items.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // "My stuff" Header + count + Multi-select + Send Selected
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("My stuff", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
                    Text(
                        text = "${items.size}",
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
                    if (selectedIds.isNotEmpty()) {
                        Surface(
                            shape = CircleShape,
                            color = PrimaryBlue,
                            modifier = Modifier.clickable {
                                val batch = items.filter { it.id in selectedIds }
                                if (batch.isNotEmpty()) {
                                    val tid = "tr_${System.currentTimeMillis()}"
                                    onCommitSend(tid, batch, "right")
                                    toastText = "Sent to ${connectedPeerName ?: "device"}"
                                }
                            }
                        ) {
                            Text(
                                text = "Send (${selectedIds.size})",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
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
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (multiSelect) PrimaryBlue else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 3 Segmented Tabs: Photos | Files | Folders
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(modifier = Modifier.padding(4.dp)) {
                    listOf(
                        BubbleMediaCategory.PHOTOS to "Photos",
                        BubbleMediaCategory.FILES to "Files",
                        BubbleMediaCategory.FOLDERS to "Folders"
                    ).forEach { (cat, label) ->
                        val active = cat == activeCategory
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                                .clickable { onSelectCategory(cat) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.5.sp,
                                fontWeight = if (active) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Hold & drag any item to either edge. Release to send or pull back to cancel.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.5.sp
            )
            Spacer(modifier = Modifier.height(8.dp))

            // Permission callout if Photos/Files need Media permission
            if (!hasMediaPermission && activeCategory != BubbleMediaCategory.FOLDERS) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = PrimaryBlue.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Grant media access to auto-load recent Photos & Files.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRequestMediaPermission) {
                            Text("Allow", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Responsive thumbnail grid (dimmed slightly when an item is lifted)
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 104.dp),
                contentPadding = PaddingValues(bottom = 96.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .alpha(if (draggedItem != null) 0.55f else 1f)
            ) {
                // Add tile
                item(key = "add_tile") {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = PrimaryBlue.copy(alpha = 0.08f),
                        border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .aspectRatio(0.92f)
                            .clickable {
                                when (activeCategory) {
                                    BubbleMediaCategory.PHOTOS -> onPickPhotos()
                                    BubbleMediaCategory.FOLDERS -> onPickFolder()
                                    BubbleMediaCategory.FILES -> onPickFiles()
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
                                text = when (activeCategory) {
                                    BubbleMediaCategory.PHOTOS -> "Add Photos"
                                    BubbleMediaCategory.FOLDERS -> "Pick Folder"
                                    BubbleMediaCategory.FILES -> "Add Files"
                                },
                                fontSize = 11.5.sp,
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
                            text = if (activeCategory == BubbleMediaCategory.FOLDERS) {
                                "Tap 'Pick Folder' to browse files from any folder on your phone."
                            } else {
                                "No items loaded yet. Tap Add above or grant media access."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 24.dp, horizontal = 12.dp)
                        )
                    }
                }

                items(filteredItems, key = { it.id }) { item ->
                    val isSelected = item.id in selectedIds
                    var tileOriginX by remember { mutableFloatStateOf(0f) }
                    var tileOriginY by remember { mutableFloatStateOf(0f) }

                    BubbleMediaTile(
                        item = item,
                        multiSelect = multiSelect,
                        selected = isSelected,
                        onTap = {
                            if (multiSelect) {
                                onToggleItemSelection(item.id)
                            }
                        },
                        modifier = Modifier
                            .onGloballyPositioned { coords ->
                                val pos = coords.positionInRoot()
                                tileOriginX = pos.x
                                tileOriginY = pos.y
                            }
                            .pointerInputLongPressDrag(
                                key = item.id,
                                onDragStart = { localOffset ->
                                    val tid = "tr_${System.currentTimeMillis()}_${item.id.takeLast(4)}"
                                    val batch = if (multiSelect && isSelected) {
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
                                        onCommitSend(tid, batch, releaseEdge)
                                        toastText = "Sent to ${connectedPeerName ?: "device"}"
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

        // Left & Right Glowing Cyan Edge Auras during LIFTED / EDGE_HOVER
        if (draggedItem != null) {
            EdgeAuraBar(
                isLeft = true,
                armed = currentEdge == "left",
                peerLabel = connectedPeerName ?: "Device",
                modifier = Modifier.align(Alignment.CenterStart)
            )
            EdgeAuraBar(
                isLeft = false,
                armed = currentEdge == "right",
                peerLabel = connectedPeerName ?: "Device",
                modifier = Modifier.align(Alignment.CenterEnd)
            )

            // Circular glossy preview bubble following finger at 60fps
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

            // Bottom blue glass guide pill
            Surface(
                shape = CircleShape,
                color = PrimaryBlue.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.5f)),
                shadowElevation = 10.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 26.dp)
            ) {
                Text(
                    text = if (currentEdge != null) "Release to send ($currentEdge)" else "Drag to either edge",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 11.dp)
                )
            }
        }

        // Light-glass Sent confirmation toast
        AnimatedVisibility(
            visible = toastText != null && draggedItem == null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 26.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, Color.White),
                shadowElevation = 10.dp
            ) {
                Text(
                    text = toastText ?: "",
                    color = Color(0xFF0F172A),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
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
                BubbleMediaRepository.getOrLoadThumbnailBitmap(context, item, 220)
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
            .aspectRatio(0.92f)
            .clickable(onClick = onTap)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize().padding(6.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(11.dp))
                        .background(PrimaryBlue.copy(alpha = 0.12f)),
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
                                    item.category == BubbleMediaCategory.FOLDERS -> R.drawable.ic_folder_open
                                    else -> R.drawable.ic_attach_file
                                }
                            ),
                            contentDescription = null,
                            tint = PrimaryBlue,
                            modifier = Modifier.size(28.dp)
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
                    text = FileTransferViewModel.formatBytes(item.size),
                    fontSize = 9.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }

            if (multiSelect) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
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
            BubbleMediaRepository.getOrLoadThumbnailBitmap(context, item, 180)
        }
    }
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0xD9FFFFFF), Color(0x6638BDF8), Color(0x662563EB))
                    )
                )
                .border(
                    width = if (armed) 3.dp else 1.5.dp,
                    color = if (armed) Color(0xFF7DD3FC) else Color.White.copy(alpha = 0.85f),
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
                    painter = painterResource(id = if (item.isVideo) R.drawable.ic_videocam else R.drawable.ic_attach_file),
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
            listOf(Color(if (armed) 0xBB0EA5E9 else 0x660EA5E9), Color.Transparent)
        )
    } else {
        Brush.horizontalGradient(
            listOf(Color.Transparent, Color(if (armed) 0xBB0EA5E9 else 0x660EA5E9))
        )
    }
    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(if (armed) 76.dp else 46.dp)
            .background(brush),
        contentAlignment = Alignment.Center
    ) {
        if (armed) {
            Surface(
                shape = CircleShape,
                color = PrimaryBlue.copy(alpha = 0.9f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.5f))
            ) {
                Text(
                    text = "→\n$peerLabel".take(10),
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp)
                )
            }
        }
    }
}

/**
 * Full-screen Receiver Overlay:
 * - Blue glass tint (rgba(15, 95, 220, 0.18)) + 60fps 3D glossy translucent soap bubbles
 * - Center Floating Preview Card (24dp radius, 1.5dp white border) + Preview / Receiving pill
 * - Top-Center Dynamic Island Pill on completion (Preview, Open, Share)
 */
@Composable
fun BubbleReceiverOverlay(
    overlayState: BubbleOverlayUiState,
    animationsEnabled: Boolean,
    onDismiss: () -> Unit,
    onOpenFile: () -> Unit,
    onShareFile: () -> Unit
) {
    val showStage = overlayState.stage == BubbleStage.EDGE_HOVER || overlayState.stage == BubbleStage.TRANSFERRING
    val showIsland = overlayState.stage == BubbleStage.TRANSFERRING || overlayState.stage == BubbleStage.COMPLETED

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
        // Subtle blue tint + 3D glossy bubbles canvas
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
                            val cx = baseX + sin((progressPhase * 2 * PI + idx * 0.7).toDouble()).toFloat() * 22f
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

        // Center Floating Preview Card + dark frosted status pill
        AnimatedVisibility(
            visible = showStage,
            enter = fadeIn(tween(220)) + scaleIn(spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(tween(250)) + scaleOut(tween(250), targetScale = 0.82f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = Color.White.copy(alpha = 0.24f),
                    border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.65f)),
                    shadowElevation = 18.dp,
                    modifier = Modifier.size(210.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(PrimaryBlue.copy(alpha = 0.28f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (previewBmp != null) {
                            Image(
                                bitmap = previewBmp.asImageBitmap(),
                                contentDescription = overlayState.fileName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                painter = painterResource(
                                    id = if (overlayState.fileType.startsWith("video/")) R.drawable.ic_videocam else R.drawable.ic_attach_file
                                ),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(54.dp)
                            )
                        }
                    }
                }

                // Dark frosted status pill beneath center card
                val pct = if (overlayState.totalBytes > 0L) {
                    ((overlayState.bytesTransferred * 100L) / overlayState.totalBytes).toInt().coerceIn(0, 100)
                } else 0
                Surface(
                    shape = CircleShape,
                    color = Color(0xD90C121E),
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
                                modifier = Modifier.width(180.dp).height(4.dp).clip(CircleShape)
                            )
                            val mbps = overlayState.speedBytesPerSec / (1024f * 1024f)
                            Text(
                                text = "$pct% • ${String.format(java.util.Locale.US, "%.1f MB/s", mbps)}",
                                color = Color(0xFF7DD3FC),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // Top-Center Dynamic Island Liquid Glass Pill
        AnimatedVisibility(
            visible = showIsland,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp, start = 14.dp, end = 14.dp)
        ) {
            val done = overlayState.stage == BubbleStage.COMPLETED
            val pct = if (overlayState.totalBytes > 0L) {
                ((overlayState.bytesTransferred * 100L) / overlayState.totalBytes).toInt().coerceIn(0, 100)
            } else if (done) 100 else 0

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xEB0C121E),
                border = BorderStroke(
                    1.dp,
                    if (done) SecondaryEmerald.copy(alpha = 0.65f) else Color(0xFF2DD4BF).copy(alpha = 0.4f)
                ),
                shadowElevation = 18.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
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
                                text = if (done) "Received • Just now$verified" else "${FileTransferViewModel.formatBytes(overlayState.bytesTransferred)} / ${FileTransferViewModel.formatBytes(overlayState.totalBytes)}",
                                color = Color(0xFFCBD5E1),
                                fontSize = 11.5.sp
                            )
                        }
                        IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) {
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

/**
 * Draggable, edge-snapping in-app floating bubble (works even without SYSTEM_ALERT_WINDOW permission).
 */
@Composable
fun InAppFloatingBubble(
    connectedPeerName: String?,
    activeTransferCount: Int,
    settings: BubbleSettings,
    onOpenBubbleShare: () -> Unit,
    onQuickReceive: () -> Unit,
    onHide: () -> Unit
) {
    if (!settings.enabled || !settings.showInAppBubble) return

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val bubbleDp = settings.bubbleSizeDp.dp
        val maxW = with(density) { (maxWidth - bubbleDp - 12.dp).toPx().coerceAtLeast(1f) }
        val maxH = with(density) { (maxHeight - bubbleDp - 96.dp).toPx().coerceAtLeast(1f) }

        var expanded by remember { mutableStateOf(false) }
        var offsetX by remember(settings.snapSide, maxW) {
            mutableFloatStateOf(if (settings.snapSide == "left") 16f else maxW)
        }
        var offsetY by remember { mutableFloatStateOf((maxH * 0.68f).coerceAtLeast(48f)) }
        val animatedX by animateFloatAsState(
            targetValue = offsetX,
            animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
            label = "bubbleSnapX"
        )

        Box(
            modifier = Modifier
                .offset { IntOffset(animatedX.roundToInt(), offsetY.roundToInt()) }
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (expanded && offsetX > maxW / 2f) {
                    BubbleQuickMenu(connectedPeerName, activeTransferCount, onOpenBubbleShare, onQuickReceive, onHide)
                }
                Surface(
                    shape = CircleShape,
                    color = PrimaryBlue,
                    border = BorderStroke(2.dp, Color.White.copy(alpha = 0.85f)),
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .size(bubbleDp)
                        .pointerInputDragSnap(
                            onDrag = { dx, dy ->
                                offsetX = (offsetX + dx).coerceIn(8f, maxW)
                                offsetY = (offsetY + dy).coerceIn(48f, maxH)
                            },
                            onDragEnd = {
                                offsetX = if (offsetX < maxW / 2f) 16f else maxW
                            }
                        )
                        .clickable { expanded = !expanded }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_swap_horiz),
                            contentDescription = "Floating Bubble Share",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                        if (activeTransferCount > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp)
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(SecondaryEmerald),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("$activeTransferCount", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                if (expanded && offsetX <= maxW / 2f) {
                    BubbleQuickMenu(connectedPeerName, activeTransferCount, onOpenBubbleShare, onQuickReceive, onHide)
                }
            }
        }
    }
}

private fun Modifier.pointerInputDragSnap(
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit
): Modifier = this.then(
    Modifier.pointerInput(Unit) {
        detectDragGestures(
            onDragEnd = onDragEnd,
            onDrag = { change, amt ->
                change.consume()
                onDrag(amt.x, amt.y)
            }
        )
    }
)

@Composable
private fun BubbleQuickMenu(
    peerName: String?,
    activeCount: Int,
    onOpenBubbleShare: () -> Unit,
    onQuickReceive: () -> Unit,
    onHide: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xEB0F172A),
        border = BorderStroke(1.dp, Color(0x5538BDF8)),
        shadowElevation = 12.dp
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = peerName ?: "Bubble Share",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (activeCount > 0) "$activeCount active transfer(s)" else "Tap Send or Receive",
                color = Color(0xFFCBD5E1),
                fontSize = 10.5.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Send",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(PrimaryBlue)
                        .clickable(onClick = onOpenBubbleShare)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
                Text(
                    text = "Recv",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color(0xFF334155))
                        .clickable(onClick = onQuickReceive)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
                Text(
                    text = "Hide",
                    color = Color(0xFFFCA5A5),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color(0x44EF4444))
                        .clickable(onClick = onHide)
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                )
            }
        }
    }
}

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
                SettingSwitchRow("In-App Floating Bubble", settings.showInAppBubble) {
                    onUpdateSettings(settings.copy(showInAppBubble = it))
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
                SettingSwitchRow("Auto-Receive (Paired Only)", settings.autoReceivePaired) {
                    onUpdateSettings(settings.copy(autoReceivePaired = it))
                }
                SettingSwitchRow("Transfer Notifications", settings.notificationsEnabled) {
                    onUpdateSettings(settings.copy(notificationsEnabled = it))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Snap Edge", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("left" to "Left", "right" to "Right").forEach { (k, label) ->
                            Surface(
                                shape = CircleShape,
                                color = if (settings.snapSide == k) PrimaryBlue else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.clickable { onUpdateSettings(settings.copy(snapSide = k)) }
                            ) {
                                Text(
                                    label,
                                    color = if (settings.snapSide == k) Color.White else MaterialTheme.colorScheme.onSurface,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
                Text(
                    text = "Default download folder: Downloads/FILE TRANSFER",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(onClick = onManageDevices, modifier = Modifier.fillMaxWidth()) {
                    Text("Manage Paired Devices")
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
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
