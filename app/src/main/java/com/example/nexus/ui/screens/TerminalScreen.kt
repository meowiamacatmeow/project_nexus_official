package com.example.nexus.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.nexus.models.TermuxBridge
import com.example.nexus.terminal.CheckState
import com.example.nexus.terminal.ShellBackendStatus
import com.example.nexus.terminal.ShellBackendType
import com.example.nexus.terminal.TerminalLine
import com.example.nexus.terminal.TerminalLineKind
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NexusAmber
import com.example.ui.theme.NexusCoral
import com.example.ui.theme.NexusEmerald

private val TerminalBg = Color(0xFF0A0F14)
private val TerminalBarBg = Color(0xFF101820)
private val TerminalBorder = Color(0xFF1E2D3D)
private val TerminalStdout = Color(0xFFE2E8F0)
private val TerminalInfo = Color(0xFF38BDF8)
private val TerminalMuted = Color(0xFF8FA3B8)

@Composable
fun TerminalScreen(
    activeBackend: ShellBackendType,
    backendStatuses: Map<ShellBackendType, ShellBackendStatus>,
    sharedWorkspacePath: String,
    lines: List<TerminalLine>,
    cwdDisplay: String,
    history: List<String>,
    completions: List<String>,
    isRunning: Boolean,
    onSelectBackend: (ShellBackendType) -> Unit,
    onRefreshBackends: () -> Unit,
    onOpenProotSetup: () -> Unit,
    onChooseSharedWorkspace: (android.net.Uri) -> Unit,
    onRunCommand: (String) -> Unit,
    onStopCommand: () -> Unit,
    onClearTerminal: () -> Unit,
    onRequestCompletions: (String) -> Unit,
    onCopiedOutput: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var inputValue by remember { mutableStateOf(TextFieldValue("")) }
    var historyIdx by remember(history.size) { mutableIntStateOf(history.size) }
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current

    val termuxPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        onCopiedOutput(
            if (granted) "Termux RUN_COMMAND permission granted."
            else "Termux RUN_COMMAND permission denied."
        )
        onRefreshBackends()
    }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) onChooseSharedWorkspace(uri)
    }

    val activeStatus = backendStatuses[activeBackend]

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) {
            listState.animateScrollToItem(lines.lastIndex)
        }
    }

    fun submitCurrent() {
        val cmd = inputValue.text
        inputValue = TextFieldValue("")
        historyIdx = history.size
        onRequestCompletions("")
        onRunCommand(cmd)
    }

    fun insertToken(token: String) {
        val current = inputValue.text
        val cursor = inputValue.selection.start.coerceIn(0, current.length)
        val updated = current.substring(0, cursor) + token + current.substring(cursor)
        val nextCursor = cursor + token.length
        inputValue = TextFieldValue(updated, TextRange(nextCursor))
        onRequestCompletions(updated)
    }

    fun applyCompletion(candidate: String) {
        val text = inputValue.text
        val lastSep = text.lastIndexOfAny(charArrayOf(' ', '\t', '|', ';'))
        val prefix = if (lastSep >= 0) text.substring(0, lastSep + 1) else ""
        val suffix = if (candidate.endsWith("/")) "" else " "
        val updated = "$prefix$candidate$suffix"
        inputValue = TextFieldValue(updated, TextRange(updated.length))
        onRequestCompletions(updated)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(TerminalBg)
            .imePadding()
            .navigationBarsPadding()
    ) {
        // Header strip with active backend badge & actions
        Surface(
            color = TerminalBarBg,
            border = BorderStroke(1.dp, TerminalBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 2.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Terminal,
                        contentDescription = null,
                        tint = NexusEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${activeBackend.shortLabel} • $cwdDisplay",
                            style = TextStyle(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = NexusEmerald
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = activeStatus?.summary ?: activeBackend.badge,
                            style = TextStyle(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = if (activeStatus?.available == true) TerminalInfo else NexusAmber
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = onRefreshBackends,
                        modifier = Modifier.testTag("terminal_refresh_backends_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Recheck shell backends",
                            tint = TerminalMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            val dump = lines.joinToString("\n") { it.text }
                            clipboard.setText(AnnotatedString(dump))
                            onCopiedOutput("Copied terminal session output.")
                        },
                        modifier = Modifier.testTag("terminal_copy_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = "Copy terminal output",
                            tint = TerminalMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onClearTerminal,
                        modifier = Modifier.testTag("terminal_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteSweep,
                            contentDescription = "Clear terminal screen",
                            tint = TerminalMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Pluggable Backend Switcher row
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 2.dp)
                ) {
                    ShellBackendType.entries.forEach { backend ->
                        val st = backendStatuses[backend]
                        val dotColor = when {
                            st?.available == true -> NexusEmerald
                            backend == ShellBackendType.INBUILT_PROOT_LINUX -> NexusAmber
                            else -> NexusCoral
                        }
                        FilterChip(
                            selected = backend == activeBackend,
                            onClick = { onSelectBackend(backend) },
                            leadingIcon = {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                            },
                            label = {
                                Text(
                                    text = backend.shortLabel,
                                    style = TextStyle(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (backend == activeBackend) FontWeight.Bold else FontWeight.Normal
                                    )
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = Color(0xFF141E28),
                                labelColor = TerminalStdout,
                                selectedContainerColor = NexusEmerald.copy(alpha = 0.2f),
                                selectedLabelColor = NexusEmerald
                            ),
                            modifier = Modifier.testTag("backend_chip_${backend.name.lowercase()}")
                        )
                    }
                }

                // Shared workspace strip
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 8.dp, bottom = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.FolderOpen,
                        contentDescription = null,
                        tint = TerminalMuted,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Shared: ${sharedWorkspacePath.ifBlank { "App default" }}",
                        style = TextStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = TerminalMuted
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    AssistChip(
                        onClick = { safLauncher.launch(null) },
                        label = {
                            Text(
                                text = "Change",
                                style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 10.sp)
                            )
                        },
                        modifier = Modifier.testTag("terminal_shared_folder_button")
                    )
                }
            }
        }

        // Availability / prerequisite diagnostic card when backend needs setup or is unavailable
        if (activeStatus != null && (!activeStatus.available || activeBackend == ShellBackendType.EXTERNAL_TERMUX && activeStatus.checks.any { it.state == CheckState.WARN_UNVERIFIED })) {
            val isHardFail = !activeStatus.available
            val accent = if (isHardFail) NexusCoral else NexusAmber
            Surface(
                color = accent.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .testTag("terminal_backend_status_card")
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(10.dp)
                ) {
                    Text(
                        text = activeStatus.summary,
                        style = TextStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent
                        )
                    )
                    activeStatus.checks.forEach { check ->
                        val (icon, tint) = when (check.state) {
                            CheckState.PASS -> Icons.Filled.CheckCircle to NexusEmerald
                            CheckState.FAIL -> Icons.Filled.ErrorOutline to NexusCoral
                            CheckState.WARN_UNVERIFIED -> Icons.Filled.Warning to NexusAmber
                            CheckState.NOT_IMPLEMENTED -> Icons.Filled.Info to NexusAmber
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(icon, contentDescription = check.state.name, tint = tint, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "${check.label}: ${check.detail}",
                                style = TextStyle(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = TerminalStdout
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 4.dp)
                    ) {
                        if (activeBackend == ShellBackendType.INBUILT_PROOT_LINUX) {
                            OutlinedButton(
                                onClick = onOpenProotSetup,
                                modifier = Modifier.testTag("terminal_open_proot_setup_button")
                            ) {
                                Text("Linux Setup", color = TerminalStdout)
                            }
                        }
                        if (activeBackend == ShellBackendType.EXTERNAL_TERMUX) {
                            val missingPerm = activeStatus.checks.any {
                                it.id == "run_command_permission" && it.state == CheckState.FAIL
                            }
                            if (missingPerm && activeStatus.checks.any { it.id == "termux_installed" && it.state == CheckState.PASS }) {
                                OutlinedButton(
                                    onClick = { termuxPermLauncher.launch(TermuxBridge.PERMISSION_RUN_COMMAND) },
                                    modifier = Modifier.testTag("terminal_grant_termux_perm_button")
                                ) {
                                    Text("Grant Permission", color = TerminalStdout)
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(TermuxBridge.ENABLE_EXTERNAL_APPS_CMD))
                                    onCopiedOutput("Copied allow-external-apps=true command for Termux.")
                                }
                            ) {
                                Text("Copy Termux Fix", color = TerminalStdout)
                            }
                        }
                        val fallback = activeStatus.suggestedFallback
                        if (fallback != null) {
                            OutlinedButton(
                                onClick = { onSelectBackend(fallback) },
                                modifier = Modifier.testTag("terminal_switch_fallback_button")
                            ) {
                                Text("Use ${fallback.shortLabel}", color = NexusEmerald)
                            }
                        }
                    }
                }
            }
        }

        // Scrollable terminal output canvas
        SelectionContainer(modifier = Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("terminal_output_list")
            ) {
                items(lines, key = { it.id }) { line ->
                    val color = when (line.kind) {
                        TerminalLineKind.PROMPT -> NexusEmerald
                        TerminalLineKind.STDOUT -> TerminalStdout
                        TerminalLineKind.STDERR -> NexusCoral
                        TerminalLineKind.INFO -> TerminalInfo
                        TerminalLineKind.SUCCESS -> NexusEmerald
                    }
                    Text(
                        text = line.text,
                        style = TextStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            fontWeight = if (line.kind == TerminalLineKind.PROMPT) FontWeight.Bold else FontWeight.Normal,
                            color = color
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Tab-completion suggestions (Sandbox only)
        if (activeBackend == ShellBackendType.KOTLIN_SANDBOX && completions.isNotEmpty() && inputValue.text.isNotBlank()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TerminalBarBg)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                completions.forEach { candidate ->
                    AssistChip(
                        onClick = { applyCompletion(candidate) },
                        label = {
                            Text(
                                text = candidate,
                                style = TextStyle(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.sp,
                                    color = TerminalInfo
                                )
                            )
                        }
                    )
                }
            }
        }

        // Quick-key accessory bar
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(TerminalBarBg)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            if (activeBackend == ShellBackendType.KOTLIN_SANDBOX) {
                TerminalKeyButton(label = "TAB", description = "Tab complete") {
                    onRequestCompletions(inputValue.text)
                    if (completions.size == 1) applyCompletion(completions.first())
                }
            }
            TerminalKeyButton(label = "↑", description = "Previous command") {
                if (history.isNotEmpty()) {
                    historyIdx = (historyIdx - 1).coerceIn(0, history.lastIndex)
                    val prev = history[historyIdx]
                    inputValue = TextFieldValue(prev, TextRange(prev.length))
                }
            }
            TerminalKeyButton(label = "↓", description = "Next command") {
                if (history.isNotEmpty()) {
                    historyIdx = (historyIdx + 1).coerceAtMost(history.size)
                    val next = if (historyIdx < history.size) history[historyIdx] else ""
                    inputValue = TextFieldValue(next, TextRange(next.length))
                }
            }
            TerminalKeyButton(label = "|", description = "Insert pipe") { insertToken(" | ") }
            TerminalKeyButton(label = ">", description = "Insert redirect") { insertToken(" > ") }
            TerminalKeyButton(label = ">>", description = "Insert append redirect") { insertToken(" >> ") }
            TerminalKeyButton(label = "&&", description = "Insert AND chain") { insertToken(" && ") }
            TerminalKeyButton(label = "~", description = "Insert home tilde") { insertToken("~") }
            TerminalKeyButton(label = "..", description = "Insert parent path") { insertToken("..") }
            TerminalKeyButton(label = "ls", description = "Run ls -la") { onRunCommand("ls -la") }
            if (activeBackend == ShellBackendType.KOTLIN_SANDBOX) {
                TerminalKeyButton(label = "hw", description = "Run nexus hw") { onRunCommand("nexus hw") }
                TerminalKeyButton(label = "models", description = "Run nexus models") { onRunCommand("nexus models") }
                TerminalKeyButton(label = "help", description = "Run help") { onRunCommand("help") }
            }
            TerminalKeyButton(label = "clear", description = "Clear screen") { onClearTerminal() }
        }

        // Interactive command prompt bar
        Surface(
            color = TerminalBarBg,
            border = BorderStroke(1.dp, TerminalBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
            ) {
                Text(
                    text = "$cwdDisplay \$ ",
                    style = TextStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = NexusEmerald
                    )
                )
                Box(modifier = Modifier.weight(1f)) {
                    if (inputValue.text.isEmpty()) {
                        Text(
                            text = if (isRunning) "running..." else "type a command",
                            style = TextStyle(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 13.sp,
                                color = TerminalMuted.copy(alpha = 0.6f)
                            )
                        )
                    }
                    BasicTextField(
                        value = inputValue,
                        onValueChange = {
                            inputValue = it
                            onRequestCompletions(it.text)
                        },
                        enabled = !isRunning,
                        singleLine = true,
                        cursorBrush = SolidColor(NexusEmerald),
                        textStyle = TextStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 13.sp,
                            color = TerminalStdout
                        ),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Send
                        ),
                        keyboardActions = KeyboardActions(onSend = { submitCurrent() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("terminal_input")
                    )
                }
                if (isRunning) {
                    IconButton(
                        onClick = onStopCommand,
                        modifier = Modifier.testTag("terminal_stop_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Stop,
                            contentDescription = "Stop running command",
                            tint = NexusCoral,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                } else {
                    IconButton(
                        onClick = { submitCurrent() },
                        modifier = Modifier.testTag("terminal_run_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Execute terminal command",
                            tint = NexusEmerald,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TerminalKeyButton(
    label: String,
    description: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        color = Color(0xFF17222D),
        border = BorderStroke(1.dp, TerminalBorder),
        modifier = Modifier
            .semantics { contentDescription = description }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
        ) {
            Text(
                text = label,
                style = TextStyle(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TerminalStdout
                )
            )
        }
    }
}
