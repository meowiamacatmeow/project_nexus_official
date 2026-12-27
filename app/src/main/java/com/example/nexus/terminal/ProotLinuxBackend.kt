package com.example.nexus.terminal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Backend (2): Inbuilt Linux environment via `proot` (`jniLibs/arm64-v8a/libproot.so`).
 *
 * Mounts ONLY the user-chosen shared workspace folder at `/workspace`.
 * In builds without `libproot.so` bundled or without an extracted rootfs, reports exact
 * failing/unimplemented checks honestly and suggests the next available backend.
 */
class ProotLinuxBackend(
    val envManager: ProotEnvironmentManager,
    private val sharedWorkspaceDirProvider: () -> File,
    private val termuxAvailableProvider: () -> Boolean = { false }
) : ShellBackend {
    override val type: ShellBackendType = ShellBackendType.INBUILT_PROOT_LINUX
    override val displayName: String = type.displayName

    private val lineIdCounter = AtomicLong(200_000L)
    private val _status = MutableStateFlow(
        ShellBackendStatus(
            type = type,
            state = BackendRunState.UNAVAILABLE,
            available = false,
            summary = "Pending environment check..."
        )
    )
    override val status: StateFlow<ShellBackendStatus> = _status.asStateFlow()

    @Volatile
    private var currentProcess: Process? = null

    override suspend fun checkAvailability(): ShellBackendStatus {
        envManager.refreshSnapshot(sharedWorkspaceDirProvider().absolutePath)
        val next = buildStatus()
        _status.value = next
        return next
    }

    override suspend fun start(): ShellStartResult {
        val current = checkAvailability()
        if (!current.available) {
            return ShellStartResult.Unavailable(current)
        }
        _status.value = current.copy(state = BackendRunState.RUNNING)
        return ShellStartResult.Started("Inbuilt Linux (proot) ready with /workspace bind mount.")
    }

    override suspend fun run(command: String): ShellResult = withContext(Dispatchers.IO) {
        val clean = command.trim()
        val promptLine = newLine(TerminalLineKind.PROMPT, "proot:/workspace \$ $clean")
        if (clean.isEmpty()) {
            return@withContext ShellResult(listOf(promptLine), exitCode = 0, cwd = displayPromptPath())
        }
        val st = checkAvailability()
        if (!st.available) {
            return@withContext ShellResult(
                lines = listOf(
                    promptLine,
                    newLine(TerminalLineKind.STDERR, "Inbuilt Linux (proot) unavailable: ${st.summary}"),
                    newLine(
                        TerminalLineKind.INFO,
                        st.notImplementedNote ?: "Open Linux Setup or switch to an available backend."
                    )
                ),
                exitCode = 127,
                cwd = displayPromptPath()
            )
        }

        val workspaceDir = sharedWorkspaceDirProvider()
        val argv = envManager.buildProotArgv(workspaceDir, clean)
        val lines = mutableListOf(promptLine)

        try {
            val pb = ProcessBuilder(argv)
                .redirectErrorStream(false)
            pb.environment()["PROOT_TMP_DIR"] = File(envManager.envDir, "tmp").apply { mkdirs() }.absolutePath
            val proc = pb.start()
            currentProcess = proc

            val (stdout, stderr, exitCode) = withTimeout(25_000L) {
                val outText = proc.inputStream.bufferedReader().use { it.readText().take(64 * 1024) }
                val errText = proc.errorStream.bufferedReader().use { it.readText().take(32 * 1024) }
                val code = proc.waitFor()
                Triple(outText, errText, code)
            }
            currentProcess = null
            if (stdout.isNotBlank()) {
                stdout.trimEnd('\n').lines().forEach { lines.add(newLine(TerminalLineKind.STDOUT, it)) }
            }
            if (stderr.isNotBlank()) {
                stderr.trimEnd('\n').lines().forEach { lines.add(newLine(TerminalLineKind.STDERR, it)) }
            }
            if (stdout.isBlank() && stderr.isBlank()) {
                lines.add(newLine(TerminalLineKind.INFO, "(exited with code $exitCode, no output)"))
            }
            ShellResult(lines, exitCode = exitCode, workspaceChanged = true, cwd = displayPromptPath())
        } catch (e: Exception) {
            currentProcess?.destroyForcibly()
            currentProcess = null
            lines.add(newLine(TerminalLineKind.STDERR, "proot execution failed: ${e.localizedMessage ?: e.javaClass.simpleName}"))
            ShellResult(lines, exitCode = 1, cwd = displayPromptPath())
        }
    }

    override suspend fun stop(): ShellStopResult {
        currentProcess?.let { proc ->
            runCatching {
                proc.destroy()
                if (!proc.waitFor(500, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
            currentProcess = null
        }
        checkAvailability()
        return ShellStopResult.Stopped("Stopped active proot process (if any).")
    }

    override fun displayPromptPath(): String = "proot:/workspace"

    override fun welcomeLines(): List<TerminalLine> = listOf(
        newLine(TerminalLineKind.SUCCESS, "NEXUS Inbuilt Linux Backend (proot • arm64-v8a)"),
        newLine(TerminalLineKind.INFO, "Mounts ONLY the chosen shared workspace folder at /workspace inside the rootfs."),
        newLine(TerminalLineKind.INFO, "Note: libproot.so is NOT bundled in this build — see Linux Setup for details.")
    )

    private fun buildStatus(): ShellBackendStatus {
        val snap = envManager.snapshot.value
        val arm64 = envManager.isArm64Supported()
        val binary = envManager.isProotBinaryBundled()
        val extracted = envManager.isRootfsExtracted()
        val storageOk = snap.freeStorageMb >= snap.spec.minFreeStorageMb
        val wsDir = sharedWorkspaceDirProvider()

        val checks = listOf(
            BackendCheck(
                id = "abi_arm64",
                label = "ARM64 ABI support (arm64-v8a)",
                state = if (arm64) CheckState.PASS else CheckState.FAIL,
                detail = if (arm64) "arm64-v8a supported." else "Device ABI does not include arm64-v8a."
            ),
            BackendCheck(
                id = "proot_binary",
                label = "Bundled proot binary (jniLibs/arm64-v8a/libproot.so)",
                state = if (binary) CheckState.PASS else CheckState.NOT_IMPLEMENTED,
                detail = if (binary) "Found executable libproot.so at ${envManager.prootBinaryFile.absolutePath}."
                else "libproot.so is not bundled in app/src/main/jniLibs/arm64-v8a/ in this build.",
                fixHint = if (binary) null else "Place a compiled arm64-v8a libproot.so into app/src/main/jniLibs/arm64-v8a/ and rebuild."
            ),
            BackendCheck(
                id = "storage_space",
                label = "Free storage (>= ${snap.spec.minFreeStorageMb} MB)",
                state = if (storageOk) CheckState.PASS else CheckState.FAIL,
                detail = "${snap.freeStorageMb} MB free available."
            ),
            BackendCheck(
                id = "rootfs_state",
                label = "Linux rootfs image",
                state = when {
                    extracted -> CheckState.PASS
                    snap.state == ProotEnvState.ARCHIVE_VERIFIED -> CheckState.WARN_UNVERIFIED
                    else -> CheckState.NOT_IMPLEMENTED
                },
                detail = when {
                    extracted -> "Rootfs extracted at ${envManager.rootfsDir.absolutePath}."
                    snap.state == ProotEnvState.ARCHIVE_VERIFIED ->
                        "Archive downloaded & verified; tar.gz extraction step is not wired in this build."
                    else -> "Rootfs not downloaded yet (${snap.spec.estimatedSizeMb} MB archive)."
                }
            ),
            BackendCheck(
                id = "workspace_mount",
                label = "Workspace-only bind mount",
                state = CheckState.PASS,
                detail = "${wsDir.absolutePath} -> /workspace (root / and broad storage are NOT mounted)."
            )
        )

        val available = arm64 && binary && extracted
        val summary = when {
            !arm64 -> "Unsupported CPU ABI (requires arm64-v8a)."
            !binary -> "NOT BUNDLED: arm64 libproot.so is missing from this build."
            !extracted -> "Rootfs not extracted yet. Open Linux Setup."
            else -> "Inbuilt Linux (proot) ready."
        }
        val fallback = if (!available) {
            LinuxCommandPolicy.pickSuggestedFallback(
                failedType = ShellBackendType.INBUILT_PROOT_LINUX,
                termuxAvailable = termuxAvailableProvider(),
                prootAvailable = false
            )
        } else null

        return ShellBackendStatus(
            type = type,
            state = if (available) BackendRunState.READY else BackendRunState.UNAVAILABLE,
            available = available,
            summary = summary,
            checks = checks,
            suggestedFallback = fallback,
            notImplementedNote = "This build does not bundle libproot.so or auto-extract tar.gz rootfs archives (and will not download executable ELF binaries at runtime per Play Policy)."
        )
    }

    private fun newLine(kind: TerminalLineKind, text: String) =
        TerminalLine(id = lineIdCounter.getAndIncrement(), kind = kind, text = text)
}
