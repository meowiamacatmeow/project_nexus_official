package com.example.nexus.agent

import android.util.Log
import com.example.nexus.ai.AiProviderLayer
import com.example.nexus.ai.NexusAiErrorType
import com.example.nexus.ai.NexusAiException
import com.example.nexus.data.AgentTaskDao
import com.example.nexus.data.AgentTaskEntity
import com.example.nexus.data.AiProviderType
import com.example.nexus.data.NexusSettings
import com.example.nexus.memory.MemoryEngine
import com.example.nexus.security.PermissionManager
import com.example.nexus.tools.ToolDescriptor
import com.example.nexus.tools.ToolExecutionResult
import com.example.nexus.tools.ToolRegistry
import com.google.firebase.ai.type.Schema
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "NexusAgentCore"

enum class AgentTaskState {
    PLANNING,
    PROPOSED,
    AWAITING_APPROVAL,
    EXECUTING,
    COMPLETED,
    FAILED
}

data class AgentStepTrace(
    val iteration: Int,
    val thought: String,
    val toolName: String,
    val params: Map<String, String>,
    val status: String, // PLANNED, AWAITING_APPROVAL, EXECUTED, DENIED, FAILED, FALLBACK
    val observation: String
)

data class PlannedDecision(
    val action: String, // "TOOL" or "FINAL"
    val thought: String,
    val toolName: String = "",
    val params: Map<String, String> = emptyMap(),
    val finalAnswer: String = ""
)

