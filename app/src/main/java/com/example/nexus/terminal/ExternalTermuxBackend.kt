package com.example.nexus.terminal

import android.content.Context
import com.example.nexus.models.AllowExternalAppsState
import com.example.nexus.models.TermuxBridge
import com.example.nexus.models.TermuxDispatchResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Backend (3): External Termux via `RUN_COMMAND` reusing [TermuxBridge].
 * Checks all three prerequisites individually and captures stdout/stderr/exitCode
 * via a non-exported [TermuxResultReceiver] PendingIntent where supported.
 */
class ExternalTermuxBackend(
    private val context: Context,
    private val sharedWorkspacePathProvider: () -> String,
    private val prootAvailableProvider: () -> Boolean = { false }
) : ShellBackend {
    override val type: ShellBackendType = ShellBackendType.EXTERNAL_TERMUX
    override val displayName: String = type.displayName

    private val lineIdCounter = AtomicLong(100_000L)
    private val _status = MutableStateFlow(buildStatus())
    override val status: StateFlow<ShellBackendStatus> = _status.asStateFlow()

    @Volatile
    private var activeRequestId: String? = null

    override suspend fun checkAvailability(): ShellBackendStatus {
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
        return ShellStartResult.Started(
            "External Termux backend ready. Commands run via com.termux.RUN_COMMAND with PendingIntent output capture."
        )
    }

    override suspend fun run(command: String): ShellResult {
        val clean = command.trim()
        val promptLine = newLine(TerminalLineKind.PROMPT, "termux \$ $clean")
        if (clean.isEmpty()) {
            return ShellResult(listOf(promptLine), exitCode = 0, cwd = displayPromptPath())
        }

        val diag = TermuxBridge.inspectDiagnostics(context)
        if (!diag.installed || !diag.runCommandPermissionGranted) {
            val st = checkAvailability()
            return ShellResult(
                lines = listOf(
                    promptLine,
                    newLine(TerminalLineKind.STDERR, "Termux backend unavailable: ${st.summary}")
                ),
                exitCode = 127,
                cwd = displayPromptPath()
            )
        }

        val requestId = UUID.randomUUID().toString().take(12)
        activeRequestId = requestId
        TermuxResultBus.registerRequest(requestId)

        val workdir = sharedWorkspacePathProvider().ifBlank { TermuxBridge.TERMUX_HOME }
        val lines = mutableListOf(promptLine)

        return when (val res = TermuxBridge.runCommand(context, clean, workdir = workdir, requestId = requestId)) {
            TermuxDispatchResult.TermuxNotInstalled -> {
                TermuxResultBus.cancelRequest(requestId)
                activeRequestId = null
                checkAvailability()
                lines.add(newLine(TerminalLineKind.STDERR, "Termux (com.termux) is not installed."))
                ShellResult(lines, exitCode = 127, cwd = displayPromptPath())
            }
            TermuxDispatchResult.PermissionRequired -> {
                TermuxResultBus.cancelRequest(requestId)
                activeRequestId = null
                checkAvailability()
                lines.add(newLine(TerminalLineKind.STDERR, "Permission required: ${TermuxBridge.PERMISSION_RUN_COMMAND}"))
                ShellResult(lines, exitCode = 126, cwd = displayPromptPath())
            }
            is TermuxDispatchResult.AllowExternalAppsRejected -> {
                TermuxResultBus.cancelRequest(requestId)
                activeRequestId = null
                checkAvailability()
                lines.add(newLine(TerminalLineKind.STDERR, res.message))
                lines.add(newLine(TerminalLineKind.INFO, "Run in Termux: ${TermuxBridge.ENABLE_EXTERNAL_APPS_CMD}"))
                ShellResult(lines, exitCode = 126, cwd = displayPromptPath())
            }
            is TermuxDispatchResult.Error -> {
                TermuxResultBus.cancelRequest(requestId)
                activeRequestId = null
                lines.add(newLine(TerminalLineKind.STDERR, res.message))
                ShellResult(lines, exitCode = 1, cwd = displayPromptPath())
            }
            is TermuxDispatchResult.Dispatched -> {
                val payload = TermuxResultBus.awaitResult(requestId, timeoutMs = 15_000L)
                activeRequestId = null
                if (payload == null) {
                    lines.add(
                        newLine(
                            TerminalLineKind.INFO,
                            "Dispatched to Termux (id=$requestId), but no result PendingIntent arrived within 15s."
                        )
                    )
                    lines.add(
                        newLine(
                            TerminalLineKind.INFO,
                            "Check that allow-external-apps=true is enabled in ~/.termux/termux.properties and Termux wasn't killed in background."
                        )
                    )
                    ShellResult(lines, exitCode = 0, cwd = displayPromptPath())
                } else {
                    checkAvailability()
                    if (payload.stdout.isNotBlank()) {
                        payload.stdout.trimEnd('\n').lines().forEach {
                            lines.add(newLine(TerminalLineKind.STDOUT, it))
                        }
                    }
                    if (payload.stderr.isNotBlank()) {
                        payload.stderr.trimEnd('\n').lines().forEach {
                            lines.add(newLine(TerminalLineKind.STDERR, it))
                        }
                    }
                    if (payload.errMessage.isNotBlank()) {
                        lines.add(newLine(TerminalLineKind.STDERR, "Termux error (${payload.errCode}): ${payload.errMessage}"))
                    }
                    if (payload.stdout.isBlank() && payload.stderr.isBlank() && payload.errMessage.isBlank()) {
                        lines.add(newLine(TerminalLineKind.INFO, "(command exited with code ${payload.exitCode}, no output)"))
                    }
                    ShellResult(lines, exitCode = payload.exitCode, cwd = displayPromptPath())
                }
            }
        }
    }

    override suspend fun stop(): ShellStopResult {
        activeRequestId?.let {
            TermuxResultBus.cancelRequest(it)
            activeRequestId = null
        }
        checkAvailability()
        return ShellStopResult.Stopped("Cancelled waiting for pending Termux command result.")
    }

    override fun displayPromptPath(): String = "termux"

    override fun welcomeLines(): List<TerminalLine> = listOf(
        newLine(TerminalLineKind.SUCCESS, "NEXUS External Termux Backend (com.termux.RUN_COMMAND)"),
        newLine(TerminalLineKind.INFO, "Output capture uses a non-exported PendingIntent receiver where supported by Termux."),
        newLine(TerminalLineKind.INFO, "Android 11+ note: Scoped Storage may block Termux from reading Android/data/ — keep a shared folder path Termux can access.")
    )

    private fun buildStatus(): ShellBackendStatus {
        val diag = TermuxBridge.inspectDiagnostics(context)
        val checks = listOf(
            BackendCheck(
                id = "termux_installed",
                label = "Termux installed (com.termux)",
                state = if (diag.installed) CheckState.PASS else CheckState.FAIL,
                detail = if (diag.installed) "Termux package detected." else "Termux is not installed on this device.",
                fixHint = if (diag.installed) null else "Install Termux from F-Droid or GitHub releases."
            ),
            BackendCheck(
                id = "run_command_permission",
                label = "RUN_COMMAND permission granted",
                state = when {
                    !diag.installed -> CheckState.FAIL
                    diag.runCommandPermissionGranted -> CheckState.PASS
                    else -> CheckState.FAIL
                },
                detail = when {
                    !diag.installed -> "Install Termux first before requesting RUN_COMMAND."
                    diag.runCommandPermissionGranted -> "com.termux.permission.RUN_COMMAND granted."
                    else -> "Runtime permission com.termux.permission.RUN_COMMAND is missing."
                },
                fixHint = if (diag.installed && !diag.runCommandPermissionGranted) "Tap Grant Permission." else null
            ),
            BackendCheck(
                id = "allow_external_apps",
                label = "allow-external-apps=true in Termux",
                state = when (diag.allowExternalAppsState) {
                    AllowExternalAppsState.CONFIRMED_ENABLED -> CheckState.PASS
                    AllowExternalAppsState.REJECTED -> CheckState.FAIL
                    AllowExternalAppsState.UNKNOWN_VERIFY -> CheckState.WARN_UNVERIFIED
                },
                detail = when (diag.allowExternalAppsState) {
                    AllowExternalAppsState.CONFIRMED_ENABLED ->
                        "Confirmed via received Termux result PendingIntent."
                    AllowExternalAppsState.REJECTED ->
                        "Termux rejected the last command with SecurityException."
                    AllowExternalAppsState.UNKNOWN_VERIFY ->
                        "Cannot be read directly from Android sandbox. Verify manually in ~/.termux/termux.properties."
                },
                fixHint = if (diag.allowExternalAppsState == AllowExternalAppsState.CONFIRMED_ENABLED) null
                else TermuxBridge.ENABLE_EXTERNAL_APPS_CMD
            ),
            BackendCheck(
                id = "result_pending_intent",
                label = "PendingIntent output capture",
                state = CheckState.PASS,
                detail = "Non-exported TermuxResultReceiver captures stdout, stderr, and exitCode."
            )
        )

        val ready = diag.installed && diag.runCommandPermissionGranted &&
            diag.allowExternalAppsState != AllowExternalAppsState.REJECTED
        val state = when {
            !diag.installed -> BackendRunState.UNAVAILABLE
            !diag.runCommandPermissionGranted -> BackendRunState.NEEDS_SETUP
            diag.allowExternalAppsState == AllowExternalAppsState.REJECTED -> BackendRunState.NEEDS_SETUP
            else -> BackendRunState.READY
        }
        val summary = when {
            !diag.installed -> "Termux (com.termux) is not installed."
            !diag.runCommandPermissionGranted -> "RUN_COMMAND permission is required."
            diag.allowExternalAppsState == AllowExternalAppsState.REJECTED ->
                "Termux blocked the command — enable allow-external-apps=true."
            diag.allowExternalAppsState == AllowExternalAppsState.UNKNOWN_VERIFY ->
                "Termux ready (allow-external-apps=true unverified until first command)."
            else -> "Termux connected and verified."
        }
        val fallback = if (!ready) {
            LinuxCommandPolicy.pickSuggestedFallback(
                failedType = ShellBackendType.EXTERNAL_TERMUX,
                termuxAvailable = false,
                prootAvailable = prootAvailableProvider()
            )
        } else null

        return ShellBackendStatus(
            type = type,
            state = state,
            available = ready,
            summary = summary,
            checks = checks,
            suggestedFallback = fallback,
            notImplementedNote = "Android prevents checking ~/.termux/termux.properties directly before dispatching a command."
        )
    }

    private fun newLine(kind: TerminalLineKind, text: String) =
        TerminalLine(id = lineIdCounter.getAndIncrement(), kind = kind, text = text)
}
