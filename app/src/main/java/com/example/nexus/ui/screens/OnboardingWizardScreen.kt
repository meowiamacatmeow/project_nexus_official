package com.example.nexus.ui.screens

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SettingsAccessibility
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.nexus.data.AiProviderType
import com.example.nexus.data.NexusSettings
import com.example.nexus.device.DeviceHardwareSnapshot
import com.example.nexus.onboarding.LaunchableAppInfo
import com.example.nexus.onboarding.OnboardingState
import com.example.nexus.onboarding.OnboardingStep
import com.example.nexus.onboarding.SystemPermissionHelper
import com.example.nexus.onboarding.SystemPermissionSnapshot
import com.example.nexus.security.PermissionPolicy
import com.example.nexus.security.PermissionScope
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NexusAmber
import com.example.ui.theme.NexusCoral
import com.example.ui.theme.NexusEmerald

@Composable
fun OnboardingWizardScreen(
    onboardingState: OnboardingState,
    settings: NexusSettings,
    hardwareSnapshot: DeviceHardwareSnapshot?,
    hasOpenRouterKey: Boolean,
    isOpenRouterKeyPersisted: Boolean,
    permissionSnapshot: SystemPermissionSnapshot,
    launchableApps: List<LaunchableAppInfo>,
    policies: Map<PermissionScope, PermissionPolicy>,
    canDismiss: Boolean,
    onRefreshPermissions: () -> Unit,
    onSelectStep: (OnboardingStep) -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onSkipStep: () -> Unit,
    onMarkStepCompleted: (OnboardingStep) -> Unit,
    onDismiss: () -> Unit,
    onSwitchProvider: (AiProviderType) -> Unit,
    onSetOpenRouterKey: (String) -> Unit,
    onLinkSafTree: (Uri) -> Unit,
    onUnlinkSafTree: () -> Unit,
    onToggleAppAllowlist: (String, Boolean) -> Unit,
    onSetWizardPolicy: (PermissionScope, PermissionPolicy) -> Unit,
    onRestoreSafetyDefaults: () -> Unit,
    onShowBanner: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Re-check all system permission states automatically when returning from Android Settings.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler {
        if (!onboardingState.isFirstStep) onBack()
        else if (canDismiss) onDismiss()
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        onRefreshPermissions()
        if (granted) {
            onMarkStepCompleted(OnboardingStep.NOTIFICATIONS)
            onShowBanner("Notifications enabled.")
        } else {
            onShowBanner("Notifications denied. You can enable them later in Settings.")
        }
    }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            onLinkSafTree(uri)
            onMarkStepCompleted(OnboardingStep.WORKSPACE_FOLDER)
            onRefreshPermissions()
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = modifier
            .fillMaxSize()
            .testTag("onboarding_wizard_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            // Top wizard header + progress
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "NEXUS SETUP  •  ${onboardingState.currentStep.ordinal + 1}/${OnboardingStep.entries.size}",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        if (canDismiss) {
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.testTag("wizard_close_button")
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = "Close setup wizard")
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { onboardingState.progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OnboardingStep.entries.forEach { step ->
                            val isCurrent = step == onboardingState.currentStep
                            val isSkipped = onboardingState.isStepSkipped(step)
                            FilterChip(
                                selected = isCurrent,
                                onClick = { onSelectStep(step) },
                                label = {
                                    Text(
                                        text = if (isSkipped) "${step.shortLabel} (skipped)" else step.shortLabel,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            )
                        }
                    }
                }
            }

            // Step content
            Box(
                contentAlignment = Alignment.TopCenter,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 760.dp)
                ) {
                    item {
                        Text(
                            text = onboardingState.currentStep.title,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = onboardingState.currentStep.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    when (onboardingState.currentStep) {
                        OnboardingStep.WELCOME -> item {
                            WelcomeLimitsStepContent(hardwareSnapshot = hardwareSnapshot)
                        }
                        OnboardingStep.AI_PROVIDER -> item {
                            AiProviderStepContent(
                                settings = settings,
                                hasOpenRouterKey = hasOpenRouterKey,
                                isOpenRouterKeyPersisted = isOpenRouterKeyPersisted,
                                onSwitchProvider = {
                                    onSwitchProvider(it)
                                    onMarkStepCompleted(OnboardingStep.AI_PROVIDER)
                                },
                                onSetOpenRouterKey = { key ->
                                    onSetOpenRouterKey(key)
                                    if (key.isNotBlank()) onMarkStepCompleted(OnboardingStep.AI_PROVIDER)
                                }
                            )
                        }
                        OnboardingStep.NOTIFICATIONS -> item {
                            NotificationsStepContent(
                                snapshot = permissionSnapshot,
                                onRequestPermission = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        onRefreshPermissions()
                                    }
                                },
                                onOpenNotificationSettings = {
                                    val ok = SystemPermissionHelper.safeLaunchIntent(
                                        context,
                                        SystemPermissionHelper.buildNotificationSettingsIntent(context),
                                        SystemPermissionHelper.buildAppInfoIntent(context)
                                    )
                                    if (!ok) onShowBanner("Could not open system notification settings.")
                                }
                            )
                        }
                        OnboardingStep.WORKSPACE_FOLDER -> item {
                            WorkspaceFolderStepContent(
                                snapshot = permissionSnapshot,
                                onPickFolder = { safLauncher.launch(null) },
                                onUnlinkFolder = {
                                    onUnlinkSafTree()
                                    onRefreshPermissions()
                                }
                            )
                        }
                        OnboardingStep.PHONE_CONTROL -> item {
                            PhoneControlStepContent(
                                snapshot = permissionSnapshot,
                                onRefresh = onRefreshPermissions,
                                onOpenAccessibility = {
                                    if (!SystemPermissionHelper.safeLaunchIntent(
                                            context,
                                            SystemPermissionHelper.buildAccessibilitySettingsIntent()
                                        )
                                    ) onShowBanner("Could not open Accessibility settings.")
                                },
                                onOpenAppInfo = {
                                    if (!SystemPermissionHelper.safeLaunchIntent(
                                            context,
                                            SystemPermissionHelper.buildAppInfoIntent(context)
                                        )
                                    ) onShowBanner("Could not open App Info settings.")
                                },
                                onOpenOverlay = {
                                    if (!SystemPermissionHelper.safeLaunchIntent(
                                            context,
                                            SystemPermissionHelper.buildOverlaySettingsIntent(context),
                                            SystemPermissionHelper.buildAppInfoIntent(context)
                                        )
                                    ) onShowBanner("Could not open Overlay permission settings.")
                                },
                                onOpenBattery = {
                                    if (!SystemPermissionHelper.safeLaunchIntent(
                                            context,
                                            SystemPermissionHelper.buildBatteryOptimizationSettingsIntent(),
                                            SystemPermissionHelper.buildAppInfoIntent(context)
                                        )
                                    ) onShowBanner("Could not open Battery optimization settings.")
                                }
                            )
                        }
                        OnboardingStep.APP_ALLOWLIST -> item {
                            AppAllowlistStepContent(
                                apps = launchableApps,
                                allowedPackages = onboardingState.allowedAppPackages,
                                onToggleApp = { pkg, allowed ->
                                    onToggleAppAllowlist(pkg, allowed)
                                    onMarkStepCompleted(OnboardingStep.APP_ALLOWLIST)
                                }
                            )
                        }
                        OnboardingStep.SAFETY_DEFAULTS -> item {
                            SafetyDefaultsStepContent(
                                policies = policies,
                                onSetPolicy = { scope, policy ->
                                    onSetWizardPolicy(scope, policy)
                                    onMarkStepCompleted(OnboardingStep.SAFETY_DEFAULTS)
                                },
                                onRestoreDefaults = onRestoreSafetyDefaults
                            )
                        }
                    }
                }
            }

            // Persistent Back / Skip / Next footer
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    if (!onboardingState.isFirstStep) {
                        OutlinedButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("wizard_back_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Back")
                        }
                    } else {
                        Spacer(Modifier.width(4.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = onSkipStep,
                        modifier = Modifier.testTag("wizard_skip_button")
                    ) {
                        Text("Skip")
                    }
                    Button(
                        onClick = onNext,
                        modifier = Modifier.testTag("wizard_next_button")
                    ) {
                        Text(if (onboardingState.isLastStep) "Finish" else "Next")
                        if (!onboardingState.isLastStep) {
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeLimitsStepContent(hardwareSnapshot: DeviceHardwareSnapshot?) {
    val primary = MaterialTheme.colorScheme.primary
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, primary.copy(alpha = 0.4f))
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(primary.copy(alpha = 0.16f), primary.copy(alpha = 0f)),
                            center = Offset(size.width * 0.9f, size.height * 0.15f),
                            radius = size.width * 0.6f
                        )
                    )
                }
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "PRIVACY-FIRST & TRANSPARENT",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = primary
                    )
                    Text(
                        text = "NEXUS is a local-first AI agent and sandboxed workspace designed to stay lightweight and under your control.",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    if (hardwareSnapshot != null) {
                        Text(
                            text = "Detected: ${hardwareSnapshot.deviceName} • ${hardwareSnapshot.tierLabel} (${hardwareSnapshot.availableRamMb}/${hardwareSnapshot.totalRamMb} MB free RAM)",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = NexusEmerald
                        )
                    }
                }
            }
        }

        LimitRowCard(
            icon = Icons.Filled.Security,
            title = "No \"Allow All\" Shortcut",
            body = "Every permission is requested individually. Risky actions (send, pay, delete, install, post, settings) stay locked on ASK."
        )
        LimitRowCard(
            icon = Icons.Filled.Info,
            title = "Honest Sandbox Limits",
            body = "The built-in Terminal (nexus-sh) runs purely in Kotlin inside nexus_workspace/. Native Linux ELF packages (llama-server, git, apt, python3) require external Termux."
        )
        LimitRowCard(
            icon = Icons.Filled.Lock,
            title = "Local Data Protection",
            body = "Cloud backup and device transfer are disabled. Your OpenRouter API key is encrypted at rest via Android Keystore (AES-256-GCM)."
        )
        Text(
            text = "Every step in this wizard is optional and skippable. You can re-open it or inspect live permission states anytime in Settings.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LimitRowCard(icon: ImageVector, title: String, body: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier.padding(14.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun AiProviderStepContent(
    settings: NexusSettings,
    hasOpenRouterKey: Boolean,
    isOpenRouterKeyPersisted: Boolean,
    onSwitchProvider: (AiProviderType) -> Unit,
    onSetOpenRouterKey: (String) -> Unit
) {
    var keyDraft by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Select Default Provider", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "Offline-first: choose Local llama.cpp when running a downloaded .gguf via Termux, or OpenRouter Cloud for instant chat. Gemini is optional.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AiProviderType.entries.forEach { provider ->
                        FilterChip(
                            selected = settings.providerType == provider,
                            onClick = { onSwitchProvider(provider) },
                            label = { Text(provider.displayName) }
                        )
                    }
                }
                val isConfigured = when (settings.providerType) {
                    AiProviderType.LOCAL_LLAMA_CPP -> true
                    AiProviderType.OPENROUTER_CLOUD -> hasOpenRouterKey
                    AiProviderType.GEMINI_CLOUD -> true
                }
                StatusBadgeRow(
                    granted = isConfigured,
                    label = when (settings.providerType) {
                        AiProviderType.LOCAL_LLAMA_CPP -> "Offline mode selected (start llama-server in Termux when ready)"
                        AiProviderType.OPENROUTER_CLOUD -> if (hasOpenRouterKey) {
                            if (isOpenRouterKeyPersisted) "OpenRouter key saved encrypted" else "OpenRouter key loaded for session"
                        } else "No OpenRouter API key saved yet"
                        AiProviderType.GEMINI_CLOUD -> "Optional Gemini selected (uses Firebase AI Logic)"
                    }
                )
            }
        }

        if (settings.providerType == AiProviderType.OPENROUTER_CLOUD) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("OpenRouter API Key (Optional)", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        label = { Text("sk-or-v1-...") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = keyDraft.isNotBlank(),
                        onClick = {
                            onSetOpenRouterKey(keyDraft)
                            keyDraft = ""
                        }
                    ) {
                        Text("Save Encrypted")
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationsStepContent(
    snapshot: SystemPermissionSnapshot,
    onRequestPermission: () -> Unit,
    onOpenNotificationSettings: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Notifications, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text("Optional Task & Download Alerts", style = MaterialTheme.typography.titleMedium)
            }
            Text(
                text = if (snapshot.notificationsRequiresRuntime) {
                    "Android 13+ requires runtime permission to post notifications for model downloads and approval reminders."
                } else {
                    "Your Android version (API ${snapshot.apiLevel}) grants notifications without a runtime prompt."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            StatusBadgeRow(
                granted = snapshot.notificationsGranted,
                label = if (snapshot.notificationsGranted) "Notifications allowed" else "Notifications not granted"
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (snapshot.notificationsRequiresRuntime && !snapshot.notificationsGranted) {
                    Button(
                        onClick = onRequestPermission,
                        modifier = Modifier.testTag("wizard_request_notifications_button")
                    ) {
                        Text("Allow Notifications")
                    }
                }
                OutlinedButton(onClick = onOpenNotificationSettings) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("App Notifications")
                }
            }
        }
    }
}

