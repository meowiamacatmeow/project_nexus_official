package com.example.nexus.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.example.nexus.data.ChatMessageEntity
import com.example.nexus.data.ConversationEntity
import com.example.nexus.data.NexusSettings
import com.example.nexus.device.DeviceHardwareSnapshot
import com.example.nexus.models.EvaluatedModel
import com.example.nexus.models.ModelFit
import com.example.nexus.security.PendingApproval
import com.example.nexus.ui.ChatUiState
import com.example.nexus.ui.NexusSection
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NexusAmber
import com.example.ui.theme.NexusCoral
import com.example.ui.theme.NexusEmerald

@Composable
fun DashboardScreen(
    settings: NexusSettings,
    snapshot: DeviceHardwareSnapshot?,
    models: List<EvaluatedModel>,
    pendingApprovals: List<PendingApproval>,
    memoryCount: Int,
    workspaceCount: Int,
    onNavigate: (NexusSection) -> Unit,
    onRefreshScan: () -> Unit,
    onResolveApproval: (PendingApproval, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val recommendedModel = models.firstOrNull { it.isRecommended }
    val primaryColor = MaterialTheme.colorScheme.primary

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 920.dp)
                .navigationBarsPadding()
        ) {
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Canvas(modifier = Modifier.matchParentSize()) {
                            val step = 32.dp.toPx()
                            var x = 0f
                            while (x < size.width) {
                                drawLine(
                                    color = primaryColor.copy(alpha = 0.06f),
                                    start = Offset(x, 0f),
                                    end = Offset(x, size.height),
                                    strokeWidth = 1f
                                )
                                x += step
                            }
                            var y = 0f
                            while (y < size.height) {
                                drawLine(
                                    color = primaryColor.copy(alpha = 0.06f),
                                    start = Offset(0f, y),
                                    end = Offset(size.width, y),
                                    strokeWidth = 1f
                                )
                                y += step
                            }
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(primaryColor.copy(alpha = 0.14f), primaryColor.copy(alpha = 0f)),
                                    center = Offset(size.width * 0.85f, size.height * 0.25f),
                                    radius = size.width * 0.55f
                                )
                            )
                        }

                        Column(modifier = Modifier.padding(18.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "NEXUS COMMAND CORE",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = snapshot?.deviceName ?: "Scanning Hardware...",
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = if (snapshot != null) {
                                            "${snapshot.androidVersion} • ${snapshot.tierLabel}"
                                        } else "Probing hardware...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = onRefreshScan,
                                    modifier = Modifier.testTag("dashboard_rescan_button")
                                ) {
                                    Icon(Icons.Filled.Refresh, contentDescription = "Rescan hardware")
                                }
                            }

                            if (snapshot != null) {
                                Spacer(Modifier.height(14.dp))
                                val ramUsed = (snapshot.totalRamMb - snapshot.availableRamMb).coerceAtLeast(0L)
                                val ramFraction = if (snapshot.totalRamMb > 0) ramUsed.toFloat() / snapshot.totalRamMb else 0f
                                Text(
                                    text = "RAM: ${snapshot.availableRamMb} MB free / ${snapshot.totalRamMb} MB total (${snapshot.cpuCores} cores, ${snapshot.abi})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.height(4.dp))
                                LinearProgressIndicator(
                                    progress = { ramFraction.coerceIn(0f, 1f) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(7.dp),
                                    color = if (snapshot.totalRamMb <= 2200L) NexusAmber else MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "Storage: ${snapshot.freeStorageMb} MB free / ${snapshot.totalStorageMb} MB total",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            if (pendingApprovals.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = NexusCoral.copy(alpha = 0.12f)
                        ),
                        border = BorderStroke(1.dp, NexusCoral.copy(alpha = 0.45f))
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Warning, contentDescription = null, tint = NexusCoral)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "${pendingApprovals.size} Pending Consequential Approval(s)",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            val first = pendingApprovals.first()
                            Text(
                                text = "${first.toolName} [${first.scope.key}]: ${first.summary}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onResolveApproval(first, true) },
                                    colors = ButtonDefaults.buttonColors(containerColor = NexusEmerald)
                                ) {
                                    Text("Approve")
                                }
                                OutlinedButton(onClick = { onResolveApproval(first, false) }) {
                                    Text("Reject")
                                }
                            }
                        }
                    }
                }
            }

            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MetricTile(
                        title = "Workspace Files",
                        value = workspaceCount.toString(),
                        subtitle = "Sandboxed",
                        onClick = { onNavigate(NexusSection.WORKSPACE) },
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        title = "Memory Nodes",
                        value = memoryCount.toString(),
                        subtitle = "6 Categories",
                        onClick = { onNavigate(NexusSection.MEMORY) },
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        title = "Active Mode",
                        value = if (settings.providerType.isLocal) "LOCAL" else "CLOUD",
                        subtitle = settings.providerType.displayName.substringBefore(' '),
                        onClick = { onNavigate(NexusSection.SETTINGS) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (recommendedModel != null) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "RECOMMENDED LOCAL MODEL FOR THIS HARDWARE",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = recommendedModel.spec.name,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "${recommendedModel.fit.label} — ${recommendedModel.fitReason}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (recommendedModel.fit == ModelFit.SMOOTH) NexusEmerald else NexusAmber
                            )
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(onClick = { onNavigate(NexusSection.MODELS) }) {
                                Icon(Icons.Filled.Memory, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Open Model Manager")
                            }
                        }
                    }
                }
            }

            if (snapshot != null && snapshot.runtimes.isNotEmpty()) {
                item {
                    val detectedCount = snapshot.runtimes.count { it.installed }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "LOCAL RUNTIMES ($detectedCount / ${snapshot.runtimes.size} DETECTED)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(6.dp))
                            snapshot.runtimes.forEach { rt ->
                                Text(
                                    text = "${if (rt.installed) "[OK]" else "[--]"} ${rt.name}: ${rt.detail}",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = if (rt.installed) NexusEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Quick Launch",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AssistChip(
                        onClick = { onNavigate(NexusSection.CHAT) },
                        label = { Text("Start AI Chat") },
                        leadingIcon = { Icon(Icons.Filled.Chat, contentDescription = null) }
                    )
                    AssistChip(
                        onClick = { onNavigate(NexusSection.TASKS) },
                        label = { Text("Run Agent Task") },
                        leadingIcon = { Icon(Icons.Filled.SmartToy, contentDescription = null) }
                    )
                    AssistChip(
                        onClick = { onNavigate(NexusSection.TERMINAL) },
                        label = { Text("Terminal") },
                        leadingIcon = { Icon(Icons.Filled.Terminal, contentDescription = null) }
                    )
                    AssistChip(
                        onClick = { onNavigate(NexusSection.TOOLS) },
                        label = { Text("Inspect Tools") },
                        leadingIcon = { Icon(Icons.Filled.Build, contentDescription = null) }
                    )
                    AssistChip(
                        onClick = { onNavigate(NexusSection.SECURITY) },
                        label = { Text("Audit & Policies") },
                        leadingIcon = { Icon(Icons.Filled.Security, contentDescription = null) }
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricTile(
    title: String,
    value: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            Text(value, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun ChatScreen(
    conversations: List<ConversationEntity>,
    activeConversationId: Long?,
    messages: List<ChatMessageEntity>,
    chatUiState: ChatUiState,
    injectMemoryContext: Boolean,
    onNewConversation: () -> Unit,
    onSelectConversation: (Long) -> Unit,
    onSendMessage: (String, Boolean) -> Unit,
    onStopStreaming: () -> Unit,
    onCopiedMessage: (String) -> Unit,
    needsAiSetup: Boolean = false,
    onOpenAiSetupStep: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(messages.size, chatUiState) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AssistChip(
                onClick = onNewConversation,
                label = { Text("New Chat") },
                leadingIcon = { Icon(Icons.Filled.Add, contentDescription = "Start new conversation") }
            )
            conversations.take(8).forEach { conv ->
                FilterChip(
                    selected = conv.id == activeConversationId,
                    onClick = { onSelectConversation(conv.id) },
                    label = { Text(conv.title.take(22)) }
                )
            }
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            if (needsAiSetup) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = NexusAmber.copy(alpha = 0.12f)),
                        border = BorderStroke(1.dp, NexusAmber.copy(alpha = 0.5f))
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(12.dp)
                        ) {
                            Text(
                                text = "OpenRouter is selected, but no encrypted API key is saved yet. Configure a key or switch to Offline / Gemini.",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = onOpenAiSetupStep,
                                modifier = Modifier.testTag("chat_ai_setup_link")
                            ) {
                                Text("Setup")
                            }
                        }
                    }
                }
            }
            if (messages.isEmpty() && chatUiState is ChatUiState.Idle) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("NEXUS Conversational Stream", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (injectMemoryContext) {
                                    "Memory context injection is ON. Relevant long-term memories are automatically retrieved for each turn."
                                } else {
                                    "Memory context injection is OFF. Pure stateless/history chat."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            items(messages, key = { it.id }) { msg ->
                val isUser = msg.role == "user"
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isUser) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = BorderStroke(
                            1.dp,
                            if (isUser) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                            else MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier.fillMaxWidth(0.92f)
                    ) {
                        Column(modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 6.dp, bottom = 12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = if (isUser) "YOU" else "NEXUS",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!isUser) {
                                    IconButton(
                                        onClick = {
                                            clipboard.setText(AnnotatedString(msg.content))
                                            onCopiedMessage("Response copied to clipboard.")
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.ContentCopy,
                                            contentDescription = "Copy response",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = msg.content,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(end = 6.dp)
                            )
                        }
                    }
                }
            }

            when (chatUiState) {
                is ChatUiState.Loading -> {
                    item {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(chatUiState.statusNote, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                is ChatUiState.Streaming -> {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth(0.92f)
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = if (chatUiState.modelLabel.isNotBlank()) {
                                        "NEXUS (STREAMING • ${chatUiState.modelLabel})"
                                    } else "NEXUS (STREAMING)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = chatUiState.partialText,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                            }
                        }
                    }
                }
                is ChatUiState.Error -> {
                    item {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = NexusCoral.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, NexusCoral.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = chatUiState.message,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = NexusCoral
                                )
                                if (chatUiState.retryPrompt != null) {
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedButton(onClick = { onSendMessage(chatUiState.retryPrompt, true) }) {
                                        Icon(Icons.Filled.Refresh, contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text("Retry")
                                    }
                                }
                            }
                        }
                    }
                }
                ChatUiState.Idle -> Unit
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("Ask NEXUS...") },
                    maxLines = 4,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_input")
                )
                if (chatUiState is ChatUiState.Loading || chatUiState is ChatUiState.Streaming) {
                    IconButton(onClick = onStopStreaming) {
                        Icon(Icons.Filled.Stop, contentDescription = "Stop streaming", tint = NexusCoral)
                    }
                } else {
                    Button(
                        onClick = {
                            if (input.isNotBlank()) {
                                onSendMessage(input, false)
                                input = ""
                            }
                        },
                        modifier = Modifier.testTag("chat_send_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send message")
                    }
                }
            }
        }
    }
}
