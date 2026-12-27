package com.example.nexus.ui.screens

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.nexus.onboarding.OnboardingState
import com.example.nexus.onboarding.OnboardingStep
import com.example.nexus.onboarding.SystemPermissionSnapshot
import com.example.nexus.security.PermissionPolicy
import com.example.nexus.security.PermissionScope
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NexusAmber
import com.example.ui.theme.NexusCoral
import com.example.ui.theme.NexusEmerald

@Composable
fun PermissionsStatusScreen(
    snapshot: SystemPermissionSnapshot,
    onboardingState: OnboardingState,
    policies: Map<PermissionScope, PermissionPolicy>,
    hasOpenRouterKey: Boolean,
    isLocalMode: Boolean,
    onRefreshPermissions: () -> Unit,
    onOpenWizardStep: (OnboardingStep) -> Unit,
    onReopenWizard: () -> Unit,
    onRestoreSafetyDefaults: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val riskyScopes = PermissionScope.entries.filter { it.risky }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 920.dp)
                .navigationBarsPadding()
                .testTag("permissions_status_screen")
        ) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Permissions & Setup Status", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = if (onboardingState.completed) {
                                        "Wizard completed • ${onboardingState.skippedSteps.size} step(s) skipped"
                                    } else {
                                        "Setup wizard incomplete"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = onRefreshPermissions,
                                modifier = Modifier.testTag("permissions_refresh_button")
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = "Refresh permission status")
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onReopenWizard,
                                modifier = Modifier.testTag("permissions_reopen_wizard_button")
                            ) {
                                Icon(Icons.Filled.RestartAlt, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Re-open Setup Wizard")
                            }
                        }
                    }
                }
            }

            item {
                PermissionStatusRowCard(
                    title = "AI Provider",
                    subtitle = if (isLocalMode) "Local llama.cpp (offline mode)" else if (hasOpenRouterKey) "Cloud key configured" else "OpenRouter key missing",
                    granted = isLocalMode || hasOpenRouterKey,
                    skipped = onboardingState.isStepSkipped(OnboardingStep.AI_PROVIDER),
                    actionLabel = "Configure",
                    onAction = { onOpenWizardStep(OnboardingStep.AI_PROVIDER) }
                )
            }

            item {
                PermissionStatusRowCard(
                    title = "Notifications (POST_NOTIFICATIONS)",
                    subtitle = if (snapshot.notificationsGranted) "Granted" else "Not granted — optional task & download alerts",
                    granted = snapshot.notificationsGranted,
                    skipped = onboardingState.isStepSkipped(OnboardingStep.NOTIFICATIONS),
                    actionLabel = "Open Step",
                    onAction = { onOpenWizardStep(OnboardingStep.NOTIFICATIONS) }
                )
            }

            item {
                PermissionStatusRowCard(
                    title = "Shared Workspace Folder (SAF)",
                    subtitle = if (snapshot.workspaceSafLinked) snapshot.workspaceFolderLabel else "Not linked (app-private nexus_workspace/ active)",
                    granted = snapshot.workspaceSafLinked,
                    skipped = onboardingState.isStepSkipped(OnboardingStep.WORKSPACE_FOLDER),
                    actionLabel = "Select Folder",
                    onAction = { onOpenWizardStep(OnboardingStep.WORKSPACE_FOLDER) }
                )
            }

            item {
                PermissionStatusRowCard(
                    title = "Termux RUN_COMMAND",
                    subtitle = when {
                        !snapshot.termuxInstalled -> "Termux not installed (optional for local llama-server)"
                        snapshot.termuxRunCommandGranted -> "Granted"
                        else -> "Termux installed — permission not yet granted"
                    },
                    granted = if (!snapshot.termuxInstalled) null else snapshot.termuxRunCommandGranted,
                    skipped = false,
                    actionLabel = "Open Step",
                    onAction = { onOpenWizardStep(OnboardingStep.WELCOME) }
                )
            }

            item { Text("Optional Phone Control", style = MaterialTheme.typography.titleMedium) }

            item {
                PermissionStatusRowCard(
                    title = "Accessibility Service",
                    subtitle = if (snapshot.accessibilityEnabled) "Enabled for NEXUS" else "Not enabled",
                    granted = snapshot.accessibilityEnabled,
                    skipped = onboardingState.isStepSkipped(OnboardingStep.PHONE_CONTROL),
                    actionLabel = "Manage",
                    onAction = { onOpenWizardStep(OnboardingStep.PHONE_CONTROL) }
                )
            }

            item {
                PermissionStatusRowCard(
                    title = "Restricted Settings (App Info)",
                    subtitle = "Manual check required on Android 13+ (no public read API)",
                    granted = null,
                    skipped = onboardingState.isStepSkipped(OnboardingStep.PHONE_CONTROL),
                    actionLabel = "Open Step",
                    onAction = { onOpenWizardStep(OnboardingStep.PHONE_CONTROL) }
                )
            }

            item {
                PermissionStatusRowCard(
                    title = "Overlay Permission",
                    subtitle = if (snapshot.overlayGranted) "Granted" else "Not granted",
                    granted = snapshot.overlayGranted,
                    skipped = onboardingState.isStepSkipped(OnboardingStep.PHONE_CONTROL),
                    actionLabel = "Manage",
                    onAction = { onOpenWizardStep(OnboardingStep.PHONE_CONTROL) }
                )
            }

            item {
                PermissionStatusRowCard(
                    title = "Battery Optimization",
                    subtitle = if (snapshot.batteryOptimizationIgnored) "Unrestricted" else "Optimized",
                    granted = snapshot.batteryOptimizationIgnored,
                    skipped = onboardingState.isStepSkipped(OnboardingStep.PHONE_CONTROL),
                    actionLabel = "Manage",
                    onAction = { onOpenWizardStep(OnboardingStep.PHONE_CONTROL) }
                )
            }

            item {
                PermissionStatusRowCard(
                    title = "Per-App Allowlist",
                    subtitle = "${onboardingState.allowedAppPackages.size} app(s) selected individually (no \"Allow All\")",
                    granted = onboardingState.allowedAppPackages.isNotEmpty(),
                    skipped = onboardingState.isStepSkipped(OnboardingStep.APP_ALLOWLIST),
                    actionLabel = "Edit Apps",
                    onAction = { onOpenWizardStep(OnboardingStep.APP_ALLOWLIST) }
                )
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, NexusAmber.copy(alpha = 0.45f))
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Risky Action Defaults (Always ASK or DENY)", style = MaterialTheme.typography.titleMedium, color = NexusAmber)
                        riskyScopes.forEach { scope ->
                            val current = policies[scope] ?: scope.defaultPolicy
                            Text(
                                text = "${scope.label}: ${current.name}",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = if (current == PermissionPolicy.ASK) NexusAmber else NexusCoral
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onOpenWizardStep(OnboardingStep.SAFETY_DEFAULTS) }) {
                                Text("Review in Wizard")
                            }
                            OutlinedButton(onClick = onRestoreSafetyDefaults) {
                                Text("Reset Defaults")
                            }
                        }
                    }
                }
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = NexusCoral.copy(alpha = 0.08f)),
                    border = BorderStroke(1.dp, NexusCoral.copy(alpha = 0.45f))
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(14.dp)) {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = NexusCoral)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "shell_exec is permanently locked to DENY. Cloud backups and device transfer are disabled.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = NexusCoral
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusRowCard(
    title: String,
    subtitle: String,
    granted: Boolean?,
    skipped: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, if (granted == true) NexusEmerald.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            StatusTickIcon(granted = granted)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = if (skipped) "$subtitle • Skipped in wizard" else subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}
