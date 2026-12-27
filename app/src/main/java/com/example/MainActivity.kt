package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.nexus.ai.configureAppCheck
import com.example.nexus.data.AiProviderType
import com.example.nexus.onboarding.OnboardingStep
import com.example.nexus.ui.NexusSection
import com.example.nexus.ui.NexusViewModel
import com.example.nexus.ui.components.NexusDrawerContent
import com.example.nexus.ui.components.NexusRailContent
import com.example.nexus.ui.components.NexusTopStatusBar
import com.example.nexus.ui.screens.AgentTasksScreen
import com.example.nexus.ui.screens.ChatScreen
import com.example.nexus.ui.screens.DashboardScreen
import com.example.nexus.ui.screens.HistoryScreen
import com.example.nexus.ui.screens.LinuxCommandApprovalDialog
import com.example.nexus.ui.screens.MemoryScreen
import com.example.nexus.ui.screens.ModelManagerScreen
import com.example.nexus.ui.screens.OnboardingWizardScreen
import com.example.nexus.ui.screens.PermissionsStatusScreen
import com.example.nexus.ui.screens.ProotSetupDialog
import com.example.nexus.ui.screens.SecurityScreen
import com.example.nexus.ui.screens.SettingsScreen
import com.example.nexus.ui.screens.TerminalScreen
import com.example.nexus.ui.screens.ToolsAndSkillsScreen
import com.example.nexus.ui.screens.WorkspaceScreen
import com.example.ui.theme.NexusTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent before UI or ViewModels
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            val viewModel: NexusViewModel = viewModel()
            val settings by viewModel.settings.collectAsStateWithLifecycle()

            DisposableEffect(settings.darkTheme) {
                val style = if (settings.darkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }

            NexusTheme(darkTheme = settings.darkTheme) {
                NexusAppShell(viewModel = viewModel)
            }
        }
    }
}

