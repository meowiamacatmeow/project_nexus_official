package com.example.nexus.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.nexus.terminal.CheckState
import com.example.nexus.terminal.ProotEnvState
import com.example.nexus.terminal.ProotEnvironmentSnapshot
import com.example.nexus.terminal.ShellBackendStatus
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NexusAmber
import com.example.ui.theme.NexusCoral
import com.example.ui.theme.NexusEmerald

@Composable
fun ProotSetupDialog(
    backendStatus: ShellBackendStatus,
    envSnapshot: ProotEnvironmentSnapshot,
    onStartDownload: () -> Unit,
    onPauseDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onVerifySha: () -> Unit,
    onUpdateSpec: (String, String) -> Unit,
    onRemoveEnvironment: () -> Unit,
    onDismiss: () -> Unit
) {
    var customUrl by remember(envSnapshot.spec.downloadUrl) { mutableStateOf(envSnapshot.spec.downloadUrl) }
    var expectedSha by remember(envSnapshot.spec.expectedSha256) { mutableStateOf(envSnapshot.spec.expectedSha256) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.background,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .testTag("proot_setup_dialog")
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Inbuilt Linux (proot) Setup", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "NOT BUNDLED: libproot.so is missing in this build",
                            style = MaterialTheme.typography.labelSmall,
                            color = NexusAmber
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "Close proot setup")
                    }
                }

                // Honest Play Policy / build limitation notice
                Card(
                    colors = CardDefaults.cardColors(containerColor = NexusAmber.copy(alpha = 0.12f)),
                    border = BorderStroke(1.dp, NexusAmber.copy(alpha = 0.5f))
                ) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                        Icon(Icons.Filled.Warning, contentDescription = null, tint = NexusAmber)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Honest status: app/src/main/jniLibs/arm64-v8a/libproot.so is not bundled in this build, and tar.gz extraction into an executable rootfs is not implemented. You can test the resumable HTTPS rootfs downloader, SHA-256 verification, and cleanup here. For live Linux commands today, use External Termux or the Kotlin Sandbox.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                // Prerequisite checks
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Environment Checks", style = MaterialTheme.typography.titleMedium)
                        backendStatus.checks.forEach { check ->
                            val (icon, tint) = when (check.state) {
                                CheckState.PASS -> Icons.Filled.CheckCircle to NexusEmerald
                                CheckState.FAIL -> Icons.Filled.ErrorOutline to NexusCoral
                                CheckState.WARN_UNVERIFIED -> Icons.Filled.Warning to NexusAmber
                                CheckState.NOT_IMPLEMENTED -> Icons.Filled.Info to NexusAmber
                            }
                            Row(verticalAlignment = Alignment.Top) {
                                Icon(icon, contentDescription = check.state.name, tint = tint)
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(check.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    Text(check.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (!check.fixHint.isNullOrBlank()) {
                                        Text(
                                            text = check.fixHint,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                            color = tint
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Rootfs download & verification card
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(envSnapshot.spec.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Estimated size: ${envSnapshot.spec.estimatedSizeMb} MB  •  Free storage: ${envSnapshot.freeStorageMb} MB  •  Min required: ${envSnapshot.spec.minFreeStorageMb} MB",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "State: ${envSnapshot.state.name} (${envSnapshot.progressPercent}%)",
                            style = MaterialTheme.typography.labelMedium,
                            color = when (envSnapshot.state) {
                                ProotEnvState.ARCHIVE_VERIFIED, ProotEnvState.EXTRACTED_READY -> NexusEmerald
                                ProotEnvState.SHA_MISMATCH, ProotEnvState.FAILED -> NexusCoral
                                ProotEnvState.DOWNLOADING, ProotEnvState.PAUSED, ProotEnvState.VERIFYING -> NexusAmber
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        if (envSnapshot.state == ProotEnvState.DOWNLOADING ||
                            envSnapshot.state == ProotEnvState.PAUSED ||
                            envSnapshot.state == ProotEnvState.VERIFYING
                        ) {
                            LinearProgressIndicator(
                                progress = { (envSnapshot.progressPercent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "${envSnapshot.downloadedBytes / 1024L} KB / ${(envSnapshot.totalBytes / 1024L).coerceAtLeast(1L)} KB",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily)
                            )
                        }
                        if (!envSnapshot.verifiedSha256.isNullOrBlank()) {
                            Text(
                                text = "SHA-256: ${envSnapshot.verifiedSha256.take(32)}...",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = if (envSnapshot.state == ProotEnvState.SHA_MISMATCH) NexusCoral else NexusEmerald
                            )
                        }
                        if (!envSnapshot.errorMessage.isNullOrBlank()) {
                            Text(
                                text = envSnapshot.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = NexusCoral
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (envSnapshot.state) {
                                ProotEnvState.DOWNLOADING -> {
                                    OutlinedButton(onClick = onPauseDownload) {
                                        Icon(Icons.Filled.Pause, contentDescription = null)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Pause")
                                    }
                                    OutlinedButton(onClick = onCancelDownload) {
                                        Text("Cancel")
                                    }
                                }
                                ProotEnvState.PAUSED -> {
                                    Button(onClick = onStartDownload) {
                                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Resume")
                                    }
                                    OutlinedButton(onClick = onCancelDownload) {
                                        Text("Cancel")
                                    }
                                }
                                ProotEnvState.ARCHIVE_VERIFIED, ProotEnvState.EXTRACTED_READY, ProotEnvState.SHA_MISMATCH -> {
                                    OutlinedButton(onClick = onVerifySha) {
                                        Icon(Icons.Filled.VerifiedUser, contentDescription = null)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Verify SHA-256")
                                    }
                                    OutlinedButton(
                                        onClick = onRemoveEnvironment,
                                        modifier = Modifier.testTag("proot_remove_env_button")
                                    ) {
                                        Icon(Icons.Filled.Delete, contentDescription = null, tint = NexusCoral)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Remove environment")
                                    }
                                }
                                else -> {
                                    Button(
                                        onClick = onStartDownload,
                                        modifier = Modifier.testTag("proot_download_rootfs_button")
                                    ) {
                                        Text("Download Rootfs")
                                    }
                                }
                            }
                        }
                    }
                }

                // Custom HTTPS rootfs URL + optional SHA-256
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Rootfs Source (HTTPS only)", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = customUrl,
                            onValueChange = { customUrl = it },
                            label = { Text("Rootfs .tar.gz URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = expectedSha,
                            onValueChange = { expectedSha = it },
                            label = { Text("Expected SHA-256 (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(onClick = { onUpdateSpec(customUrl, expectedSha) }) {
                            Text("Apply Source")
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Workspace bind mount: ${envSnapshot.sharedWorkspacePath.ifBlank { "(default shared workspace)" }} -> /workspace",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
