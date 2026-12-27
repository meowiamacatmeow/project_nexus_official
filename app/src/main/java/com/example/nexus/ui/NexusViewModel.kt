package com.example.nexus.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.nexus.agent.AgentCore
import com.example.nexus.ai.AiProviderLayer
import com.example.nexus.ai.AiStreamEvent
import com.example.nexus.ai.ChatTurn
import com.example.nexus.data.AgentTaskEntity
import com.example.nexus.data.AiProviderType
import com.example.nexus.data.AuditLogEntity
import com.example.nexus.data.ChatMessageEntity
import com.example.nexus.data.ConversationEntity
import com.example.nexus.data.CustomSkillEntity
import com.example.nexus.data.MemoryItemEntity
import com.example.nexus.data.NexusDatabase
import com.example.nexus.data.NexusSettings
import com.example.nexus.data.NexusSettingsStore
import com.example.nexus.data.NoteEntity
import com.example.nexus.data.ReminderEntity
import com.example.nexus.device.DeviceAdapter
import com.example.nexus.device.DeviceHardwareSnapshot
import com.example.nexus.memory.MemoryCategory
import com.example.nexus.memory.MemoryEngine
import com.example.nexus.models.EvaluatedModel
import com.example.nexus.models.GgufModelSpec
import com.example.nexus.models.LlamaServerStatus
import com.example.nexus.models.ModelManager
import com.example.nexus.models.TermuxBridge
import com.example.nexus.models.TermuxDispatchResult
import com.example.nexus.onboarding.LaunchableAppInfo
import com.example.nexus.onboarding.OnboardingState
import com.example.nexus.onboarding.OnboardingStep
import com.example.nexus.onboarding.SystemPermissionHelper
import com.example.nexus.onboarding.SystemPermissionSnapshot
import com.example.nexus.security.PendingApproval
import com.example.nexus.security.PermissionManager
import com.example.nexus.security.PermissionPolicy
import com.example.nexus.security.PermissionScope
import com.example.nexus.security.SecureKeyStore
import com.example.nexus.terminal.ExternalTermuxBackend
import com.example.nexus.terminal.KotlinSandboxBackend
import com.example.nexus.terminal.NexusShellEngine
import com.example.nexus.terminal.ProotEnvironmentManager
import com.example.nexus.terminal.ProotEnvironmentSnapshot
import com.example.nexus.terminal.ProotLinuxBackend
import com.example.nexus.terminal.ShellBackend
import com.example.nexus.terminal.ShellBackendStatus
import com.example.nexus.terminal.ShellBackendType
import com.example.nexus.terminal.TerminalLine
import com.example.nexus.tools.ToolDescriptor
import com.example.nexus.tools.ToolExecutionResult
import com.example.nexus.tools.ToolRegistry
import com.example.nexus.workspace.AndroidStorageAdapter
import com.example.nexus.workspace.SearchHit
import com.example.nexus.workspace.WorkspaceEntry
import com.example.nexus.workspace.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class NexusSection(val title: String) {
    DASHBOARD("Dashboard"),
    CHAT("AI Chat"),
    TASKS("Agent Tasks"),
    TOOLS("Tools & Skills"),
    WORKSPACE("Workspace"),
    TERMINAL("Terminal"),
    MODELS("Model Manager"),
    MEMORY("Memory"),
    HISTORY("History"),
    SECURITY("Security"),
    PERMISSIONS("Permissions"),
    SETTINGS("Settings")
}

sealed interface ChatUiState {
    data object Idle : ChatUiState
    data class Loading(val statusNote: String = "Streaming response...") : ChatUiState
    data class Streaming(val partialText: String, val modelLabel: String = "") : ChatUiState
    data class Error(val message: String, val retryPrompt: String? = null) : ChatUiState
}

