package com.example.nexus.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.example.nexus.device.DeviceHardwareSnapshot
import com.example.nexus.models.DownloadStatus
import com.example.nexus.models.EvaluatedModel
import com.example.nexus.models.GgufModelSpec
import com.example.nexus.models.LlamaServerStatus
import com.example.nexus.models.ModelFit
import com.example.nexus.models.ShaStatus
import com.example.nexus.models.TermuxBridge
import com.example.nexus.ui.FileEditorState
import com.example.nexus.workspace.SearchHit
import com.example.nexus.workspace.WorkspaceEntry
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NexusAmber
import com.example.ui.theme.NexusCoral
import com.example.ui.theme.NexusEmerald

@Composable
fun WorkspaceScreen(
    currentWorkspacePath: String,
    workspaceEntries: List<WorkspaceEntry>,
    workspaceSearchHits: List<SearchHit>,
    currentAndroidPath: String,
    androidEntries: List<WorkspaceEntry>,
    androidSearchHits: List<SearchHit>,
    androidFolderLabel: String,
    isSafLinked: Boolean,
    editorState: FileEditorState,
    onRefresh: () -> Unit,
    onOpenWorkspaceDir: (String) -> Unit,
    onNavigateWorkspaceUp: () -> Unit,
    onOpenAndroidDir: (String) -> Unit,
    onNavigateAndroidUp: () -> Unit,
    onSearchWorkspace: (String) -> Unit,
    onSearchAndroid: (String) -> Unit,
    onOpenFileAsync: (String, Boolean) -> Unit,
    onEditorPathChange: (String) -> Unit,
    onEditorContentChange: (String) -> Unit,
    onWriteWorkspaceFileGated: (String, String) -> Unit,
    onWriteAndroidFileGated: (String, String) -> Unit,
    onCreateWorkspaceFolderGated: (String) -> Unit,
    onDeleteWorkspaceEntryGated: (String) -> Unit,
    onLinkSafTree: (Uri) -> Unit,
    onUnlinkSafTree: () -> Unit,
    onOpenWorkspaceSetupStep: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var newFolderName by remember { mutableStateOf("") }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) onLinkSafTree(uri)
    }

    val isAndroidTab = selectedTab == 1
    val activeEntries = if (isAndroidTab) androidEntries else workspaceEntries
    val activeHits = if (isAndroidTab) androidSearchHits else workspaceSearchHits
    val activePath = if (isAndroidTab) currentAndroidPath else currentWorkspacePath

    Column(modifier = modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selectedTab) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("nexus_workspace/") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Android Storage") })
        }

        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 920.dp)
                    .navigationBarsPadding()
            ) {
                if (isAndroidTab) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text("Android Storage Adapter (SAF Zero-Permission)", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = androidFolderLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { safLauncher.launch(null) }) {
                                        Icon(Icons.Filled.FolderOpen, contentDescription = null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(if (isSafLinked) "Change Folder" else "Link Downloads / Docs")
                                    }
                                    if (isSafLinked) {
                                        OutlinedButton(onClick = onUnlinkSafTree) {
                                            Icon(Icons.Filled.LinkOff, contentDescription = null)
                                            Spacer(Modifier.width(6.dp))
                                            Text("Unlink")
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = onOpenWorkspaceSetupStep,
                                            modifier = Modifier.testTag("workspace_setup_step_link")
                                        ) {
                                            Text("Open Setup Step")
                                        }
                                    }
                                }
                                if (!isSafLinked) {
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = "No shared Android folder linked yet. Currently using app-internal sandbox Documents.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = NexusAmber
                                    )
                                }
                            }
                        }
                    }
                }

                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            label = {
                                Text(if (isAndroidTab) "Search Android storage" else "Search workspace")
                            },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = {
                            if (isAndroidTab) onSearchAndroid(searchQuery) else onSearchWorkspace(searchQuery)
                        }) {
                            Icon(Icons.Filled.Search, contentDescription = "Search files")
                        }
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh directory")
                        }
                    }
                }

                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (activePath.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    if (isAndroidTab) onNavigateAndroidUp() else onNavigateWorkspaceUp()
                                }
                            ) {
                                Icon(Icons.Filled.ArrowUpward, contentDescription = "Up one directory")
                            }
                        }
                        Text(
                            text = if (isAndroidTab) {
                                "storage/${activePath}"
                            } else {
                                "nexus_workspace/${activePath}"
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (!isAndroidTab) {
                    item {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = newFolderName,
                                onValueChange = { newFolderName = it },
                                label = { Text("New folder name") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                enabled = newFolderName.isNotBlank(),
                                onClick = {
                                    onCreateWorkspaceFolderGated(newFolderName)
                                    newFolderName = ""
                                }
                            ) {
                                Icon(Icons.Filled.CreateNewFolder, contentDescription = "Create folder")
                                Spacer(Modifier.width(6.dp))
                                Text("Mkdir")
                            }
                        }
                    }
                }

                if (activeHits.isNotEmpty()) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text("Search Results (${activeHits.size})", style = MaterialTheme.typography.titleMedium)
                                Spacer(Modifier.height(4.dp))
                                activeHits.forEach { hit ->
                                    Text(
                                        text = "${hit.relativePath}:${hit.lineNumber} — ${hit.snippet}",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onOpenFileAsync(hit.relativePath, isAndroidTab) }
                                            .padding(vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (activeEntries.isEmpty()) {
                    item {
                        Text(
                            text = if (isAndroidTab && isSafLinked) {
                                "This linked SAF folder is empty."
                            } else {
                                "Directory is empty."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                items(activeEntries, key = { "${isAndroidTab}_${it.relativePath}" }) { entry ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.clickable {
                            if (entry.isDirectory) {
                                if (isAndroidTab) onOpenAndroidDir(entry.relativePath)
                                else onOpenWorkspaceDir(entry.relativePath)
                            } else {
                                onOpenFileAsync(entry.relativePath, isAndroidTab)
                            }
                        }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(12.dp)
                        ) {
                            Icon(
                                imageVector = if (entry.isDirectory) Icons.Filled.FolderOpen else Icons.Filled.InsertDriveFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = if (entry.isDirectory) "Directory • tap to open" else "${entry.sizeBytes} bytes",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!isAndroidTab) {
                                IconButton(onClick = { onDeleteWorkspaceEntryGated(entry.relativePath) }) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = if (entry.isDirectory) "Delete folder" else "Delete file",
                                        tint = NexusCoral
                                    )
                                }
                            }
                        }
                    }
                }

                item {
                    val saveToAndroid = if (editorState.isAndroidStorage) true else isAndroidTab
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "File Editor (${if (saveToAndroid) "Android Storage" else "nexus_workspace/"})",
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                if (editorState.isLoading) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                }
                            }
                            if (editorState.error != null) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = editorState.error,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = NexusCoral
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = editorState.path,
                                onValueChange = onEditorPathChange,
                                label = { Text("Relative path (e.g., notes.txt)") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("workspace_path_input")
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = editorState.content,
                                onValueChange = onEditorContentChange,
                                label = { Text("File contents") },
                                enabled = !editorState.isLoading,
                                minLines = 4,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("workspace_content_input")
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(
                                enabled = !editorState.isLoading && editorState.path.isNotBlank(),
                                onClick = {
                                    if (saveToAndroid) {
                                        onWriteAndroidFileGated(editorState.path, editorState.content)
                                    } else {
                                        onWriteWorkspaceFileGated(editorState.path, editorState.content)
                                    }
                                },
                                modifier = Modifier.testTag("workspace_save_button")
                            ) {
                                Text("Save via Permission Gate")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ModelManagerScreen(
    snapshot: DeviceHardwareSnapshot?,
    activeLocalModel: String,
    modelsDirPath: String,
    termuxInstalled: Boolean,
    models: List<EvaluatedModel>,
    llamaStatus: LlamaServerStatus?,
    onRescan: () -> Unit,
    onDownload: (GgufModelSpec) -> Unit,
    onPause: (String) -> Unit,
    onDeleteOrCancel: (GgufModelSpec) -> Unit,
    onVerifySha: (GgufModelSpec) -> Unit,
    onUseLocalModel: (GgufModelSpec) -> Unit,
    onBuildTermuxCommand: (GgufModelSpec) -> String,
    onStartLlamaServer: (String) -> Boolean,
    onStopLlamaServer: () -> Boolean,
    onShowBanner: (String) -> Unit,
    onAddCustomUrl: (String, String, Long, Long, String) -> Unit,
    onCheckLlamaHealth: () -> Unit,
    notificationsGranted: Boolean = true,
    onOpenNotificationSetupStep: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var customName by remember { mutableStateOf("") }
    var customUrl by remember { mutableStateOf("") }
    var customSizeMb by remember { mutableStateOf("400") }
    var customSha by remember { mutableStateOf("") }
    var pendingTermuxAction by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current

    val termuxPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingTermuxAction
        pendingTermuxAction = null
        if (!granted) {
            onShowBanner("Termux RUN_COMMAND permission denied. Grant it in App Info or use Copy Cmd.")
            return@rememberLauncherForActivityResult
        }
        when {
            action == "stop" -> onStopLlamaServer()
            action != null && action.startsWith("start:") -> onStartLlamaServer(action.removePrefix("start:"))
        }
    }

    fun requestStart(modelFilename: String) {
        if (onStartLlamaServer(modelFilename)) {
            pendingTermuxAction = "start:$modelFilename"
            termuxPermissionLauncher.launch(TermuxBridge.PERMISSION_RUN_COMMAND)
        }
    }

    fun requestStop() {
        if (onStopLlamaServer()) {
            pendingTermuxAction = "stop"
            termuxPermissionLauncher.launch(TermuxBridge.PERMISSION_RUN_COMMAND)
        }
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 920.dp)
                .navigationBarsPadding()
        ) {
            if (!notificationsGranted) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = NexusAmber.copy(alpha = 0.1f)),
                        border = BorderStroke(1.dp, NexusAmber.copy(alpha = 0.45f))
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(12.dp)
                        ) {
                            Text(
                                text = "Notifications are off — enable them in Setup if you want background download & approval alerts.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = onOpenNotificationSetupStep,
                                modifier = Modifier.testTag("models_notification_setup_link")
                            ) {
                                Text("Setup")
                            }
                        }
                    }
                }
            }
            item {
                val recommended = models.firstOrNull { it.isRecommended }
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Detected Hardware & Auto-Recommendations", style = MaterialTheme.typography.titleMedium)
                                if (snapshot != null) {
                                    Text(
                                        text = "${snapshot.deviceName} • ${snapshot.tierLabel}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            IconButton(
                                onClick = onRescan,
                                modifier = Modifier.testTag("models_rescan_button")
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = "Rescan hardware")
                            }
                        }
                        if (snapshot != null) {
                            Spacer(Modifier.height(6.dp))
                            val ramUsed = (snapshot.totalRamMb - snapshot.availableRamMb).coerceAtLeast(0L)
                            val ramFrac = if (snapshot.totalRamMb > 0L) ramUsed.toFloat() / snapshot.totalRamMb else 0f
                            Text(
                                text = "${snapshot.androidVersion} • ${snapshot.abi} • ${snapshot.cpuCores} cores (${snapshot.cpuModel})",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "RAM: ${snapshot.availableRamMb} MB free / ${snapshot.totalRamMb} MB total • Storage: ${snapshot.freeStorageMb} MB free",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { ramFrac.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp),
                                color = if (snapshot.totalRamMb <= 2300L) NexusAmber else MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(10.dp))
                            Surface(
                                color = if (recommended != null) NexusEmerald.copy(alpha = 0.12f) else NexusAmber.copy(alpha = 0.12f),
                                shape = MaterialTheme.shapes.small,
                                border = BorderStroke(
                                    1.dp,
                                    (if (recommended != null) NexusEmerald else NexusAmber).copy(alpha = 0.45f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = if (recommended != null) {
                                        "Auto-recommended for detected hardware: ${recommended.spec.name} (${recommended.fit.label} — ${recommended.fitReason})"
                                    } else {
                                        "No catalog model fits your currently free RAM/storage. Close background apps and tap Rescan, use Online mode, or add a smaller custom GGUF URL below."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (recommended != null) NexusEmerald else NexusAmber,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        } else {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Probing device RAM, storage, CPU, and ABI...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (snapshot != null && snapshot.runtimes.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text("Detected AI Runtimes", style = MaterialTheme.typography.titleMedium)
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
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, NexusAmber.copy(alpha = 0.45f))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Local llama-server Control",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                color = NexusAmber.copy(alpha = 0.16f),
                                shape = MaterialTheme.shapes.extraSmall
                            ) {
                                Text(
                                    text = "PARTIAL • EXTERNAL TERMUX",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NexusAmber,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = llamaStatus?.message ?: "Not checked yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (llamaStatus?.running == true) NexusEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Termux: ${if (termuxInstalled) "Installed" else "Not detected"} • Active file: $activeLocalModel",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Models dir: $modelsDirPath",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "No embedded inference engine is bundled (Android SELinux / Play Policy). Start/Stop dispatches Termux's RUN_COMMAND intent — requires Termux, llama-server on PATH, RUN_COMMAND permission, and allow-external-apps=true in ~/.termux/termux.properties.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { requestStart(activeLocalModel) },
                                modifier = Modifier.testTag("termux_start_llama_button")
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Start in Termux")
                            }
                            OutlinedButton(
                                onClick = { requestStop() },
                                modifier = Modifier.testTag("termux_stop_llama_button")
                            ) {
                                Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Stop")
                            }
                            OutlinedButton(onClick = onCheckLlamaHealth) {
                                Text("Probe /health")
                            }
                        }
                    }
                }
            }

            items(models, key = { it.spec.id }) { item ->
                val isActive = item.spec.filename == activeLocalModel
                val fitColor = when (item.fit) {
                    ModelFit.SMOOTH -> NexusEmerald
                    ModelFit.TIGHT -> NexusAmber
                    ModelFit.INCOMPATIBLE -> NexusCoral
                }
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(
                        width = if (item.isRecommended || isActive) 1.5.dp else 1.dp,
                        color = when {
                            isActive -> NexusEmerald
                            item.isRecommended -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.outline
                        }
                    )
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = item.spec.name,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = item.fit.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = fitColor
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (item.isRecommended) {
                                Text(
                                    text = "RECOMMENDED",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (isActive) {
                                Text(
                                    text = "ACTIVE LOCAL MODEL",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NexusEmerald
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${item.spec.repo} • ${item.spec.sizeMb} MB • Min RAM ${item.spec.minFreeRamMb} MB",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = item.fitReason,
                            style = MaterialTheme.typography.bodyMedium,
                            color = fitColor
                        )

                        if (item.downloadStatus == DownloadStatus.DOWNLOADING || item.downloadStatus == DownloadStatus.PAUSED) {
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { item.progressPercent / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "${item.downloadStatus.name} (${item.progressPercent}%)",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }

                        if (item.verifiedSha256 != null) {
                            Spacer(Modifier.height(4.dp))
                            val shaColor = when (item.shaStatus) {
                                ShaStatus.VERIFIED -> NexusEmerald
                                ShaStatus.MISMATCH -> NexusCoral
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Text(
                                text = "SHA-256 [${item.shaStatus?.name ?: "COMPUTED"}]: ${item.verifiedSha256.take(28)}...",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = shaColor
                            )
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            when (item.downloadStatus) {
                                DownloadStatus.NOT_DOWNLOADED, DownloadStatus.FAILED -> {
                                    Button(onClick = { onDownload(item.spec) }) {
                                        Icon(Icons.Filled.CloudDownload, contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text("Download")
                                    }
                                }
                                DownloadStatus.DOWNLOADING -> {
                                    OutlinedButton(onClick = { onPause(item.spec.id) }) {
                                        Icon(Icons.Filled.Pause, contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text("Pause")
                                    }
                                    OutlinedButton(onClick = { onDeleteOrCancel(item.spec) }) {
                                        Text("Cancel")
                                    }
                                }
                                DownloadStatus.PAUSED -> {
                                    Button(onClick = { onDownload(item.spec) }) {
                                        Text("Resume")
                                    }
                                    OutlinedButton(onClick = { onDeleteOrCancel(item.spec) }) {
                                        Text("Cancel")
                                    }
                                }
                                DownloadStatus.COMPLETED -> {
                                    OutlinedButton(onClick = { onVerifySha(item.spec) }) {
                                        Icon(Icons.Filled.VerifiedUser, contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text("SHA-256")
                                    }
                                    OutlinedButton(onClick = { onDeleteOrCancel(item.spec) }) {
                                        Icon(Icons.Filled.Delete, contentDescription = null, tint = NexusCoral)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Remove")
                                    }
                                }
                            }
                            if (!isActive) {
                                OutlinedButton(onClick = { onUseLocalModel(item.spec) }) {
                                    Text("Use Model")
                                }
                            }
                            if (item.downloadStatus == DownloadStatus.COMPLETED) {
                                OutlinedButton(onClick = { requestStart(item.spec.filename) }) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Start")
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    val cmd = onBuildTermuxCommand(item.spec)
                                    clipboard.setText(AnnotatedString(cmd))
                                    onShowBanner("Copied llama-server Termux command.")
                                }
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Copy Cmd")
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
                        Text("Add Direct GGUF URL", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "HTTPS URLs (or loopback http://127.0.0.1) only. Partial downloads are verified (size & optional SHA-256) before being registered. Custom catalog entries reset on app restart (downloaded .gguf files remain on disk).",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = customName,
                            onValueChange = { customName = it },
                            label = { Text("Display Name") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = customUrl,
                            onValueChange = { customUrl = it },
                            label = { Text("Direct Hugging Face .gguf URL") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = customSizeMb,
                            onValueChange = { customSizeMb = it },
                            label = { Text("Estimated Size (MB)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = customSha,
                            onValueChange = { customSha = it },
                            label = { Text("Expected SHA-256 (optional)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                if (customUrl.isNotBlank()) {
                                    val size = customSizeMb.toLongOrNull() ?: 400L
                                    onAddCustomUrl(customName, customUrl, size, size + 250L, customSha)
                                    customName = ""
                                    customUrl = ""
                                    customSha = ""
                                }
                            }
                        ) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Add to Catalog")
                        }
                    }
                }
            }
        }
    }
}
