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
    var emailError by remember { mutableStateOf<String?>(null) }
    var pinError by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        OpaqueModalContainer {
            // Fixed Non-Scrolling Header (Close button always reachable)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (currentProfile == null && pendingGoogleEmail == null) {
                            "Sign In & Avatar"
                        } else {
                            "Profile & Backup"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Sign-in is optional — you can share files without an account.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = "Close",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Scrollable Body
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (pendingGoogleEmail != null) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SuccessGreen.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Google Account Linked", fontWeight = FontWeight.Bold, color = SuccessGreen, fontSize = 13.sp)
                            Text(
                                text = "$pendingGoogleEmail — enter your name below and tap Save.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                } else if (currentProfile != null) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            AnimatedAvatarLogo(avatar = pickedAvatar, size = 44.dp, animateRing = false)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = currentProfile.displayName,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${currentProfile.provider.displayLabel} • ${currentProfile.email}",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "$savedActivityCount saved transfer record(s)",
                                    fontSize = 11.sp,
                                    color = SuccessGreen
                                )
                            }
                        }
                    }
                }

                // Google Sign-In button (solid readable card)
                Surface(
                    onClick = onRequestSystemGoogleSignIn,
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFEA4335),
                            modifier = Modifier.size(30.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("G", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (pendingGoogleEmail != null || currentProfile?.provider == AuthProvider.GOOGLE) {
                                    "Switch Google Account"
                                } else {
                                    "Continue with Google"
                                },
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            )
                            Text(
                                text = "Choose a Google account stored on this device",
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (deviceGoogleAccounts.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Accounts on this device",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        deviceGoogleAccounts.forEach { email ->
                            Surface(
                                onClick = { onSelectDeviceGoogleEmail(email) },
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = email,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "Use",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }

                // Balanced 2x2 Avatar Grid
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Choose Avatar",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    val pairs = AvatarChoice.entries.chunked(2)
                    pairs.forEachIndexed { rowIdx, rowChoices ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowChoices.forEachIndexed { colIdx, choice ->
                                val globalIdx = rowIdx * 2 + colIdx
                                val isSelected = pickedAvatar == choice
                                val label = if (choice.isBoy) "Boy ${globalIdx + 1}" else "Girl ${globalIdx - 1}"
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                    border = BorderStroke(
                                        width = if (isSelected) 1.5.dp else 1.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            pickedAvatar = choice
                                            onUpdateAvatarOnly(choice)
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        AnimatedAvatarLogo(avatar = choice, size = 40.dp, animateRing = false)
                                        Text(
                                            text = label,
                                            fontSize = 13.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                                            else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Inputs with clear validation
                OutlinedTextField(
                    value = displayName,
                    onValueChange = {
                        displayName = it
                        nameError = null
                    },
                    label = { Text("Display Name") },
                    placeholder = { Text("Shown to nearby devices") },
                    singleLine = true,
                    isError = nameError != null,
                    supportingText = nameError?.let { msg -> { Text(msg) } },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = emailInput,
                    onValueChange = {
                        emailInput = it
                        emailError = null
                    },
                    label = { Text("Email (Optional)") },
                    placeholder = { Text("name@example.com") },
                    singleLine = true,
                    enabled = pendingGoogleEmail == null,
                    isError = emailError != null,
                    supportingText = emailError?.let { msg -> { Text(msg) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { raw ->
                        pinInput = raw.filter { it.isDigit() }.take(6)
                        pinError = null
                    },
                    label = {
                        Text(
                            if (!currentProfile?.pinVerifier.isNullOrBlank()) {
                                "Change App PIN (Optional, 4-6 digits)"
                            } else {
                                "App PIN (Optional, 4-6 digits)"
                            }
                        )
                    },
                    placeholder = { Text("Leave blank if not needed") },
                    singleLine = true,
                    isError = pinError != null,
                    supportingText = pinError?.let { msg -> { Text(msg) } },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = {
                        val trimmedName = displayName.trim()
                        val trimmedEmail = emailInput.trim()
                        var valid = true
                        if (trimmedName.isEmpty()) {
                            nameError = "Enter a display name."
                            valid = false
                        }
                        if (trimmedEmail.isNotEmpty() && !trimmedEmail.contains('@')) {
                            emailError = "Enter a valid email address or leave blank."
                            valid = false
                        }
                        if (pinInput.isNotEmpty() && pinInput.length < 4) {
                            pinError = "PIN must be 4 to 6 digits."
                            valid = false
                        }
                        if (valid) {
                            onCompleteAccountLogin(trimmedName, trimmedEmail, pickedAvatar, pinInput)
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text(
                        text = if (currentProfile == null) "Save Profile" else "Save Changes",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Backup & Restore info
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Backup & Restore",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = buildString {
                            if (isHardwareVaultEncrypted) {
                                append("Local profile is encrypted using AndroidKeyStore. ")
                            } else {
                                append("Local profile is saved in private app storage. ")
                            }
                            if (isDeviceLockProtected) {
                                append("Export requests your device lock when available.")
                            } else {
                                append("Export saves a JSON backup file to move settings across devices.")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onExportVaultBackup,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Export Backup", fontSize = 12.5.sp, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onRestoreVaultBackup,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Restore", fontSize = 12.5.sp, maxLines = 1)
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Fixed Bottom Actions Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (currentProfile != null) {
                    TextButton(onClick = onSignOut) {
                        Text("Sign Out", color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    Spacer(modifier = Modifier.width(8.dp))
                }
                TextButton(onClick = onDismiss) {
                    Text("Close")
                }
            }
        }
    }
}
