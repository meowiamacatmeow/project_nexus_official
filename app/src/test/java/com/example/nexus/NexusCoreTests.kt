package com.example.nexus

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.nexus.agent.AgentCore
import com.example.nexus.agent.AgentTaskState
import com.example.nexus.ai.AiProviderLayer
import com.example.nexus.ai.ChatTurn
import com.example.nexus.ai.NexusAiErrorType
import com.example.nexus.ai.NexusAiException
import com.example.nexus.data.CustomSkillEntity
import com.example.nexus.data.MemoryItemEntity
import com.example.nexus.data.NexusDatabase
import com.example.nexus.data.NexusSettings
import com.example.nexus.data.ReminderEntity
import com.example.nexus.device.DeviceAdapter
import com.example.nexus.device.DeviceHardwareSnapshot
import com.example.nexus.memory.MemoryEngine
import com.example.nexus.models.GgufModelSpec
import com.example.nexus.models.ModelFit
import com.example.nexus.models.ModelManager
import com.example.nexus.models.ShaStatus
import com.example.nexus.security.PermissionDecision
import com.example.nexus.security.PermissionManager
import com.example.nexus.security.PermissionPolicy
import com.example.nexus.security.PermissionScope
import com.example.nexus.tools.SafeCalculator
import com.example.nexus.tools.ToolExecutionResult
import com.example.nexus.tools.ToolRegistry
import com.example.nexus.workspace.AndroidStorageAdapter
import com.example.nexus.workspace.WorkspaceManager
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ThinkingLevel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NexusCoreTests {
    private lateinit var context: Context
    private lateinit var db: NexusDatabase
    private lateinit var tempWorkspaceDir: File
    private lateinit var tempModelsDir: File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, NexusDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempWorkspaceDir = createTempDirectory("nexus_ws_test").toFile()
        tempModelsDir = createTempDirectory("nexus_models_test").toFile()
    }

    @After
    fun tearDown() {
        db.close()
        tempWorkspaceDir.deleteRecursively()
        tempModelsDir.deleteRecursively()
    }

    private fun buildToolRegistry(
        pm: PermissionManager = PermissionManager(db.auditLogDao()),
        wm: WorkspaceManager = WorkspaceManager(tempWorkspaceDir)
    ): ToolRegistry = ToolRegistry(
        permissionManager = pm,
        workspaceManager = wm,
        androidStorageAdapter = AndroidStorageAdapter(context),
        memoryEngine = MemoryEngine(db.memoryDao()),
        deviceAdapter = DeviceAdapter(context),
        noteDao = db.noteDao(),
        reminderDao = db.reminderDao(),
        customSkillDao = db.customSkillDao()
    )

    @Test
    fun calculator_evaluatesExpressionsSafelyWithoutEval() {
        assertEquals(22.0, SafeCalculator.evaluate("2 + 5 * 4"), 0.0001)
        assertEquals(40.0, SafeCalculator.evaluate("2 * (14 + 6)"), 0.0001)
        assertEquals(5.0, SafeCalculator.evaluate("sqrt(25)"), 0.0001)
        assertEquals(8.0, SafeCalculator.evaluate("2 ^ 3"), 0.0001)

        var divByZeroThrown = false
        try {
            SafeCalculator.evaluate("10 / 0")
        } catch (_: IllegalArgumentException) {
            divByZeroThrown = true
        }
        assertTrue(divByZeroThrown)
    }

    @Test
    fun workspaceManager_blocksPathTraversalSupportsCrudAndTruncatesReads() {
        val wm = WorkspaceManager(tempWorkspaceDir)
        wm.writeFile("docs/hello.txt", "nexus-content")
        assertEquals("nexus-content", wm.readFile("docs/hello.txt"))
        assertEquals(1, wm.search("nexus-content").size)

        val largePayload = "A".repeat(200)
        wm.writeFile("docs/large.txt", largePayload)
        val truncated = wm.readFile("docs/large.txt", maxBytes = 64)
        assertTrue(truncated.startsWith("A".repeat(64)))
        assertTrue(truncated.contains("[Truncated at 64 bytes]"))

        val exact = wm.readFile("docs/large.txt", maxBytes = 200)
        assertEquals(largePayload, exact)
        assertFalse(exact.contains("[Truncated"))

        var blockedDotDot = false
        try {
            wm.readFile("../../etc/passwd")
        } catch (_: SecurityException) {
            blockedDotDot = true
        }
        assertTrue("Expected ../ traversal to be blocked", blockedDotDot)

        var blockedWriteEscape = false
        try {
            wm.writeFile("../escape.txt", "bad")
        } catch (_: SecurityException) {
            blockedWriteEscape = true
        }
        assertTrue("Expected write escape to be blocked", blockedWriteEscape)
    }

    @Test
    fun androidStorageAdapter_blocksTraversalAndUsesSandboxMirrorWhenUnlinked() {
        val adapter = AndroidStorageAdapter(context)
        assertFalse(adapter.isSafLinked())
        assertTrue(adapter.getSafTreeLabel().contains("Zero-Permission Sandbox"))

        var blockedRead = false
        try {
            adapter.readFile("../secret.txt")
        } catch (_: SecurityException) {
            blockedRead = true
        }
        assertTrue("Expected SAF adapter to block ../ read traversal", blockedRead)

        var blockedWrite = false
        try {
            adapter.writeFile("nested/../../escape.txt", "nope")
        } catch (_: SecurityException) {
            blockedWrite = true
        }
        assertTrue("Expected SAF adapter to block ../ write traversal", blockedWrite)

        adapter.writeFile("notes/sample.txt", "sandbox-mirror-ok")
        assertEquals("sandbox-mirror-ok", adapter.readFile("notes/sample.txt"))
        assertTrue(adapter.listFiles("notes").any { it.name == "sample.txt" })
        assertTrue(adapter.search("mirror-ok").any { it.relativePath == "notes/sample.txt" })
    }

    @Test
    fun permissionManager_locksShellExecQueuesApprovalsAndPrunesAuditLog() = runBlocking {
        val pm = PermissionManager(db.auditLogDao())
        val unlocked = pm.setPolicy(PermissionScope.SHELL_EXEC, PermissionPolicy.ALLOW)
        assertFalse("SHELL_EXEC must remain locked", unlocked)
        assertTrue(pm.evaluate(PermissionScope.SHELL_EXEC, false) is PermissionDecision.Denied)
        assertTrue(pm.evaluate(PermissionScope.WORKSPACE_WRITE, true) is PermissionDecision.RequiresApproval)

        repeat(510) { idx ->
            pm.recordAudit("test_action", "system", "ALLOWED", "entry $idx")
        }
        assertEquals(PermissionManager.MAX_AUDIT_LOG_ENTRIES, db.auditLogDao().count())
    }

    @Test
    fun aiProviderHelpers_sanitizeHistoryParseSseAndCheckCleartext() {
        val rawHistory = listOf(
            ChatTurn("assistant", "orphan leading"),
            ChatTurn("user", "hi"),
            ChatTurn("user", "are you there?"),
            ChatTurn("assistant", "yes"),
            ChatTurn("assistant", "how can I help?"),
            ChatTurn("user", "unanswered trailing")
        )
        val sanitized = AiProviderLayer.sanitizeGeminiHistory(rawHistory)
        assertEquals(2, sanitized.size)
        assertEquals("user", sanitized[0].role)
        assertEquals("hi\n\nare you there?", sanitized[0].content)
        assertEquals("assistant", sanitized[1].role)
        assertEquals("yes\n\nhow can I help?", sanitized[1].content)

        assertEquals(
            "Hello",
            AiProviderLayer.parseSseDelta("""data: {"choices":[{"delta":{"content":"Hello"}}]}""")
        )
        assertNull(AiProviderLayer.parseSseDelta("data: [DONE]"))
        assertNull(AiProviderLayer.parseSseDelta(": keepalive"))
        assertNull(AiProviderLayer.parseSseDelta(""))

        assertFalse(AiProviderLayer.isNonLoopbackCleartext("http://127.0.0.1:8080"))
        assertFalse(AiProviderLayer.isNonLoopbackCleartext("http://localhost:8080/v1/chat"))
        assertFalse(AiProviderLayer.isNonLoopbackCleartext("https://openrouter.ai/api/v1"))
        assertTrue(AiProviderLayer.isNonLoopbackCleartext("http://192.168.1.5:8080"))

        assertEquals("gemini-4-hydrogen", AiProviderLayer.normalizeGeminiModel("unknown-model"))
        assertEquals("gemini-3.5-flash-lite", AiProviderLayer.normalizeGeminiModel("gemini-3.5-flash-lite"))
        assertEquals(ThinkingLevel.LOW, AiProviderLayer.thinkingLevelFor("gemini-4-hydrogen"))
        assertEquals(ThinkingLevel.MINIMAL, AiProviderLayer.thinkingLevelFor("gemini-3.5-flash-lite"))
    }

    @Test
    fun deviceAdapterAndModelManager_recommendValidateUrlsAndVerifySha256() = runBlocking {
        val memSample = """
            MemTotal:        2048000 kB
            MemFree:          420000 kB
            MemAvailable:    1024000 kB
        """.trimIndent()
        val memStats = DeviceAdapter.parseProcMemInfo(memSample)
        assertEquals(2000L, memStats.totalMb)
        assertEquals(1000L, memStats.availableMb)

        val snapshot2Gb = DeviceHardwareSnapshot(
            deviceName = "Test 2GB Device",
            androidVersion = "Android 10",
            abi = "arm64-v8a",
            cpuCores = 4,
            cpuModel = "ARM64 Quad-Core",
            totalRamMb = memStats.totalMb,
            availableRamMb = memStats.availableMb,
            freeStorageMb = 8192L,
            totalStorageMb = 16384L,
            sourceTag = "DETECTED",
            runtimes = emptyList()
        )
        val mm = ModelManager(tempModelsDir)
        val evaluated = mm.evaluateModels(snapshot2Gb)
        val qwen05 = evaluated.first { it.spec.id == "qwen2.5-0.5b-instruct-q4" }
        val phi3 = evaluated.first { it.spec.id == "phi-3-mini-4k-q4" }

        assertEquals(ModelFit.SMOOTH, qwen05.fit)
        assertTrue(qwen05.isRecommended)
        assertEquals(ModelFit.INCOMPATIBLE, phi3.fit)

        val snapshot6Gb = snapshot2Gb.copy(
            deviceName = "Test 6GB Device",
            totalRamMb = 6144L,
            availableRamMb = 4400L,
            freeStorageMb = 16384L
        )
        val evaluated6Gb = mm.evaluateModels(snapshot6Gb)
        assertTrue(evaluated6Gb.first { it.spec.id == "phi-3-mini-4k-q4" }.isRecommended)

        assertEquals("evil_model_.gguf", ModelManager.sanitizeFilename("../../evil model!.gguf"))
        assertNull(mm.addCustomDirectUrl("Bad", "http://192.168.1.9/m.gguf", 400, 600))
        assertNotNull(mm.lastError.value)

        val countBefore = mm.catalog().size
        val added = mm.addCustomDirectUrl("Local", "https://example.com/custom.gguf", 400, 600)
        assertNotNull(added)
        assertEquals(countBefore + 1, mm.catalog().size)
        mm.addCustomDirectUrl("Local Dup", "https://example.com/custom.gguf", 400, 600)
        assertEquals("Duplicate URL must not be added twice", countBefore + 1, mm.catalog().size)

        val payload = "gguf-test-bytes".toByteArray()
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it) }
        File(tempModelsDir, "sha_test.gguf").writeBytes(payload)

        val baseSpec = GgufModelSpec(
            id = "sha_test",
            name = "SHA Test",
            repo = "test/repo",
            filename = "sha_test.gguf",
            downloadUrl = "https://example.com/sha_test.gguf",
            sizeMb = 1,
            minFreeRamMb = 128,
            recommendedRamMb = 256,
            capabilityTier = 1,
            description = "Test"
        )
        assertEquals(ShaStatus.COMPUTED, mm.verifySha256(baseSpec)?.status)
        assertEquals(ShaStatus.VERIFIED, mm.verifySha256(baseSpec.copy(sha256 = expectedSha))?.status)
        assertEquals(ShaStatus.MISMATCH, mm.verifySha256(baseSpec.copy(sha256 = "0".repeat(64)))?.status)

        val health = mm.checkLlamaServerHealth("http://127.0.0.1:59999")
        assertFalse("Must honestly report unreachable llama-server", health.running)
    }

    @Test
    fun memoryEngine_scoresRelevantMemoriesFirst() {
        val items = listOf(
            MemoryItemEntity(id = 1, category = "project_context", title = "NEXUS Tablet", content = "Target hardware is low-RAM ARM64 2GB RAM", tags = "android,ram"),
            MemoryItemEntity(id = 2, category = "user_preferences", title = "Coffee", content = "Prefers black espresso", tags = "drink")
        )
        val ranked = MemoryEngine.scoreItems(items, "ARM64 RAM hardware")
        assertEquals(1, ranked.size)
        assertEquals(1L, ranked.first().item.id)
    }

    @Test
    fun toolRegistry_enforcesTerminalAllowlistScriptsRemindersAndCustomSkills() = runBlocking {
        val pm = PermissionManager(db.auditLogDao())
        val wm = WorkspaceManager(tempWorkspaceDir)
        val registry = buildToolRegistry(pm, wm)

        val pwdRes = registry.invoke("terminal_run", mapOf("command" to "pwd"))
        assertTrue(pwdRes is ToolExecutionResult.Success)
        assertEquals(wm.rootCanonicalPath, (pwdRes as ToolExecutionResult.Success).output)

        val blockedRm = registry.invoke("terminal_run", mapOf("command" to "rm -rf /"))
        assertTrue(blockedRm is ToolExecutionResult.Denied)

        wm.writeFile("demo.nx", "SET x 6\nSET xy 10\nCALC \$x * 2 + \$xy\nECHO total=\$xy\nLIST\nNOTE Demo | val=\$x")
        val scriptRes = registry.invoke("script_run", mapOf("path" to "demo.nx"), bypassApproval = true)
        assertTrue(scriptRes is ToolExecutionResult.Success)
        val scriptOut = (scriptRes as ToolExecutionResult.Success).output
        assertTrue(scriptOut.contains("=> 22"))
        assertTrue(scriptOut.contains("total=10"))
        assertTrue(scriptOut.contains("Saved note #"))

        wm.writeFile("bad.js", "console.log('hi')")
        assertTrue(registry.invoke("script_run", mapOf("path" to "bad.js"), bypassApproval = true) is ToolExecutionResult.Denied)
        wm.writeFile("bad.py", "print('hi')")
        assertTrue(registry.invoke("script_run", mapOf("path" to "bad.py"), bypassApproval = true) is ToolExecutionResult.Denied)

        val missingRem = registry.invoke("reminder_complete", mapOf("id" to "9999"))
        assertTrue(missingRem is ToolExecutionResult.Error)
        val remId = db.reminderDao().insert(ReminderEntity(title = "Test", dueHint = "today"))
        val okRem = registry.invoke("reminder_complete", mapOf("id" to remId.toString()))
        assertTrue(okRem is ToolExecutionResult.Success)

        db.customSkillDao().insert(
            CustomSkillEntity(
                name = "greet_user",
                description = "Greets a user",
                scope = PermissionScope.TASK_MANAGE.key,
                template = "Hello, {{input}}!"
            )
        )
        val descriptors = registry.getAllToolDescriptors()
        assertTrue(descriptors.any { it.name == "greet_user" && it.isCustomSkill })
        val skillRes = registry.invoke("greet_user", mapOf("input" to "NEXUS"))
        assertTrue(skillRes is ToolExecutionResult.Success)
        assertEquals("Hello, NEXUS!", (skillRes as ToolExecutionResult.Success).output)
    }

    @Test
    fun agentCore_parsesDecisionsAdaptsMultiStepLogsFallbackAndFailsOnError() = runBlocking {
        val d1 = AgentCore.parsePlannedDecision(
            """{"action":"TOOL","thought":"calc","toolName":"calculator","parameters":[{"key":"expression","value":"2+2"}]}""",
            strictRawJson = true
        )
        assertEquals("TOOL", d1.action)
        assertEquals("2+2", d1.params["expression"])

        val d2 = AgentCore.parsePlannedDecision(
            """Here is JSON: {"action":"TOOL","thought":"read","toolName":"workspace_read","params":{"path":"a.txt"}}""",
            strictRawJson = false
        )
        assertEquals("a.txt", d2.params["path"])

        val d3 = AgentCore.parsePlannedDecision(
            """{"action":"TOOL","thought":"legacy","toolName":"note_add","paramsJson":"{\"title\":\"T\",\"body\":\"B\"}"}"""
        )
        assertEquals("T", d3.params["title"])

        val pm = PermissionManager(db.auditLogDao())
        val wm = WorkspaceManager(tempWorkspaceDir)
        val registry = buildToolRegistry(pm, wm)

        var llmCallCount = 0
        val scriptedProvider = object : AiProviderLayer() {
            override suspend fun generateStructuredJson(
                settings: NexusSettings,
                prompt: String,
                schema: Schema?
            ): String {
                llmCallCount++
                return if (llmCallCount == 1) {
                    """{"action":"TOOL","thought":"compute","toolName":"calculator","parameters":[{"key":"expression","value":"7*6"}]}"""
                } else {
                    assertTrue("Observation must be fed back to step 2", prompt.contains("42"))
                    """{"action":"FINAL","thought":"done","finalAnswer":"Verified answer is 42"}"""
                }
            }
        }
        val multiStepAgent = AgentCore(scriptedProvider, registry, pm, db.agentTaskDao())
        val completed = multiStepAgent.runGoal("Compute 7 times 6", NexusSettings(), forceDeterministic = false)
        assertEquals(AgentTaskState.COMPLETED.name, completed.state)
        assertEquals("Verified answer is 42", completed.resultSummary)
        assertEquals(2, llmCallCount)

        val failingProvider = object : AiProviderLayer() {
            override suspend fun generateStructuredJson(
                settings: NexusSettings,
                prompt: String,
                schema: Schema?
            ): String {
                throw NexusAiException(NexusAiErrorType.MISSING_API_KEY, "No key configured")
            }
        }
        val fallbackAgent = AgentCore(failingProvider, registry, pm, db.agentTaskDao())
        val fbTask = fallbackAgent.runGoal("Calculate 3 + 4", NexusSettings(), forceDeterministic = false)
        assertEquals("DETERMINISTIC_FALLBACK", fbTask.plannerMode)
        val fbTraces = AgentCore.parseTraces(fbTask.stepsJson)
        assertTrue(fbTraces.any { it.status == "FALLBACK" && it.iteration == 0 && it.observation.contains("MISSING_API_KEY") })
        assertTrue(fbTask.resultSummary.contains("7"))

        val failedRead = fallbackAgent.runGoal("read file missing_file.txt", NexusSettings(), forceDeterministic = true)
        assertEquals(AgentTaskState.FAILED.name, failedRead.state)
    }

    @Test
    fun agentCore_pausesForApprovalAndResumesToCompleted() = runBlocking {
        val pm = PermissionManager(db.auditLogDao())
        val wm = WorkspaceManager(tempWorkspaceDir)
        val registry = buildToolRegistry(pm, wm)
        val agent = AgentCore(
            aiProvider = AiProviderLayer(),
            toolRegistry = registry,
            permissionManager = pm,
            agentTaskDao = db.agentTaskDao()
        )

        val pausedTask = agent.runGoal(
            goal = "Write file report.txt with summary",
            settings = NexusSettings(),
            forceDeterministic = true
        )
        assertEquals(AgentTaskState.AWAITING_APPROVAL.name, pausedTask.state)
        val pending = pm.pendingApprovals.value.firstOrNull()
        assertNotNull(pending)

        val resumed = agent.resumeAfterApproval(
            task = pausedTask,
            approvalId = pending!!.id,
            approved = true,
            settings = NexusSettings()
        )
        assertEquals(AgentTaskState.COMPLETED.name, resumed.state)
        assertTrue(wm.readFile("report.txt").contains("report.txt"))
    }
}
