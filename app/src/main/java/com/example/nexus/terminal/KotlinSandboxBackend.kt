package com.example.nexus.terminal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Backend (1): Pure Kotlin/JVM sandboxed Termux-style shell wrapping [NexusShellEngine].
 * Always available on all Android devices with zero native ELF binaries.
 */
class KotlinSandboxBackend(
    private val engine: NexusShellEngine
) : ShellBackend {
    override val type: ShellBackendType = ShellBackendType.KOTLIN_SANDBOX
    override val displayName: String = type.displayName

    private val _status = MutableStateFlow(readyStatus())
    override val status: StateFlow<ShellBackendStatus> = _status.asStateFlow()

    val commandHistory: List<String>
        get() = engine.commandHistory

    override suspend fun checkAvailability(): ShellBackendStatus {
        val next = readyStatus()
        _status.value = next
        return next
    }

    override suspend fun start(): ShellStartResult {
        _status.value = readyStatus(state = BackendRunState.RUNNING)
        return ShellStartResult.Started("Kotlin sandbox shell (nexus-sh) ready.")
    }

    override suspend fun run(command: String): ShellResult {
        return engine.execute(command)
    }

    override suspend fun stop(): ShellStopResult {
        _status.value = readyStatus(state = BackendRunState.READY)
        return ShellStopResult.Stopped("Kotlin sandbox session idle.")
    }

    override fun displayPromptPath(): String = engine.displayPromptPath()

    override fun welcomeLines(): List<TerminalLine> = engine.welcomeBannerLines()

    override fun complete(input: String): List<String> = engine.complete(input)

    private fun readyStatus(state: BackendRunState = BackendRunState.READY): ShellBackendStatus {
        return ShellBackendStatus(
            type = type,
            state = state,
            available = true,
            summary = "Pure Kotlin sandbox active inside nexus_workspace/ (no root / no ELF apt binaries).",
            checks = listOf(
                BackendCheck(
                    id = "jvm_engine",
                    label = "Kotlin sandbox engine",
                    state = CheckState.PASS,
                    detail = "nexus-sh 1.0 active in-process."
                ),
                BackendCheck(
                    id = "workspace_jail",
                    label = "Canonical workspace confinement",
                    state = CheckState.PASS,
                    detail = "Confined to nexus_workspace/ as \$HOME."
                )
            )
        )
    }
}
