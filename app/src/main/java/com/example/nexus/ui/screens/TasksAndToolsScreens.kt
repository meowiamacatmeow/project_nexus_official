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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.nexus.agent.AgentCore
import com.example.nexus.data.AgentTaskEntity
import com.example.nexus.data.CustomSkillEntity
import com.example.nexus.memory.MemoryCategory
import com.example.nexus.security.PendingApproval
import com.example.nexus.security.PermissionScope
import com.example.nexus.tools.ToolDescriptor
import com.example.nexus.tools.ToolRegistry
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NexusAmber
import com.example.ui.theme.NexusCoral
import com.example.ui.theme.NexusEmerald

@Composable
fun AgentTasksScreen(
    tasks: List<AgentTaskEntity>,
    pendingApprovals: List<PendingApproval>,
    isRunning: Boolean,
    onRunGoal: (String, Boolean) -> Unit,
    onDeleteTask: (Long) -> Unit,
    onResolveApproval: (PendingApproval, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var goalInput by remember { mutableStateOf("") }
    var forceDeterministic by remember { mutableStateOf(false) }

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
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("Autonomous Agent Core", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Iterative Plan -> Tool -> Approval -> Verify loop (max 5 iterations). Transparently logs fallback reason if the LLM is unreachable.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !forceDeterministic,
                                onClick = { forceDeterministic = false },
                                label = { Text("Auto (LLM)") }
                            )
                            FilterChip(
                                selected = forceDeterministic,
                                onClick = { forceDeterministic = true },
                                label = { Text("Offline Deterministic") }
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = goalInput,
                            onValueChange = { goalInput = it },
                            label = { Text("Goal (e.g., Calculate (25*4)+12 or Write file summary.txt)") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("agent_goal_input")
                        )
                        if (isRunning) {
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !isRunning && goalInput.isNotBlank(),
                                onClick = {
                                    onRunGoal(goalInput, forceDeterministic)
                                    goalInput = ""
                                },
                                modifier = Modifier.testTag("agent_run_button")
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(if (isRunning) "Running..." else "Execute Goal")
                            }
                            OutlinedButton(onClick = { goalInput = "Inspect device hardware and free RAM" }) {
                                Text("Sample Goal")
                            }
                        }
                    }
                }
            }

            if (tasks.isEmpty()) {
                item {
                    Text(
                        text = "No agent tasks yet. Enter a goal above to run the autonomous loop.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            items(tasks, key = { it.id }) { task ->
                val traces = remember(task.stepsJson) { AgentCore.parseTraces(task.stepsJson) }
                val stateColor = when (task.state) {
                    "COMPLETED" -> NexusEmerald
                    "FAILED" -> NexusCoral
                    "AWAITING_APPROVAL" -> NexusAmber
                    else -> MaterialTheme.colorScheme.primary
                }
                val linkedApproval = pendingApprovals.firstOrNull { it.taskId == task.id }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, stateColor.copy(alpha = 0.45f))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = task.state,
                                style = MaterialTheme.typography.labelMedium,
                                color = stateColor
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "[${task.plannerMode}]",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { onDeleteTask(task.id) }) {
                                Icon(
                                    imageVector = Icons.Filled.Delete,
                                    contentDescription = "Delete agent task",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Text(task.goal, style = MaterialTheme.typography.titleMedium)

                        traces.forEach { step ->
                            val isFallback = step.status == "FALLBACK"
                            Spacer(Modifier.height(8.dp))
                            Surface(
                                color = if (isFallback) {
                                    NexusAmber.copy(alpha = 0.14f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                },
                                shape = MaterialTheme.shapes.small
                            ) {
                                Column(
                                    modifier = Modifier
                                        .padding(10.dp)
                                        .fillMaxWidth()
                                ) {
                                    Text(
                                        text = if (isFallback) {
                                            "FALLBACK DIAGNOSTIC"
                                        } else {
                                            "Step ${step.iteration}: ${step.toolName} [${step.status}]"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isFallback) NexusAmber else MaterialTheme.colorScheme.primary
                                    )
                                    if (step.thought.isNotBlank() && !isFallback) {
                                        Text(step.thought, style = MaterialTheme.typography.bodyMedium)
                                    }
                                    Text(
                                        text = step.observation,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        if (task.resultSummary.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Result: ${task.resultSummary}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        if (linkedApproval != null) {
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onResolveApproval(linkedApproval, true) },
                                    colors = ButtonDefaults.buttonColors(containerColor = NexusEmerald)
                                ) {
                                    Text("Approve & Resume")
                                }
                                OutlinedButton(onClick = { onResolveApproval(linkedApproval, false) }) {
                                    Text("Deny")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ToolsAndSkillsScreen(
    tools: List<ToolDescriptor>,
    customSkills: List<CustomSkillEntity>,
    toolOutput: String,
    onInvokeTool: (String, Map<String, String>) -> Unit,
    onClearOutput: () -> Unit,
    onAddSkill: (String, String, PermissionScope, String) -> Unit,
    onDeleteSkill: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val allDescriptors = remember(tools, customSkills) {
        tools + customSkills.map { s ->
            val scope = PermissionScope.entries.find { it.key == s.scope && !it.locked } ?: PermissionScope.TASK_MANAGE
            ToolDescriptor(s.name, s.description, scope, false, listOf("input"), isCustomSkill = true)
        }
    }
    var selectedToolName by remember { mutableStateOf("calculator") }
    val paramValues = remember { mutableStateMapOf("expression" to "2 * (14 + 6)") }
    val skillInputs = remember { mutableStateMapOf<Long, String>() }

    var newSkillName by remember { mutableStateOf("") }
    var newSkillDesc by remember { mutableStateOf("") }
    var newSkillScope by remember { mutableStateOf(PermissionScope.TASK_MANAGE) }
    var newSkillTemplate by remember { mutableStateOf("Skill output for: {{input}}") }

    val selectedTool = allDescriptors.find { it.name == selectedToolName } ?: allDescriptors.firstOrNull()
    val selectableScopes = remember { PermissionScope.entries.filterNot { it.locked } }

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
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "Interactive Tool Runner (${allDescriptors.size} tools)",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            allDescriptors.forEach { tool ->
                                FilterChip(
                                    selected = tool.name == selectedTool?.name,
                                    onClick = {
                                        selectedToolName = tool.name
                                        paramValues.clear()
                                        when (tool.name) {
                                            "calculator" -> paramValues["expression"] = "2 * (14 + 6)"
                                            "terminal_run" -> paramValues["command"] = "free"
                                            "workspace_read" -> paramValues["path"] = "README.txt"
                                            "script_run" -> paramValues["path"] = "sample_script.nx"
                                            "linux_command" -> {
                                                paramValues["command"] = "ls -la"
                                                paramValues["backend"] = "termux"
                                            }
                                            "memory_save" -> paramValues["category"] = "important_facts"
                                        }
                                    },
                                    label = {
                                        Text(
                                            when {
                                                tool.isCustomSkill -> "${tool.name} *"
                                                tool.name == "terminal_run" -> "terminal_run (emulated)"
                                                tool.name == "script_run" -> "script_run (.nx only)"
                                                tool.name == "linux_command" -> "linux_command (ASK)"
                                                else -> tool.name
                                            }
                                        )
                                    }
                                )
                            }
                        }

                        if (selectedTool != null) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "${selectedTool.description} • Scope: ${selectedTool.scope.key}" +
                                    if (selectedTool.consequential) " • CONSEQUENTIAL" else "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            if (selectedTool.name == "terminal_run" || selectedTool.name == "script_run" || selectedTool.name == "linux_command") {
                                Spacer(Modifier.height(6.dp))
                                Surface(
                                    color = NexusAmber.copy(alpha = 0.14f),
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, NexusAmber.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = when (selectedTool.name) {
                                            "terminal_run" ->
                                                "AGENT TOOL (READ-ONLY): Emulates 8 diagnostic commands in Kotlin. For an interactive Termux-style sandboxed shell (pipes, redirects, 40+ commands), open the Terminal screen. AI shell_exec stays permanently locked to DENY."
                                            "linux_command" ->
                                                "ALWAYS REQUIRES APPROVAL: Runs only on Inbuilt Linux (proot) or External Termux — never Kotlin sandbox. Delete, install, chmod, and network commands are flagged in the approval dialog. Every run is logged to the audit log."
                                            else ->
                                                "SANDBOXED (.nx ONLY): Executes 6 workspace directives with a 5s timeout. Does not run real .js or .py runtimes."
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = NexusAmber,
                                        modifier = Modifier.padding(8.dp)
                                    )
                                }
                            }

                            if (selectedTool.name == "linux_command") {
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf("termux", "proot").forEach { bk ->
                                        AssistChip(
                                            onClick = { paramValues["backend"] = bk },
                                            label = { Text("backend=$bk") }
                                        )
                                    }
                                }
                            }

                            if (selectedTool.name == "terminal_run") {
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    ToolRegistry.ALLOWLISTED_COMMANDS.forEach { cmd ->
                                        AssistChip(
                                            onClick = { paramValues["command"] = cmd },
                                            label = { Text(cmd) }
                                        )
                                    }
                                }
                            }

                            if (selectedTool.name == "memory_save") {
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    MemoryCategory.entries.forEach { cat ->
                                        AssistChip(
                                            onClick = { paramValues["category"] = cat.key },
                                            label = { Text(cat.key) }
                                        )
                                    }
                                }
                            }

                            selectedTool.paramHints.forEach { hint ->
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(
                                    value = paramValues[hint].orEmpty(),
                                    onValueChange = { paramValues[hint] = it },
                                    label = { Text(hint) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        val params = selectedTool.paramHints.associateWith {
                                            paramValues[it].orEmpty()
                                        }
                                        onInvokeTool(selectedTool.name, params)
                                    },
                                    modifier = Modifier.testTag("tool_run_button")
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Invoke ${selectedTool.name}")
                                }
                                if (toolOutput.isNotBlank()) {
                                    OutlinedButton(onClick = onClearOutput) {
                                        Icon(Icons.Filled.Clear, contentDescription = null)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Clear")
                                    }
                                }
                            }
                        }

                        if (toolOutput.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = toolOutput,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                                    modifier = Modifier.padding(12.dp)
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
                        Text("Create Custom Skill", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newSkillName,
                            onValueChange = { newSkillName = it },
                            label = { Text("Skill name (e.g., standup_format)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = newSkillDesc,
                            onValueChange = { newSkillDesc = it },
                            label = { Text("Description") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("Permission Scope", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            selectableScopes.forEach { scope ->
                                FilterChip(
                                    selected = newSkillScope == scope,
                                    onClick = { newSkillScope = scope },
                                    label = { Text(scope.key) }
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = newSkillTemplate,
                            onValueChange = { newSkillTemplate = it },
                            label = { Text("Template (supports {{input}})") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                if (newSkillName.isNotBlank() && newSkillTemplate.isNotBlank()) {
                                    onAddSkill(newSkillName, newSkillDesc, newSkillScope, newSkillTemplate)
                                    newSkillName = ""
                                    newSkillDesc = ""
                                }
                            }
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Save Custom Skill")
                        }
                    }
                }
            }

            items(customSkills, key = { it.id }) { skill ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(skill.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "${skill.description} • [${skill.scope}]",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { onDeleteSkill(skill.id) }) {
                                Icon(Icons.Filled.Delete, contentDescription = "Delete skill", tint = NexusCoral)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = skillInputs[skill.id].orEmpty(),
                                onValueChange = { skillInputs[skill.id] = it },
                                label = { Text("{{input}} value") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = {
                                    onInvokeTool(skill.name, mapOf("input" to skillInputs[skill.id].orEmpty()))
                                }
                            ) {
                                Text("Run")
                            }
                        }
                    }
                }
            }
        }
    }
}
