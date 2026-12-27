package com.example.nexus.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.nexus.ai.AiProviderLayer
import com.example.nexus.data.AiProviderType
import com.example.nexus.data.AuditLogEntity
import com.example.nexus.data.NexusSettings
import com.example.nexus.security.PendingApproval
import com.example.nexus.security.PermissionManager
import com.example.nexus.security.PermissionPolicy
import com.example.nexus.security.PermissionScope
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NexusAmber
import com.example.ui.theme.NexusCoral
import com.example.ui.theme.NexusEmerald
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SecurityScreen(
    policies: Map<PermissionScope, PermissionPolicy>,
    pendingApprovals: List<PendingApproval>,
    auditLogs: List<AuditLogEntity>,
    onSetPolicy: (PermissionScope, PermissionPolicy) -> Unit,
    onResolveApproval: (PendingApproval, Boolean) -> Unit,
    onOpenPermissionsStatus: () -> Unit = {},
    onRestoreSafetyDefaults: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 920.dp)
                .navigationBarsPadding()
        ) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, NexusCoral.copy(alpha = 0.45f))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Lock, contentDescription = null, tint = NexusCoral)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("shell_exec Permanently Locked to DENY", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "In-process architecture (no embedded HTTP server or bearer token). Cloud backup and device transfer are disabled for private data.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onOpenPermissionsStatus,
                                modifier = Modifier.testTag("security_open_permissions_button")
                            ) {
                                Text("Permissions Status")
                            }
                            OutlinedButton(
                                onClick = onRestoreSafetyDefaults,
                                modifier = Modifier.testTag("security_reset_defaults_button")
                            ) {
                                Text("Reset Defaults")
                            }
                        }
                    }
                }
            }

            if (pendingApprovals.isNotEmpty()) {
                item {
                    Text("Pending Approval Queue (${pendingApprovals.size})", style = MaterialTheme.typography.titleMedium)
                }
                items(pendingApprovals, key = { it.id }) { approval ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = NexusAmber.copy(alpha = 0.1f)),
                        border = BorderStroke(1.dp, NexusAmber.copy(alpha = 0.5f))
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("${approval.toolName} [${approval.scope.key}]", style = MaterialTheme.typography.titleMedium)
                            Text(approval.summary, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onResolveApproval(approval, true) },
                                    colors = ButtonDefaults.buttonColors(containerColor = NexusEmerald)
                                ) { Text("Approve") }
                                OutlinedButton(onClick = { onResolveApproval(approval, false) }) { Text("Reject") }
                            }
                        }
                    }
                }
            }

            item {
                Text("Scope Permission Matrix", style = MaterialTheme.typography.titleMedium)
            }

            items(PermissionScope.entries, key = { it.key }) { scope ->
                val current = policies[scope] ?: scope.defaultPolicy
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(scope.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            if (scope.locked) {
                                Text("LOCKED", style = MaterialTheme.typography.labelMedium, color = NexusCoral)
                            } else if (scope.risky) {
                                Text("RISKY • ASK/DENY", style = MaterialTheme.typography.labelSmall, color = NexusAmber)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PermissionPolicy.entries.forEach { policy ->
                                val enabled = when {
                                    scope.locked -> policy == PermissionPolicy.DENY
                                    scope.risky -> policy != PermissionPolicy.ALLOW
                                    else -> true
                                }
                                FilterChip(
                                    selected = current == policy,
                                    enabled = enabled,
                                    onClick = { onSetPolicy(scope, policy) },
                                    label = {
                                        Text(
                                            if (scope.risky && policy == PermissionPolicy.ALLOW) "ALLOW (locked)"
                                            else policy.name
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Audit Log (${auditLogs.size} shown • max ${PermissionManager.MAX_AUDIT_LOG_ENTRIES} retained)",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            items(auditLogs.take(50), key = { it.id }) { log ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = "${timeFmt.format(Date(log.timestamp))} • ${log.decision} • ${log.action} [${log.scope}]",
                            style = MaterialTheme.typography.labelMedium,
                            color = when (log.decision) {
                                "DENIED", "REJECTED", "FAILED" -> NexusCoral
                                "AWAITING_APPROVAL" -> NexusAmber
                                else -> NexusEmerald
                            }
                        )
                        Text(
                            text = log.detail,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(
    settings: NexusSettings,
    hasOpenRouterKey: Boolean,
    isOpenRouterKeyPersisted: Boolean,
    onToggleTheme: () -> Unit,
    onSwitchProvider: (AiProviderType) -> Unit,
    onToggleOnlineOffline: () -> Unit,
    onSetOpenRouterKey: (String) -> Unit,
    onSaveConfig: (String, String, String, String, String, Float, Int, Boolean) -> Unit,
    onOpenPermissionsStatus: () -> Unit = {},
    onReopenWizard: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var openRouterKeyInput by remember { mutableStateOf("") }
    var geminiModel by remember(settings.geminiModel) {
        mutableStateOf(AiProviderLayer.normalizeGeminiModel(settings.geminiModel))
    }
    var openRouterModel by remember(settings.openRouterModel) { mutableStateOf(settings.openRouterModel) }
    var llamaUrl by remember(settings.localLlamaUrl) { mutableStateOf(settings.localLlamaUrl) }
    var llamaModel by remember(settings.localLlamaModel) { mutableStateOf(settings.localLlamaModel) }
    var systemPrompt by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }
    var temperatureStr by remember(settings.temperature) { mutableStateOf(settings.temperature.toString()) }
    var maxTokensStr by remember(settings.maxTokens) { mutableStateOf(settings.maxTokens.toString()) }
    var injectMemory by remember(settings.injectMemoryContext) { mutableStateOf(settings.injectMemoryContext) }

    val cleartextWarning = remember(llamaUrl) { AiProviderLayer.isNonLoopbackCleartext(llamaUrl) }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 920.dp)
                .navigationBarsPadding()
        ) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(14.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Dark Theme", style = MaterialTheme.typography.titleMedium)
                            Text("Tactical low-glare UI for tablets and phones", style = MaterialTheme.typography.bodyMedium)
                        }
                        Switch(checked = settings.darkTheme, onCheckedChange = { onToggleTheme() })
                    }
                }
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("Setup & Permissions", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Inspect live Android permission states, per-app allowlist, and risky-action safety locks, or re-open the first-run setup wizard at any time.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onOpenPermissionsStatus,
                                modifier = Modifier.testTag("settings_permissions_status_button")
                            ) {
                                Text("Permissions Status")
                            }
                            OutlinedButton(
                                onClick = onReopenWizard,
                                modifier = Modifier.testTag("settings_reopen_wizard_button")
                            ) {
                                Text("Re-open Setup Wizard")
                            }
                        }
                    }
                }
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Active AI Provider", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Offline-first default: Local llama.cpp when a .gguf is installed, OpenRouter otherwise. Gemini is optional.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onToggleOnlineOffline,
                            modifier = Modifier.testTag("settings_online_offline_button")
                        ) {
                            Icon(
                                imageVector = if (settings.providerType.isLocal) Icons.Filled.Cloud else Icons.Filled.CloudOff,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (settings.providerType.isLocal) {
                                    "Switch to Online (${settings.lastOnlineProvider.displayName})"
                                } else {
                                    "Switch to Offline (Local llama.cpp)"
                                }
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AiProviderType.entries.forEach { provider ->
                                FilterChip(
                                    selected = settings.providerType == provider,
                                    onClick = { onSwitchProvider(provider) },
                                    label = { Text(provider.displayName) },
                                    modifier = Modifier.testTag("provider_${provider.name.lowercase()}")
                                )
                            }
                        }
                    }
                }
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("OpenRouter API Key (Encrypted)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = when {
                                hasOpenRouterKey && isOpenRouterKeyPersisted ->
                                    "Status: Saved encrypted at rest via Android Keystore (AES-256-GCM). Survives restarts; excluded from backups."
                                hasOpenRouterKey ->
                                    "Status: Loaded in RAM for this session only (Android Keystore unavailable; never stored in plaintext)."
                                else ->
                                    "Status: Not set. Required for OpenRouter; Local llama.cpp runs offline and Gemini is optional."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = openRouterKeyInput,
                            onValueChange = { openRouterKeyInput = it },
                            label = { Text("sk-or-v1-...") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                onSetOpenRouterKey(openRouterKeyInput)
                                openRouterKeyInput = ""
                            }) { Text("Save Encrypted") }
                            OutlinedButton(onClick = { onSetOpenRouterKey("") }) { Text("Clear Key") }
                        }
                    }
                }
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("Inference & Model Settings", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        Text("Gemini Model (Optional — Firebase AI Logic)", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            AiProviderLayer.SUPPORTED_GEMINI_MODELS.forEach { modelId ->
                                FilterChip(
                                    selected = geminiModel == modelId,
                                    onClick = { geminiModel = modelId },
                                    label = { Text(modelId) }
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = openRouterModel,
                            onValueChange = { openRouterModel = it },
                            label = { Text("OpenRouter Model ID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = llamaUrl,
                            onValueChange = { llamaUrl = it },
                            label = { Text("Local llama-server URL (180s read timeout)") },
                            isError = cleartextWarning,
                            supportingText = if (cleartextWarning) {
                                { Text("Android blocks cleartext HTTP to non-loopback hosts. Use https:// or 127.0.0.1.", color = NexusAmber) }
                            } else null,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = llamaModel,
                            onValueChange = { llamaModel = it },
                            label = { Text("Local GGUF Model Filename") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = systemPrompt,
                            onValueChange = { systemPrompt = it },
                            label = { Text("System Prompt") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = temperatureStr,
                                onValueChange = { temperatureStr = it },
                                label = { Text("Temp (0.0–1.5)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = maxTokensStr,
                                onValueChange = { maxTokensStr = it },
                                label = { Text("Max Tokens (128–4096)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Inject Memory Context", modifier = Modifier.weight(1f))
                            Switch(checked = injectMemory, onCheckedChange = { injectMemory = it })
                        }
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            onSaveConfig(
                                geminiModel,
                                openRouterModel,
                                llamaUrl,
                                llamaModel,
                                systemPrompt,
                                temperatureStr.toFloatOrNull() ?: 0.4f,
                                maxTokensStr.toIntOrNull() ?: 1024,
                                injectMemory
                            )
                        }) {
                            Text("Save Inference Config")
                        }
                    }
                }
            }
        }
    }
}
