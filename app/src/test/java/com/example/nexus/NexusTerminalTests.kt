package com.example.nexus

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.nexus.data.NexusDatabase
import com.example.nexus.data.NexusSettings
import com.example.nexus.device.DeviceAdapter
import com.example.nexus.memory.MemoryCategory
import com.example.nexus.memory.MemoryEngine
import com.example.nexus.models.ModelManager
import com.example.nexus.security.PermissionManager
import com.example.nexus.security.PermissionPolicy
import com.example.nexus.security.PermissionScope
import com.example.nexus.terminal.NexusShellEngine
import com.example.nexus.terminal.TerminalLineKind
import com.example.nexus.tools.ToolRegistry
import com.example.nexus.workspace.AndroidStorageAdapter
import com.example.nexus.workspace.WorkspaceManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NexusTerminalTests {
    private lateinit var context: Context
    private lateinit var db: NexusDatabase
    private lateinit var wsDir: File
    private lateinit var modelsDir: File
    private lateinit var workspaceManager: WorkspaceManager
    private lateinit var permissionManager: PermissionManager
    private lateinit var memoryEngine: MemoryEngine
    private lateinit var shell: NexusShellEngine

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, NexusDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        wsDir = createTempDirectory("nexus_term_ws").toFile()
        modelsDir = createTempDirectory("nexus_term_models").toFile()
        workspaceManager = WorkspaceManager(wsDir)
        permissionManager = PermissionManager(db.auditLogDao())
        memoryEngine = MemoryEngine(db.memoryDao())
        val deviceAdapter = DeviceAdapter(context)
        val modelManager = ModelManager(modelsDir)
        val toolRegistry = ToolRegistry(
            permissionManager = permissionManager,
            workspaceManager = workspaceManager,
            androidStorageAdapter = AndroidStorageAdapter(context),
            memoryEngine = memoryEngine,
            deviceAdapter = deviceAdapter,
            noteDao = db.noteDao(),
            reminderDao = db.reminderDao(),
            customSkillDao = db.customSkillDao()
        )
        shell = NexusShellEngine(
            workspaceManager = workspaceManager,
            deviceAdapter = deviceAdapter,
            modelManager = modelManager,
            memoryEngine = memoryEngine,
            noteDao = db.noteDao(),
            reminderDao = db.reminderDao(),
            permissionManager = permissionManager,
            toolRegistry = toolRegistry,
            settingsProvider = { NexusSettings() },
            termuxInstalledProvider = { false },
            onServerStart = { "mock-start" },
            onServerStop = { "mock-stop" }
        )
    }

    @After
    fun tearDown() {
        db.close()
        wsDir.deleteRecursively()
        modelsDir.deleteRecursively()
    }

    private fun stdoutOf(res: com.example.nexus.terminal.ShellResult): String =
        res.lines.filter { it.kind == TerminalLineKind.STDOUT || it.kind == TerminalLineKind.INFO || it.kind == TerminalLineKind.SUCCESS }
            .joinToString("\n") { it.text }

    private fun stderrOf(res: com.example.nexus.terminal.ShellResult): String =
        res.lines.filter { it.kind == TerminalLineKind.STDERR }.joinToString("\n") { it.text }

    @Test
    fun quotesVariablesChainingPipesAndRedirectionWork() = runBlocking {
        assertEquals(0, shell.execute("export GREETING=\"hello world\"").exitCode)
        val echoRes = shell.execute("echo \"\$GREETING\" '\$GREETING' # trailing comment")
        assertEquals("hello world \$GREETING", stdoutOf(echoRes))

        val redir = shell.execute("echo alpha > data.txt && echo beta >> data.txt && echo alpha >> data.txt")
        assertEquals(0, redir.exitCode)
        assertTrue(redir.workspaceChanged)

        val pipeRes = shell.execute("cat data.txt | sort | uniq -c")
        assertEquals(0, pipeRes.exitCode)
        val pipeOut = stdoutOf(pipeRes)
        assertTrue(pipeOut.contains("2 alpha"))
        assertTrue(pipeOut.contains("1 beta"))

        val orRes = shell.execute("false || echo recovered")
        assertEquals("recovered", stdoutOf(orRes))
        val andSkip = shell.execute("false && echo should_not_run")
        assertFalse(stdoutOf(andSkip).contains("should_not_run"))

        val exitCodeEcho = shell.execute("false; echo \$?")
        assertEquals("1", stdoutOf(exitCodeEcho))
    }

    @Test
    fun sandboxBlocksTraversalAndRootDeletion() = runBlocking {
        val cdEscape = shell.execute("cd ../../")
        assertEquals(1, cdEscape.exitCode)
        assertTrue(stderrOf(cdEscape).contains("escapes"))

        val catEscape = shell.execute("cat ../secret.txt")
        assertEquals(1, catEscape.exitCode)
        assertTrue(stderrOf(catEscape).contains("escapes"))

        val redirEscape = shell.execute("echo evil > ../escape.txt")
        assertEquals(1, redirEscape.exitCode)
        assertTrue(stderrOf(redirEscape).contains("escapes"))

        val rmRoot = shell.execute("rm -rf ~")
        assertEquals(1, rmRoot.exitCode)
        assertTrue(stderrOf(rmRoot).contains("root"))
    }

    @Test
    fun filesystemAndTextUtilitiesOperateInsideWorkspace() = runBlocking {
        assertEquals(0, shell.execute("mkdir -p docs/sub").exitCode)
        assertEquals(0, shell.execute("cd docs && touch note.md && echo \"Line One\" > note.md && echo \"line two\" >> note.md").exitCode)
        assertEquals("~/docs", shell.displayPromptPath())

        val grepRes = shell.execute("grep -i -n line note.md")
        assertEquals(0, grepRes.exitCode)
        assertTrue(stdoutOf(grepRes).contains("1:Line One"))
        assertTrue(stdoutOf(grepRes).contains("2:line two"))

        val wcRes = shell.execute("cat note.md | wc -l")
        assertEquals("2", stdoutOf(wcRes).trim())

        assertEquals(0, shell.execute("cp note.md sub/copy.md && mv sub/copy.md sub/moved.md").exitCode)
        val findRes = shell.execute("find . -name \"*.md\"")
        assertTrue(stdoutOf(findRes).contains("docs/sub/moved.md"))

        val b64 = stdoutOf(shell.execute("echo nexus | base64")).trim()
        assertEquals("nexus", stdoutOf(shell.execute("echo $b64 | base64 -d")).trim())

        assertEquals("42", stdoutOf(shell.execute("calc (6 + 1) * 6")).trim())
        assertEquals(0, shell.execute("cd -").exitCode)
        assertEquals("~", shell.displayPromptPath())

        val treeOut = stdoutOf(shell.execute("tree"))
        assertTrue(treeOut.contains("moved.md"))

        assertEquals(0, shell.execute("rm -r docs").exitCode)
        assertFalse(File(wsDir, "docs").exists())
    }

    @Test
    fun nexusCliNativeNoticesPermissionsAndTabCompletionWork() = runBlocking {
        memoryEngine.addMemory(MemoryCategory.IMPORTANT_FACTS, "Device RAM", "Auto detected hardware", "hw")
        val hw = shell.execute("nexus hw")
        assertEquals(0, hw.exitCode)
        assertTrue(stdoutOf(hw).contains("Tier:"))
        assertTrue(stdoutOf(hw).contains("RAM:"))

        val models = shell.execute("nexus models")
        assertEquals(0, models.exitCode)
        assertTrue(stdoutOf(models).contains("Detected Tier:"))

        assertEquals(0, shell.execute("nexus notes add \"Term Title | hello note\"").exitCode)
        assertTrue(stdoutOf(shell.execute("nexus notes")).contains("Term Title"))

        assertEquals(0, shell.execute("nexus reminders add Test reminder").exitCode)
        assertTrue(stdoutOf(shell.execute("nexus reminders")).contains("Test reminder"))

        assertTrue(stdoutOf(shell.execute("nexus mem hardware")).contains("Device RAM"))
        assertEquals("mock-start", stdoutOf(shell.execute("nexus server start")))

        val pkgRes = shell.execute("pkg install python")
        assertEquals(127, pkgRes.exitCode)
        assertTrue(stderrOf(pkgRes).contains("Termux"))

        workspaceManager.writeFile("alpha.nx", "ECHO ok\nCALC 2 + 3")
        val nxRes = shell.execute("nx alpha.nx")
        assertEquals(0, nxRes.exitCode)
        assertTrue(stdoutOf(nxRes).contains("=> 5"))

        // Tab completion
        assertTrue(shell.complete("gr").contains("grep"))
        assertTrue(shell.complete("nexus m").contains("models"))
        assertTrue(shell.complete("cat al").contains("alpha.nx"))

        // Security policy DENY must block terminal writes too
        assertTrue(permissionManager.setPolicy(PermissionScope.WORKSPACE_WRITE, PermissionPolicy.DENY))
        val blockedWrite = shell.execute("echo blocked > deny.txt")
        assertEquals(1, blockedWrite.exitCode)
        assertTrue(stderrOf(blockedWrite).contains("DENY"))
        assertFalse(File(wsDir, "deny.txt").exists())
    }
}
