package com.example.nexus.tools

import com.example.nexus.data.CustomSkillDao
import com.example.nexus.data.CustomSkillEntity
import com.example.nexus.data.NoteDao
import com.example.nexus.data.NoteEntity
import com.example.nexus.data.ReminderDao
import com.example.nexus.data.ReminderEntity
import com.example.nexus.device.DeviceAdapter
import com.example.nexus.memory.MemoryCategory
import com.example.nexus.memory.MemoryEngine
import com.example.nexus.security.PendingApproval
import com.example.nexus.security.PermissionDecision
import com.example.nexus.security.PermissionManager
import com.example.nexus.security.PermissionScope
import com.example.nexus.terminal.LinuxCommandPolicy
import com.example.nexus.terminal.ShellBackendType
import com.example.nexus.workspace.AndroidStorageAdapter
import com.example.nexus.workspace.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ToolDescriptor(
    val name: String,
    val description: String,
    val scope: PermissionScope,
    val consequential: Boolean,
    val paramHints: List<String>,
    val isCustomSkill: Boolean = false
)

sealed interface ToolExecutionResult {
    data class Success(val toolName: String, val output: String) : ToolExecutionResult
    data class AwaitingApproval(val approval: PendingApproval, val reason: String) : ToolExecutionResult
    data class Denied(val toolName: String, val reason: String) : ToolExecutionResult
    data class Error(val toolName: String, val message: String) : ToolExecutionResult
}

