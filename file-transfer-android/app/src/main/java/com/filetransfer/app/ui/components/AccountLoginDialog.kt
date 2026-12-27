package com.filetransfer.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.filetransfer.app.R
import com.filetransfer.app.data.AuthProvider
import com.filetransfer.app.data.AvatarChoice
import com.filetransfer.app.data.UserAccountProfile
import com.filetransfer.app.ui.theme.PrimaryBlue
import com.filetransfer.app.ui.theme.SuccessGreen

@Composable
fun AccountLoginDialog(
    currentProfile: UserAccountProfile?,
    selectedAvatar: AvatarChoice,
    pendingGoogleEmail: String?,
    pendingGoogleSuggestedName: String?,
    deviceGoogleAccounts: List<String> = emptyList(),
    onSelectDeviceGoogleEmail: (String) -> Unit = {},
    isHardwareVaultEncrypted: Boolean,
    isDeviceLockProtected: Boolean,
    savedActivityCount: Int,
    onDismiss: () -> Unit,
    onRequestSystemGoogleSignIn: () -> Unit,
    onCompleteAccountLogin: (displayName: String, email: String, avatar: AvatarChoice, pin: String) -> Unit,
    onUpdateAvatarOnly: (AvatarChoice) -> Unit,
    onExportVaultBackup: () -> Unit,
    onRestoreVaultBackup: () -> Unit,
    onSignOut: () -> Unit
) {
    var pickedAvatar by remember(currentProfile, selectedAvatar) {
        mutableStateOf(currentProfile?.avatar ?: selectedAvatar)
    }
    var displayName by remember(pendingGoogleSuggestedName, currentProfile) {
        mutableStateOf(pendingGoogleSuggestedName ?: currentProfile?.displayName.orEmpty())
    }
    var emailInput by remember(pendingGoogleEmail, currentProfile) {
        mutableStateOf(
            pendingGoogleEmail
                ?: currentProfile?.email?.takeUnless { it.startsWith("Hardware Keystore") || it.startsWith("Protected on") }
                ?: ""
        )
    }
    var pinInput by remember { mutableStateOf("") }
    var nameError by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        LiquidGlassSurface(
            shape = RoundedCornerShape(28.dp),
            accentTint = PrimaryBlue,
            elevation = 14.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 18.dp)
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (currentProfile == null && pendingGoogleEmail == null) {
                                "Sign In & Customize Avatar"
                            } else {
                                "Your Profile & Vault"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (isHardwareVaultEncrypted) {
                                "Protected by AndroidKeyStore AES-256-GCM"
                            } else {
                                "Set your name & Boy / Girl animated logo"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(painter = painterResource(R.drawable.ic_close), contentDescription = "Close")
                    }
                }

                // Live Preview Banner showing logged-in / pending Google account cleanly
                if (pendingGoogleEmail != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = SuccessGreen.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                tint = SuccessGreen,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Google Account Linked!",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = SuccessGreen
                                )
                                Text(
                                    text = "$pendingGoogleEmail — Customize your Name & Animated Logo below, then tap Save.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                } else if (currentProfile != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = SuccessGreen.copy(alpha = 0.10f),
                        border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            AnimatedAvatarLogo(
                                avatar = pickedAvatar,
                                size = 46.dp,
                                animateRing = true
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = currentProfile.displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontSize = 15.sp
                                )
                                Text(
                                    text = "${currentProfile.provider.displayLabel} • ${currentProfile.email}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "$savedActivityCount saved activity log(s)",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontSize = 11.sp,
                                    color = SuccessGreen
                                )
                            }
                        }
                    }
                }

                // Step 1: Quick Google System Account Picker
                LiquidGlassSurface(
                    onClick = onRequestSystemGoogleSignIn,
                    shape = RoundedCornerShape(16.dp),
                    accentTint = Color(0xFFEA4335),
                    elevation = 3.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFEA4335),
                            modifier = Modifier.size(32.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "G",
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 15.sp
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (pendingGoogleEmail != null || currentProfile?.provider == AuthProvider.GOOGLE) {
                                    "Switch Google Account"
                                } else {
                                    "Continue with Google Account"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontSize = 14.sp
                            )
                            Text(
                                text = "1-tap sign in using the Google account on your phone",
                                style = MaterialTheme.typography.bodyMedium,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (deviceGoogleAccounts.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Tap an account on this phone to sign in:",
                            style = MaterialTheme.typography.labelMedium,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        deviceGoogleAccounts.forEach { email ->
                            Surface(
                                onClick = { onSelectDeviceGoogleEmail(email) },
                                shape = RoundedCornerShape(12.dp),
                                color = PrimaryBlue.copy(alpha = 0.08f),
                                border = BorderStroke(1.dp, PrimaryBlue.copy(alpha = 0.25f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = email,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "Sign in ->",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontSize = 11.sp,
                                        color = PrimaryBlue,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                // Step 2: Animated Boy & Girl Logo Selector (Zero hardcoded names!)
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Select Your Animated Avatar Logo",
                            style = MaterialTheme.typography.labelLarge,
                            fontSize = 13.sp
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AvatarChoice.entries.forEachIndexed { index, choice ->
                                val isSelected = pickedAvatar == choice
                                val styleTag = if (choice.isBoy) {
                                    "Boy ${index + 1}"
                                } else {
                                    "Girl ${index - 1}"
                                }
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(
                                            if (isSelected) PrimaryBlue.copy(alpha = 0.16f)
                                            else Color.Transparent
                                        )
                                        .clickable {
                                            pickedAvatar = choice
                                            onUpdateAvatarOnly(choice)
                                        }
                                        .padding(vertical = 8.dp, horizontal = 4.dp)
                                ) {
                                    AnimatedAvatarLogo(
                                        avatar = choice,
                                        size = 54.dp,
                                        animateRing = isSelected
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = styleTag,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontSize = 11.sp,
                                        color = if (isSelected) PrimaryBlue else MaterialTheme.colorScheme.onSurface,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }

                // Step 3: Enter Custom Name, Optional Email, Optional Security PIN
                OutlinedTextField(
                    value = displayName,
                    onValueChange = {
                        displayName = it
                        nameError = null
                    },
                    label = { Text("Your Name (Shown Inside Animation & to Peers)") },
                    placeholder = { Text("Enter your name") },
                    singleLine = true,
                    isError = nameError != null,
                    supportingText = nameError?.let { msg -> { Text(msg) } },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = emailInput,
                    onValueChange = { emailInput = it },
                    label = { Text("Email Address (Optional)") },
                    placeholder = { Text("you@gmail.com") },
                    singleLine = true,
                    enabled = pendingGoogleEmail == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { raw -> pinInput = raw.filter { it.isDigit() }.take(6) },
                    label = {
                        Text(
                            if (!currentProfile?.pinVerifier.isNullOrBlank()) {
                                "Change Security PIN (Optional, 4-6 digits)"
                            } else {
                                "Set Security PIN (Optional, 4-6 digits)"
                            }
                        )
                    },
                    placeholder = { Text("Leave blank if not needed") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = {
                        if (displayName.trim().isEmpty()) {
                            nameError = "Please enter your name first"
                        } else {
                            onCompleteAccountLogin(displayName, emailInput, pickedAvatar, pinInput)
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Text(
                        text = if (currentProfile == null) "Complete Sign In & Save Avatar" else "Update Name & Animated Logo",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                HorizontalDivider()

                // Encrypted Backup Export / Restore
                Text(
                    text = if (isDeviceLockProtected) {
                        "Encrypted Vault Backup (PIN / Fingerprint Protected)"
                    } else {
                        "Encrypted Vault Backup (JSON)"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onExportVaultBackup,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Export Backup", fontSize = 12.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onRestoreVaultBackup,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Restore Backup", fontSize = 12.sp, maxLines = 1)
                    }
                }

                Text(
                    text = "Tip: Apple Sign-In works natively inside the iOS (iPhone) app; backup JSON transfers your profile between phones.",
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (currentProfile != null) {
                        TextButton(onClick = onSignOut) {
                            Text("Sign Out", color = MaterialTheme.colorScheme.error)
                        }
                    } else {
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Close")
                    }
                }
            }
        }
    }
}
