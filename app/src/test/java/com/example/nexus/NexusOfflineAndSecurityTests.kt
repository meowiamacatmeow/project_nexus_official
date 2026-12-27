package com.example.nexus

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.nexus.agent.AgentCore
import com.example.nexus.agent.AgentStepTrace
import com.example.nexus.agent.AgentTaskState
import com.example.nexus.ai.AiProviderLayer
import com.example.nexus.ai.NexusAiErrorType
import com.example.nexus.ai.NexusAiException
import com.example.nexus.data.AiProviderType
import com.example.nexus.data.NexusDatabase
import com.example.nexus.data.NexusSettings
import com.example.nexus.data.NexusSettingsStore
import com.example.nexus.device.DeviceAdapter
import com.example.nexus.memory.MemoryEngine
import com.example.nexus.models.DownloadStatus
import com.example.nexus.models.GgufModelSpec
import com.example.nexus.models.ModelManager
import com.example.nexus.models.ShaStatus
import com.example.nexus.models.TermuxBridge
import com.example.nexus.security.PermissionManager
import com.example.nexus.security.SecureKeyStore
import com.example.nexus.tools.ToolRegistry
import com.example.nexus.workspace.AndroidStorageAdapter
import com.example.nexus.workspace.WorkspaceManager
import com.google.firebase.ai.type.Schema
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NexusOfflineAndSecurityTests {
    private lateinit var context: Context
    private lateinit var db: NexusDatabase
    private lateinit var tempWorkspaceDir: File
    private lateinit var tempModelsDir: File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(SecureKeyStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, NexusDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempWorkspaceDir = createTempDirectory("nexus_offline_ws").toFile()
        tempModelsDir = createTempDirectory("nexus_offline_models").toFile()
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

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun manifest_disablesCloudBackupSetsAppNameAndDeclaresTermuxPermission() {
        assertEquals("NEXUS", context.getString(R.string.app_name))
        assertEquals(
            "android:allowBackup must be false",
            0,
            context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP
        )
        @Suppress("DEPRECATION")
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(TermuxBridge.PERMISSION_RUN_COMMAND in requested)
    }

    @Test
    fun secureKeyStore_encryptsWithAesGcmDetectsTamperAndFailsClosed() {
        val rawPrefs = context.getSharedPreferences(SecureKeyStore.PREFS_NAME, Context.MODE_PRIVATE)
        val testKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = SecureKeyStore(context) { testKey }
        val secret = "sk-or-v1-super-secret-test-key"

        assertTrue(store.saveOpenRouterKey(secret))
        assertTrue(store.hasPersistedOpenRouterKey())
        val storedValues = rawPrefs.all.values.joinToString("|")
        assertFalse("Plaintext API key must never be written to SharedPreferences", storedValues.contains(secret))
        assertEquals(secret, store.loadOpenRouterKey())

        // Tamper with ciphertext; AES-GCM auth tag must reject and clear entry
        rawPrefs.edit().putString("or_key_ct", "AAAA").apply()
        assertEquals("", store.loadOpenRouterKey())
        assertFalse(store.hasPersistedOpenRouterKey())

        // Default AndroidKeyStore is unavailable on Robolectric JVM -> must fail closed (no plaintext)
        val unavailableStore = SecureKeyStore(context)
        assertFalse(unavailableStore.saveOpenRouterKey(secret))
        assertTrue("Failed Keystore save must leave SharedPreferences empty", rawPrefs.all.isEmpty())
    }

    @Test
    fun settingsStore_resolvesOfflineFirstDefaultAndTogglesOnlineOffline() {
        assertEquals(
            AiProviderType.LOCAL_LLAMA_CPP,
            NexusSettingsStore.resolveDefaultProvider(
                hasRegisteredLocalModel = true,
                hasExplicitChoice = false,
                savedProvider = AiProviderType.OPENROUTER_CLOUD
            )
        )
        assertEquals(
            AiProviderType.OPENROUTER_CLOUD,
            NexusSettingsStore.resolveDefaultProvider(
                hasRegisteredLocalModel = false,
                hasExplicitChoice = false,
                savedProvider = AiProviderType.LOCAL_LLAMA_CPP
            )
        )
        assertEquals(
            AiProviderType.GEMINI_CLOUD,
            NexusSettingsStore.resolveDefaultProvider(
                hasRegisteredLocalModel = true,
                hasExplicitChoice = true,
                savedProvider = AiProviderType.GEMINI_CLOUD
            )
        )

        val openRouterSettings = NexusSettings(
            providerType = AiProviderType.OPENROUTER_CLOUD,
            lastOnlineProvider = AiProviderType.OPENROUTER_CLOUD
        )
        assertEquals(AiProviderType.LOCAL_LLAMA_CPP, NexusSettingsStore.toggleOnlineOfflineTarget(openRouterSettings))

        val offlineFromGemini = NexusSettings(
            providerType = AiProviderType.LOCAL_LLAMA_CPP,
            lastOnlineProvider = AiProviderType.GEMINI_CLOUD
        )
        assertEquals(AiProviderType.GEMINI_CLOUD, NexusSettingsStore.toggleOnlineOfflineTarget(offlineFromGemini))

        val mm = ModelManager(tempModelsDir)
        assertFalse(mm.hasRegisteredLocalModel())
        File(tempModelsDir, "partial.gguf.part").writeText("abc")
        assertFalse(".part files must not count as registered models", mm.hasRegisteredLocalModel())
        File(tempModelsDir, "tiny.gguf").writeText("gguf")
        assertTrue(mm.hasRegisteredLocalModel())
    }

    @Test
    fun agentCore_repairsJsonBuildsCompactLocalPromptAndRetriesOnceBeforeFallback() = runBlocking {
        // Code fence + trailing comma + prose
        val fenced = "Sure!\n```json\n{\"action\":\"FINAL\",\"finalAnswer\":\"ok\",}\n```\nHope that helps!"
        assertEquals("{\"action\":\"FINAL\",\"finalAnswer\":\"ok\"}", AgentCore.extractFirstJsonObject(fenced))

        // Two consecutive objects -> extract only the first
        val twoObjs = "First: {\"action\":\"TOOL\",\"toolName\":\"calculator\",\"params\":{\"expression\":\"1+1\"}} Extra: {\"foo\":\"bar\"}"
        val parsed = AgentCore.parsePlannedDecision(twoObjs, strictRawJson = false)
        assertEquals("TOOL", parsed.action)
        assertEquals("calculator", parsed.toolName)
        assertEquals("1+1", parsed.params["expression"])

        // Braces inside quoted string must not terminate early
        val braced = "Prefix {\"action\":\"FINAL\",\"finalAnswer\":\"value is {42}!\"} suffix"
        assertEquals("value is {42}!", AgentCore.parsePlannedDecision(braced).finalAnswer)

        // Missing 'action' must throw so retry triggers
        var threwMissingAction = false
        try {
            AgentCore.parsePlannedDecision("{\"hello\":\"world\"}")
        } catch (_: IllegalArgumentException) {
            threwMissingAction = true
        }
        assertTrue(threwMissingAction)

        // Local prompt must be strictly shorter than cloud prompt
        val registry = buildToolRegistry()
        val sampleTrace = listOf(AgentStepTrace(1, "t", "workspace_list", emptyMap(), "EXECUTED", "a.txt"))
        val localPrompt = AgentCore.buildPlannerPrompt("Check files", registry.builtInTools, sampleTrace, "", isLocalCompact = true)
        val cloudPrompt = AgentCore.buildPlannerPrompt("Check files", registry.builtInTools, sampleTrace, "", isLocalCompact = false)
        assertTrue("Local prompt (${localPrompt.length}) should be shorter than cloud (${cloudPrompt.length})", localPrompt.length < cloudPrompt.length)

        // Retry once on invalid reply and recover without falling back
        val pm = PermissionManager(db.auditLogDao())
        val promptsSeen = mutableListOf<String>()
        val flakyProvider = object : AiProviderLayer() {
            override suspend fun generateStructuredJson(settings: NexusSettings, prompt: String, schema: Schema?): String {
                promptsSeen.add(prompt)
                assertNull("Local llama.cpp should not pass Gemini Schema", schema)
                return if (promptsSeen.size == 1) "Let me think about that..."
                else "{\"action\":\"FINAL\",\"finalAnswer\":\"Recovered on retry\"}"
            }
        }
        val localSettings = NexusSettings(providerType = AiProviderType.LOCAL_LLAMA_CPP)
        val recovered = AgentCore(flakyProvider, registry, pm, db.agentTaskDao())
            .runGoal("Say ok", localSettings, forceDeterministic = false)
        assertEquals(2, promptsSeen.size)
        assertTrue(promptsSeen[1].contains("not valid JSON"))
        assertEquals(AgentTaskState.COMPLETED.name, recovered.state)
        assertEquals("LLM", recovered.plannerMode)
        assertEquals("Recovered on retry", recovered.resultSummary)

        // Failing both attempts falls back transparently after 2 calls
        var alwaysBadCalls = 0
        val alwaysBadProvider = object : AiProviderLayer() {
            override suspend fun generateStructuredJson(settings: NexusSettings, prompt: String, schema: Schema?): String {
                alwaysBadCalls++
                return "no json here"
            }
        }
        val fb = AgentCore(alwaysBadProvider, registry, pm, db.agentTaskDao())
            .runGoal("Calculate 2 + 3", localSettings, forceDeterministic = false)
        assertEquals(2, alwaysBadCalls)
        assertEquals("DETERMINISTIC_FALLBACK", fb.plannerMode)
        assertTrue(AgentCore.parseTraces(fb.stepsJson).any { it.status == "FALLBACK" })

        // Unreachable server must NOT waste a retry call
        var unreachableCalls = 0
        val unreachableProvider = object : AiProviderLayer() {
            override suspend fun generateStructuredJson(settings: NexusSettings, prompt: String, schema: Schema?): String {
                unreachableCalls++
                throw NexusAiException(NexusAiErrorType.LOCAL_SERVER_UNREACHABLE, "Connection refused")
            }
        }
        AgentCore(unreachableProvider, registry, pm, db.agentTaskDao())
            .runGoal("Calculate 2 + 3", localSettings, forceDeterministic = false)
        assertEquals(1, unreachableCalls)
    }

    @Test
    fun termuxBridge_buildsSafePositionalArgvIntents() {
        val sneakyPath = "/sdcard/My Models/a;rm -rf /;.gguf"
        val startIntent = TermuxBridge.buildStartLlamaIntent(sneakyPath, 8085)
        assertEquals(TermuxBridge.ACTION_RUN_COMMAND, startIntent.action)
        assertEquals(TermuxBridge.TERMUX_PACKAGE, startIntent.component?.packageName)
        assertEquals(TermuxBridge.RUN_COMMAND_SERVICE, startIntent.component?.className)
        assertTrue(startIntent.getBooleanExtra(TermuxBridge.EXTRA_BACKGROUND, false))
        val args = startIntent.getStringArrayExtra(TermuxBridge.EXTRA_ARGUMENTS)
        assertNotNull(args)
        assertFalse("Path must never be interpolated into shell script string", args!![1].contains("rm -rf"))
        assertEquals(sneakyPath, args[3])
        assertEquals("8085", args[4])

        val stopIntent = TermuxBridge.buildStopLlamaIntent()
        assertEquals(TermuxBridge.ACTION_RUN_COMMAND, stopIntent.action)
        assertTrue(stopIntent.getBooleanExtra(TermuxBridge.EXTRA_BACKGROUND, false))
        val stopArgs = stopIntent.getStringArrayExtra(TermuxBridge.EXTRA_ARGUMENTS)
        assertTrue(stopArgs!![1].contains(".nexus_llama.pid"))
    }

    @Test
    fun modelManager_resumesWithHttpRangeVerifiesShaBeforeRegisteringAndSupportsPauseCancel() = runBlocking {
        val payload = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".repeat(400).toByteArray()
        val validSha = sha256Hex(payload)
        val receivedRanges = CopyOnWriteArrayList<String>()
        val firstChunkSent = CountDownLatch(1)
        val releaseSlowStream = CountDownLatch(1)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/model.gguf") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            if (range != null) receivedRanges.add(range)
            val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
            if (start >= payload.size) {
                ex.sendResponseHeaders(416, -1)
                ex.close()
                return@createContext
            }
            val slice = payload.copyOfRange(start, payload.size)
            val code = if (range != null && start > 0) 206 else 200
            if (code == 206) {
                ex.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
            }
            ex.sendResponseHeaders(code, slice.size.toLong())
            ex.responseBody.use { it.write(slice) }
        }
        server.createContext("/slow.gguf") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
            val slice = payload.copyOfRange(start, payload.size)
            val code = if (range != null && start > 0) 206 else 200
            ex.sendResponseHeaders(code, slice.size.toLong())
            runCatching {
                ex.responseBody.use { out ->
                    if (start == 0) {
                        out.write(slice, 0, 512)
                        out.flush()
                        firstChunkSent.countDown()
                        releaseSlowStream.await(5, TimeUnit.SECONDS)
                    } else {
                        out.write(slice)
                        out.flush()
                    }
                }
            }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val mm = ModelManager(tempModelsDir)

            // 1. Resume from existing partial file with Range header and valid SHA-256
            val resumeSpec = GgufModelSpec(
                id = "resume_ok",
                name = "Resume OK",
                repo = "local/test",
                filename = "resume_ok.gguf",
                downloadUrl = "$baseUrl/model.gguf",
                sizeMb = 1,
                minFreeRamMb = 128,
                recommendedRamMb = 256,
                capabilityTier = 1,
                description = "test",
                sha256 = validSha
            )
            val partFile = File(tempModelsDir, "resume_ok.gguf.part")
            partFile.writeBytes(payload.copyOfRange(0, 100))
            mm.downloadModel(resumeSpec)

            assertTrue("Expected Range: bytes=100- header", receivedRanges.contains("bytes=100-"))
            assertFalse("Partial file should be removed after rename", partFile.exists())
            val finalFile = File(tempModelsDir, "resume_ok.gguf")
            assertTrue(finalFile.exists())
            assertEquals(payload.size, finalFile.readBytes().size)
            assertEquals(DownloadStatus.COMPLETED, mm.activeStatuses.value["resume_ok"]?.first)
            assertEquals(ShaStatus.VERIFIED, mm.verifiedHashes.value["resume_ok"]?.status)

            // 2. Mismatched SHA-256 must NOT promote/register final .gguf file
            val badShaSpec = resumeSpec.copy(id = "bad_sha", filename = "bad_sha.gguf", sha256 = "f".repeat(64))
            mm.downloadModel(badShaSpec)
            assertFalse("Corrupt model must not be registered", File(tempModelsDir, "bad_sha.gguf").exists())
            assertFalse("Corrupt .part file must be discarded", File(tempModelsDir, "bad_sha.gguf.part").exists())
            assertEquals(DownloadStatus.FAILED, mm.activeStatuses.value["bad_sha"]?.first)
            assertEquals(ShaStatus.MISMATCH, mm.verifiedHashes.value["bad_sha"]?.status)

            // 3. Pause mid-stream preserves .part and marks PAUSED; resume finishes cleanly
            val slowSpec = resumeSpec.copy(id = "slow_ok", filename = "slow_ok.gguf", downloadUrl = "$baseUrl/slow.gguf")
            val job = launch(Dispatchers.IO) { mm.downloadModel(slowSpec) }
            mm.registerJob(slowSpec.id, job)
            assertTrue("Expected server to send initial chunk", firstChunkSent.await(5, TimeUnit.SECONDS))
            delay(80)
            mm.pauseDownload(slowSpec.id)
            job.join()
            releaseSlowStream.countDown()

            val slowPart = File(tempModelsDir, "slow_ok.gguf.part")
            assertTrue("Paused download should retain .part bytes", slowPart.exists() && slowPart.length() > 0L)
            assertEquals(DownloadStatus.PAUSED, mm.activeStatuses.value["slow_ok"]?.first)
            assertFalse(File(tempModelsDir, "slow_ok.gguf").exists())

            mm.downloadModel(slowSpec)
            assertTrue(File(tempModelsDir, "slow_ok.gguf").exists())
            assertEquals(DownloadStatus.COMPLETED, mm.activeStatuses.value["slow_ok"]?.first)

            // 4. Cancel/remove deletes files and clears status
            mm.cancelAndRemoveDownload(slowSpec)
            assertFalse(File(tempModelsDir, "slow_ok.gguf").exists())
            assertFalse(slowPart.exists())
            assertNull(mm.activeStatuses.value["slow_ok"])
        } finally {
            releaseSlowStream.countDown()
            server.stop(0)
        }
    }

    @Test
    fun agentCore_fullLocalModelRunCreatesNotesFileWithApprovalAndListsFolder() = runBlocking {
        val turn = AtomicInteger(0)
        val capturedBodies = CopyOnWriteArrayList<String>()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { ex ->
            val reqBody = ex.requestBody.bufferedReader(Charsets.UTF_8).readText()
            capturedBodies.add(reqBody)
            val content = when (turn.incrementAndGet()) {
                1 -> "Sure, I will create the file.\n```json\n{\"action\":\"TOOL\",\"thought\":\"create notes\",\"toolName\":\"workspace_write\",\"params\":{\"path\":\"notes.txt\",\"content\":\"hello from local llm\",},}\n```"
                2 -> "Hmm let me check what to do next..." // triggers single strict-JSON retry
                3 -> "{\"action\":\"TOOL\",\"thought\":\"verify folder\",\"toolName\":\"workspace_list\",\"params\":{\"path\":\"\"}} trailing {\"ignored\":true}"
                else -> "{\"action\":\"FINAL\",\"finalAnswer\":\"Created notes.txt and verified via workspace_list.\"}"
            }
            val respJson = JSONObject().put(
                "choices",
                JSONArray().put(
                    JSONObject().put(
                        "message",
                        JSONObject().put("role", "assistant").put("content", content)
                    )
                )
            ).toString().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, respJson.size.toLong())
            ex.responseBody.use { it.write(respJson) }
        }
        server.start()
        try {
            val pm = PermissionManager(db.auditLogDao())
            val wm = WorkspaceManager(tempWorkspaceDir)
            val registry = buildToolRegistry(pm, wm)
            val agent = AgentCore(AiProviderLayer(), registry, pm, db.agentTaskDao())
            val localSettings = NexusSettings(
                providerType = AiProviderType.LOCAL_LLAMA_CPP,
                localLlamaUrl = "http://127.0.0.1:${server.address.port}",
                localLlamaModel = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
                injectMemoryContext = false
            )

            // Step 1: pauses for user approval before writing notes.txt
            val paused = agent.runGoal("create a notes file, then list the folder", localSettings, forceDeterministic = false)
            assertEquals(AgentTaskState.AWAITING_APPROVAL.name, paused.state)
            assertEquals("LLM", paused.plannerMode)
            assertTrue("notes.txt must not be written before approval", wm.list().none { it.name == "notes.txt" })
            val approval = pm.pendingApprovals.value.single()
            assertEquals("workspace_write", approval.toolName)

            // Step 2: approve -> writes file -> model emits bad JSON -> retried -> workspace_list -> FINAL
            val completed = agent.resumeAfterApproval(paused, approval.id, approved = true, settings = localSettings)
            assertEquals(AgentTaskState.COMPLETED.name, completed.state)
            assertEquals("LLM", completed.plannerMode)
            assertEquals("hello from local llm", wm.readFile("notes.txt"))
            assertEquals(4, turn.get())
            assertTrue("Turn 2 should include write observation", capturedBodies[1].contains("Wrote"))
            assertTrue("Turn 3 should be the strict JSON retry prompt", capturedBodies[2].contains("not valid JSON"))
            assertTrue("Turn 4 should include notes.txt from workspace_list", capturedBodies[3].contains("notes.txt"))

            val traces = AgentCore.parseTraces(completed.stepsJson)
            assertTrue(traces.any { it.toolName == "workspace_write" && it.status == "EXECUTED" })
            assertTrue(traces.any { it.toolName == "workspace_list" && it.status == "EXECUTED" })
            assertFalse(traces.any { it.status == "FALLBACK" })
        } finally {
            server.stop(0)
        }
    }
}