class ToolRegistry(
    private val permissionManager: PermissionManager,
    private val workspaceManager: WorkspaceManager,
    private val androidStorageAdapter: AndroidStorageAdapter,
    private val memoryEngine: MemoryEngine,
    private val deviceAdapter: DeviceAdapter,
    private val noteDao: NoteDao,
    private val reminderDao: ReminderDao,
    private val customSkillDao: CustomSkillDao,
    private val linuxCommandExecutor: (suspend (ShellBackendType, String) -> String)? = null
) {
    val builtInTools: List<ToolDescriptor> = listOf(
        ToolDescriptor("workspace_list", "List files inside nexus_workspace/", PermissionScope.WORKSPACE_READ, false, listOf("path")),
        ToolDescriptor("workspace_read", "Read a file inside nexus_workspace/", PermissionScope.WORKSPACE_READ, false, listOf("path")),
        ToolDescriptor("workspace_search", "Search text inside nexus_workspace/", PermissionScope.WORKSPACE_READ, false, listOf("query")),
        ToolDescriptor("workspace_write", "Write or update a file inside nexus_workspace/", PermissionScope.WORKSPACE_WRITE, true, listOf("path", "content")),
        ToolDescriptor("workspace_mkdir", "Create a directory inside nexus_workspace/", PermissionScope.WORKSPACE_WRITE, true, listOf("path")),
        ToolDescriptor("workspace_delete", "Delete a file or directory inside nexus_workspace/", PermissionScope.WORKSPACE_DELETE, true, listOf("path")),
        ToolDescriptor("android_list", "List files in Android Documents / SAF folder", PermissionScope.ANDROID_STORAGE_READ, false, listOf("path")),
        ToolDescriptor("android_read", "Read a file from Android Documents / SAF folder", PermissionScope.ANDROID_STORAGE_READ, false, listOf("path")),
        ToolDescriptor("android_search", "Search text in Android Documents / SAF folder", PermissionScope.ANDROID_STORAGE_READ, false, listOf("query")),
        ToolDescriptor("android_write", "Write a file in Android Documents / SAF folder", PermissionScope.ANDROID_STORAGE_WRITE, true, listOf("path", "content")),
        ToolDescriptor("calculator", "Evaluate math expressions safely (no eval)", PermissionScope.TASK_MANAGE, false, listOf("expression")),
        ToolDescriptor("note_add", "Save a structured quick note", PermissionScope.MEMORY_WRITE, false, listOf("title", "body")),
        ToolDescriptor("note_list", "List saved notes", PermissionScope.MEMORY_READ, false, emptyList()),
        ToolDescriptor("reminder_add", "Add a reminder", PermissionScope.TASK_MANAGE, false, listOf("title", "dueHint")),
        ToolDescriptor("reminder_list", "List active & completed reminders", PermissionScope.TASK_MANAGE, false, emptyList()),
        ToolDescriptor("reminder_complete", "Mark a reminder completed by id", PermissionScope.TASK_MANAGE, false, listOf("id")),
        ToolDescriptor("memory_save", "Save a curated long-term memory entry", PermissionScope.MEMORY_WRITE, false, listOf("category", "title", "content")),
        ToolDescriptor("memory_search", "Search long-term memory", PermissionScope.MEMORY_READ, false, listOf("query")),
        ToolDescriptor("device_info", "Inspect real hardware RAM, storage, and runtimes", PermissionScope.RESTRICTED_TERMINAL, false, emptyList()),
        ToolDescriptor("terminal_run", "[EMULATED — read-only] 8 diagnostic commands for the agent (use Terminal screen for interactive sandboxed shell)", PermissionScope.RESTRICTED_TERMINAL, false, listOf("command")),
        ToolDescriptor("script_run", "[SANDBOXED — .nx only] Runs 6-directive .nx workspace script (5s timeout; no .js/.py runtime)", PermissionScope.SCRIPT_EXEC, true, listOf("path")),
        ToolDescriptor("linux_command", "[APPROVAL REQUIRED] Runs a command on Inbuilt Linux (proot) or External Termux only (never sandbox). Logs every run.", PermissionScope.LINUX_COMMAND, true, listOf("command", "backend"))
    )

    suspend fun getAllToolDescriptors(): List<ToolDescriptor> = withContext(Dispatchers.IO) {
        val customs = customSkillDao.getAllOnce().map { skill ->
            val scope = PermissionScope.entries.find { s -> s.key == skill.scope && !s.locked }
                ?: PermissionScope.TASK_MANAGE
            ToolDescriptor(
                name = skill.name,
                description = skill.description,
                scope = scope,
                consequential = scope == PermissionScope.WORKSPACE_WRITE ||
                    scope == PermissionScope.WORKSPACE_DELETE ||
                    scope == PermissionScope.ANDROID_STORAGE_WRITE ||
                    scope == PermissionScope.SCRIPT_EXEC,
                paramHints = listOf("input"),
                isCustomSkill = true
            )
        }
        builtInTools + customs
    }

    suspend fun invoke(
        toolName: String,
        params: Map<String, String>,
        bypassApproval: Boolean = false,
        taskId: Long? = null,
        llamaUrl: String = "http://127.0.0.1:8080"
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        val customSkill = customSkillDao.getAllOnce().find { it.name == toolName }
        val descriptor = builtInTools.find { it.name == toolName }
            ?: customSkill?.let {
                val scope = PermissionScope.entries.find { s -> s.key == it.scope && !s.locked }
                    ?: PermissionScope.TASK_MANAGE
                ToolDescriptor(
                    name = it.name,
                    description = it.description,
                    scope = scope,
                    consequential = isConsequentialScope(scope),
                    paramHints = listOf("input"),
                    isCustomSkill = true
                )
            }
            ?: return@withContext ToolExecutionResult.Error(toolName, "Unknown tool '$toolName'.")

        if (toolName == "linux_command") {
            val command = params["command"]?.trim().orEmpty()
            val backendRaw = params["backend"]?.trim().orEmpty().ifBlank { "termux" }
            if (command.isBlank()) {
                return@withContext ToolExecutionResult.Error(toolName, "Missing 'command' parameter.")
            }
            val targetBackend = LinuxCommandPolicy.parseAgentTargetBackend(backendRaw)
                ?: return@withContext ToolExecutionResult.Denied(
                    toolName,
                    "linux_command only supports 'proot' (Inbuilt Linux) or 'termux' (External Termux), not '$backendRaw'. Use terminal_run for read-only sandbox checks."
                ).also {
                    permissionManager.recordAudit(toolName, PermissionScope.LINUX_COMMAND.key, "DENIED", "Rejected backend '$backendRaw' for: $command")
                }

            val decision = permissionManager.evaluate(PermissionScope.LINUX_COMMAND, consequential = true)
            if (decision is PermissionDecision.Denied) {
                permissionManager.recordAudit(
                    toolName,
                    PermissionScope.LINUX_COMMAND.key,
                    "DENIED",
                    "Policy DENY blocked ${targetBackend.displayName} command: $command"
                )
                return@withContext ToolExecutionResult.Denied(toolName, decision.reason)
            }

            val risks = LinuxCommandPolicy.classifyRisks(command)
            val riskText = LinuxCommandPolicy.formatRiskLabels(risks)
            if (!bypassApproval) {
                val approval = PendingApproval(
                    toolName = toolName,
                    scope = PermissionScope.LINUX_COMMAND,
                    summary = "Backend: ${targetBackend.displayName} | Risk: $riskText | Command: $command",
                    params = mapOf(
                        "command" to command,
                        "backend" to targetBackend.name,
                        "risks" to risks.joinToString(",") { it.label },
                        "complex" to (LinuxCommandPolicy.isComplex(command)).toString(),
                        "high_risk" to (LinuxCommandPolicy.isHighRisk(command)).toString()
                    ),
                    taskId = taskId
                )
                permissionManager.enqueueApproval(approval)
                return@withContext ToolExecutionResult.AwaitingApproval(
                    approval,
                    "Explicit approval required for ${targetBackend.displayName} command [$riskText]."
                )
            }
        } else if (!bypassApproval) {
            when (val decision = permissionManager.evaluate(descriptor.scope, descriptor.consequential)) {
                is PermissionDecision.Denied -> {
                    permissionManager.recordAudit(toolName, descriptor.scope.key, "DENIED", decision.reason)
                    return@withContext ToolExecutionResult.Denied(toolName, decision.reason)
                }
                is PermissionDecision.RequiresApproval -> {
                    val approval = PendingApproval(
                        toolName = toolName,
                        scope = descriptor.scope,
                        summary = "$toolName(${params.entries.joinToString { "${it.key}=${it.value.take(40)}" }})",
                        params = params,
                        taskId = taskId
                    )
                    permissionManager.enqueueApproval(approval)
                    return@withContext ToolExecutionResult.AwaitingApproval(approval, decision.reason)
                }
                PermissionDecision.Allowed -> Unit
            }
        }

        try {
            val output = executeVerified(toolName, params, customSkill, llamaUrl)
            permissionManager.recordAudit(toolName, descriptor.scope.key, "EXECUTED", output.take(180))
            ToolExecutionResult.Success(toolName, output)
        } catch (e: SecurityException) {
            permissionManager.recordAudit(toolName, descriptor.scope.key, "DENIED", e.message ?: "Security violation")
            ToolExecutionResult.Denied(toolName, e.message ?: "Security policy blocked execution.")
        } catch (e: Exception) {
            permissionManager.recordAudit(toolName, descriptor.scope.key, "FAILED", e.message ?: "Execution error")
            ToolExecutionResult.Error(toolName, e.message ?: "Tool execution failed.")
        }
    }

    private suspend fun executeVerified(
        toolName: String,
        params: Map<String, String>,
        customSkill: CustomSkillEntity?,
        llamaUrl: String
    ): String {
        if (customSkill != null) {
            val input = params["input"].orEmpty()
            return customSkill.template.replace("{{input}}", input)
        }

        return when (toolName) {
            "workspace_list" -> {
                val entries = workspaceManager.list(params["path"].orEmpty())
                if (entries.isEmpty()) "(empty directory)"
                else entries.joinToString("\n") {
                    val tag = if (it.isDirectory) "[DIR]" else "[FILE ${it.sizeBytes}B]"
                    "$tag ${it.relativePath}"
                }
            }
            "workspace_read" -> {
                val path = params["path"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'path'")
                workspaceManager.readFile(path)
            }
            "workspace_search" -> {
                val query = params["query"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'query'")
                val hits = workspaceManager.search(query)
                if (hits.isEmpty()) "No matches found for '$query'."
                else hits.joinToString("\n") { "${it.relativePath}:${it.lineNumber} — ${it.snippet}" }
            }
            "workspace_write" -> {
                val path = params["path"]?.trim()?.takeIf { it.isNotBlank() && !it.endsWith("/") && !it.endsWith("\\") }
                    ?: throw IllegalArgumentException("Missing valid file 'path'")
                val content = params["content"].orEmpty()
                val entry = workspaceManager.writeFile(path, content)
                "Wrote ${entry.sizeBytes} bytes to nexus_workspace/${entry.relativePath}"
            }
            "workspace_mkdir" -> {
                val path = params["path"]?.trim()?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'path'")
                val entry = workspaceManager.mkdir(path)
                "Directory ready: nexus_workspace/${entry.relativePath}"
            }
            "workspace_delete" -> {
                val path = params["path"]?.trim()?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'path'")
                val deleted = workspaceManager.delete(path)
                if (deleted) "Deleted nexus_workspace/$path" else "Target did not exist: $path"
            }
            "android_list" -> {
                val entries = androidStorageAdapter.listFiles(params["path"].orEmpty())
                if (entries.isEmpty()) "(empty Android storage folder)"
                else entries.joinToString("\n") {
                    val tag = if (it.isDirectory) "[DIR]" else "[FILE ${it.sizeBytes}B]"
                    "$tag ${it.relativePath}"
                }
            }
            "android_read" -> {
                val path = params["path"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'path'")
                androidStorageAdapter.readFile(path)
            }
            "android_search" -> {
                val query = params["query"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'query'")
                val hits = androidStorageAdapter.search(query)
                if (hits.isEmpty()) "No matches found in Android storage."
                else hits.joinToString("\n") { "${it.relativePath}:${it.lineNumber} — ${it.snippet}" }
            }
            "android_write" -> {
                val path = params["path"]?.trim()?.takeIf { it.isNotBlank() && !it.endsWith("/") && !it.endsWith("\\") }
                    ?: throw IllegalArgumentException("Missing valid file 'path'")
                val entry = androidStorageAdapter.writeFile(path, params["content"].orEmpty())
                "Wrote ${entry.sizeBytes} bytes to Android storage/${entry.relativePath}"
            }
            "calculator" -> {
                val expr = params["expression"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'expression'")
                val value = SafeCalculator.evaluate(expr)
                val formatted = formatNumber(value)
                "$expr = $formatted"
            }
            "note_add" -> {
                val title = params["title"]?.takeIf { it.isNotBlank() } ?: "Quick Note"
                val body = params["body"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'body'")
                val id = noteDao.insert(NoteEntity(title = title, body = body))
                "Saved note #$id: $title"
            }
            "note_list" -> {
                val notes = noteDao.getAllOnce()
                if (notes.isEmpty()) "No saved notes."
                else notes.joinToString("\n") { "#${it.id} ${it.title}: ${it.body}" }
            }
            "reminder_add" -> {
                val title = params["title"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'title'")
                val due = params["dueHint"].orEmpty()
                val id = reminderDao.insert(ReminderEntity(title = title, dueHint = due))
                "Reminder #$id created: $title ${if (due.isNotBlank()) "($due)" else ""}".trim()
            }
            "reminder_list" -> {
                val reminders = reminderDao.getAllOnce()
                if (reminders.isEmpty()) "No reminders."
                else reminders.joinToString("\n") {
                    val mark = if (it.completed) "[x]" else "[ ]"
                    "$mark #${it.id} ${it.title} ${if (it.dueHint.isNotBlank()) "(${it.dueHint})" else ""}".trim()
                }
            }
            "reminder_complete" -> {
                val id = params["id"]?.trim()?.toLongOrNull()
                    ?: throw IllegalArgumentException("Missing numeric 'id'")
                val updated = reminderDao.setCompleted(id, true)
                if (updated == 0) throw IllegalArgumentException("Reminder #$id not found.")
                "Reminder #$id marked completed."
            }
            "memory_save" -> {
                val catKey = params["category"].orEmpty().trim().lowercase()
                val matched = MemoryCategory.entries.find { it.key == catKey }
                val category = matched ?: MemoryCategory.IMPORTANT_FACTS
                val title = params["title"]?.takeIf { it.isNotBlank() } ?: "Agent Memory"
                val content = params["content"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'content'")
                val id = memoryEngine.addMemory(category, title, content, params["tags"].orEmpty())
                val note = if (matched == null && catKey.isNotBlank()) " (unknown category '$catKey' mapped to ${category.key})" else ""
                "Memory #$id saved under ${category.label}$note"
            }
            "memory_search" -> {
                val query = params["query"].orEmpty()
                val results = memoryEngine.search(query)
                if (results.isEmpty()) "No memory matches for '$query'."
                else results.take(8).joinToString("\n") { (m, s) ->
                    "[${m.category} | score=$s] ${m.title}: ${m.content}"
                }
            }
            "device_info" -> {
                val snap = deviceAdapter.scan(llamaUrl)
                buildString {
                    appendLine("Device: ${snap.deviceName} [${snap.sourceTag}]")
                    appendLine("OS: ${snap.androidVersion} | ABI: ${snap.abi}")
                    appendLine("CPU: ${snap.cpuCores} cores (${snap.cpuModel})")
                    appendLine("RAM: ${snap.availableRamMb} MB avail / ${snap.totalRamMb} MB total")
                    appendLine("Storage: ${snap.freeStorageMb} MB free / ${snap.totalStorageMb} MB total")
                    snap.runtimes.forEach { rt ->
                        val status = if (rt.installed) "OK" else "MISSING"
                        appendLine("Runtime ${rt.name}: [$status] ${rt.detail}")
                    }
                }.trim()
            }
            "terminal_run" -> {
                val cmd = params["command"]?.trim().orEmpty()
                executeAllowlistedTerminal(cmd, llamaUrl)
            }
            "script_run" -> {
                val path = params["path"]?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing workspace script 'path'")
                executeSandboxedScript(path)
            }
            "linux_command" -> {
                val command = params["command"]?.trim()?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'command'")
                val backendRaw = params["backend"]?.trim().orEmpty()
                val targetBackend = LinuxCommandPolicy.parseAgentTargetBackend(backendRaw)
                    ?: throw SecurityException("linux_command only allows 'proot' or 'termux' backends.")
                val executor = linuxCommandExecutor
                    ?: throw IllegalStateException("No Linux/Termux backend executor wired.")
                val output = executor(targetBackend, command)
                "[${targetBackend.shortLabel}] $ $command\n$output"
            }
            else -> throw IllegalArgumentException("Unhandled tool: $toolName")
        }
    }

    private fun executeAllowlistedTerminal(
        rawCommand: String,
        llamaUrl: String
    ): String {
        val normalized = rawCommand.trim().replace(Regex("\\s+"), " ")
        if (normalized !in ALLOWLISTED_COMMANDS) {
            throw SecurityException(
                "Command '$rawCommand' blocked. Allowlisted read-only commands: ${ALLOWLISTED_COMMANDS.joinToString(", ")}"
            )
        }
        val snap = deviceAdapter.scan(llamaUrl)
        return when (normalized) {
            "pwd" -> workspaceManager.rootCanonicalPath
            "ls" -> workspaceManager.list().joinToString("\n") {
                if (it.isDirectory) "${it.name}/" else "${it.name}\t${it.sizeBytes}B"
            }.ifBlank { "(workspace empty)" }
            "whoami" -> "nexus-sandbox (uid=${android.os.Process.myUid()})"
            "uname" -> "${snap.androidVersion} ${snap.abi} (${snap.cpuCores} cores)"
            "df" -> "nexus_workspace: ${snap.freeStorageMb} MB free / ${snap.totalStorageMb} MB total"
            "free" -> "MemTotal: ${snap.totalRamMb} MB | MemAvailable: ${snap.availableRamMb} MB [${snap.sourceTag}]"
            "date" -> SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
            "node -v" -> {
                val nodeProbe = snap.runtimes.find { it.name == "node" }
                if (nodeProbe?.installed == true) nodeProbe.detail
                else "Node.js binary not present in Android sandbox (running native Kotlin JVM)."
            }
            else -> throw SecurityException("Command not allowlisted.")
        }
    }

    suspend fun executeSandboxedScript(relativePath: String): String {
        val ext = relativePath.substringAfterLast('.', "").lowercase()
        if (ext == "js" || ext == "py") {
            throw SecurityException(
                "Direct .$ext runtime execution is disabled inside the Android sandbox for security and Play Policy compliance. Use sandboxed .nx scripts (directives: ECHO, CALC, SET, READ, LIST, NOTE)."
            )
        }
        val raw = workspaceManager.readFile(relativePath)
        return withTimeout(5_000L) {
            val out = mutableListOf<String>()
            val vars = mutableMapOf<String, String>()
            val lines = raw.lines().map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("//") }
            if (lines.isEmpty()) return@withTimeout "Script '$relativePath' executed (0 instructions)."

            fun substitute(text: String): String {
                var result = text
                vars.entries.sortedByDescending { it.key.length }.forEach { (k, v) ->
                    result = result.replace("\$$k", v)
                }
                return result
            }

            for ((index, line) in lines.withIndex()) {
                when {
                    line.startsWith("SET ", ignoreCase = true) -> {
                        val rest = line.substring(4).trim()
                        val eqOrSpace = rest.indexOfFirst { it == '=' || it.isWhitespace() }
                        if (eqOrSpace <= 0) {
                            throw IllegalArgumentException("Line ${index + 1}: Expected SET <name> <expr>")
                        }
                        val name = rest.substring(0, eqOrSpace).trim()
                        if (!Regex("^[a-zA-Z_][a-zA-Z0-9_]*$").matches(name)) {
                            throw IllegalArgumentException("Line ${index + 1}: Invalid variable name '$name'")
                        }
                        val expr = substitute(rest.substring(eqOrSpace + 1).trim())
                        val value = formatNumber(SafeCalculator.evaluate(expr))
                        vars[name] = value
                        out.add("[${index + 1}] $name = $value")
                    }
                    line.startsWith("CALC ", ignoreCase = true) -> {
                        val expr = substitute(line.substring(5).trim())
                        out.add("[${index + 1}] $expr => ${formatNumber(SafeCalculator.evaluate(expr))}")
                    }
                    line.startsWith("ECHO ", ignoreCase = true) -> {
                        out.add("[${index + 1}] ${substitute(line.substring(5).trim())}")
                    }
                    line.startsWith("READ ", ignoreCase = true) -> {
                        val target = line.substring(5).trim()
                        val text = workspaceManager.readFile(target)
                        out.add("[${index + 1}] READ $target (${text.length} chars)")
                    }
                    line.startsWith("LIST", ignoreCase = true) && (line.length == 4 || line[4].isWhitespace()) -> {
                        val target = line.substring(4).trim()
                        val entries = workspaceManager.list(target)
                        out.add("[${index + 1}] LIST '$target' => ${entries.size} item(s)")
                    }
                    line.startsWith("NOTE ", ignoreCase = true) -> {
                        val rest = substitute(line.substring(5).trim())
                        val parts = rest.split("|", limit = 2)
                        val title = parts[0].trim().ifBlank { "Script Note" }
                        val body = parts.getOrNull(1)?.trim()?.ifBlank { rest } ?: rest
                        val id = noteDao.insert(NoteEntity(title = title, body = body))
                        out.add("[${index + 1}] Saved note #$id: $title")
                    }
                    else -> {
                        throw IllegalArgumentException(
                            "Unsupported sandbox directive at line ${index + 1}: '$line'. Supported: ECHO, CALC, SET, READ, LIST, NOTE."
                        )
                    }
                }
            }
            out.joinToString("\n")
        }
    }

    private fun formatNumber(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

    private fun isConsequentialScope(scope: PermissionScope): Boolean =
        scope == PermissionScope.WORKSPACE_WRITE ||
            scope == PermissionScope.WORKSPACE_DELETE ||
            scope == PermissionScope.ANDROID_STORAGE_WRITE ||
            scope == PermissionScope.SCRIPT_EXEC ||
            scope == PermissionScope.LINUX_COMMAND

    companion object {
        val ALLOWLISTED_COMMANDS = listOf("pwd", "ls", "whoami", "uname", "df", "free", "date", "node -v")
    }
}