class AgentCore(
    private val aiProvider: AiProviderLayer,
    private val toolRegistry: ToolRegistry,
    private val permissionManager: PermissionManager,
    private val agentTaskDao: AgentTaskDao,
    private val memoryEngine: MemoryEngine? = null
) {
    val maxIterations: Int = 5

    fun observeTasks(): Flow<List<AgentTaskEntity>> = agentTaskDao.observeAll()

    suspend fun getTaskById(id: Long): AgentTaskEntity? = withContext(Dispatchers.IO) {
        agentTaskDao.getById(id)
    }

    suspend fun deleteTask(id: Long) = withContext(Dispatchers.IO) {
        agentTaskDao.deleteById(id)
    }

    suspend fun runGoal(
        goal: String,
        settings: NexusSettings,
        forceDeterministic: Boolean = false
    ): AgentTaskEntity {
        val initialMode = if (forceDeterministic) "DETERMINISTIC_FALLBACK" else "LLM"
        var task = AgentTaskEntity(
            goal = goal.trim(),
            state = AgentTaskState.PLANNING.name,
            plannerMode = initialMode,
            stepsJson = "[]"
        )
        val taskId = withContext(Dispatchers.IO) { agentTaskDao.upsert(task) }
        task = task.copy(id = taskId)

        val traces = mutableListOf<AgentStepTrace>()
        return executeLoop(task, traces, initialMode, settings, forceDeterministic)
    }

    suspend fun resumeAfterApproval(
        task: AgentTaskEntity,
        approvalId: String,
        approved: Boolean,
        settings: NexusSettings
    ): AgentTaskEntity {
        val traces = parseTraces(task.stepsJson).toMutableList()
        val lastTrace = traces.lastOrNull()

        if (!approved) {
            permissionManager.rejectApproval(approvalId)
            if (lastTrace != null && lastTrace.status == "AWAITING_APPROVAL") {
                traces[traces.lastIndex] = lastTrace.copy(
                    status = "DENIED",
                    observation = "User rejected consequential tool '${lastTrace.toolName}'."
                )
            }
            val failed = task.copy(
                state = AgentTaskState.FAILED.name,
                stepsJson = serializeTraces(traces),
                resultSummary = "Task halted: user rejected approval.",
                updatedAt = System.currentTimeMillis()
            )
            withContext(Dispatchers.IO) { agentTaskDao.upsert(failed) }
            return failed
        }

        val approval = permissionManager.consumeApproval(approvalId)
            ?: return task.copy(state = AgentTaskState.FAILED.name, resultSummary = "Approval item expired.")

        permissionManager.recordAudit(
            action = approval.toolName,
            scope = approval.scope.key,
            decision = "APPROVED",
            detail = "User approved: ${approval.summary}"
        )

        val executing = task.copy(
            state = AgentTaskState.EXECUTING.name,
            updatedAt = System.currentTimeMillis()
        )
        withContext(Dispatchers.IO) { agentTaskDao.upsert(executing) }

        val result = toolRegistry.invoke(
            toolName = approval.toolName,
            params = approval.params,
            bypassApproval = true,
            taskId = task.id,
            llamaUrl = settings.localLlamaUrl
        )

        val observationText: String
        val statusTag: String
        when (result) {
            is ToolExecutionResult.Success -> {
                observationText = result.output
                statusTag = "EXECUTED"
            }
            is ToolExecutionResult.Denied -> {
                observationText = result.reason
                statusTag = "DENIED"
            }
            is ToolExecutionResult.Error -> {
                observationText = result.message
                statusTag = "FAILED"
            }
            is ToolExecutionResult.AwaitingApproval -> {
                observationText = result.reason
                statusTag = "AWAITING_APPROVAL"
            }
        }

        if (lastTrace != null && lastTrace.status == "AWAITING_APPROVAL") {
            traces[traces.lastIndex] = lastTrace.copy(
                status = statusTag,
                observation = observationText
            )
        }

        if (statusTag == "DENIED") {
            val halted = task.copy(
                state = AgentTaskState.FAILED.name,
                stepsJson = serializeTraces(traces),
                resultSummary = observationText,
                updatedAt = System.currentTimeMillis()
            )
            withContext(Dispatchers.IO) { agentTaskDao.upsert(halted) }
            return halted
        }

        if (task.plannerMode == "DETERMINISTIC_FALLBACK") {
            val finalState = if (statusTag == "FAILED") AgentTaskState.FAILED else AgentTaskState.COMPLETED
            val summaryPrefix = if (statusTag == "FAILED") "Failed after approval" else "Completed after approval"
            val done = task.copy(
                state = finalState.name,
                stepsJson = serializeTraces(traces),
                resultSummary = "$summaryPrefix: $observationText",
                updatedAt = System.currentTimeMillis()
            )
            withContext(Dispatchers.IO) { agentTaskDao.upsert(done) }
            return done
        }

        return executeLoop(
            task = executing,
            traces = traces,
            initialPlannerMode = task.plannerMode,
            settings = settings,
            forceDeterministic = false
        )
    }

    private suspend fun executeLoop(
        task: AgentTaskEntity,
        traces: MutableList<AgentStepTrace>,
        initialPlannerMode: String,
        settings: NexusSettings,
        forceDeterministic: Boolean
    ): AgentTaskEntity {
        var plannerMode = initialPlannerMode
        var currentTask = task
        var fallbackNote: String? = null

        var toolIterationCount = traces.count { it.status != "FALLBACK" }
        while (toolIterationCount < maxIterations) {
            val nextIteration = toolIterationCount + 1
            currentTask = currentTask.copy(
                state = AgentTaskState.PLANNING.name,
                plannerMode = plannerMode,
                stepsJson = serializeTraces(traces),
                updatedAt = System.currentTimeMillis()
            )
            withContext(Dispatchers.IO) { agentTaskDao.upsert(currentTask) }

            val actionTraces = traces.filter { it.status != "FALLBACK" }
            val decision = if (forceDeterministic || plannerMode == "DETERMINISTIC_FALLBACK") {
                plannerMode = "DETERMINISTIC_FALLBACK"
                deterministicPlan(task.goal, actionTraces)
            } else {
                try {
                    planWithLlm(task.goal, actionTraces, settings)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val code = (e as? NexusAiException)?.errorType?.name ?: e.javaClass.simpleName
                    val detail = e.localizedMessage?.take(200) ?: "Planner error"
                    val reason = "LLM planner failed ($code: $detail). Switched to deterministic_fallback."
                    Log.w(TAG, reason, e)
                    fallbackNote = reason
                    plannerMode = "DETERMINISTIC_FALLBACK"
                    traces.add(
                        AgentStepTrace(
                            iteration = 0,
                            thought = "Transparent planner fallback triggered",
                            toolName = "planner",
                            params = emptyMap(),
                            status = "FALLBACK",
                            observation = reason
                        )
                    )
                    deterministicPlan(task.goal, actionTraces)
                }
            }

            if (decision.action == "FINAL") {
                val lastAction = traces.lastOrNull { it.status != "FALLBACK" }
                val isFailed = plannerMode == "DETERMINISTIC_FALLBACK" && lastAction?.status == "FAILED"
                val baseSummary = decision.finalAnswer.ifBlank {
                    lastAction?.observation ?: "Completed goal."
                }
                val summary = if (fallbackNote != null && !baseSummary.contains("deterministic_fallback")) {
                    "$baseSummary\n\n[$fallbackNote]"
                } else {
                    baseSummary
                }
                val done = currentTask.copy(
                    state = if (isFailed) AgentTaskState.FAILED.name else AgentTaskState.COMPLETED.name,
                    plannerMode = plannerMode,
                    stepsJson = serializeTraces(traces),
                    resultSummary = summary,
                    updatedAt = System.currentTimeMillis()
                )
                withContext(Dispatchers.IO) { agentTaskDao.upsert(done) }
                return done
            }

            currentTask = currentTask.copy(
                state = AgentTaskState.PROPOSED.name,
                plannerMode = plannerMode,
                stepsJson = serializeTraces(traces),
                updatedAt = System.currentTimeMillis()
            )
            withContext(Dispatchers.IO) { agentTaskDao.upsert(currentTask) }

            currentTask = currentTask.copy(
                state = AgentTaskState.EXECUTING.name,
                updatedAt = System.currentTimeMillis()
            )
            withContext(Dispatchers.IO) { agentTaskDao.upsert(currentTask) }

            val result = toolRegistry.invoke(
                toolName = decision.toolName,
                params = decision.params,
                bypassApproval = false,
                taskId = currentTask.id,
                llamaUrl = settings.localLlamaUrl
            )
            toolIterationCount++

            when (result) {
                is ToolExecutionResult.AwaitingApproval -> {
                    traces.add(
                        AgentStepTrace(
                            iteration = nextIteration,
                            thought = decision.thought,
                            toolName = decision.toolName,
                            params = decision.params,
                            status = "AWAITING_APPROVAL",
                            observation = result.reason
                        )
                    )
                    val paused = currentTask.copy(
                        state = AgentTaskState.AWAITING_APPROVAL.name,
                        plannerMode = plannerMode,
                        stepsJson = serializeTraces(traces),
                        resultSummary = "Paused awaiting approval for ${decision.toolName}",
                        updatedAt = System.currentTimeMillis()
                    )
                    withContext(Dispatchers.IO) { agentTaskDao.upsert(paused) }
                    return paused
                }
                is ToolExecutionResult.Denied -> {
                    traces.add(
                        AgentStepTrace(
                            iteration = nextIteration,
                            thought = decision.thought,
                            toolName = decision.toolName,
                            params = decision.params,
                            status = "DENIED",
                            observation = result.reason
                        )
                    )
                    val failed = currentTask.copy(
                        state = AgentTaskState.FAILED.name,
                        plannerMode = plannerMode,
                        stepsJson = serializeTraces(traces),
                        resultSummary = "Blocked by policy: ${result.reason}",
                        updatedAt = System.currentTimeMillis()
                    )
                    withContext(Dispatchers.IO) { agentTaskDao.upsert(failed) }
                    return failed
                }
                is ToolExecutionResult.Success -> {
                    traces.add(
                        AgentStepTrace(
                            iteration = nextIteration,
                            thought = decision.thought,
                            toolName = decision.toolName,
                            params = decision.params,
                            status = "EXECUTED",
                            observation = result.output
                        )
                    )
                }
                is ToolExecutionResult.Error -> {
                    traces.add(
                        AgentStepTrace(
                            iteration = nextIteration,
                            thought = decision.thought,
                            toolName = decision.toolName,
                            params = decision.params,
                            status = "FAILED",
                            observation = result.message
                        )
                    )
                }
            }
        }

        val lastAction = traces.lastOrNull { it.status != "FALLBACK" }
        val finalState = if (lastAction?.status == "FAILED") AgentTaskState.FAILED else AgentTaskState.COMPLETED
        val finalSummary = lastAction?.observation ?: "Reached max iterations ($maxIterations)."
        val completed = currentTask.copy(
            state = finalState.name,
            plannerMode = plannerMode,
            stepsJson = serializeTraces(traces),
            resultSummary = finalSummary,
            updatedAt = System.currentTimeMillis()
        )
        withContext(Dispatchers.IO) { agentTaskDao.upsert(completed) }
        return completed
    }

    private suspend fun planWithLlm(
        goal: String,
        traces: List<AgentStepTrace>,
        settings: NexusSettings
    ): PlannedDecision {
        val allTools = toolRegistry.getAllToolDescriptors()
        val isLocal = settings.providerType == AiProviderType.LOCAL_LLAMA_CPP
        val isGemini = settings.providerType == AiProviderType.GEMINI_CLOUD
        val memoryContext = if (settings.injectMemoryContext && memoryEngine != null) {
            withContext(Dispatchers.IO) {
                memoryEngine.retrieveContextForPrompt(goal, maxItems = if (isLocal) 2 else 3)
            }
        } else ""

        val prompt = buildPlannerPrompt(
            goal = goal,
            tools = allTools,
            traces = traces,
            memoryContext = memoryContext,
            isLocalCompact = isLocal
        )

        val schema = if (isGemini) {
            Schema.obj(
                properties = mapOf(
                    "action" to Schema.enumeration(listOf("TOOL", "FINAL")),
                    "thought" to Schema.string(),
                    "toolName" to Schema.string(nullable = true),
                    "parameters" to Schema.array(
                        items = Schema.obj(
                            properties = mapOf(
                                "key" to Schema.string(),
                                "value" to Schema.string()
                            )
                        ),
                        nullable = true
                    ),
                    "finalAnswer" to Schema.string(nullable = true)
                ),
                optionalProperties = listOf("toolName", "parameters", "finalAnswer")
            )
        } else null

        val firstRaw = aiProvider.generateStructuredJson(settings, prompt, schema)
        return try {
            parsePlannedDecision(firstRaw, strictRawJson = isGemini)
        } catch (firstErr: CancellationException) {
            throw firstErr
        } catch (firstErr: Exception) {
            if (!isRetryablePlannerError(firstErr)) throw firstErr
            Log.w(TAG, "Planner reply failed JSON parse (${firstErr.message}); retrying once with stricter prompt")
            val retryPrompt = buildStrictRetryPrompt(goal, firstRaw, firstErr.message.orEmpty())
            val retryRaw = aiProvider.generateStructuredJson(settings, retryPrompt, schema)
            parsePlannedDecision(retryRaw, strictRawJson = false)
        }
    }

    private fun isRetryablePlannerError(e: Exception): Boolean {
        val aiErr = e as? NexusAiException ?: return true
        return aiErr.errorType !in setOf(
            NexusAiErrorType.MISSING_API_KEY,
            NexusAiErrorType.AUTH_ERROR,
            NexusAiErrorType.LOCAL_SERVER_UNREACHABLE,
            NexusAiErrorType.APP_CHECK_ERROR,
            NexusAiErrorType.RATE_LIMIT
        )
    }

    companion object {
        fun buildPlannerPrompt(
            goal: String,
            tools: List<ToolDescriptor>,
            traces: List<AgentStepTrace>,
            memoryContext: String = "",
            isLocalCompact: Boolean = false
        ): String {
            if (isLocalCompact) {
                val toolList = tools.joinToString(", ") { t ->
                    "${t.name}(${t.paramHints.joinToString(",")})"
                }
                val history = if (traces.isEmpty()) "none" else traces.takeLast(3).joinToString(" | ") { t ->
                    "#${t.iteration} ${t.toolName}[${t.status}]: ${t.observation.replace('\n', ' ').take(160)}"
                }
                val mem = if (memoryContext.isNotBlank()) "\nMem: ${memoryContext.replace('\n', ' ').take(200)}" else ""
                return "Goal: $goal\n" +
                    "Tools: $toolList$mem\n" +
                    "Done: $history\n" +
                    "Reply with ONE JSON object only (no markdown, no extra text):\n" +
                    "{\"action\":\"TOOL\",\"thought\":\"why\",\"toolName\":\"name\",\"params\":{\"k\":\"v\"}}\n" +
                    "or {\"action\":\"FINAL\",\"finalAnswer\":\"summary\"}"
            }

            val toolCatalog = tools.joinToString("\n") {
                val tag = if (it.isCustomSkill) " [custom_skill]" else ""
                "- ${it.name}(${it.paramHints.joinToString(", ")})$tag: ${it.description}"
            }
            val historyText = if (traces.isEmpty()) "None yet." else traces.joinToString("\n") {
                "Step ${it.iteration} [${it.status}] ${it.toolName}(${it.params}) -> ${it.observation.take(350)}"
            }
            val memoryBlock = if (memoryContext.isNotBlank()) "\n\nRelevant Long-Term Memory:\n$memoryContext" else ""

            return """
                You are NEXUS Agent Core. Plan one step at a time using ONLY the listed tools, or return FINAL when the goal is verified complete.
                Goal: $goal

                Available Tools:
                $toolCatalog$memoryBlock

                Previous Verified Observations:
                $historyText

                Return strict JSON with:
                - action: "TOOL" or "FINAL"
                - thought: brief reasoning
                - toolName: tool name when action is TOOL
                - parameters: array of {"key": "...", "value": "..."} string pairs for the tool arguments (or a "params" string map)
                - finalAnswer: clear final summary when action is FINAL
            """.trimIndent()
        }

        fun buildStrictRetryPrompt(goal: String, previousReply: String, errorHint: String): String {
            return "Your previous reply was not valid JSON (${errorHint.take(80)}).\n" +
                "Previous reply snippet: ${previousReply.trim().take(160)}\n" +
                "Goal: $goal\n" +
                "Output ONLY a single valid JSON object starting with { and ending with }. No prose, no code fences.\n" +
                "Format: {\"action\":\"TOOL\",\"thought\":\"...\",\"toolName\":\"...\",\"params\":{}} " +
                "OR {\"action\":\"FINAL\",\"finalAnswer\":\"...\"}"
        }

        /**
         * Extracts the first balanced `{ ... }` JSON object from [raw], ignoring braces inside
         * quoted strings, stripping Markdown code fences, and removing simple trailing commas.
         */
        fun extractFirstJsonObject(raw: String): String? {
            val cleaned = raw.trim()
                .replace(Regex("^```(?:json|JSON)?\\s*"), "")
                .replace(Regex("\\s*```$"), "")
                .trim()
            var start = -1
            var depth = 0
            var inString = false
            var escaped = false
            for (i in cleaned.indices) {
                val c = cleaned[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    }
                    continue
                }
                when (c) {
                    '"' -> inString = true
                    '{' -> {
                        if (depth == 0) start = i
                        depth++
                    }
                    '}' -> {
                        if (depth > 0) {
                            depth--
                            if (depth == 0 && start >= 0) {
                                val slice = cleaned.substring(start, i + 1)
                                return slice.replace(Regex(",\\s*([}\\]])"), "$1")
                            }
                        }
                    }
                }
            }
            return null
        }

        fun parsePlannedDecision(rawJson: String, strictRawJson: Boolean = false): PlannedDecision {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) throw IllegalArgumentException("Empty planner response.")
            val obj = if (strictRawJson) {
                JSONObject(trimmed)
            } else {
                runCatching { JSONObject(trimmed) }.getOrElse {
                    val repaired = extractFirstJsonObject(trimmed)
                        ?: throw IllegalArgumentException("No JSON object found in planner response.")
                    JSONObject(repaired)
                }
            }
            val rawAction = if (obj.isNull("action")) "" else obj.optString("action", "").trim().uppercase()
            if (rawAction != "TOOL" && rawAction != "FINAL") {
                throw IllegalArgumentException("Missing or invalid 'action' field: '$rawAction'")
            }
            val thought = obj.optString("thought", "Next step")
            val toolName = if (obj.isNull("toolName")) "" else obj.optString("toolName", "").trim()
            val paramsMap = mutableMapOf<String, String>()

            val paramArray = obj.optJSONArray("parameters")
            if (paramArray != null) {
                for (i in 0 until paramArray.length()) {
                    val entry = paramArray.optJSONObject(i) ?: continue
                    val k = entry.optString("key", "").trim()
                    if (k.isNotEmpty()) paramsMap[k] = entry.optString("value", "")
                }
            }

            // Compatibility with OpenRouter / local llama.cpp responses that emit a plain "params" object or legacy "paramsJson"
            if (paramsMap.isEmpty()) {
                val pObj = obj.optJSONObject("params")
                if (pObj != null) {
                    pObj.keys().forEach { k -> paramsMap[k] = pObj.optString(k, "") }
                } else if (!obj.isNull("paramsJson")) {
                    val pStr = obj.optString("paramsJson", "")
                    if (pStr.isNotBlank()) {
                        val legacyObj = JSONObject(pStr)
                        legacyObj.keys().forEach { k -> paramsMap[k] = legacyObj.optString(k, "") }
                    }
                }
            }

            if (rawAction == "TOOL" && toolName.isBlank()) {
                throw IllegalArgumentException("TOOL action requires non-empty 'toolName'.")
            }

            val finalAnswer = if (obj.isNull("finalAnswer")) "" else obj.optString("finalAnswer", "")
            return PlannedDecision(
                action = rawAction,
                thought = thought,
                toolName = toolName,
                params = paramsMap,
                finalAnswer = finalAnswer
            )
        }

        fun deterministicPlan(goal: String, traces: List<AgentStepTrace>): PlannedDecision {
            if (traces.isNotEmpty()) {
                val last = traces.last()
                return PlannedDecision(
                    action = "FINAL",
                    thought = if (last.status == "FAILED") "Tool ${last.toolName} returned an error." else "Verified tool observation from ${last.toolName}.",
                    finalAnswer = last.observation
                )
            }
            val lower = goal.lowercase().trim()
            return when {
                lower in ToolRegistry.ALLOWLISTED_COMMANDS || lower.startsWith("run command ") -> {
                    val cmd = lower.removePrefix("run command ").trim()
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Running allowlisted read-only diagnostic command.",
                        toolName = "terminal_run",
                        params = mapOf("command" to cmd)
                    )
                }
                lower.startsWith("run script ") -> {
                    val path = goal.replace(Regex("(?i)^run script\\s+"), "").trim()
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Executing sandboxed workspace script.",
                        toolName = "script_run",
                        params = mapOf("path" to path)
                    )
                }
                Regex("\\bcalculate\\b|\\bcompute\\b|[0-9]+\\s*[+\\-*/^]\\s*[0-9]+").containsMatchIn(lower) -> {
                    val expr = goal.replace(Regex("(?i)^(calculate|compute|eval|what is)\\s*"), "").trim()
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Evaluating arithmetic safely with calculator tool.",
                        toolName = "calculator",
                        params = mapOf("expression" to expr)
                    )
                }
                lower.contains("create folder") || lower.startsWith("mkdir ") -> {
                    val dir = goal.replace(Regex("(?i)^.*?(create folder|mkdir)\\s+"), "").trim()
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Creating folder inside sandboxed workspace.",
                        toolName = "workspace_mkdir",
                        params = mapOf("path" to dir.ifBlank { "new_folder" })
                    )
                }
                lower.contains("write file") || lower.contains("create file") || lower.contains("save file") -> {
                    val pathMatch = Regex("([a-zA-Z0-9_./-]+\\.[a-zA-Z0-9]+)").find(goal)
                    val path = pathMatch?.groupValues?.get(1) ?: "agent_note.txt"
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Writing requested file into sandboxed workspace.",
                        toolName = "workspace_write",
                        params = mapOf("path" to path, "content" to goal)
                    )
                }
                lower.contains("read file") || lower.startsWith("open file ") -> {
                    val pathMatch = Regex("([a-zA-Z0-9_./-]+\\.[a-zA-Z0-9]+)").find(goal)
                    val path = pathMatch?.groupValues?.get(1) ?: "README.txt"
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Reading requested file from sandboxed workspace.",
                        toolName = "workspace_read",
                        params = mapOf("path" to path)
                    )
                }
                lower.contains("search memory") -> {
                    val q = goal.replace(Regex("(?i).*search memory\\s*(for)?\\s*"), "").trim()
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Searching curated long-term memory.",
                        toolName = "memory_search",
                        params = mapOf("query" to q)
                    )
                }
                lower.contains("search") && (lower.contains("file") || lower.contains("workspace")) -> {
                    val q = goal.replace(Regex("(?i).*search\\s*(workspace|files)?\\s*(for)?\\s*"), "").trim()
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Searching text inside sandboxed workspace.",
                        toolName = "workspace_search",
                        params = mapOf("query" to q.ifBlank { goal })
                    )
                }
                lower.contains("delete") && lower.contains("file") -> {
                    val pathMatch = Regex("([a-zA-Z0-9_./-]+\\.[a-zA-Z0-9]+)").find(goal)
                    val path = pathMatch?.groupValues?.get(1) ?: "agent_note.txt"
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Requesting approval to delete workspace file.",
                        toolName = "workspace_delete",
                        params = mapOf("path" to path)
                    )
                }
                lower.contains("list files") || lower.contains("workspace") -> {
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Inspecting sandboxed nexus_workspace/ files.",
                        toolName = "workspace_list",
                        params = mapOf("path" to "")
                    )
                }
                lower.contains("device") || lower.contains("ram") || lower.contains("hardware") || lower.contains("memory info") -> {
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Inspecting real device hardware specs.",
                        toolName = "device_info"
                    )
                }
                lower.contains("list reminders") || lower.contains("show reminders") -> {
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Listing reminders.",
                        toolName = "reminder_list"
                    )
                }
                lower.contains("reminder") -> {
                    val title = goal.replace(Regex("(?i).*reminder\\s*(to|for)?\\s*"), "").ifBlank { goal }
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Adding reminder via task_manage scope.",
                        toolName = "reminder_add",
                        params = mapOf("title" to title)
                    )
                }
                lower.contains("list notes") || lower.contains("show notes") -> {
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Listing saved notes.",
                        toolName = "note_list"
                    )
                }
                lower.contains("note") -> {
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Saving quick note.",
                        toolName = "note_add",
                        params = mapOf("title" to "Agent Note", "body" to goal)
                    )
                }
                lower.contains("remember") || lower.contains("memory") -> {
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Storing fact into long-term MemoryEngine.",
                        toolName = "memory_save",
                        params = mapOf("category" to "important_facts", "title" to "Saved Fact", "content" to goal)
                    )
                }
                else -> {
                    PlannedDecision(
                        action = "TOOL",
                        thought = "Running workspace inspection as safe default diagnostic.",
                        toolName = "workspace_list",
                        params = mapOf("path" to "")
                    )
                }
            }
        }

        fun serializeTraces(traces: List<AgentStepTrace>): String {
            val arr = JSONArray()
            traces.forEach { t ->
                val pObj = JSONObject()
                t.params.forEach { (k, v) -> pObj.put(k, v) }
                arr.put(
                    JSONObject()
                        .put("iteration", t.iteration)
                        .put("thought", t.thought)
                        .put("toolName", t.toolName)
                        .put("params", pObj)
                        .put("status", t.status)
                        .put("observation", t.observation)
                )
            }
            return arr.toString()
        }

        fun parseTraces(json: String): List<AgentStepTrace> {
            return runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    val pObj = o.optJSONObject("params") ?: JSONObject()
                    val pMap = mutableMapOf<String, String>()
                    pObj.keys().forEach { k -> pMap[k] = pObj.optString(k, "") }
                    AgentStepTrace(
                        iteration = o.optInt("iteration", i + 1),
                        thought = o.optString("thought", ""),
                        toolName = o.optString("toolName", ""),
                        params = pMap,
                        status = o.optString("status", ""),
                        observation = o.optString("observation", "")
                    )
                }
            }.getOrDefault(emptyList())
        }
    }
}
