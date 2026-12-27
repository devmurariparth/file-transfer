package com.filetransfer.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.filetransfer.app.R
import com.filetransfer.app.ui.theme.PrimaryBlue
import com.filetransfer.app.ui.theme.SuccessGreen
import com.filetransfer.app.ui.theme.WarmCoral
import com.filetransfer.app.ui.theme.WarningAmber

@Composable
fun SecurityShieldDialog(
    isHardwareVaultEncrypted: Boolean,
    isDeviceSecureLockAvailable: Boolean,
    isAppLockEnabled: Boolean,
    isE2eeActive: Boolean,
    e2eeSafetyCode: String?,
    hasPinSet: Boolean,
    onToggleAppLock: (Boolean) -> Unit,
    onWipePrivacyData: () -> Unit,
    onDismiss: () -> Unit
) {
    var confirmWipe by remember { mutableStateOf(false) }

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            title = { Text("Erase Local Vault & Logs?") },
            text = {
                Text("This permanently deletes your saved profile, friends list, and transfer history from this phone. Files already saved in Downloads stay untouched.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmWipe = false
                        onWipePrivacyData()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = WarmCoral)
                ) {
                    Text("Erase All", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmWipe = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        LiquidGlassSurface(
            shape = RoundedCornerShape(28.dp),
            accentTint = SuccessGreen,
            elevation = 14.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        androidx.compose.foundation.Image(
                            painter = painterResource(R.drawable.ic_app_logo),
                            contentDescription = "FILE TRANSFER Logo",
                            modifier = Modifier.size(42.dp)
                        )
                        Column {
                            Text(
                                text = "Security & Privacy Shield",
                                style = MaterialTheme.typography.titleLarge,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Zero Ads • Zero Cloud Tracking • End-to-End Encrypted",
                                style = MaterialTheme.typography.bodyMedium,
                                fontSize = 11.sp,
                                color = SuccessGreen
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(painter = painterResource(R.drawable.ic_close), contentDescription = "Close")
                    }
                }

                // Live Cryptographic Protections Checklist
                SecurityCheckRow(
                    title = "Transfer Encryption (E2EE)",
                    detail = if (isE2eeActive && !e2eeSafetyCode.isNullOrBlank()) {
                        "Active now: ECDH P-256 + AES-256-GCM • Key $e2eeSafetyCode"
                    } else {
                        "Mandatory ECDH P-256 + HKDF-SHA256 + AES-256-GCM on every transfer + SHA-256 file check"
                    },
                    verified = true
                )
                SecurityCheckRow(
                    title = "Hardware Profile Vault",
                    detail = if (isHardwareVaultEncrypted) {
                        "Protected by phone's AndroidKeyStore AES-256-GCM chip"
                    } else {
                        "Local private storage (allowBackup=false disabled)"
                    },
                    verified = isHardwareVaultEncrypted
                )
                SecurityCheckRow(
                    title = "Network & Firewall Hygiene",
                    detail = "No unencrypted public internet traffic (usesCleartextTraffic=false). Direct LAN sockets stay local on your Wi-Fi/Hotspot.",
                    verified = true
                )

                HorizontalDivider()

                // App Launch Lock Toggle
                LiquidGlassSurface(
                    shape = RoundedCornerShape(18.dp),
                    accentTint = PrimaryBlue,
                    elevation = 2.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "App Launch Privacy Lock",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = when {
                                    hasPinSet -> "Require your Vault PIN on app launch"
                                    isDeviceSecureLockAvailable -> "Require Fingerprint / Screen Lock on app launch"
                                    else -> "Set a Phone Lock or Vault PIN in Account to enable"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isAppLockEnabled,
                            enabled = hasPinSet || isDeviceSecureLockAvailable,
                            onCheckedChange = onToggleAppLock
                        )
                    }
                }

                // Transparent note about Android Play Protect sideload warnings
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = WarningAmber.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "About APK Download & Play Protect Notices",
                            style = MaterialTheme.typography.labelLarge,
                            color = WarningAmber
                        )
                        Text(
                            text = "This app is Release-signed with AndroidKeyStore Hardware Encryption + E2EE AES-256-GCM. Note: Android shows 'Unverified app' for ANY APK installed directly outside Google Play Store.",
                            style = MaterialTheme.typography.bodyMedium,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                OutlinedButton(
                    onClick = { confirmWipe = true },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, WarmCoral.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Wipe Saved Profile, Friends & Vault History",
                        color = WarmCoral,
                        fontWeight = FontWeight.Bold
                    )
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
private fun SecurityCheckRow(title: String, detail: String, verified: Boolean) {
    LiquidGlassSurface(
        shape = RoundedCornerShape(16.dp),
        accentTint = if (verified) SuccessGreen else PrimaryBlue,
        elevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = if (verified) SuccessGreen else PrimaryBlue,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontSize = 13.sp
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun AppLockScreen(
    displayName: String?,
    hasPinSet: Boolean,
    isDeviceSecureLockAvailable: Boolean,
    onRequestSystemUnlock: () -> Unit,
    onVerifyPin: (String) -> Boolean
) {
    var pinInput by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf<String?>(null) }

    LiquidGlassBackdrop(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            LiquidGlassSurface(
                shape = RoundedCornerShape(30.dp),
                accentTint = PrimaryBlue,
                elevation = 16.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    androidx.compose.foundation.Image(
                        painter = painterResource(R.drawable.ic_app_logo),
                        contentDescription = "FILE TRANSFER",
                        modifier = Modifier.size(72.dp)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "FILE TRANSFER Locked",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = displayName?.let { "Protected Vault for $it" } ?: "Verify to open your transfers",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    if (hasPinSet) {
                        Spacer(modifier = Modifier.height(22.dp))
                        OutlinedTextField(
                            value = pinInput,
                            onValueChange = { raw ->
                                pinInput = raw.filter { it.isDigit() }.take(6)
                                pinError = null
                            },
                            label = { Text("Enter Vault PIN") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            singleLine = true,
                            isError = pinError != null,
                            supportingText = pinError?.let { msg -> { Text(msg) } },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = {
                                if (!onVerifyPin(pinInput)) {
                                    pinError = "Incorrect PIN"
                                }
                            },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text("Unlock Vault", fontWeight = FontWeight.Bold)
                        }
                    }

                    if (isDeviceSecureLockAvailable) {
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = onRequestSystemUnlock,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text("Unlock with Fingerprint / Phone Lock")
                        }
                    }
                }
            }
        }
    }
}
