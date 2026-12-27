package com.example.nexus.terminal

import kotlinx.coroutines.flow.StateFlow

enum class ShellBackendType(
    val displayName: String,
    val shortLabel: String,
    val badge: String,
    val description: String,
    val allowsAgentLinuxCommand: Boolean
) {
    KOTLIN_SANDBOX(
        displayName = "Kotlin Sandbox Shell",
        shortLabel = "Sandbox",
        badge = "IN-APP • SAFE",
        description = "Pure Kotlin/JVM Termux-style shell inside nexus_workspace/. Always available; no root or ELF binaries.",
        allowsAgentLinuxCommand = false
    ),
    INBUILT_PROOT_LINUX(
        displayName = "Inbuilt Linux (proot)",
        shortLabel = "Linux (proot)",
        badge = "NEEDS LIBPROOT",
        description = "Runs an isolated rootfs via bundled arm64 libproot.so with only the chosen workspace folder mounted.",
        allowsAgentLinuxCommand = true
    ),
    EXTERNAL_TERMUX(
        displayName = "External Termux",
        shortLabel = "Termux",
        badge = "RUN_COMMAND",
        description = "Dispatches commands to com.termux via RUN_COMMAND and captures output through result PendingIntent.",
        allowsAgentLinuxCommand = true
    );

    companion object {
        fun fromStored(raw: String): ShellBackendType =
            entries.find { it.name.equals(raw.trim(), ignoreCase = true) } ?: KOTLIN_SANDBOX
    }
}

enum class CheckState {
    PASS,
    FAIL,
    WARN_UNVERIFIED,
    NOT_IMPLEMENTED
}

data class BackendCheck(
    val id: String,
    val label: String,
    val state: CheckState,
    val detail: String,
    val fixHint: String? = null
)

enum class BackendRunState {
    READY,
    RUNNING,
    NEEDS_SETUP,
    UNAVAILABLE,
    ERROR
}

data class ShellBackendStatus(
    val type: ShellBackendType,
    val state: BackendRunState,
    val available: Boolean,
    val summary: String,
    val checks: List<BackendCheck> = emptyList(),
    val suggestedFallback: ShellBackendType? = null,
    val notImplementedNote: String? = null
) {
    val failingChecks: List<BackendCheck>
        get() = checks.filter { it.state == CheckState.FAIL || it.state == CheckState.NOT_IMPLEMENTED }
}

sealed interface ShellStartResult {
    data class Started(val message: String) : ShellStartResult
    data class Unavailable(val status: ShellBackendStatus) : ShellStartResult
}

sealed interface ShellStopResult {
    data class Stopped(val message: String) : ShellStopResult
}

/**
 * Common contract for pluggable NEXUS Terminal backends.
 */
interface ShellBackend {
    val type: ShellBackendType
    val displayName: String
    val status: StateFlow<ShellBackendStatus>

    suspend fun checkAvailability(): ShellBackendStatus
    suspend fun start(): ShellStartResult
    suspend fun run(command: String): ShellResult
    suspend fun stop(): ShellStopResult

    fun displayPromptPath(): String
    fun welcomeLines(): List<TerminalLine>
    fun complete(input: String): List<String> = emptyList()
    fun clear() {}
}

enum class LinuxCommandRisk(val label: String) {
    DELETE("DELETE"),
    OVERWRITE("OVERWRITE"),
    INSTALL("INSTALL"),
    CHMOD("CHMOD/PERM"),
    PROCESS("PROCESS"),
    FIND_ACTION("FIND -DELETE/-EXEC"),
    NETWORK("NETWORK"),
    COMPLEX("COMPLEX"),
    HIGH_RISK("HIGH RISK")
}

object LinuxCommandPolicy {
    private val DELETE_PATTERNS = listOf(
        Regex("""(^|[;&|\s])rm(\s+|$)"""),
        Regex("""(^|[;&|\s])rmdir(\s+|$)"""),
        Regex("""(^|[;&|\s])shred(\s+|$)"""),
        Regex("""(^|[;&|\s])unlink(\s+|$)"""),
        Regex("""(^|[;&|\s])dd(\s+|$)"""),
        Regex("""(^|[;&|\s])truncate(\s+|$)"""),
        Regex("""\bfind\b.*\s-delete\b""")
    )

    private val OVERWRITE_PATTERNS = listOf(
        // Matches > or >> redirections while avoiding ->, =>, and 2>&1 fd duplications
        Regex("""(?<![=<\-])>{1,2}(?![&>])"""),
        Regex("""(^|[;&|\s])(tee|dd|mv)(\s+|$)""")
    )

    private val INSTALL_PATTERNS = listOf(
        Regex("""(^|[;&|\s])(apt|apt-get|pkg|apk|dpkg|rpm|pacman|dnf|yum|brew)(\s+|$)"""),
        Regex("""(^|[;&|\s])(pip|pip3|npm|pnpm|yarn|cargo|gem|composer)(\s+|$)"""),
        Regex("""\bpython3?\s+-m\s+pip\b""")
    )

    private val CHMOD_PATTERNS = listOf(
        Regex("""(^|[;&|\s])(chmod|chown|chgrp|chattr|umask|setfacl)(\s+|$)""")
    )