data class FileEditorState(
    val path: String = "notes.txt",
    val content: String = "",
    val isAndroidStorage: Boolean = false,
    val isLoading: Boolean = false,
    val error: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class NexusViewModel(application: Application) : AndroidViewModel(application) {
    private val db = NexusDatabase.getInstance(application)
    private val settingsStore = NexusSettingsStore(application)
    private val secureKeyStore = SecureKeyStore(application)

    val aiProvider = AiProviderLayer()
    val permissionManager = PermissionManager(db.auditLogDao())
    val workspaceManager = WorkspaceManager(File(application.filesDir, "nexus_workspace"))
    val androidStorageAdapter = AndroidStorageAdapter(application)
    val memoryEngine = MemoryEngine(db.memoryDao())
    val deviceAdapter = DeviceAdapter(application)
    // Prefer app-external directory (zero runtime permission) so Termux can read .gguf files on Android 10.
    val modelManager = ModelManager(
        application.getExternalFilesDir("nexus_models") ?: File(application.filesDir, "nexus_models")
    )

    val defaultSharedWorkspaceDir: File = (
        application.getExternalFilesDir("nexus_shared_workspace")
            ?: File(application.filesDir, "nexus_shared_workspace")
        ).apply { if (!exists()) mkdirs() }

    private val _sharedWorkspacePath = MutableStateFlow(defaultSharedWorkspaceDir.absolutePath)
    val sharedWorkspacePath: StateFlow<String> = _sharedWorkspacePath.asStateFlow()

    val prootEnvManager = ProotEnvironmentManager(
        envDir = File(application.filesDir, "nexus_proot"),
        nativeLibDir = File(application.applicationInfo.nativeLibraryDir),
        supportedAbis = android.os.Build.SUPPORTED_ABIS?.toList().orEmpty()
    )

    val toolRegistry = ToolRegistry(
        permissionManager = permissionManager,
        workspaceManager = workspaceManager,
        androidStorageAdapter = androidStorageAdapter,
        memoryEngine = memoryEngine,
        deviceAdapter = deviceAdapter,
        noteDao = db.noteDao(),
        reminderDao = db.reminderDao(),
        customSkillDao = db.customSkillDao(),
        linuxCommandExecutor = { backendType, cmd ->
            executeLinuxCommandForAgent(backendType, cmd)
        }
    )

    val agentCore = AgentCore(
        aiProvider = aiProvider,
        toolRegistry = toolRegistry,
        permissionManager = permissionManager,
        agentTaskDao = db.agentTaskDao(),
        memoryEngine = memoryEngine
    )

    val shellEngine = NexusShellEngine(
        workspaceManager = workspaceManager,
        deviceAdapter = deviceAdapter,
        modelManager = modelManager,
        memoryEngine = memoryEngine,
        noteDao = db.noteDao(),
        reminderDao = db.reminderDao(),
        permissionManager = permissionManager,
        toolRegistry = toolRegistry,
        settingsProvider = { settings.value },
        termuxInstalledProvider = { _termuxInstalled.value },
        onServerStart = {
            val needsPerm = startLlamaViaTermux()
            if (needsPerm) "Termux RUN_COMMAND permission required. Grant it from Model Manager -> Start in Termux."
            else _statusBanner.value ?: "Dispatched start command to Termux."
        },
        onServerStop = {
            val needsPerm = stopLlamaViaTermux()
            if (needsPerm) "Termux RUN_COMMAND permission required. Grant it from Model Manager -> Stop."
            else _statusBanner.value ?: "Dispatched stop command to Termux."
        }
    )

    val kotlinSandboxBackend: KotlinSandboxBackend = KotlinSandboxBackend(shellEngine)
    val prootLinuxBackend: ProotLinuxBackend = ProotLinuxBackend(
        envManager = prootEnvManager,
        sharedWorkspaceDirProvider = { resolveSharedWorkspaceFile() },
        termuxAvailableProvider = { externalTermuxBackend.status.value.available }
    )
    val externalTermuxBackend: ExternalTermuxBackend = ExternalTermuxBackend(
        context = application,
        sharedWorkspacePathProvider = { _sharedWorkspacePath.value },
        prootAvailableProvider = { prootLinuxBackend.status.value.available }
    )

    private val shellBackends: Map<ShellBackendType, ShellBackend> = linkedMapOf(
        ShellBackendType.KOTLIN_SANDBOX to kotlinSandboxBackend,
        ShellBackendType.INBUILT_PROOT_LINUX to prootLinuxBackend,
        ShellBackendType.EXTERNAL_TERMUX to externalTermuxBackend
    )

    private val _activeShellBackend = MutableStateFlow(ShellBackendType.KOTLIN_SANDBOX)
    val activeShellBackend: StateFlow<ShellBackendType> = _activeShellBackend.asStateFlow()

    private val _backendStatuses = MutableStateFlow<Map<ShellBackendType, ShellBackendStatus>>(emptyMap())
    val backendStatuses: StateFlow<Map<ShellBackendType, ShellBackendStatus>> = _backendStatuses.asStateFlow()

    val prootEnvSnapshot: StateFlow<ProotEnvironmentSnapshot> = prootEnvManager.snapshot

    private val _showProotSetup = MutableStateFlow(false)
    val showProotSetup: StateFlow<Boolean> = _showProotSetup.asStateFlow()

    private val _selectedSection = MutableStateFlow(NexusSection.DASHBOARD)
    val selectedSection: StateFlow<NexusSection> = _selectedSection.asStateFlow()

    val settings: StateFlow<NexusSettings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, NexusSettings())

    val policies: StateFlow<Map<PermissionScope, PermissionPolicy>> = permissionManager.policies
    val pendingApprovals: StateFlow<List<PendingApproval>> = permissionManager.pendingApprovals

    val memories: StateFlow<List<MemoryItemEntity>> = memoryEngine.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val conversations: StateFlow<List<ConversationEntity>> = db.conversationDao().observeConversations()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _activeConversationId = MutableStateFlow<Long?>(null)
    val activeConversationId: StateFlow<Long?> = _activeConversationId.asStateFlow()

    val activeMessages: StateFlow<List<ChatMessageEntity>> = _activeConversationId
        .flatMapLatest { id ->
            if (id == null) flowOf(emptyList()) else db.conversationDao().observeMessages(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val notes: StateFlow<List<NoteEntity>> = db.noteDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val reminders: StateFlow<List<ReminderEntity>> = db.reminderDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val customSkills: StateFlow<List<CustomSkillEntity>> = db.customSkillDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val auditLogs: StateFlow<List<AuditLogEntity>> = db.auditLogDao().observeRecent()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val agentTasks: StateFlow<List<AgentTaskEntity>> = agentCore.observeTasks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isAgentRunning = MutableStateFlow(false)
    val isAgentRunning: StateFlow<Boolean> = _isAgentRunning.asStateFlow()

    private val _chatUiState = MutableStateFlow<ChatUiState>(ChatUiState.Idle)
    val chatUiState: StateFlow<ChatUiState> = _chatUiState.asStateFlow()

    private val _hardwareSnapshot = MutableStateFlow<DeviceHardwareSnapshot?>(null)
    val hardwareSnapshot: StateFlow<DeviceHardwareSnapshot?> = _hardwareSnapshot.asStateFlow()

    val evaluatedModels: StateFlow<List<EvaluatedModel>> = combine(
        _hardwareSnapshot,
        modelManager.activeStatuses,
        modelManager.verifiedHashes,
        modelManager.customModels
    ) { snap, _, _, _ ->
        if (snap == null) emptyList() else modelManager.evaluateModels(snap)
    }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _llamaServerStatus = MutableStateFlow<LlamaServerStatus?>(null)
    val llamaServerStatus: StateFlow<LlamaServerStatus?> = _llamaServerStatus.asStateFlow()

    private val _termuxInstalled = MutableStateFlow(false)
    val termuxInstalled: StateFlow<Boolean> = _termuxInstalled.asStateFlow()

    private val _currentWorkspacePath = MutableStateFlow("")
    val currentWorkspacePath: StateFlow<String> = _currentWorkspacePath.asStateFlow()

    private val _workspaceEntries = MutableStateFlow<List<WorkspaceEntry>>(emptyList())
    val workspaceEntries: StateFlow<List<WorkspaceEntry>> = _workspaceEntries.asStateFlow()

    private val _workspaceTotalFileCount = MutableStateFlow(0)
    val workspaceTotalFileCount: StateFlow<Int> = _workspaceTotalFileCount.asStateFlow()

    private val _workspaceSearchHits = MutableStateFlow<List<SearchHit>>(emptyList())
    val workspaceSearchHits: StateFlow<List<SearchHit>> = _workspaceSearchHits.asStateFlow()

    private val _currentAndroidPath = MutableStateFlow("")
    val currentAndroidPath: StateFlow<String> = _currentAndroidPath.asStateFlow()

    private val _androidStorageEntries = MutableStateFlow<List<WorkspaceEntry>>(emptyList())
    val androidStorageEntries: StateFlow<List<WorkspaceEntry>> = _androidStorageEntries.asStateFlow()

    private val _androidSearchHits = MutableStateFlow<List<SearchHit>>(emptyList())
    val androidSearchHits: StateFlow<List<SearchHit>> = _androidSearchHits.asStateFlow()

    private val _androidFolderLabel = MutableStateFlow(androidStorageAdapter.getSafTreeLabel())
    val androidFolderLabel: StateFlow<String> = _androidFolderLabel.asStateFlow()

    private val _isSafLinked = MutableStateFlow(false)
    val isSafLinked: StateFlow<Boolean> = _isSafLinked.asStateFlow()

    private val _fileEditor = MutableStateFlow(FileEditorState())
    val fileEditor: StateFlow<FileEditorState> = _fileEditor.asStateFlow()

    private val _toolOutput = MutableStateFlow("")
    val toolOutput: StateFlow<String> = _toolOutput.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _openRouterKeyPresent = MutableStateFlow(false)
    val openRouterKeyPresent: StateFlow<Boolean> = _openRouterKeyPresent.asStateFlow()

    private val _openRouterKeyPersisted = MutableStateFlow(false)
    val openRouterKeyPersisted: StateFlow<Boolean> = _openRouterKeyPersisted.asStateFlow()

    private val _terminalLines = MutableStateFlow<List<TerminalLine>>(shellEngine.welcomeBannerLines())
    val terminalLines: StateFlow<List<TerminalLine>> = _terminalLines.asStateFlow()

    private val _terminalCwd = MutableStateFlow(shellEngine.displayPromptPath())
    val terminalCwd: StateFlow<String> = _terminalCwd.asStateFlow()

    private val _terminalHistory = MutableStateFlow<List<String>>(emptyList())
    val terminalHistory: StateFlow<List<String>> = _terminalHistory.asStateFlow()

    private val _terminalCompletions = MutableStateFlow<List<String>>(emptyList())
    val terminalCompletions: StateFlow<List<String>> = _terminalCompletions.asStateFlow()

    private val _terminalRunning = MutableStateFlow(false)
    val terminalRunning: StateFlow<Boolean> = _terminalRunning.asStateFlow()

    private val _settingsLoaded = MutableStateFlow(false)
    val settingsLoaded: StateFlow<Boolean> = _settingsLoaded.asStateFlow()

    private val _onboardingState = MutableStateFlow(OnboardingState())
    val onboardingState: StateFlow<OnboardingState> = _onboardingState.asStateFlow()

    private val _wizardVisible = MutableStateFlow(false)
    val wizardVisible: StateFlow<Boolean> = _wizardVisible.asStateFlow()

    private val _systemPermissions = MutableStateFlow(
        SystemPermissionHelper.inspectAll(
            context = application,
            workspaceSafLinked = false,
            workspaceFolderLabel = androidStorageAdapter.getSafTreeLabel()
        )
    )
    val systemPermissions: StateFlow<SystemPermissionSnapshot> = _systemPermissions.asStateFlow()

    private val _launchableApps = MutableStateFlow<List<LaunchableAppInfo>>(emptyList())
    val launchableApps: StateFlow<List<LaunchableAppInfo>> = _launchableApps.asStateFlow()

    private var chatJob: Job? = null
    private var defaultProviderResolved = false
    private var onboardingHydrated = false
    private var launchableAppsLoaded = false

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val savedKey = secureKeyStore.loadOpenRouterKey()
            if (savedKey.isNotBlank()) {
                aiProvider.setOpenRouterApiKey(savedKey)
                _openRouterKeyPresent.value = true
                _openRouterKeyPersisted.value = true
            }
        }
        viewModelScope.launch {
            settingsStore.settingsFlow.collect { s ->
                permissionManager.loadPolicies(s.permissionPoliciesRaw)
                if (!defaultProviderResolved) {
                    defaultProviderResolved = true
                    if (!s.providerExplicitlySet) {
                        val hasLocal = withContext(Dispatchers.IO) { modelManager.hasRegisteredLocalModel() }
                        val resolved = NexusSettingsStore.resolveDefaultProvider(
                            hasRegisteredLocalModel = hasLocal,
                            hasExplicitChoice = false,
                            savedProvider = s.providerType
                        )
                        if (resolved != s.providerType) {
                            settingsStore.updateProvider(resolved, explicit = false)
                        }
                    }
                }
                val uriStr = s.androidSafTreeUri
                if (uriStr.isNotBlank() && !androidStorageAdapter.hasPersistedReadPermission(uriStr)) {
                    androidStorageAdapter.setSafTreeUri("")
                    settingsStore.updateSafTreeUri("")
                    _isSafLinked.value = false
                    _androidFolderLabel.value = androidStorageAdapter.getSafTreeLabel()
                    _statusBanner.value = "Previous SAF folder permission expired. Please re-link in Workspace."
                } else {
                    androidStorageAdapter.setSafTreeUri(uriStr)
                    _isSafLinked.value = androidStorageAdapter.isSafLinked()
                    _androidFolderLabel.value = androidStorageAdapter.getSafTreeLabel()
                }
                if (!onboardingHydrated) {
                    onboardingHydrated = true
                    _onboardingState.value = OnboardingState(
                        completed = s.onboardingCompleted,
                        currentStep = OnboardingStep.fromIndex(s.onboardingCurrentStep),
                        skippedSteps = OnboardingState.parseSkippedSteps(s.onboardingSkippedStepsRaw),
                        allowedAppPackages = OnboardingState.parseAllowedPackages(s.allowedAppPackagesRaw)
                    )
                    val restoredBackend = ShellBackendType.fromStored(s.shellBackend)
                    _activeShellBackend.value = restoredBackend
                    if (s.sharedWorkspacePath.isNotBlank()) {
                        _sharedWorkspacePath.value = s.sharedWorkspacePath
                    }
                    _terminalLines.value = (shellBackends[restoredBackend] ?: kotlinSandboxBackend).welcomeLines()
                    _terminalCwd.value = (shellBackends[restoredBackend] ?: kotlinSandboxBackend).displayPromptPath()
                    _settingsLoaded.value = true
                    refreshShellBackends()
                }
                refreshSystemPermissions()
            }
        }
        viewModelScope.launch {
            modelManager.lastError.collect { err ->
                if (!err.isNullOrBlank()) {
                    _statusBanner.value = err
                    modelManager.clearError()
                }
            }
        }
        seedInitialWorkspaceIfEmpty()
        refreshHardwareAndModels()
        refreshWorkspace()
    }

    private fun seedInitialWorkspaceIfEmpty() {
        viewModelScope.launch(Dispatchers.IO) {
            if (workspaceManager.list().isEmpty()) {
                workspaceManager.writeFile(
                    "README.txt",
                    "NEXUS Sandboxed Workspace\nPath-traversal protected local agent directory.\n"
                )
                workspaceManager.writeFile(
                    "sample_script.nx",
                    "# Sandboxed NEXUS script (5s timeout)\nSET base 128 * 4\nECHO Initializing workspace check (base=\$base)\nCALC \$base + 512\nLIST\n"
                )
                refreshWorkspace()
            }
        }
    }

    fun navigateTo(section: NexusSection) {
        _selectedSection.value = section
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    fun showBanner(message: String) {
        _statusBanner.value = message
    }

    fun toggleTheme() {
        viewModelScope.launch {
            settingsStore.updateDarkTheme(!settings.value.darkTheme)
        }
    }

    fun switchProvider(provider: AiProviderType) {
        viewModelScope.launch {
            settingsStore.updateProvider(provider, explicit = true)
            permissionManager.recordAudit("provider_switch", "system", "ALLOWED", "Switched AI provider to ${provider.displayName}")
        }
    }

    fun toggleOnlineOffline() {
        viewModelScope.launch {
            val current = settings.value
            val target = NexusSettingsStore.toggleOnlineOfflineTarget(current)
            settingsStore.updateProvider(target, explicit = true)
            permissionManager.recordAudit("mode_toggle", "system", "ALLOWED", "Toggled provider to ${target.displayName}")
            _statusBanner.value = if (target.isLocal) {
                val hasLocal = withContext(Dispatchers.IO) { modelManager.hasRegisteredLocalModel() }
                if (hasLocal) "Switched to Offline (${target.displayName})."
                else "Switched to Offline (${target.displayName}). Download a .gguf model in Model Manager."
            } else {
                "Switched to Online (${target.displayName})."
            }
        }
    }

    fun setOpenRouterApiKey(key: String) {
        val clean = key.trim()
        aiProvider.setOpenRouterApiKey(clean)
        _openRouterKeyPresent.value = aiProvider.hasOpenRouterApiKey()
        viewModelScope.launch {
            val persisted = withContext(Dispatchers.IO) {
                if (clean.isEmpty()) {
                    secureKeyStore.clearOpenRouterKey()
                    false
                } else {
                    secureKeyStore.saveOpenRouterKey(clean)
                }
            }
            _openRouterKeyPersisted.value = persisted
            _statusBanner.value = when {
                clean.isEmpty() -> "OpenRouter API key cleared from memory and encrypted storage."
                persisted -> "OpenRouter API key saved encrypted via Android Keystore."
                else -> "Keystore unavailable; key kept in RAM for this session only (never written in plaintext)."
            }
        }
    }

    fun saveInferenceConfig(
        geminiModel: String,
        openRouterModel: String,
        localLlamaUrl: String,
        localLlamaModel: String,
        systemPrompt: String,
        temperature: Float,
        maxTokens: Int,
        injectMemory: Boolean
    ) {
        viewModelScope.launch {
            settingsStore.updateInferenceConfig(
                geminiModel = AiProviderLayer.normalizeGeminiModel(geminiModel),
                openRouterModel = openRouterModel.trim(),
                localLlamaUrl = localLlamaUrl.trim().trimEnd('/'),
                localLlamaModel = localLlamaModel.trim(),
                systemPrompt = systemPrompt,
                temperature = temperature,
                maxTokens = maxTokens,
                injectMemory = injectMemory
            )
            _statusBanner.value = if (AiProviderLayer.isNonLoopbackCleartext(localLlamaUrl)) {
                "Saved. Note: cleartext HTTP is only allowed for 127.0.0.1 / localhost."
            } else {
                "Settings saved locally."
            }
        }
    }

    fun refreshHardwareAndModels() {
        viewModelScope.launch(Dispatchers.IO) {
            val s = settings.value
            val snap = deviceAdapter.scan(s.localLlamaUrl)
            _hardwareSnapshot.value = snap
            _termuxInstalled.value = TermuxBridge.isTermuxInstalled(getApplication())
            _llamaServerStatus.value = modelManager.checkLlamaServerHealth(s.localLlamaUrl)
        }
    }

    fun startNewConversation() {
        _activeConversationId.value = null
        _chatUiState.value = ChatUiState.Idle
    }

    fun selectConversation(id: Long) {
        _activeConversationId.value = id
        _chatUiState.value = ChatUiState.Idle
        _selectedSection.value = NexusSection.CHAT
    }

    fun deleteConversation(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            db.conversationDao().deleteMessagesForConversation(id)
            db.conversationDao().deleteConversation(id)
            if (_activeConversationId.value == id) {
                _activeConversationId.value = null
            }
        }
    }

    fun sendChatMessage(prompt: String, isRetry: Boolean = false) {
        val clean = prompt.trim()
        if (clean.isBlank()) return
        chatJob?.cancel()
        chatJob = viewModelScope.launch {
            val s = settings.value
            val existingConvId = _activeConversationId.value
            val activeModelLabel = when (s.providerType) {
                AiProviderType.GEMINI_CLOUD -> s.geminiModel
                AiProviderType.OPENROUTER_CLOUD -> s.openRouterModel
                AiProviderType.LOCAL_LLAMA_CPP -> s.localLlamaModel
            }
            val convId = existingConvId ?: withContext(Dispatchers.IO) {
                val newId = db.conversationDao().insertConversation(
                    ConversationEntity(
                        title = clean.take(42),
                        providerName = s.providerType.displayName,
                        modelName = activeModelLabel
                    )
                )
                _activeConversationId.value = newId
                newId
            }

            val historyBefore = withContext(Dispatchers.IO) {
                db.conversationDao().getMessagesOnce(convId).map {
                    ChatTurn(it.role, it.content)
                }
            }

            val shouldInsertUserMsg = !(isRetry && historyBefore.lastOrNull()?.role == "user" && historyBefore.lastOrNull()?.content == clean)
            if (shouldInsertUserMsg) {
                withContext(Dispatchers.IO) {
                    db.conversationDao().insertMessage(
                        ChatMessageEntity(conversationId = convId, role = "user", content = clean)
                    )
                    if (existingConvId != null) {
                        db.conversationDao().touchConversation(convId, System.currentTimeMillis())
                    }
                }
            }

            val effectiveHistory = if (shouldInsertUserMsg) historyBefore else historyBefore.dropLast(1)

            val memoryContext = if (s.injectMemoryContext) {
                withContext(Dispatchers.IO) { memoryEngine.retrieveContextForPrompt(clean, maxItems = 4) }
            } else ""

            _chatUiState.value = ChatUiState.Loading()
            val accumulated = StringBuilder()
            var streamingModelLabel = activeModelLabel

            aiProvider.streamChat(s, effectiveHistory, clean, memoryContext).collect { event ->
                when (event) {
                    is AiStreamEvent.Reset -> {
                        accumulated.setLength(0)
                        streamingModelLabel = event.modelName
                        _chatUiState.value = ChatUiState.Loading(event.reason)
                    }
                    is AiStreamEvent.Chunk -> {
                        accumulated.append(event.delta)
                        _chatUiState.value = ChatUiState.Streaming(accumulated.toString(), streamingModelLabel)
                    }
                    is AiStreamEvent.Completed -> {
                        withContext(Dispatchers.IO) {
                            db.conversationDao().insertMessage(
                                ChatMessageEntity(
                                    conversationId = convId,
                                    role = "assistant",
                                    content = event.fullText
                                )
                            )
                            db.conversationDao().touchConversation(convId, System.currentTimeMillis())
                        }
                        _chatUiState.value = ChatUiState.Idle
                    }
                    is AiStreamEvent.Failed -> {
                        _chatUiState.value = ChatUiState.Error(
                            message = "[${event.errorType.name}] ${event.message}",
                            retryPrompt = clean
                        )
                    }
                }
            }
        }
    }

    fun stopStreamingChat() {
        chatJob?.cancel()
        _chatUiState.value = ChatUiState.Idle
    }

    fun runAgentGoal(goal: String, forceDeterministic: Boolean = false) {
        val clean = goal.trim()
        if (clean.isBlank() || _isAgentRunning.value) return
        viewModelScope.launch {
            _isAgentRunning.value = true
            try {
                agentCore.runGoal(clean, settings.value, forceDeterministic = forceDeterministic)
                refreshWorkspace()
            } finally {
                _isAgentRunning.value = false
            }
        }
    }

    fun deleteAgentTask(id: Long) {
        viewModelScope.launch {
            agentCore.deleteTask(id)
        }
    }

    fun resolveApproval(approval: PendingApproval, approved: Boolean) {
        viewModelScope.launch {
            val linkedTask = approval.taskId?.let { tid -> agentCore.getTaskById(tid) }
            if (linkedTask != null) {
                _isAgentRunning.value = true
                try {
                    agentCore.resumeAfterApproval(linkedTask, approval.id, approved, settings.value)
                    refreshWorkspace()
                } finally {
                    _isAgentRunning.value = false
                }
            } else {
                if (!approved) {
                    permissionManager.rejectApproval(approval.id)
                    _statusBanner.value = "Rejected ${approval.toolName}."
                } else {
                    permissionManager.consumeApproval(approval.id)
                    permissionManager.recordAudit(approval.toolName, approval.scope.key, "APPROVED", approval.summary)
                    val res = toolRegistry.invoke(
                        toolName = approval.toolName,
                        params = approval.params,
                        bypassApproval = true,
                        llamaUrl = settings.value.localLlamaUrl
                    )
                    _toolOutput.value = when (res) {
                        is ToolExecutionResult.Success -> res.output
                        is ToolExecutionResult.Denied -> "DENIED: ${res.reason}"
                        is ToolExecutionResult.Error -> "ERROR: ${res.message}"
                        is ToolExecutionResult.AwaitingApproval -> res.reason
                    }
                    refreshWorkspace()
                }
            }
        }
    }

    fun invokeTool(toolName: String, params: Map<String, String>) {
        viewModelScope.launch {
            val res = toolRegistry.invoke(
                toolName = toolName,
                params = params,
                bypassApproval = false,
                llamaUrl = settings.value.localLlamaUrl
            )
            _toolOutput.value = when (res) {
                is ToolExecutionResult.Success -> res.output
                is ToolExecutionResult.AwaitingApproval -> {
                    _statusBanner.value = "Approval queued for $toolName"
                    "AWAITING APPROVAL: ${res.reason} (Approve in Security or Top Bar)"
                }
                is ToolExecutionResult.Denied -> "DENIED: ${res.reason}"
                is ToolExecutionResult.Error -> "ERROR: ${res.message}"
            }
            refreshWorkspace()
        }
    }

    fun clearToolOutput() {
        _toolOutput.value = ""
    }

    fun addCustomSkill(name: String, description: String, scope: PermissionScope, template: String) {
        if (name.isBlank() || template.isBlank()) return
        val sanitized = name.trim().lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')
        if (sanitized.isBlank() || toolRegistry.builtInTools.any { it.name == sanitized }) {
            _statusBanner.value = "Choose a unique skill name that does not conflict with a built-in tool."
            return
        }
        val safeScope = if (scope.locked) PermissionScope.TASK_MANAGE else scope
        viewModelScope.launch(Dispatchers.IO) {
            db.customSkillDao().insert(
                CustomSkillEntity(
                    name = sanitized,
                    description = description.trim().ifBlank { "Custom NEXUS skill" },
                    scope = safeScope.key,
                    template = template.trim()
                )
            )
        }
    }

    fun deleteCustomSkill(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            db.customSkillDao().deleteById(id)
        }
    }

    fun setPermissionPolicy(scope: PermissionScope, policy: PermissionPolicy, fromWizard: Boolean = false) {
        viewModelScope.launch {
            val ok = permissionManager.setPolicy(scope, policy, fromWizard = fromWizard)
            if (ok) {
                settingsStore.updatePermissionPoliciesRaw(permissionManager.serializePolicies())
            } else {
                _statusBanner.value = when {
                    scope.locked -> "${scope.label} is permanently locked to DENY."
                    scope.risky && policy == PermissionPolicy.ALLOW ->
                        "${scope.label} is a risky action and must stay on ASK or DENY."
                    else -> "Policy change rejected for ${scope.label}."
                }
            }
        }
    }

    fun restoreSafetyDefaults() {
        viewModelScope.launch {
            permissionManager.resetToSafetyDefaults()
            settingsStore.updatePermissionPoliciesRaw(permissionManager.serializePolicies())
            _statusBanner.value = "Restored least-privilege safety defaults (risky actions set to ASK, shell_exec locked to DENY)."
        }
    }

    fun refreshSystemPermissions() {
        val app = getApplication<Application>()
        val safLinked = _isSafLinked.value
        _systemPermissions.value = SystemPermissionHelper.inspectAll(
            context = app,
            workspaceSafLinked = safLinked,
            workspaceFolderLabel = _androidFolderLabel.value
        )
        _termuxInstalled.value = TermuxBridge.isTermuxInstalled(app)
        if (!launchableAppsLoaded) {
            launchableAppsLoaded = true
            viewModelScope.launch(Dispatchers.IO) {
                _launchableApps.value = SystemPermissionHelper.listLaunchableApps(app)
            }
        }
    }

    fun openWizardAtStep(step: OnboardingStep) {
        _onboardingState.value = _onboardingState.value.reopenedAt(step)
        _wizardVisible.value = true
        refreshSystemPermissions()
    }

    fun reopenWizard() {
        openWizardAtStep(OnboardingStep.WELCOME)
    }

    fun dismissWizard() {
        if (_onboardingState.value.completed) {
            _wizardVisible.value = false
        }
    }

    fun selectWizardStep(step: OnboardingStep) {
        val updated = _onboardingState.value.copy(currentStep = step)
        _onboardingState.value = updated
        persistOnboarding(updated)
    }

    fun wizardNext() {
        val updated = _onboardingState.value.withNext()
        _onboardingState.value = updated
        if (updated.completed) {
            _wizardVisible.value = false
        }
        persistOnboarding(updated)
    }

    fun wizardBack() {
        val updated = _onboardingState.value.withBack()
        _onboardingState.value = updated
        persistOnboarding(updated)
    }

    fun wizardSkipStep() {
        val updated = _onboardingState.value.withSkipCurrent()
        _onboardingState.value = updated
        if (updated.completed) {
            _wizardVisible.value = false
        }
        persistOnboarding(updated)
    }

    fun markWizardStepCompleted(step: OnboardingStep) {
        val updated = _onboardingState.value.withStepCompleted(step)
        _onboardingState.value = updated
        persistOnboarding(updated)
    }

    fun toggleAllowedAppPackage(packageName: String, allowed: Boolean) {
        val updated = _onboardingState.value.withAppToggled(packageName, allowed)
        _onboardingState.value = updated
        viewModelScope.launch {
            settingsStore.updateAllowedAppPackagesRaw(
                OnboardingState.serializeAllowedPackages(updated.allowedAppPackages)
            )
        }
    }

    private fun persistOnboarding(state: OnboardingState) {
        viewModelScope.launch {
            settingsStore.updateOnboardingState(
                completed = state.completed,
                currentStep = state.currentStep.ordinal,
                skippedStepsRaw = OnboardingState.serializeSkippedSteps(state.skippedSteps)
            )
        }
    }

    fun refreshWorkspace(wsSubPath: String = _currentWorkspacePath.value, androidSubPath: String = _currentAndroidPath.value) {
        viewModelScope.launch(Dispatchers.IO) {
            _workspaceEntries.value = runCatching { workspaceManager.list(wsSubPath) }.getOrDefault(emptyList())
            _workspaceTotalFileCount.value = runCatching { workspaceManager.stats().first }.getOrDefault(0)
            _androidStorageEntries.value = runCatching { androidStorageAdapter.listFiles(androidSubPath) }.getOrDefault(emptyList())
            _isSafLinked.value = androidStorageAdapter.isSafLinked()
            _androidFolderLabel.value = androidStorageAdapter.getSafTreeLabel()
        }
    }

    fun openWorkspaceDirectory(relativePath: String) {
        _currentWorkspacePath.value = relativePath
        refreshWorkspace(wsSubPath = relativePath)
    }

    fun navigateWorkspaceUp() {
        val current = _currentWorkspacePath.value
        val parent = if (current.contains('/')) current.substringBeforeLast('/') else ""
        openWorkspaceDirectory(parent)
    }

    fun openAndroidDirectory(relativePath: String) {
        _currentAndroidPath.value = relativePath
        refreshWorkspace(androidSubPath = relativePath)
    }

    fun navigateAndroidUp() {
        val current = _currentAndroidPath.value
        val parent = if (current.contains('/')) current.substringBeforeLast('/') else ""
        openAndroidDirectory(parent)
    }

    fun searchWorkspace(query: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _workspaceSearchHits.value = workspaceManager.search(query)
        }
    }

    fun searchAndroidStorage(query: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _androidSearchHits.value = androidStorageAdapter.search(query)
        }
    }

    fun updateEditorPath(path: String) {
        _fileEditor.value = _fileEditor.value.copy(path = path, error = null)
    }

    fun updateEditorContent(content: String) {
        _fileEditor.value = _fileEditor.value.copy(content = content, error = null)
    }

    fun openFileAsync(relativePath: String, isAndroidStorage: Boolean) {
        _fileEditor.value = FileEditorState(
            path = relativePath,
            content = "",
            isAndroidStorage = isAndroidStorage,
            isLoading = true,
            error = null
        )
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                if (isAndroidStorage) androidStorageAdapter.readFile(relativePath)
                else workspaceManager.readFile(relativePath)
            }
            _fileEditor.value = result.fold(
                onSuccess = { text ->
                    FileEditorState(
                        path = relativePath,
                        content = text,
                        isAndroidStorage = isAndroidStorage,
                        isLoading = false
                    )
                },
                onFailure = { err ->
                    FileEditorState(
                        path = relativePath,
                        content = "",
                        isAndroidStorage = isAndroidStorage,
                        isLoading = false,
                        error = err.localizedMessage ?: "Failed to read file."
                    )
                }
            )
        }
    }

    fun writeWorkspaceFileGated(path: String, content: String) {
        val fullPath = joinPath(_currentWorkspacePath.value, path)
        invokeTool("workspace_write", mapOf("path" to fullPath, "content" to content))
    }

    fun createWorkspaceFolderGated(folderName: String) {
        val fullPath = joinPath(_currentWorkspacePath.value, folderName)
        invokeTool("workspace_mkdir", mapOf("path" to fullPath))
    }

    fun deleteWorkspaceEntryGated(path: String) {
        invokeTool("workspace_delete", mapOf("path" to path))
    }

    fun writeAndroidFileGated(path: String, content: String) {
        val fullPath = joinPath(_currentAndroidPath.value, path)
        invokeTool("android_write", mapOf("path" to fullPath, "content" to content))
    }

    private fun joinPath(dir: String, child: String): String {
        val c = child.trim().trimStart('/')
        if (dir.isBlank() || c.contains('/')) return c
        return "$dir/$c"
    }

    fun linkSafDirectory(uri: Uri) {
        viewModelScope.launch {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching {
                getApplication<Application>().contentResolver.takePersistableUriPermission(uri, flags)
            }.onFailure {
                runCatching {
                    getApplication<Application>().contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            settingsStore.updateSafTreeUri(uri.toString())
            androidStorageAdapter.setSafTreeUri(uri.toString())
            _currentAndroidPath.value = ""
            _isSafLinked.value = true
            _androidFolderLabel.value = androidStorageAdapter.getSafTreeLabel()
            refreshWorkspace(androidSubPath = "")
            _statusBanner.value = "Linked Android SAF folder with persisted permission."
        }
    }

    fun unlinkSafDirectory() {
        viewModelScope.launch {
            val currentUri = settings.value.androidSafTreeUri
            if (currentUri.isNotBlank()) {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                runCatching {
                    getApplication<Application>().contentResolver.releasePersistableUriPermission(Uri.parse(currentUri), flags)
                }
            }
            settingsStore.updateSafTreeUri("")
            androidStorageAdapter.setSafTreeUri("")
            _currentAndroidPath.value = ""
            _androidSearchHits.value = emptyList()
            _isSafLinked.value = false
            _androidFolderLabel.value = androidStorageAdapter.getSafTreeLabel()
            refreshWorkspace(androidSubPath = "")
            _statusBanner.value = "Unlinked SAF folder; returned to App Documents sandbox."
        }
    }

    fun addMemory(category: MemoryCategory, title: String, content: String, tags: String) {
        if (title.isBlank() || content.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            memoryEngine.addMemory(category, title, content, tags)
        }
    }

    fun updateMemory(item: MemoryItemEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            memoryEngine.updateMemory(item)
        }
    }

    fun deleteMemory(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            memoryEngine.deleteMemory(id)
        }
    }

    fun addNote(title: String, body: String) {
        if (body.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            db.noteDao().insert(NoteEntity(title = title.ifBlank { "Note" }, body = body))
        }
    }

    fun deleteNote(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { db.noteDao().deleteById(id) }
    }

    fun addReminder(title: String, dueHint: String) {
        if (title.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            db.reminderDao().insert(ReminderEntity(title = title, dueHint = dueHint))
        }
    }

    fun toggleReminder(reminder: ReminderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            db.reminderDao().setCompleted(reminder.id, !reminder.completed)
        }
    }

    fun deleteReminder(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { db.reminderDao().deleteById(id) }
    }

    fun downloadModel(spec: GgufModelSpec) {
        if (modelManager.isDownloadActive(spec.id)) {
            _statusBanner.value = "${spec.name} is already downloading."
            return
        }
        val job = viewModelScope.launch {
            modelManager.downloadModel(spec)
            val installed = withContext(Dispatchers.IO) { modelManager.getInstalledModelFile(spec.filename) != null }
            val s = settings.value
            if (installed && !s.providerExplicitlySet && !s.providerType.isLocal) {
                settingsStore.updateLocalModelSelection(spec.filename, switchToLocalProvider = false)
                settingsStore.updateProvider(AiProviderType.LOCAL_LLAMA_CPP, explicit = false)
                _statusBanner.value = "Verified & installed ${spec.name}. Switched to offline Local llama.cpp."
            }
        }
        modelManager.registerJob(spec.id, job)
    }

    fun pauseModelDownload(modelId: String) {
        modelManager.pauseDownload(modelId)
    }

    fun cancelOrDeleteModel(spec: GgufModelSpec) {
        modelManager.cancelAndRemoveDownload(spec)
    }

    fun addCustomModelUrl(name: String, url: String, sizeMb: Long, minRamMb: Long, expectedSha256: String = "") {
        if (url.isBlank()) return
        val beforeCount = modelManager.catalog().size
        val added = modelManager.addCustomDirectUrl(name, url, sizeMb, minRamMb, expectedSha256)
        if (added != null && modelManager.catalog().size > beforeCount) {
            _statusBanner.value = "Added ${added.name} to catalog."
        }
    }

    fun verifyModelHash(spec: GgufModelSpec) {
        viewModelScope.launch {
            val result = modelManager.verifySha256(spec)
            _statusBanner.value = if (result != null) {
                "SHA-256 [${result.status.name}]: ${result.sha256.take(24)}..."
            } else {
                "Model file not installed."
            }
        }
    }

    fun useLocalModel(spec: GgufModelSpec, switchToLocal: Boolean = true) {
        viewModelScope.launch {
            settingsStore.updateLocalModelSelection(spec.filename, switchToLocal)
            _statusBanner.value = if (switchToLocal) {
                "Switched to Local llama.cpp (${spec.filename})."
            } else {
                "Selected local model ${spec.filename}."
            }
        }
    }

    private fun configuredLlamaPort(): Int {
        return Regex(":(\\d+)").find(settings.value.localLlamaUrl)
            ?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1024, 65535) ?: 8080
    }

    fun buildTermuxCommand(spec: GgufModelSpec): String {
        return modelManager.buildTermuxLaunchCommand(spec, configuredLlamaPort())
    }

    /**
     * Dispatches Termux RUN_COMMAND to start llama-server.
     * Returns true if the caller must request [TermuxBridge.PERMISSION_RUN_COMMAND] first.
     */
    fun startLlamaViaTermux(modelFilename: String = settings.value.localLlamaModel): Boolean {
        val app = getApplication<Application>()
        if (!TermuxBridge.isTermuxInstalled(app)) {
            _statusBanner.value = "Termux is not installed. Install Termux or use Copy Cmd."
            return false
        }
        if (!TermuxBridge.hasRunCommandPermission(app)) {
            return true
        }
        val cleanName = modelFilename.trim()
        val file = modelManager.getInstalledModelFile(cleanName)
        if (file == null) {
            _statusBanner.value = "Model '$cleanName' is not downloaded yet. Download or verify it first."
            return false
        }
        when (val res = TermuxBridge.startLlamaServer(app, file.absolutePath, configuredLlamaPort())) {
            is TermuxDispatchResult.Dispatched -> {
                _statusBanner.value = res.message
                viewModelScope.launch {
                    permissionManager.recordAudit("termux_start_llama", "system", "ALLOWED", file.name)
                    delay(2500L)
                    checkLlamaServer()
                }
            }
            TermuxDispatchResult.TermuxNotInstalled -> _statusBanner.value = "Termux is not installed."
            TermuxDispatchResult.PermissionRequired -> return true
            is TermuxDispatchResult.AllowExternalAppsRejected -> _statusBanner.value = res.message
            is TermuxDispatchResult.Error -> _statusBanner.value = res.message
        }
        return false
    }

    /**
     * Dispatches Termux RUN_COMMAND to stop llama-server.
     * Returns true if the caller must request [TermuxBridge.PERMISSION_RUN_COMMAND] first.
     */
    fun stopLlamaViaTermux(): Boolean {
        val app = getApplication<Application>()
        if (!TermuxBridge.isTermuxInstalled(app)) {
            _statusBanner.value = "Termux is not installed."
            return false
        }
        if (!TermuxBridge.hasRunCommandPermission(app)) {
            return true
        }
        when (val res = TermuxBridge.stopLlamaServer(app)) {
            is TermuxDispatchResult.Dispatched -> {
                _statusBanner.value = res.message
                viewModelScope.launch {
                    permissionManager.recordAudit("termux_stop_llama", "system", "ALLOWED", "Stopped llama-server")
                    delay(1200L)
                    checkLlamaServer()
                }
            }
            TermuxDispatchResult.TermuxNotInstalled -> _statusBanner.value = "Termux is not installed."
            TermuxDispatchResult.PermissionRequired -> return true
            is TermuxDispatchResult.AllowExternalAppsRejected -> _statusBanner.value = res.message
            is TermuxDispatchResult.Error -> _statusBanner.value = res.message
        }
        return false
    }

    fun checkLlamaServer() {
        viewModelScope.launch {
            val status = modelManager.checkLlamaServerHealth(settings.value.localLlamaUrl)
            _llamaServerStatus.value = status
            _termuxInstalled.value = TermuxBridge.isTermuxInstalled(getApplication())
            _statusBanner.value = status.message
        }
    }

    fun getBuiltInTools(): List<ToolDescriptor> = toolRegistry.builtInTools

    private fun resolveSharedWorkspaceFile(): File {
        val configured = _sharedWorkspacePath.value.trim()
        if (configured.startsWith("/") && File(configured).let { it.exists() || it.parentFile?.canWrite() == true }) {
            return File(configured).apply { if (!exists()) mkdirs() }
        }
        return defaultSharedWorkspaceDir
    }

    private suspend fun executeLinuxCommandForAgent(backendType: ShellBackendType, command: String): String {
        val backend = shellBackends[backendType]
            ?: throw IllegalStateException("Unsupported backend: $backendType")
        if (!backendType.allowsAgentLinuxCommand) {
            throw SecurityException("linux_command cannot target ${backendType.displayName}.")
        }
        val st = backend.checkAvailability()
        refreshShellBackends()
        if (!st.available) {
            throw IllegalStateException("${backendType.displayName} unavailable: ${st.summary}")
        }
        val result = backend.run(command)
        return result.lines.drop(1).joinToString("\n") { it.text }.ifBlank { "(exit ${result.exitCode})" }
    }

    fun selectShellBackend(type: ShellBackendType) {
        if (_activeShellBackend.value == type) return
        _activeShellBackend.value = type
        val backend = shellBackends[type] ?: kotlinSandboxBackend
        _terminalLines.value = backend.welcomeLines()
        _terminalCwd.value = backend.displayPromptPath()
        _terminalCompletions.value = emptyList()
        viewModelScope.launch {
            settingsStore.updateShellBackend(type.name)
            refreshShellBackends()
        }
    }

    fun refreshShellBackends() {
        viewModelScope.launch(Dispatchers.IO) {
            prootEnvManager.refreshSnapshot(_sharedWorkspacePath.value)
            val map = linkedMapOf<ShellBackendType, ShellBackendStatus>()
            // Refresh Termux & proot before computing fallback suggestions
            map[ShellBackendType.KOTLIN_SANDBOX] = kotlinSandboxBackend.checkAvailability()
            map[ShellBackendType.EXTERNAL_TERMUX] = externalTermuxBackend.checkAvailability()
            map[ShellBackendType.INBUILT_PROOT_LINUX] = prootLinuxBackend.checkAvailability()
            _backendStatuses.value = map
        }
    }

    fun openProotSetup() {
        prootEnvManager.refreshSnapshot(_sharedWorkspacePath.value)
        refreshShellBackends()
        _showProotSetup.value = true
    }

    fun dismissProotSetup() {
        _showProotSetup.value = false
        refreshShellBackends()
    }

    fun downloadProotRootfs() {
        if (prootEnvManager.isDownloading()) return
        val job = viewModelScope.launch {
            prootEnvManager.downloadRootfs()
            refreshShellBackends()
        }
        prootEnvManager.registerJob(job)
    }

    fun pauseProotRootfs() {
        prootEnvManager.pauseDownload()
        refreshShellBackends()
    }

    fun cancelProotRootfs() {
        prootEnvManager.cancelDownload()
        refreshShellBackends()
    }

    fun verifyProotSha() {
        viewModelScope.launch {
            val sha = prootEnvManager.verifyArchiveSha256()
            _statusBanner.value = if (sha != null) "Rootfs SHA-256: ${sha.take(24)}..." else "No rootfs archive downloaded."
            refreshShellBackends()
        }
    }

    fun updateProotSpec(url: String, expectedSha256: String) {
        prootEnvManager.updateSpec(url, expectedSha256)
        refreshShellBackends()
    }

    fun removeProotEnvironment() {
        viewModelScope.launch {
            prootEnvManager.removeEnvironment()
            refreshShellBackends()
            _statusBanner.value = "Removed Inbuilt Linux (proot) archive and rootfs files."
        }
    }

    fun chooseSharedWorkspaceUri(uri: Uri) {
        linkSafDirectory(uri)
        val label = androidStorageAdapter.getSafTreeLabel()
        val displayPath = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            uri.path!!
        } else {
            defaultSharedWorkspaceDir.absolutePath
        }
        _sharedWorkspacePath.value = displayPath
        viewModelScope.launch {
            settingsStore.updateSharedWorkspacePath(displayPath)
            refreshShellBackends()
            _statusBanner.value = "Shared workspace updated ($label). Note: Termux/proot bind-mount uses filesystem path $displayPath."
        }
    }

    fun runTerminalCommand(rawCommand: String) {
        if (_terminalRunning.value) return
        val activeType = _activeShellBackend.value
        val backend = shellBackends[activeType] ?: kotlinSandboxBackend
        viewModelScope.launch {
            _terminalRunning.value = true
            try {
                val result = withContext(Dispatchers.IO) { backend.run(rawCommand) }
                if (result.clearScreen) {
                    _terminalLines.value = emptyList()
                } else {
                    val combined = _terminalLines.value + result.lines
                    _terminalLines.value = if (combined.size > NexusShellEngine.MAX_OUTPUT_LINES) {
                        combined.takeLast(NexusShellEngine.MAX_OUTPUT_LINES)
                    } else combined
                }
                _terminalCwd.value = backend.displayPromptPath()
                _terminalHistory.value = kotlinSandboxBackend.commandHistory
                _terminalCompletions.value = emptyList()
                if (result.workspaceChanged) {
                    refreshWorkspace()
                }
                refreshShellBackends()
            } finally {
                _terminalRunning.value = false
            }
        }
    }

    fun stopTerminalCommand() {
        val backend = shellBackends[_activeShellBackend.value] ?: kotlinSandboxBackend
        viewModelScope.launch {
            val res = backend.stop()
            _terminalRunning.value = false
            if (res is com.example.nexus.terminal.ShellStopResult.Stopped) {
                _statusBanner.value = res.message
            }
        }
    }

    fun clearTerminal() {
        _terminalLines.value = emptyList()
        _terminalCompletions.value = emptyList()
    }

    fun updateTerminalCompletions(input: String) {
        if (_activeShellBackend.value != ShellBackendType.KOTLIN_SANDBOX || input.isBlank()) {
            _terminalCompletions.value = emptyList()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _terminalCompletions.value = kotlinSandboxBackend.complete(input)
        }
    }
}