@Composable
private fun WorkspaceFolderStepContent(
    snapshot: SystemPermissionSnapshot,
    onPickFolder: () -> Unit,
    onUnlinkFolder: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text("Zero-Permission Storage Access", style = MaterialTheme.typography.titleMedium)
            }
            Text(
                text = "NEXUS never asks for broad storage permissions. Your private nexus_workspace/ works immediately. Optionally link one shared folder (e.g., Documents or Downloads) using Android's Storage Access Framework.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            StatusBadgeRow(
                granted = snapshot.workspaceSafLinked,
                label = if (snapshot.workspaceSafLinked) snapshot.workspaceFolderLabel else "Using app-private sandbox only (SAF not linked)"
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onPickFolder,
                    modifier = Modifier.testTag("wizard_pick_saf_button")
                ) {
                    Text(if (snapshot.workspaceSafLinked) "Change Folder" else "Select Folder (SAF)")
                }
                if (snapshot.workspaceSafLinked) {
                    OutlinedButton(onClick = onUnlinkFolder) {
                        Icon(Icons.Filled.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Unlink")
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneControlStepContent(
    snapshot: SystemPermissionSnapshot,
    onRefresh: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenBattery: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = NexusCoral.copy(alpha = 0.1f)),
            border = BorderStroke(1.dp, NexusCoral.copy(alpha = 0.5f))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Warning, contentDescription = null, tint = NexusCoral)
                    Spacer(Modifier.width(8.dp))
                    Text("Optional — High-Privilege Settings", style = MaterialTheme.typography.titleMedium, color = NexusCoral)
                }
                Text(
                    text = "Only enable these if you explicitly want future phone-control automation. Accessibility can read screen content and perform taps; overlays can draw above other apps; battery exemptions increase background drain. NEXUS never enables these automatically and provides no \"allow all\" shortcut.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Status re-checks automatically when you return from Settings.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onRefresh,
                modifier = Modifier.testTag("wizard_refresh_permissions_button")
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = "Re-check permission states")
            }
        }

        SystemSettingLinkCard(
            icon = Icons.Filled.SettingsAccessibility,
            title = "Accessibility Settings",
            detail = "Grants UI inspection/control if a NEXUS Accessibility service is enabled.",
            statusText = if (snapshot.accessibilityEnabled) "Enabled" else "Not enabled",
            granted = snapshot.accessibilityEnabled,
            buttonLabel = "Open Accessibility",
            testTag = "wizard_open_accessibility",
            onOpen = onOpenAccessibility
        )

        SystemSettingLinkCard(
            icon = Icons.Filled.Info,
            title = "App Info (Allow Restricted Settings)",
            detail = if (snapshot.restrictedSettingsApplicable) {
                "On Android 13+, sideloaded apps require App Info -> ⋮ menu -> Allow restricted settings before Accessibility can be turned on. Android does not let apps read this toggle directly."
            } else {
                "Useful on Android 13+ for restricted settings; opens NEXUS App Info."
            },
            statusText = "Verify manually in App Info",
            granted = null,
            buttonLabel = "Open App Info",
            testTag = "wizard_open_app_info",
            onOpen = onOpenAppInfo
        )

        SystemSettingLinkCard(
            icon = Icons.Filled.Layers,
            title = "Overlay Permission (Display Over Other Apps)",
            detail = "Allows showing floating approval prompts over another app when needed.",
            statusText = if (snapshot.overlayGranted) "Granted" else "Not granted",
            granted = snapshot.overlayGranted,
            buttonLabel = "Open Overlay Settings",
            testTag = "wizard_open_overlay",
            onOpen = onOpenOverlay
        )

        SystemSettingLinkCard(
            icon = Icons.Filled.BatterySaver,
            title = "Battery Optimization",
            detail = "Exempting NEXUS prevents the OS from killing long model downloads or background checks.",
            statusText = if (snapshot.batteryOptimizationIgnored) "Unrestricted" else "Optimized (restricted)",
            granted = snapshot.batteryOptimizationIgnored,
            buttonLabel = "Open Battery Settings",
            testTag = "wizard_open_battery",
            onOpen = onOpenBattery
        )
    }
}