    private val PROCESS_PATTERNS = listOf(
        Regex("""(^|[;&|\s])(kill|pkill)(\s+|$)""")
    )

    private val FIND_ACTION_PATTERNS = listOf(
        Regex("""\bfind\b.*\s-(delete|exec|execdir)\b""")
    )

    private val NETWORK_PATTERNS = listOf(
        Regex("""(^|[;&|\s])(curl|wget|ssh|scp|sftp|rsync|nc|netcat|socat|nmap|ping|dig|nslookup|telnet|ftp)(\s+|$)"""),
        Regex("""\bgit\s+(clone|pull|push|fetch|ls-remote)\b""")
    )

    private val COMPLEX_PATTERNS = listOf(
        Regex("""\$\("""),
        Regex("""`[^`]*`"""),
        Regex("""(^|[;&|\s])eval(\s+|$)"""),
        Regex("""\|\s*(sudo\s+)?(sh|bash|zsh|dash)\b"""),
        Regex("""\bpython3?\s+-c\b"""),
        Regex("""\bbase64\b.*(-d|--decode)\b.*\|""")
    )

    private val PIPE_TO_SHELL_HIGH_RISK_PATTERNS = listOf(
        Regex("""\b(curl|wget)\b[^;\n]*\|\s*(sudo\s+)?(sh|bash|zsh|dash)\b""")
    )

    /**
     * Classifies potentially risky command categories for explicit approval highlighting.
     * Note: `linux_command` ALWAYS requires approval when policy is ASK (and refuses on DENY).
     */
    fun classifyRisks(command: String): Set<LinuxCommandRisk> {
        val normalized = command.trim().lowercase()
        if (normalized.isEmpty()) return emptySet()
        val risks = linkedSetOf<LinuxCommandRisk>()
        if (DELETE_PATTERNS.any { it.containsMatchIn(normalized) }) risks.add(LinuxCommandRisk.DELETE)
        if (OVERWRITE_PATTERNS.any { it.containsMatchIn(normalized) }) risks.add(LinuxCommandRisk.OVERWRITE)
        if (INSTALL_PATTERNS.any { it.containsMatchIn(normalized) }) risks.add(LinuxCommandRisk.INSTALL)
        if (CHMOD_PATTERNS.any { it.containsMatchIn(normalized) }) risks.add(LinuxCommandRisk.CHMOD)
        if (PROCESS_PATTERNS.any { it.containsMatchIn(normalized) }) risks.add(LinuxCommandRisk.PROCESS)
        if (FIND_ACTION_PATTERNS.any { it.containsMatchIn(normalized) }) risks.add(LinuxCommandRisk.FIND_ACTION)
        if (NETWORK_PATTERNS.any { it.containsMatchIn(normalized) }) risks.add(LinuxCommandRisk.NETWORK)
        val pipeToShell = PIPE_TO_SHELL_HIGH_RISK_PATTERNS.any { it.containsMatchIn(normalized) }
        if (COMPLEX_PATTERNS.any { it.containsMatchIn(normalized) } || pipeToShell) {
            risks.add(LinuxCommandRisk.COMPLEX)
        }
        if (pipeToShell) {
            risks.add(LinuxCommandRisk.HIGH_RISK)
        }
        return risks
    }

    fun isComplex(command: String): Boolean = LinuxCommandRisk.COMPLEX in classifyRisks(command)

    fun isHighRisk(command: String): Boolean = LinuxCommandRisk.HIGH_RISK in classifyRisks(command)

    fun requiresElevatedWarning(command: String): Boolean = classifyRisks(command).isNotEmpty()

    fun formatRiskLabels(risks: Set<LinuxCommandRisk>): String =
        if (risks.isEmpty()) "STANDARD (still requires approval)"
        else risks.joinToString(", ") { it.label }

    /**
     * Only `INBUILT_PROOT_LINUX` and `EXTERNAL_TERMUX` are valid targets for the `linux_command` agent tool.
     */
    fun parseAgentTargetBackend(raw: String): ShellBackendType? {
        val clean = raw.trim().lowercase()
        return when (clean) {
            "termux", "external_termux", "external" -> ShellBackendType.EXTERNAL_TERMUX
            "inbuilt", "proot", "linux", "inbuilt_proot_linux" -> ShellBackendType.INBUILT_PROOT_LINUX
            else -> null
        }
    }

    fun pickSuggestedFallback(
        failedType: ShellBackendType,
        termuxAvailable: Boolean,
        prootAvailable: Boolean
    ): ShellBackendType {
        return when (failedType) {
            ShellBackendType.INBUILT_PROOT_LINUX ->
                if (termuxAvailable) ShellBackendType.EXTERNAL_TERMUX else ShellBackendType.KOTLIN_SANDBOX
            ShellBackendType.EXTERNAL_TERMUX ->
                if (prootAvailable) ShellBackendType.INBUILT_PROOT_LINUX else ShellBackendType.KOTLIN_SANDBOX
            ShellBackendType.KOTLIN_SANDBOX -> ShellBackendType.KOTLIN_SANDBOX
        }
    }
}
