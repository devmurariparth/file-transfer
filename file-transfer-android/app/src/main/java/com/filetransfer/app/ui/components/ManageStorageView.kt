package com.filetransfer.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.filetransfer.app.FileTransferViewModel
import com.filetransfer.app.R
import com.filetransfer.app.data.DeviceStorageRepository
import com.filetransfer.app.data.DeviceStorageStats
import com.filetransfer.app.data.MediaStorageBreakdown
import com.filetransfer.app.data.UserAccountProfile
import com.filetransfer.app.ui.theme.PrimaryBlue
import com.filetransfer.app.ui.theme.SecondaryEmerald
import com.filetransfer.app.ui.theme.SuccessGreen
import com.filetransfer.app.ui.theme.VioletAccent
import com.filetransfer.app.ui.theme.WarningAmber

@Composable
fun ManageStorageView(
    storageStats: DeviceStorageStats,
    mediaBreakdown: MediaStorageBreakdown,
    accountProfile: UserAccountProfile?,
    isHardwareVaultEncrypted: Boolean,
    installedAppsCount: Int,
    recentActivityCount: Int,
    onBack: () -> Unit,
    onRefreshStorage: () -> Unit,
    onRequestMediaPermission: () -> Unit,
    onCleanAppCache: () -> Unit,
    onOpenAccountDialog: () -> Unit,
    onPickPhotos: () -> Unit,
    onPickVideos: () -> Unit,
    onPickAudio: () -> Unit,
    onOpenAppsPicker: () -> Unit,
    onPickFilesAndApks: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Top Header (< Manage Storage)
        Row(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            LiquidGlassSurface(
                onClick = onBack,
                shape = androidx.compose.foundation.shape.CircleShape,
                elevation = 4.dp,
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(
                        painter = painterResource(R.drawable.ic_arrow_back),
                        contentDescription = "Back to Home",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Text(
                text = "Manage Storage",
                style = MaterialTheme.typography.titleLarge,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            LiquidGlassSurface(
                onClick = onRefreshStorage,
                shape = androidx.compose.foundation.shape.CircleShape,
                elevation = 4.dp,
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(
                        painter = painterResource(R.drawable.ic_refresh),
                        contentDescription = "Refresh device storage",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Circular Gauge Card showing real Android OS StorageStatsManager totals
            LiquidGlassSurface(
                shape = RoundedCornerShape(26.dp),
                accentTint = PrimaryBlue,
                elevation = 10.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 22.dp, horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    StorageGaugeRing(
                        percent = storageStats.usedPercent,
                        size = 154.dp,
                        strokeWidth = 18.dp,
                        labelSize = 26.sp
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "Used Space",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = DeviceStorageRepository.formatDeviceStorageBytes(storageStats.usedBytes),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "Free Available",
                                style = MaterialTheme.typography.labelMedium,
                                color = SecondaryEmerald
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = DeviceStorageRepository.formatDeviceStorageBytes(storageStats.freeBytes),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = SecondaryEmerald
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "Total Phone",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = DeviceStorageRepository.formatDeviceStorageBytes(storageStats.totalBytes),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }

                    Button(
                        onClick = onCleanAppCache,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryBlue,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = if (mediaBreakdown.appCacheBytes > 0L) {
                                "Clean App Cache (${FileTransferViewModel.formatBytes(mediaBreakdown.appCacheBytes)})"
                            } else {
                                "App Cache Clean (0 B)"
                            },
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }
            }

            // Account Security & Safe Vault Card
            LiquidGlassSurface(
                onClick = onOpenAccountDialog,
                shape = RoundedCornerShape(24.dp),
                accentTint = if (isHardwareVaultEncrypted) SuccessGreen else PrimaryBlue,
                elevation = 6.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isHardwareVaultEncrypted) SuccessGreen else PrimaryBlue,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(R.drawable.ic_lock),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (accountProfile != null) {
                                "${accountProfile.displayName} • ${accountProfile.provider.displayLabel}"
                            } else {
                                "Encrypted Device Vault & Sign In"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (isHardwareVaultEncrypted) {
                                "AndroidKeyStore AES-256 Encrypted • $recentActivityCount record(s)"
                            } else {
                                "Choose your Google device account & encrypted local vault"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (accountProfile != null) "Manage Account & Backup JSON" else "Open Account & Security",
                            style = MaterialTheme.typography.labelMedium,
                            color = PrimaryBlue,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (!mediaBreakdown.hasMediaPermission) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = PrimaryBlue.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Allow Media Access to Count Real Photos, Videos & Music",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Android hides gallery file counts until you grant permission. Total & free GB above are live from OS.",
                            style = MaterialTheme.typography.bodyMedium,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = onRequestMediaPermission,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Allow Media Scan")
                        }
                    }
                }
            }

            // "File Type" Real Category Rows
            Text(
                text = "File Type",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth()
            )

            FileTypeActionRow(
                iconRes = R.drawable.ic_image,
                title = "Photos",
                subtitle = if (mediaBreakdown.hasMediaPermission) {
                    "${mediaBreakdown.photos.count} files • ${DeviceStorageRepository.formatDeviceStorageBytes(mediaBreakdown.photos.totalBytes)}"
                } else {
                    "Tap to pick photos from gallery"
                },
                accent = SecondaryEmerald,
                onClick = onPickPhotos
            )
            FileTypeActionRow(
                iconRes = R.drawable.ic_videocam,
                title = "Videos",
                subtitle = if (mediaBreakdown.hasMediaPermission) {
                    "${mediaBreakdown.videos.count} files • ${DeviceStorageRepository.formatDeviceStorageBytes(mediaBreakdown.videos.totalBytes)}"
                } else {
                    "Tap to pick HD & multi-GB videos"
                },
                accent = WarningAmber,
                onClick = onPickVideos
            )
            FileTypeActionRow(
                iconRes = R.drawable.ic_music,
                title = "Music & Audio",
                subtitle = if (mediaBreakdown.hasMediaPermission) {
                    "${mediaBreakdown.audio.count} files • ${DeviceStorageRepository.formatDeviceStorageBytes(mediaBreakdown.audio.totalBytes)}"
                } else {
                    "Tap to pick MP3 & audio files"
                },
                accent = Color(0xFFEC4899),
                onClick = onPickAudio
            )
            FileTypeActionRow(
                iconRes = R.drawable.ic_apps,
                title = "Installed Apps",
                subtitle = if (installedAppsCount > 0) {
                    "$installedAppsCount installed apps ready to send as APK"
                } else {
                    "Browse & share installed app APKs"
                },
                accent = VioletAccent,
                onClick = onOpenAppsPicker
            )
            FileTypeActionRow(
                iconRes = R.drawable.ic_folder_open,
                title = "Downloads & Documents",
                subtitle = if (mediaBreakdown.hasMediaPermission && mediaBreakdown.docs.count > 0) {
                    "${mediaBreakdown.docs.count} files • ${DeviceStorageRepository.formatDeviceStorageBytes(mediaBreakdown.docs.totalBytes)}"
                } else {
                    "Documents, ZIP archives, installers & any file"
                },
                accent = PrimaryBlue,
                onClick = onPickFilesAndApks
            )
        }
    }
}

@Composable
private fun FileTypeActionRow(
    iconRes: Int,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit
) {
    LiquidGlassSurface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        accentTint = accent,
        elevation = 4.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = accent.copy(alpha = 0.14f),
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = title,
                        tint = accent,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = PrimaryBlue.copy(alpha = 0.10f)
            ) {
                Text(
                    text = "Send",
                    style = MaterialTheme.typography.labelMedium,
                    color = PrimaryBlue,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}