@Composable
private fun SystemSettingLinkCard(
    icon: ImageVector,
    title: String,
    detail: String,
    statusText: String,
    granted: Boolean?,
    buttonLabel: String,
    testTag: String,
    onOpen: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            when (granted) {
                true -> NexusEmerald.copy(alpha = 0.5f)
                else -> MaterialTheme.colorScheme.outline
            }
        )
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                StatusTickIcon(granted = granted)
            }
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = when (granted) {
                        true -> NexusEmerald
                        false -> NexusAmber
                        null -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = onOpen, modifier = Modifier.testTag(testTag)) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(buttonLabel)
                }
            }
        }
    }
}

@Composable
private fun AppAllowlistStepContent(
    apps: List<LaunchableAppInfo>,
    allowedPackages: Set<String>,
    onToggleApp: (String, Boolean) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(apps, query) {
        if (query.isBlank()) apps
        else apps.filter {
            it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                Icon(Icons.Filled.Apps, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "${allowedPackages.size} app(s) allowlisted. Select individually — there is intentionally no \"Allow All\" option.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Filter apps by name or package") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        if (filtered.isEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Text(
                    text = if (apps.isEmpty()) {
                        "No other launchable apps were exposed by Android package visibility. You can skip this step and revisit later."
                    } else {
                        "No apps match '$query'."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp)
                )
            }
        } else {
            filtered.take(40).forEach { app ->
                val isAllowed = app.packageName in allowedPackages
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, if (isAllowed) NexusEmerald.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleApp(app.packageName, !isAllowed) }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(app.label, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = app.packageName,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isAllowed,
                            onCheckedChange = { onToggleApp(app.packageName, it) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SafetyDefaultsStepContent(
    policies: Map<PermissionScope, PermissionPolicy>,
    onSetPolicy: (PermissionScope, PermissionPolicy) -> Unit,
    onRestoreDefaults: () -> Unit
) {
    val riskyScopes = remember { PermissionScope.entries.filter { it.risky } }
    val standardScopes = remember { PermissionScope.entries.filter { !it.risky && !it.locked } }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = NexusAmber.copy(alpha = 0.1f)),
            border = BorderStroke(1.dp, NexusAmber.copy(alpha = 0.5f))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Risky Actions Always Stay on ASK (or DENY)", style = MaterialTheme.typography.titleMedium, color = NexusAmber)
                Text(
                    text = "Send, pay, delete, install, post, and system settings changes cannot be set to ALLOW from this wizard. You can tighten them to DENY if desired.",
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedButton(onClick = onRestoreDefaults) {
                    Text("Restore Least-Privilege Defaults")
                }
            }
        }

        riskyScopes.forEach { scope ->
            val current = policies[scope] ?: scope.defaultPolicy
            val effective = if (current == PermissionPolicy.ALLOW) PermissionPolicy.ASK else current
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, NexusAmber.copy(alpha = 0.35f))
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(scope.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Text("RISKY", style = MaterialTheme.typography.labelSmall, color = NexusAmber, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = false,
                            enabled = false,
                            onClick = {},
                            label = { Text("ALLOW (locked)") }
                        )
                        FilterChip(
                            selected = effective == PermissionPolicy.ASK,
                            onClick = { onSetPolicy(scope, PermissionPolicy.ASK) },
                            label = { Text("ASK") }
                        )
                        FilterChip(
                            selected = effective == PermissionPolicy.DENY,
                            onClick = { onSetPolicy(scope, PermissionPolicy.DENY) },
                            label = { Text("DENY") }
                        )
                    }
                }
            }
        }

        Text("Standard Scopes", style = MaterialTheme.typography.titleMedium)
        standardScopes.forEach { scope ->
            val current = policies[scope] ?: scope.defaultPolicy
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(scope.label, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PermissionPolicy.entries.forEach { policy ->
                            FilterChip(
                                selected = current == policy,
                                onClick = { onSetPolicy(scope, policy) },
                                label = { Text(policy.name) }
                            )
                        }
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = NexusCoral.copy(alpha = 0.08f)),
            border = BorderStroke(1.dp, NexusCoral.copy(alpha = 0.45f))
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                Icon(Icons.Filled.Lock, contentDescription = null, tint = NexusCoral)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Arbitrary Shell Exec (shell_exec) is permanently locked to DENY.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = NexusCoral
                )
            }
        }
    }
}

@Composable
internal fun StatusBadgeRow(granted: Boolean, label: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = (if (granted) NexusEmerald else NexusAmber).copy(alpha = 0.12f),
        border = BorderStroke(1.dp, (if (granted) NexusEmerald else NexusAmber).copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            StatusTickIcon(granted = granted)
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (granted) NexusEmerald else NexusAmber
            )
        }
    }
}

@Composable
internal fun StatusTickIcon(granted: Boolean?) {
    val icon = when (granted) {
        true -> Icons.Filled.CheckCircle
        false -> Icons.Filled.RadioButtonUnchecked
        null -> Icons.Filled.Info
    }
    val tint = when (granted) {
        true -> NexusEmerald
        false -> NexusAmber
        null -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val desc = when (granted) {
        true -> "Enabled"
        false -> "Not enabled"
        null -> "Manual check required"
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(24.dp)
            .clip(CircleShape)
    ) {
        Icon(imageVector = icon, contentDescription = desc, tint = tint, modifier = Modifier.size(20.dp))
    }
}