@Composable
fun NexusAppShell(viewModel: NexusViewModel) {
    val selectedSection by viewModel.selectedSection.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val snapshot by viewModel.hardwareSnapshot.collectAsStateWithLifecycle()
    val models by viewModel.evaluatedModels.collectAsStateWithLifecycle()
    val llamaStatus by viewModel.llamaServerStatus.collectAsStateWithLifecycle()
    val termuxInstalled by viewModel.termuxInstalled.collectAsStateWithLifecycle()
    val pendingApprovals by viewModel.pendingApprovals.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val activeConvId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val activeMessages by viewModel.activeMessages.collectAsStateWithLifecycle()
    val chatUiState by viewModel.chatUiState.collectAsStateWithLifecycle()
    val agentTasks by viewModel.agentTasks.collectAsStateWithLifecycle()
    val isAgentRunning by viewModel.isAgentRunning.collectAsStateWithLifecycle()
    val currentWorkspacePath by viewModel.currentWorkspacePath.collectAsStateWithLifecycle()
    val workspaceEntries by viewModel.workspaceEntries.collectAsStateWithLifecycle()
    val workspaceTotalFileCount by viewModel.workspaceTotalFileCount.collectAsStateWithLifecycle()
    val workspaceSearchHits by viewModel.workspaceSearchHits.collectAsStateWithLifecycle()
    val currentAndroidPath by viewModel.currentAndroidPath.collectAsStateWithLifecycle()
    val androidEntries by viewModel.androidStorageEntries.collectAsStateWithLifecycle()
    val androidSearchHits by viewModel.androidSearchHits.collectAsStateWithLifecycle()
    val androidFolderLabel by viewModel.androidFolderLabel.collectAsStateWithLifecycle()
    val isSafLinked by viewModel.isSafLinked.collectAsStateWithLifecycle()
    val fileEditor by viewModel.fileEditor.collectAsStateWithLifecycle()
    val toolOutput by viewModel.toolOutput.collectAsStateWithLifecycle()
    val customSkills by viewModel.customSkills.collectAsStateWithLifecycle()
    val notes by viewModel.notes.collectAsStateWithLifecycle()
    val reminders by viewModel.reminders.collectAsStateWithLifecycle()
    val policies by viewModel.policies.collectAsStateWithLifecycle()
    val auditLogs by viewModel.auditLogs.collectAsStateWithLifecycle()
    val banner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val hasOpenRouterKey by viewModel.openRouterKeyPresent.collectAsStateWithLifecycle()
    val isOpenRouterKeyPersisted by viewModel.openRouterKeyPersisted.collectAsStateWithLifecycle()
    val terminalLines by viewModel.terminalLines.collectAsStateWithLifecycle()
    val terminalCwd by viewModel.terminalCwd.collectAsStateWithLifecycle()
    val terminalHistory by viewModel.terminalHistory.collectAsStateWithLifecycle()
    val terminalCompletions by viewModel.terminalCompletions.collectAsStateWithLifecycle()
    val terminalRunning by viewModel.terminalRunning.collectAsStateWithLifecycle()
    val settingsLoaded by viewModel.settingsLoaded.collectAsStateWithLifecycle()
    val onboardingState by viewModel.onboardingState.collectAsStateWithLifecycle()
    val wizardVisible by viewModel.wizardVisible.collectAsStateWithLifecycle()
    val systemPermissions by viewModel.systemPermissions.collectAsStateWithLifecycle()
    val launchableApps by viewModel.launchableApps.collectAsStateWithLifecycle()
    val activeShellBackend by viewModel.activeShellBackend.collectAsStateWithLifecycle()
    val backendStatuses by viewModel.backendStatuses.collectAsStateWithLifecycle()
    val sharedWorkspacePath by viewModel.sharedWorkspacePath.collectAsStateWithLifecycle()
    val prootEnvSnapshot by viewModel.prootEnvSnapshot.collectAsStateWithLifecycle()
    val showProotSetup by viewModel.showProotSetup.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    LaunchedEffect(banner) {
        val msg = banner
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBanner()
        }
    }

    val showWizard = (settingsLoaded && !onboardingState.completed) || wizardVisible

    BackHandler(enabled = !showWizard && selectedSection != NexusSection.DASHBOARD) {
        viewModel.navigateTo(NexusSection.DASHBOARD)
    }

    if (showWizard) {
        OnboardingWizardScreen(
            onboardingState = onboardingState,
            settings = settings,
            hardwareSnapshot = snapshot,
            hasOpenRouterKey = hasOpenRouterKey,
            isOpenRouterKeyPersisted = isOpenRouterKeyPersisted,
            permissionSnapshot = systemPermissions,
            launchableApps = launchableApps,
            policies = policies,
            canDismiss = onboardingState.completed,
            onRefreshPermissions = viewModel::refreshSystemPermissions,
            onSelectStep = viewModel::selectWizardStep,
            onNext = viewModel::wizardNext,
            onBack = viewModel::wizardBack,
            onSkipStep = viewModel::wizardSkipStep,
            onMarkStepCompleted = viewModel::markWizardStepCompleted,
            onDismiss = viewModel::dismissWizard,
            onSwitchProvider = viewModel::switchProvider,
            onSetOpenRouterKey = viewModel::setOpenRouterApiKey,
            onLinkSafTree = { uri ->
                viewModel.linkSafDirectory(uri)
                viewModel.markWizardStepCompleted(OnboardingStep.WORKSPACE_FOLDER)
            },
            onUnlinkSafTree = viewModel::unlinkSafDirectory,
            onToggleAppAllowlist = viewModel::toggleAllowedAppPackage,
            onSetWizardPolicy = { scope, policy ->
                viewModel.setPermissionPolicy(scope, policy, fromWizard = true)
            },
            onRestoreSafetyDefaults = viewModel::restoreSafetyDefaults,
            onShowBanner = viewModel::showBanner
        )
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 680.dp

        val mainContent: @Composable () -> Unit = {
            Scaffold(
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    NexusTopStatusBar(
                        currentSection = selectedSection,
                        settings = settings,
                        pendingApprovalsCount = pendingApprovals.size,
                        showMenuButton = !useRail,
                        onOpenMenu = { scope.launch { drawerState.open() } },
                        onToggleOnlineOffline = viewModel::toggleOnlineOffline,
                        onToggleTheme = viewModel::toggleTheme,
                        onOpenApprovals = { viewModel.navigateTo(NexusSection.SECURITY) }
                    )
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useRail) {
                        NexusRailContent(
                            selected = selectedSection,
                            onSelect = viewModel::navigateTo
                        )
                    }

                    val contentModifier = Modifier
                        .weight(1f)
                        .fillMaxSize()

                    when (selectedSection) {
                        NexusSection.DASHBOARD -> DashboardScreen(
                            settings = settings,
                            snapshot = snapshot,
                            models = models,
                            pendingApprovals = pendingApprovals,
                            memoryCount = memories.size,
                            workspaceCount = workspaceTotalFileCount,
                            onNavigate = viewModel::navigateTo,
                            onRefreshScan = { viewModel.refreshHardwareAndModels() },
                            onResolveApproval = viewModel::resolveApproval,
                            modifier = contentModifier
                        )
                        NexusSection.CHAT -> ChatScreen(
                            conversations = conversations,
                            activeConversationId = activeConvId,
                            messages = activeMessages,
                            chatUiState = chatUiState,
                            injectMemoryContext = settings.injectMemoryContext,
                            onNewConversation = viewModel::startNewConversation,
                            onSelectConversation = viewModel::selectConversation,
                            onSendMessage = viewModel::sendChatMessage,
                            onStopStreaming = viewModel::stopStreamingChat,
                            onCopiedMessage = viewModel::showBanner,
                            needsAiSetup = settings.providerType == AiProviderType.OPENROUTER_CLOUD && !hasOpenRouterKey,
                            onOpenAiSetupStep = { viewModel.openWizardAtStep(OnboardingStep.AI_PROVIDER) },
                            modifier = contentModifier
                        )
                        NexusSection.TASKS -> AgentTasksScreen(
                            tasks = agentTasks,
                            pendingApprovals = pendingApprovals,
                            isRunning = isAgentRunning,
                            onRunGoal = viewModel::runAgentGoal,
                            onDeleteTask = viewModel::deleteAgentTask,
                            onResolveApproval = viewModel::resolveApproval,
                            modifier = contentModifier
                        )
                        NexusSection.TOOLS -> ToolsAndSkillsScreen(
                            tools = viewModel.getBuiltInTools(),
                            customSkills = customSkills,
                            toolOutput = toolOutput,
                            onInvokeTool = viewModel::invokeTool,
                            onClearOutput = viewModel::clearToolOutput,
                            onAddSkill = viewModel::addCustomSkill,
                            onDeleteSkill = viewModel::deleteCustomSkill,
                            modifier = contentModifier
                        )
                        NexusSection.WORKSPACE -> WorkspaceScreen(
                            currentWorkspacePath = currentWorkspacePath,
                            workspaceEntries = workspaceEntries,
                            workspaceSearchHits = workspaceSearchHits,
                            currentAndroidPath = currentAndroidPath,
                            androidEntries = androidEntries,
                            androidSearchHits = androidSearchHits,
                            androidFolderLabel = androidFolderLabel,
                            isSafLinked = isSafLinked,
                            editorState = fileEditor,
                            onRefresh = { viewModel.refreshWorkspace() },
                            onOpenWorkspaceDir = viewModel::openWorkspaceDirectory,
                            onNavigateWorkspaceUp = viewModel::navigateWorkspaceUp,
                            onOpenAndroidDir = viewModel::openAndroidDirectory,
                            onNavigateAndroidUp = viewModel::navigateAndroidUp,
                            onSearchWorkspace = viewModel::searchWorkspace,
                            onSearchAndroid = viewModel::searchAndroidStorage,
                            onOpenFileAsync = viewModel::openFileAsync,
                            onEditorPathChange = viewModel::updateEditorPath,
                            onEditorContentChange = viewModel::updateEditorContent,
                            onWriteWorkspaceFileGated = viewModel::writeWorkspaceFileGated,
                            onWriteAndroidFileGated = viewModel::writeAndroidFileGated,
                            onCreateWorkspaceFolderGated = viewModel::createWorkspaceFolderGated,
                            onDeleteWorkspaceEntryGated = viewModel::deleteWorkspaceEntryGated,
                            onLinkSafTree = viewModel::linkSafDirectory,
                            onUnlinkSafTree = viewModel::unlinkSafDirectory,
                            onOpenWorkspaceSetupStep = { viewModel.openWizardAtStep(OnboardingStep.WORKSPACE_FOLDER) },
                            modifier = contentModifier
                        )
                        NexusSection.TERMINAL -> TerminalScreen(
                            activeBackend = activeShellBackend,
                            backendStatuses = backendStatuses,
                            sharedWorkspacePath = sharedWorkspacePath,
                            lines = terminalLines,
                            cwdDisplay = terminalCwd,
                            history = terminalHistory,
                            completions = terminalCompletions,
                            isRunning = terminalRunning,
                            onSelectBackend = viewModel::selectShellBackend,
                            onRefreshBackends = viewModel::refreshShellBackends,
                            onOpenProotSetup = viewModel::openProotSetup,
                            onChooseSharedWorkspace = viewModel::chooseSharedWorkspaceUri,
                            onRunCommand = viewModel::runTerminalCommand,
                            onStopCommand = viewModel::stopTerminalCommand,
                            onClearTerminal = viewModel::clearTerminal,
                            onRequestCompletions = viewModel::updateTerminalCompletions,
                            onCopiedOutput = viewModel::showBanner,
                            modifier = contentModifier
                        )
                        NexusSection.MODELS -> ModelManagerScreen(
                            snapshot = snapshot,
                            activeLocalModel = settings.localLlamaModel,
                            modelsDirPath = viewModel.modelManager.modelsDirectoryPath,
                            termuxInstalled = termuxInstalled,
                            models = models,
                            llamaStatus = llamaStatus,
                            onRescan = { viewModel.refreshHardwareAndModels() },
                            onDownload = viewModel::downloadModel,
                            onPause = viewModel::pauseModelDownload,
                            onDeleteOrCancel = viewModel::cancelOrDeleteModel,
                            onVerifySha = viewModel::verifyModelHash,
                            onUseLocalModel = { viewModel.useLocalModel(it, switchToLocal = true) },
                            onBuildTermuxCommand = viewModel::buildTermuxCommand,
                            onStartLlamaServer = viewModel::startLlamaViaTermux,
                            onStopLlamaServer = viewModel::stopLlamaViaTermux,
                            onShowBanner = viewModel::showBanner,
                            onAddCustomUrl = viewModel::addCustomModelUrl,
                            onCheckLlamaHealth = viewModel::checkLlamaServer,
                            notificationsGranted = systemPermissions.notificationsGranted,
                            onOpenNotificationSetupStep = { viewModel.openWizardAtStep(OnboardingStep.NOTIFICATIONS) },
                            modifier = contentModifier
                        )
                        NexusSection.MEMORY -> MemoryScreen(
                            memories = memories,
                            onAddMemory = viewModel::addMemory,
                            onUpdateMemory = viewModel::updateMemory,
                            onDeleteMemory = viewModel::deleteMemory,
                            modifier = contentModifier
                        )
                        NexusSection.HISTORY -> HistoryScreen(
                            conversations = conversations,
                            notes = notes,
                            reminders = reminders,
                            onOpenConversation = viewModel::selectConversation,
                            onDeleteConversation = viewModel::deleteConversation,
                            onAddNote = viewModel::addNote,
                            onDeleteNote = viewModel::deleteNote,
                            onAddReminder = viewModel::addReminder,
                            onToggleReminder = viewModel::toggleReminder,
                            onDeleteReminder = viewModel::deleteReminder,
                            modifier = contentModifier
                        )
                        NexusSection.SECURITY -> SecurityScreen(
                            policies = policies,
                            pendingApprovals = pendingApprovals,
                            auditLogs = auditLogs,
                            onSetPolicy = { scope, policy -> viewModel.setPermissionPolicy(scope, policy, fromWizard = false) },
                            onResolveApproval = viewModel::resolveApproval,
                            onOpenPermissionsStatus = { viewModel.navigateTo(NexusSection.PERMISSIONS) },
                            onRestoreSafetyDefaults = viewModel::restoreSafetyDefaults,
                            modifier = contentModifier
                        )
                        NexusSection.PERMISSIONS -> PermissionsStatusScreen(
                            snapshot = systemPermissions,
                            onboardingState = onboardingState,
                            policies = policies,
                            hasOpenRouterKey = hasOpenRouterKey,
                            isLocalMode = settings.providerType.isLocal,
                            onRefreshPermissions = viewModel::refreshSystemPermissions,
                            onOpenWizardStep = viewModel::openWizardAtStep,
                            onReopenWizard = viewModel::reopenWizard,
                            onRestoreSafetyDefaults = viewModel::restoreSafetyDefaults,
                            modifier = contentModifier
                        )
                        NexusSection.SETTINGS -> SettingsScreen(
                            settings = settings,
                            hasOpenRouterKey = hasOpenRouterKey,
                            isOpenRouterKeyPersisted = isOpenRouterKeyPersisted,
                            onToggleTheme = viewModel::toggleTheme,
                            onSwitchProvider = viewModel::switchProvider,
                            onToggleOnlineOffline = viewModel::toggleOnlineOffline,
                            onSetOpenRouterKey = viewModel::setOpenRouterApiKey,
                            onSaveConfig = viewModel::saveInferenceConfig,
                            onOpenPermissionsStatus = { viewModel.navigateTo(NexusSection.PERMISSIONS) },
                            onReopenWizard = viewModel::reopenWizard,
                            modifier = contentModifier
                        )
                    }
                }
            }
        }

        if (useRail) {
            mainContent()
        } else {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet {
                        NexusDrawerContent(
                            selected = selectedSection,
                            pendingApprovals = pendingApprovals.size,
                            onSelect = { section ->
                                viewModel.navigateTo(section)
                                scope.launch { drawerState.close() }
                            }
                        )
                    }
                },
                content = mainContent
            )
        }

        if (showProotSetup) {
            val prootStatus = backendStatuses[com.example.nexus.terminal.ShellBackendType.INBUILT_PROOT_LINUX]
            if (prootStatus != null) {
                ProotSetupDialog(
                    backendStatus = prootStatus,
                    envSnapshot = prootEnvSnapshot,
                    onStartDownload = viewModel::downloadProotRootfs,
                    onPauseDownload = viewModel::pauseProotRootfs,
                    onCancelDownload = viewModel::cancelProotRootfs,
                    onVerifySha = viewModel::verifyProotSha,
                    onUpdateSpec = viewModel::updateProotSpec,
                    onRemoveEnvironment = viewModel::removeProotEnvironment,
                    onDismiss = viewModel::dismissProotSetup
                )
            }
        }

        val pendingLinuxApproval = pendingApprovals.firstOrNull { it.toolName == "linux_command" }
        if (pendingLinuxApproval != null) {
            LinuxCommandApprovalDialog(
                approval = pendingLinuxApproval,
                sharedWorkspacePath = sharedWorkspacePath,
                onApprove = { viewModel.resolveApproval(pendingLinuxApproval, approved = true) },
                onReject = { viewModel.resolveApproval(pendingLinuxApproval, approved = false) }
            )
        }
    }
}
