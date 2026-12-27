package com.filetransfer.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.filetransfer.app.R
import com.filetransfer.app.data.QrCodeHelper
import com.filetransfer.app.ui.theme.PrimaryBlue
import com.filetransfer.app.ui.theme.SecondaryEmerald
import com.filetransfer.app.ui.theme.SuccessGreen
import com.filetransfer.app.ui.theme.VioletAccent

@Composable
fun ServerlessP2pDialog(
    stage: String?,
    seedCode: String?,
    shareText: String?,
    token: String?,
    errorMessage: String?,
    onCreateOffer: () -> Unit,
    onShareSignalText: () -> Unit,
    onSubmitSignalText: (String) -> Boolean,
    onSwitchToCloudRelay: () -> Unit = {},
    onCancelSession: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var pasteInput by remember(stage) { mutableStateOf("") }
    var showQr by remember(stage) { mutableStateOf(false) }

    fun readClipboardText(): String {
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip
            if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            } else {
                ""
            }
        } catch (_: Throwable) {
            ""
        }
    }

    fun copyToClipboard(label: String, text: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText(label, text))
            Toast.makeText(context, "Copied! Paste on WhatsApp to your peer.", Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {}
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_web),
                    contentDescription = null,
                    tint = VioletAccent,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = "Zero-Server 500+ km P2P",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Direct WebRTC • No Server URL Required",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!errorMessage.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Button(
                                onClick = onSwitchToCloudRelay,
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_web),
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Use 6-Digit Cloud Relay (Works on All SIMs)",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                LiquidGlassSurface(
                    shape = RoundedCornerShape(14.dp),
                    accentTint = PrimaryBlue,
                    elevation = 2.dp,
                    onClick = onSwitchToCloudRelay,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_web),
                            contentDescription = null,
                            tint = PrimaryBlue,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Need 100% Reliability on Jio / Airtel / Vi?",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryBlue
                            )
                            Text(
                                text = "Tap here for 6-Digit Cloudflare Relay (auto-bypasses carrier firewalls).",
                                style = MaterialTheme.typography.bodySmall,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                when (stage) {
                    "gathering_offer", "gathering_answer", "connecting_answer" -> {
                        LiquidGlassSurface(
                            shape = RoundedCornerShape(16.dp),
                            accentTint = VioletAccent,
                            elevation = 4.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = VioletAccent,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(28.dp)
                                )
                                Column {
                                    Text(
                                        text = when (stage) {
                                            "gathering_offer" -> "Creating encrypted P2P Offer..."
                                            "gathering_answer" -> "Creating Reply Answer..."
                                            else -> "Connecting peer-to-peer across network..."
                                        },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "Discovering public STUN routes (takes ~2–4 seconds)...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    "offer_ready" -> {
                        LiquidGlassSurface(
                            shape = RoundedCornerShape(16.dp),
                            accentTint = PrimaryBlue,
                            elevation = 4.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Step 1: Send Invite to Friend on WhatsApp",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = PrimaryBlue,
                                    fontWeight = FontWeight.Bold
                                )
                                if (!seedCode.isNullOrBlank()) {
                                    Text(
                                        text = "Security Key Seed: ${seedCode.chunked(3).joinToString(" ")}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = onShareSignalText,
                                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_send_plane),
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("WhatsApp Share", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            copyToClipboard("FILE TRANSFER P2P Offer", shareText ?: token.orEmpty())
                                        }
                                    ) {
                                        Text("Copy")
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(onClick = { showQr = !showQr }) {
                                        Text(if (showQr) "Hide QR Code" else "Show QR Code")
                                    }
                                }
                                val qrBmp = remember(showQr, token) {
                                    if (showQr && !token.isNullOrBlank()) QrCodeHelper.generateQrBitmap(token, 460) else null
                                }
                                if (qrBmp != null) {
                                    Image(
                                        bitmap = qrBmp,
                                        contentDescription = "Serverless P2P Offer QR",
                                        modifier = Modifier
                                            .size(210.dp)
                                            .align(Alignment.CenterHorizontally)
                                    )
                                }
                            }
                        }

                        HorizontalDivider()

                        Text(
                            text = "Step 2: Paste Friend's WhatsApp Reply Answer",
                            style = MaterialTheme.typography.labelLarge,
                            color = SuccessGreen,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "તમારો મિત્ર WhatsApp પર Reply Answer મોકલે ત્યારે Copy કરીને અહીં Paste કરો (અથવા સીધી Reply લિંક પર ટૅપ કરો):",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = pasteInput,
                            onValueChange = { pasteInput = it },
                            label = { Text("Paste Reply Answer (FT_RTC_1:...)") },
                            placeholder = { Text("Paste WhatsApp reply message here") },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    val clip = readClipboardText()
                                    if (clip.isNotBlank()) {
                                        pasteInput = clip
                                        onSubmitSignalText(clip)
                                    } else {
                                        Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = SecondaryEmerald),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Paste & Connect", color = Color.White, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { onSubmitSignalText(pasteInput) },
                                enabled = pasteInput.isNotBlank()
                            ) {
                                Text("Connect")
                            }
                        }
                    }

                    "answer_ready" -> {
                        LiquidGlassSurface(
                            shape = RoundedCornerShape(16.dp),
                            accentTint = SuccessGreen,
                            elevation = 4.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Step 2: Send This Answer Back to Sender",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = SuccessGreen,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "આ Reply મેસેજ WhatsApp પર Sender ને પાછો મોકલો. Sender તે Paste/Tap કરશે એટલે તરત જ સીધું Encrypted કનેક્શન શરૂ થઈ જશે!",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = onShareSignalText,
                                        colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_send_plane),
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Send Reply on WhatsApp", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            copyToClipboard("FILE TRANSFER P2P Answer", shareText ?: token.orEmpty())
                                        }
                                    ) {
                                        Text("Copy")
                                    }
                                }
                                TextButton(
                                    onClick = { showQr = !showQr },
                                    modifier = Modifier.align(Alignment.End)
                                ) {
                                    Text(if (showQr) "Hide QR Code" else "Show Reply QR")
                                }
                                val qrBmp = remember(showQr, token) {
                                    if (showQr && !token.isNullOrBlank()) QrCodeHelper.generateQrBitmap(token, 460) else null
                                }
                                if (qrBmp != null) {
                                    Image(
                                        bitmap = qrBmp,
                                        contentDescription = "Serverless P2P Answer QR",
                                        modifier = Modifier
                                            .size(210.dp)
                                            .align(Alignment.CenterHorizontally)
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "To Receive (Receiver Phone):",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = SecondaryEmerald,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Sender એ WhatsApp પર મોકલેલી લિંક/મેસેજ Copy કરીને નીચે Paste કરો:",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        OutlinedTextField(
                            value = pasteInput,
                            onValueChange = { pasteInput = it },
                            label = { Text("Paste WhatsApp Offer Message or Link") },
                            placeholder = { Text("FT_RTC_1:... or filetransfer://pair?rtc=...") },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    val clip = readClipboardText()
                                    if (clip.isNotBlank()) {
                                        pasteInput = clip
                                        onSubmitSignalText(clip)
                                    } else {
                                        Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = SecondaryEmerald),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Paste Clipboard & Create Reply", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = { onSubmitSignalText(pasteInput) },
                                enabled = pasteInput.isNotBlank()
                            ) {
                                Text("Go")
                            }
                        }

                        HorizontalDivider()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Or want to Send files?",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(onClick = onCreateOffer) {
                                Text("Create P2P Offer Link", color = PrimaryBlue, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Minimize")
            }
        },
        dismissButton = {
            if (stage != null) {
                TextButton(onClick = onCancelSession) {
                    Text("End Session", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    )
}
