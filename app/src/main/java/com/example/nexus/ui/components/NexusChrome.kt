package com.example.nexus.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.nexus.data.AiProviderType
import com.example.nexus.data.NexusSettings
import com.example.nexus.ui.NexusSection
import com.example.ui.theme.NexusAmber
import com.example.ui.theme.NexusCoral
import com.example.ui.theme.NexusEmerald

fun sectionIcon(section: NexusSection): ImageVector = when (section) {
    NexusSection.DASHBOARD -> Icons.Filled.Dashboard
    NexusSection.CHAT -> Icons.Filled.Chat
    NexusSection.TASKS -> Icons.Filled.SmartToy
    NexusSection.TOOLS -> Icons.Filled.Build
    NexusSection.WORKSPACE -> Icons.Filled.Folder
    NexusSection.TERMINAL -> Icons.Filled.Terminal
    NexusSection.MODELS -> Icons.Filled.Memory
    NexusSection.MEMORY -> Icons.Filled.Psychology
    NexusSection.HISTORY -> Icons.Filled.History
    NexusSection.SECURITY -> Icons.Filled.Security
    NexusSection.PERMISSIONS -> Icons.Filled.AdminPanelSettings
    NexusSection.SETTINGS -> Icons.Filled.Settings
}

@Composable
fun NexusTopStatusBar(
    currentSection: NexusSection,
    settings: NexusSettings,
    pendingApprovalsCount: Int,
    showMenuButton: Boolean,
    onOpenMenu: () -> Unit,
    onToggleOnlineOffline: () -> Unit,
    onToggleTheme: () -> Unit,
    onOpenApprovals: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeModel = when (settings.providerType) {
        AiProviderType.GEMINI_CLOUD -> settings.geminiModel
        AiProviderType.OPENROUTER_CLOUD -> settings.openRouterModel.substringAfterLast('/')
        AiProviderType.LOCAL_LLAMA_CPP -> settings.localLlamaModel
    }
    val isOffline = settings.providerType.isLocal
    val modeLabel = if (isOffline) "OFFLINE" else "ONLINE"
    val modeColor = if (isOffline) NexusAmber else NexusEmerald

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        shadowElevation = 2.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (showMenuButton) {
                    IconButton(
                        onClick = onOpenMenu,
                        modifier = Modifier.testTag("drawer_menu_button")
                    ) {
                        Icon(Icons.Filled.Menu, contentDescription = "Open navigation menu")
                    }
                }
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "NEXUS",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "/ ${currentSection.title}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onToggleOnlineOffline)
                        .semantics {
                            contentDescription = if (isOffline) {
                                "Offline model active. Tap to switch to online model."
                            } else {
                                "Online model active. Tap to switch to offline model."
                            }
                        }
                        .testTag("online_offline_toggle_button")
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = modeColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, modeColor.copy(alpha = 0.55f))
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = if (isOffline) Icons.Filled.CloudOff else Icons.Filled.Cloud,
                                contentDescription = null,
                                tint = modeColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (isOffline) "Offline" else "Online",
                                style = MaterialTheme.typography.labelMedium,
                                color = modeColor,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onToggleTheme,
                    modifier = Modifier.testTag("theme_toggle_button")
                ) {
                    Icon(
                        imageVector = if (settings.darkTheme) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                        contentDescription = "Toggle dark or light theme"
                    )
                }
            }

            Spacer(Modifier.height(2.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusChip(label = "CORE", value = "ROOM-OK", accent = NexusEmerald)
                StatusChip(label = "MODE", value = modeLabel, accent = modeColor, onClick = onToggleOnlineOffline)
                StatusChip(
                    label = "PROVIDER",
                    value = settings.providerType.displayName,
                    accent = MaterialTheme.colorScheme.primary
                )
                StatusChip(
                    label = "MODEL",
                    value = activeModel.take(26),
                    accent = MaterialTheme.colorScheme.secondary
                )
                StatusChip(
                    label = "APPROVALS",
                    value = pendingApprovalsCount.toString(),
                    accent = if (pendingApprovalsCount > 0) NexusCoral else MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = onOpenApprovals
                )
            }
        }
    }
}

@Composable
fun StatusChip(
    label: String,
    value: String,
    accent: Color,
    onClick: (() -> Unit)? = null
) {
    val chipContent: @Composable () -> Unit = {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "$label:",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }

    if (onClick != null) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onClick)
                .testTag("status_chip_${label.lowercase()}")
        ) {
            chipContent()
        }
    } else {
        chipContent()
    }
}

@Composable
fun NexusDrawerContent(
    selected: NexusSection,
    pendingApprovals: Int,
    onSelect: (NexusSection) -> Unit
) {
    Column(
        modifier = Modifier
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(12.dp)
    ) {
        Text(
            text = "NEXUS AGENT",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
        Text(
            text = "Local-First Modular Workspace",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
        )
        NexusSection.entries.forEach { section ->
            NavigationDrawerItem(
                selected = selected == section,
                onClick = { onSelect(section) },
                icon = { Icon(sectionIcon(section), contentDescription = section.title) },
                label = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(section.title, modifier = Modifier.weight(1f))
                        if (section == NexusSection.SECURITY && pendingApprovals > 0) {
                            Text(
                                text = "$pendingApprovals",
                                style = MaterialTheme.typography.labelMedium,
                                color = NexusCoral
                            )
                        }
                    }
                },
                modifier = Modifier
                    .padding(vertical = 2.dp)
                    .testTag("nav_${section.name.lowercase()}")
            )
        }
    }
}

@Composable
fun NexusRailContent(
    selected: NexusSection,
    onSelect: (NexusSection) -> Unit,
    modifier: Modifier = Modifier
) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxHeight()
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            NexusSection.entries.forEach { section ->
                NavigationRailItem(
                    selected = selected == section,
                    onClick = { onSelect(section) },
                    icon = { Icon(sectionIcon(section), contentDescription = section.title) },
                    label = {
                        Text(
                            text = section.title.substringBefore(' '),
                            maxLines = 1,
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    modifier = Modifier.testTag("rail_${section.name.lowercase()}")
                )
            }
        }
    }
}
