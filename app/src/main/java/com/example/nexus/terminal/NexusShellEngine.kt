package com.example.nexus.terminal

import android.os.Process
import android.util.Base64
import com.example.nexus.data.NexusSettings
import com.example.nexus.data.NoteDao
import com.example.nexus.data.NoteEntity
import com.example.nexus.data.ReminderDao
import com.example.nexus.data.ReminderEntity
import com.example.nexus.device.DeviceAdapter
import com.example.nexus.memory.MemoryEngine
import com.example.nexus.models.ModelManager
import com.example.nexus.security.PermissionDecision
import com.example.nexus.security.PermissionManager
import com.example.nexus.security.PermissionScope
import com.example.nexus.tools.SafeCalculator
import com.example.nexus.tools.ToolRegistry
import com.example.nexus.workspace.WorkspaceManager
import kotlinx.coroutines.delay
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Sandboxed, Termux-style in-app POSIX shell engine operating strictly inside `nexus_workspace/`
 * as `$HOME`. Pure Kotlin/JVM — zero native ELF binary execution or Dynamic Code Loading.
 */
class NexusShellEngine(
    private val workspaceManager: WorkspaceManager,
    private val deviceAdapter: DeviceAdapter,
    private val modelManager: ModelManager,
    private val memoryEngine: MemoryEngine,
    private val noteDao: NoteDao,
    private val reminderDao: ReminderDao,
    private val permissionManager: PermissionManager,
    private val toolRegistry: ToolRegistry,
    private val settingsProvider: () -> NexusSettings,
    private val termuxInstalledProvider: () -> Boolean,
    private val onServerStart: () -> String = { "Termux bridge unavailable in this context." },
    private val onServerStop: () -> String = { "Termux bridge unavailable in this context." }
) {
    private val lineIdCounter = AtomicLong(1L)
    private val sessionStartMs = System.currentTimeMillis()
    private val historyInternal = mutableListOf<String>()

    var cwd: String = ""
        private set
    private var previousCwd: String = ""
    var lastExitCode: Int = 0
        private set

    val env: LinkedHashMap<String, String> = linkedMapOf(
        "HOME" to workspaceManager.rootCanonicalPath,
        "PWD" to workspaceManager.rootCanonicalPath,
        "USER" to "nexus",
        "SHELL" to "/system/bin/nexus-sh",
        "TERM" to "xterm-256color",
        "LANG" to "en_US.UTF-8",
        "PREFIX" to "nexus_sandbox/usr",
        "PATH" to "nexus_sandbox/usr/bin:/system/bin"
    )

    val aliases: LinkedHashMap<String, String> = linkedMapOf(
        "ll" to "ls -la",
        "la" to "ls -a",
        "cls" to "clear",
        ".." to "cd .."
    )

    val commandHistory: List<String>
        get() = historyInternal.toList()

    fun displayPromptPath(): String = if (cwd.isBlank()) "~" else "~/$cwd"

    fun welcomeBannerLines(): List<TerminalLine> = listOf(
        newLine(TerminalLineKind.SUCCESS, "NEXUS Sandboxed Shell (Termux-style • nexus-sh 1.0)"),
        newLine(TerminalLineKind.INFO, "\$HOME = nexus_workspace/  |  Pure Kotlin JVM sandbox (no root / no ELF apt binaries)"),
        newLine(TerminalLineKind.INFO, "Supports quotes, \$VARS, pipes (|), redirects (> / >>), chains (; && ||), tab-complete."),
        newLine(TerminalLineKind.INFO, "Type 'help' for commands, 'nexus hw' for detected hardware, 'nexus models' for fit check.")
    )

    suspend fun execute(rawInput: String): ShellResult {
        val trimmed = rawInput.trim()
        val promptLine = newLine(TerminalLineKind.PROMPT, "${displayPromptPath()} \$ $trimmed")
        if (trimmed.isEmpty()) {
            return ShellResult(listOf(promptLine), exitCode = 0, cwd = cwd)
        }

        if (historyInternal.lastOrNull() != trimmed) {
            historyInternal.add(trimmed)
            if (historyInternal.size > MAX_HISTORY) historyInternal.removeAt(0)
        }

        val outLines = mutableListOf(promptLine)
        var clearScreen = false
        var workspaceChanged = false

        val chains = try {
            NexusShellParser.parse(trimmed, env, lastExitCode)
        } catch (e: IllegalArgumentException) {
            lastExitCode = 2
            outLines.add(newLine(TerminalLineKind.STDERR, "nexus-sh: ${e.message}"))
            return ShellResult(outLines, exitCode = 2, cwd = cwd)
        }

        for (chain in chains) {
            val shouldRun = when (chain.opBefore) {
                ChainOp.NONE, ChainOp.SEQ -> true
                ChainOp.AND -> lastExitCode == 0
                ChainOp.OR -> lastExitCode != 0
            }
            if (!shouldRun) continue

            val pResult = executePipeline(chain.pipeline)
            lastExitCode = pResult.exitCode
            if (pResult.clearScreen) clearScreen = true
            if (pResult.workspaceChanged) workspaceChanged = true
            outLines.addAll(pResult.lines)
        }

        return ShellResult(
            lines = outLines,
            exitCode = lastExitCode,
            clearScreen = clearScreen,
            workspaceChanged = workspaceChanged,
            cwd = cwd
        )
    }

    private data class CmdOutcome(
        val stdout: String = "",
        val stderr: String = "",
        val exitCode: Int = 0,
        val clearScreen: Boolean = false,
        val workspaceChanged: Boolean = false,
        val stdoutKind: TerminalLineKind = TerminalLineKind.STDOUT
    )

    private data class PipelineOutcome(
        val lines: List<TerminalLine>,
        val exitCode: Int,
        val clearScreen: Boolean,
        val workspaceChanged: Boolean
    )

    private suspend fun executePipeline(pipeline: Pipeline): PipelineOutcome {
        val collectedLines = mutableListOf<TerminalLine>()
        var stdin = ""
        var exitCode = 0
        var clearScreen = false
        var workspaceChanged = false
        var lastKind = TerminalLineKind.STDOUT

        for ((index, cmd) in pipeline.commands.withIndex()) {
            val isLast = index == pipeline.commands.lastIndex
            val expanded = expandAlias(cmd)
            val outcome = executeSingleCommand(expanded, stdin)
            if (outcome.clearScreen) clearScreen = true
            if (outcome.workspaceChanged) workspaceChanged = true
            exitCode = outcome.exitCode
            lastKind = outcome.stdoutKind

            if (outcome.stderr.isNotEmpty()) {
                collectedLines.add(newLine(TerminalLineKind.STDERR, outcome.stderr))
            }

            if (expanded.redirection != null) {
                val redir = expanded.redirection
                val denyErr = checkWriteAllowed("terminal_redirect:${redir.target}")
                if (denyErr != null) {
                    collectedLines.add(newLine(TerminalLineKind.STDERR, denyErr))
                    exitCode = 1
                } else {
                    try {
                        val rel = resolveRelPath(redir.target)
                        val content = if (outcome.stdout.isNotEmpty() && !outcome.stdout.endsWith("\n")) {
                            "${outcome.stdout}\n"
                        } else {
                            outcome.stdout
                        }
                        workspaceManager.writeFile(rel, content, append = redir.mode == RedirectMode.APPEND)
                        permissionManager.recordAudit("terminal_write", PermissionScope.WORKSPACE_WRITE.key, "USER_TERMINAL", "${if (redir.mode == RedirectMode.APPEND) ">>" else ">"} $rel")
                        workspaceChanged = true
                        stdin = ""
                    } catch (e: Exception) {
                        collectedLines.add(newLine(TerminalLineKind.STDERR, "nexus-sh: ${e.message}"))
                        exitCode = 1
                        stdin = ""
                    }
                }
            } else if (!isLast) {
                stdin = outcome.stdout
            } else if (outcome.stdout.isNotEmpty()) {
                collectedLines.add(newLine(lastKind, outcome.stdout.trimEnd('\n')))
            }
        }

        return PipelineOutcome(collectedLines, exitCode, clearScreen, workspaceChanged)
    }

    private fun expandAlias(cmd: ParsedCommand, depth: Int = 0): ParsedCommand {
        if (depth >= 4 || cmd.argv.isEmpty()) return cmd
        val replacement = aliases[cmd.argv.first()] ?: return cmd
        val aliasTokens = runCatching { NexusShellParser.parse(replacement, env, lastExitCode) }
            .getOrNull()?.singleOrNull()?.pipeline?.commands?.singleOrNull() ?: return cmd
        return ParsedCommand(
            envAssignments = aliasTokens.envAssignments + cmd.envAssignments,
            argv = aliasTokens.argv + cmd.argv.drop(1),
            redirection = cmd.redirection ?: aliasTokens.redirection
        )
    }

    private suspend fun executeSingleCommand(cmd: ParsedCommand, stdin: String): CmdOutcome {
        if (cmd.argv.isEmpty()) {
            // Bare variable assignment(s), e.g., FOO=bar
            cmd.envAssignments.forEach { (k, v) -> env[k] = v }
            return CmdOutcome(exitCode = 0)
        }

        val name = cmd.argv.first()
        val args = cmd.argv.drop(1)
        val mergedEnv = if (cmd.envAssignments.isEmpty()) env else env + cmd.envAssignments

        return try {
            when (name) {
                "pwd" -> CmdOutcome(stdout = currentAbsPath())
                "cd" -> cmdCd(args)
                "ls" -> cmdLs(args)
                "tree" -> cmdTree(args)
                "mkdir" -> cmdMkdir(args)
                "touch" -> cmdTouch(args)
                "cp" -> cmdCp(args)
                "mv" -> cmdMv(args)
                "rm" -> cmdRm(args)
                "cat" -> cmdCat(args, stdin)
                "head" -> cmdHead(args, stdin)
                "tail" -> cmdTail(args, stdin)
                "wc" -> cmdWc(args, stdin)
                "stat" -> cmdStat(args)
                "find" -> cmdFind(args)
                "du" -> cmdDu(args)
                "echo" -> cmdEcho(args)
                "printf" -> CmdOutcome(stdout = unescapeBasic(args.joinToString(" ")))
                "grep" -> cmdGrep(args, stdin)
                "sort" -> cmdSort(args, stdin)
                "uniq" -> cmdUniq(args, stdin)
                "cut" -> cmdCut(args, stdin)
                "tr" -> cmdTr(args, stdin)
                "rev" -> cmdRev(stdin, args)
                "tee" -> cmdTee(args, stdin)
                "sha256sum" -> cmdSha256(args, stdin)
                "base64" -> cmdBase64(args, stdin)
                "calc", "expr" -> cmdCalc(args)
                "seq" -> cmdSeq(args)
                "env", "printenv" -> CmdOutcome(stdout = mergedEnv.entries.joinToString("\n") { "${it.key}=${it.value}" })
                "export" -> cmdExport(args)
                "unset" -> {
                    args.forEach { if (it != "HOME" && it != "PWD") env.remove(it) }
                    CmdOutcome()
                }
                "alias" -> cmdAlias(args)
                "unalias" -> {
                    args.forEach { aliases.remove(it) }
                    CmdOutcome()
                }
                "which", "type" -> cmdWhich(args)
                "true" -> CmdOutcome(exitCode = 0)
                "false" -> CmdOutcome(exitCode = 1)
                "sleep" -> {
                    val sec = args.firstOrNull()?.toDoubleOrNull()?.coerceIn(0.0, 3.0) ?: 0.0
                    delay((sec * 1000L).toLong())
                    CmdOutcome()
                }
                "history" -> cmdHistory(args)
                "clear" -> CmdOutcome(clearScreen = true)
                "whoami" -> CmdOutcome(stdout = "nexus (uid=${Process.myUid()})")
                "id" -> CmdOutcome(stdout = "uid=${Process.myUid()}(nexus) gid=${Process.myUid()}(nexus) groups=sandbox")
                "hostname" -> CmdOutcome(stdout = deviceAdapter.scan(settingsProvider().localLlamaUrl).deviceName.replace(' ', '-').lowercase())
                "date" -> CmdOutcome(stdout = SimpleDateFormat("EEE MMM dd HH:mm:ss z yyyy", Locale.US).format(Date()))
                "uname" -> cmdUname(args)
                "nproc" -> CmdOutcome(stdout = Runtime.getRuntime().availableProcessors().toString())
                "free" -> cmdFree(args)
                "df" -> cmdDf(args)
                "uptime" -> cmdUptime()
                "help", "man" -> cmdHelp(args)
                "nx" -> cmdNx(args)
                "nexus" -> cmdNexus(args)
                in NATIVE_UNAVAILABLE_CMDS -> CmdOutcome(
                    stderr = "$name: unavailable inside the Android app sandbox.\n" +
                        "Android SELinux (noexec app data) and Play Policy prohibit downloading or running native ELF binaries/root shells inside this app.\n" +
                        "For native Linux packages (llama.cpp, git, python3, node, pkg/apt), install external Termux (com.termux). Use 'nexus server start' to bridge via RUN_COMMAND.",
                    exitCode = 127
                )
                else -> CmdOutcome(
                    stderr = "nexus-sh: $name: command not found. Type 'help' for built-in commands.",
                    exitCode = 127
                )
            }
        } catch (e: SecurityException) {
            CmdOutcome(stderr = "$name: sandbox blocked — ${e.message}", exitCode = 1)
        } catch (e: IllegalArgumentException) {
            CmdOutcome(stderr = "$name: ${e.message}", exitCode = 1)
        } catch (e: Exception) {
            CmdOutcome(stderr = "$name: ${e.localizedMessage ?: e.javaClass.simpleName}", exitCode = 1)
        }
    }

    private fun cmdCd(args: List<String>): CmdOutcome {
        val target = args.firstOrNull() ?: "~"
        val resolved = if (target == "-") {
            previousCwd
        } else {
            resolveRelPath(target)
        }
        val dir = workspaceManager.resolveSafePath(resolved)
        if (!dir.exists()) return CmdOutcome(stderr = "cd: $target: No such directory", exitCode = 1)
        if (!dir.isDirectory) return CmdOutcome(stderr = "cd: $target: Not a directory", exitCode = 1)
        previousCwd = cwd
        cwd = resolved
        env["PWD"] = currentAbsPath()
        return CmdOutcome()
    }

    private fun cmdLs(args: List<String>): CmdOutcome {
        var showAll = false
        var longFmt = false
        val paths = mutableListOf<String>()
        for (a in args) {
            if (a.startsWith("-") && a.length > 1) {
                if ('a' in a) showAll = true
                if ('l' in a) longFmt = true
            } else {
                paths.add(a)
            }
        }
        val target = paths.firstOrNull() ?: "."
        val rel = resolveRelPath(target)
        val file = workspaceManager.resolveSafePath(rel)
        if (!file.exists()) return CmdOutcome(stderr = "ls: $target: No such file or directory", exitCode = 1)
        val fmt = SimpleDateFormat("MMM dd HH:mm", Locale.US)

        if (file.isFile) {
            val line = if (longFmt) {
                "-rw------- ${file.length().toString().padStart(8)} ${fmt.format(Date(file.lastModified()))} ${file.name}"
            } else file.name
            return CmdOutcome(stdout = line)
        }

        val entries = workspaceManager.list(rel).filter { showAll || !it.name.startsWith(".") }
        val lines = mutableListOf<String>()
        if (showAll) {
            lines.add(if (longFmt) "drwx------ ${0.toString().padStart(8)} ${fmt.format(Date(file.lastModified()))} ." else "./")
            if (rel.isNotEmpty()) {
                lines.add(if (longFmt) "drwx------ ${0.toString().padStart(8)} ${fmt.format(Date(file.lastModified()))} .." else "../")
            }
        }
        entries.forEach { e ->
            val displayName = if (e.isDirectory) "${e.name}/" else e.name
            if (longFmt) {
                val perms = if (e.isDirectory) "drwx------" else "-rw-------"
                val sizeStr = e.sizeBytes.toString().padStart(8)
                lines.add("$perms $sizeStr ${fmt.format(Date(e.lastModified))} $displayName")
            } else {
                lines.add(displayName)
            }
        }
        return CmdOutcome(stdout = if (longFmt) lines.joinToString("\n") else lines.joinToString("  "))
    }

    private fun cmdTree(args: List<String>): CmdOutcome {
        val target = args.firstOrNull() ?: "."
        val rel = resolveRelPath(target)
        val root = workspaceManager.resolveSafePath(rel)
        if (!root.exists()) return CmdOutcome(stderr = "tree: $target: No such file or directory", exitCode = 1)
        val out = StringBuilder(if (rel.isEmpty()) "~" else rel)
        var dirs = 0
        var files = 0
        fun walk(dir: File, prefix: String, depth: Int) {
            if (depth > 4) return
            val children = dir.listFiles().orEmpty()
                .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
            children.forEachIndexed { idx, child ->
                val isLast = idx == children.lastIndex
                val branch = if (isLast) "└── " else "├── "
                out.append("\n").append(prefix).append(branch).append(child.name)
                if (child.isDirectory) {
                    out.append("/")
                    dirs++
                    walk(child, prefix + if (isLast) "    " else "│   ", depth + 1)
                } else {
                    files++
                }
            }
        }
        if (root.isDirectory) walk(root, "", 0)
        out.append("\n\n$dirs directories, $files files")
        return CmdOutcome(stdout = out.toString())
    }

    private suspend fun cmdMkdir(args: List<String>): CmdOutcome {
        val paths = args.filterNot { it.startsWith("-") }
        if (paths.isEmpty()) return CmdOutcome(stderr = "mkdir: missing operand", exitCode = 1)
        checkWriteAllowed("terminal_mkdir")?.let { return CmdOutcome(stderr = it, exitCode = 1) }
        for (p in paths) {
            val rel = resolveRelPath(p)
            workspaceManager.mkdir(rel)
            permissionManager.recordAudit("terminal_mkdir", PermissionScope.WORKSPACE_WRITE.key, "USER_TERMINAL", rel)
        }
        return CmdOutcome(workspaceChanged = true)
    }

    private suspend fun cmdTouch(args: List<String>): CmdOutcome {
        if (args.isEmpty()) return CmdOutcome(stderr = "touch: missing file operand", exitCode = 1)
        checkWriteAllowed("terminal_touch")?.let { return CmdOutcome(stderr = it, exitCode = 1) }
        for (p in args) {
            val rel = resolveRelPath(p)
            val f = workspaceManager.resolveSafePath(rel)
            if (f.exists()) {
                f.setLastModified(System.currentTimeMillis())
            } else {
                workspaceManager.writeFile(rel, "")
            }
            permissionManager.recordAudit("terminal_touch", PermissionScope.WORKSPACE_WRITE.key, "USER_TERMINAL", rel)
        }
        return CmdOutcome(workspaceChanged = true)
    }

    private suspend fun cmdCp(args: List<String>): CmdOutcome {
        val positional = args.filterNot { it.startsWith("-") }
        if (positional.size < 2) return CmdOutcome(stderr = "cp: usage: cp <source> <destination>", exitCode = 1)
        checkWriteAllowed("terminal_cp")?.let { return CmdOutcome(stderr = it, exitCode = 1) }
        val srcRel = resolveRelPath(positional[0])
        val dstRel = resolveRelPath(positional[1])
        val src = workspaceManager.resolveSafePath(srcRel)
        if (!src.exists()) return CmdOutcome(stderr = "cp: '${positional[0]}': No such file or directory", exitCode = 1)
        var dst = workspaceManager.resolveSafePath(dstRel)
        if (dst.exists() && dst.isDirectory) {
            dst = workspaceManager.resolveSafePath(if (dstRel.isEmpty()) src.name else "$dstRel/${src.name}")
        }
        if (src.isDirectory) {
            src.copyRecursively(dst, overwrite = true)
        } else {
            dst.parentFile?.mkdirs()
            src.copyTo(dst, overwrite = true)
        }
        permissionManager.recordAudit("terminal_cp", PermissionScope.WORKSPACE_WRITE.key, "USER_TERMINAL", "$srcRel -> $dstRel")
        return CmdOutcome(workspaceChanged = true)
    }

    private suspend fun cmdMv(args: List<String>): CmdOutcome {
        val positional = args.filterNot { it.startsWith("-") }
        if (positional.size < 2) return CmdOutcome(stderr = "mv: usage: mv <source> <destination>", exitCode = 1)
        checkWriteAllowed("terminal_mv")?.let { return CmdOutcome(stderr = it, exitCode = 1) }
        checkDeleteAllowed("terminal_mv")?.let { return CmdOutcome(stderr = it, exitCode = 1) }
        val srcRel = resolveRelPath(positional[0])
        val dstRel = resolveRelPath(positional[1])
        val src = workspaceManager.resolveSafePath(srcRel)
        if (!src.exists()) return CmdOutcome(stderr = "mv: '${positional[0]}': No such file or directory", exitCode = 1)
        if (src.canonicalPath == workspaceManager.rootCanonicalPath) {
            return CmdOutcome(stderr = "mv: cannot move workspace root", exitCode = 1)
        }
        var dst = workspaceManager.resolveSafePath(dstRel)
        if (dst.exists() && dst.isDirectory) {
            dst = workspaceManager.resolveSafePath(if (dstRel.isEmpty()) src.name else "$dstRel/${src.name}")
        }
        dst.parentFile?.mkdirs()
        if (!src.renameTo(dst)) {
            src.copyRecursively(dst, overwrite = true)
            src.deleteRecursively()
        }
        permissionManager.recordAudit("terminal_mv", PermissionScope.WORKSPACE_WRITE.key, "USER_TERMINAL", "$srcRel -> $dstRel")
        return CmdOutcome(workspaceChanged = true)
    }

    private suspend fun cmdRm(args: List<String>): CmdOutcome {
        var recursive = false
        val targets = mutableListOf<String>()
        for (a in args) {
            if (a.startsWith("-") && a.length > 1) {
                if ('r' in a || 'R' in a) recursive = true
            } else {
                targets.add(a)
            }
        }
        if (targets.isEmpty()) return CmdOutcome(stderr = "rm: missing operand", exitCode = 1)
        checkDeleteAllowed("terminal_rm")?.let { return CmdOutcome(stderr = it, exitCode = 1) }
        for (t in targets) {
            val rel = resolveRelPath(t)
            if (rel.isEmpty()) return CmdOutcome(stderr = "rm: refusing to delete workspace root '~'", exitCode = 1)
            val file = workspaceManager.resolveSafePath(rel)
            if (!file.exists()) return CmdOutcome(stderr = "rm: cannot remove '$t': No such file or directory", exitCode = 1)
            if (file.isDirectory && !recursive) {
                return CmdOutcome(stderr = "rm: cannot remove '$t': Is a directory (use -r)", exitCode = 1)
            }
            workspaceManager.delete(rel)
            if (cwd == rel || cwd.startsWith("$rel/")) {
                cwd = ""
                env["PWD"] = currentAbsPath()
            }
            permissionManager.recordAudit("terminal_rm", PermissionScope.WORKSPACE_DELETE.key, "USER_TERMINAL", rel)
        }
        return CmdOutcome(workspaceChanged = true)
    }

    private fun cmdCat(args: List<String>, stdin: String): CmdOutcome {
        if (args.isEmpty()) return CmdOutcome(stdout = stdin)
        val out = StringBuilder()
        for (a in args) {
            if (a == "-") {
                out.append(stdin)
            } else {
                val rel = resolveRelPath(a)
                out.append(workspaceManager.readFile(rel))
            }
        }
        return CmdOutcome(stdout = out.toString())
    }

    private fun cmdHead(args: List<String>, stdin: String): CmdOutcome {
        val (n, files) = parseCountFlag(args, defaultCount = 10)
        val text = if (files.isEmpty()) stdin else workspaceManager.readFile(resolveRelPath(files.first()))
        return CmdOutcome(stdout = text.lineSequence().take(n).joinToString("\n"))
    }

    private fun cmdTail(args: List<String>, stdin: String): CmdOutcome {
        val (n, files) = parseCountFlag(args, defaultCount = 10)
        val text = if (files.isEmpty()) stdin else workspaceManager.readFile(resolveRelPath(files.first()))
        val lines = text.trimEnd('\n').lines()
        val slice = if (lines.size <= n) lines else lines.takeLast(n)
        return CmdOutcome(stdout = slice.joinToString("\n"))
    }

    private fun cmdWc(args: List<String>, stdin: String): CmdOutcome {
        var wantLines = false
        var wantWords = false
        var wantChars = false
        val files = mutableListOf<String>()
        for (a in args) {
            if (a.startsWith("-") && a.length > 1) {
                if ('l' in a) wantLines = true
                if ('w' in a) wantWords = true
                if ('c' in a || 'm' in a) wantChars = true
            } else files.add(a)
        }
        if (!wantLines && !wantWords && !wantChars) {
            wantLines = true; wantWords = true; wantChars = true
        }
        fun formatStats(text: String, label: String?): String {
            val lCount = if (text.isEmpty()) 0 else text.trimEnd('\n').lines().size
            val wCount = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
            val cCount = text.toByteArray(Charsets.UTF_8).size
            val parts = mutableListOf<String>()
            if (wantLines) parts.add(lCount.toString())
            if (wantWords) parts.add(wCount.toString())
            if (wantChars) parts.add(cCount.toString())
            if (label != null) parts.add(label)
            return parts.joinToString(" ")
        }
        return if (files.isEmpty()) {
            CmdOutcome(stdout = formatStats(stdin, null))
        } else {
            val out = files.map { f -> formatStats(workspaceManager.readFile(resolveRelPath(f)), f) }
            CmdOutcome(stdout = out.joinToString("\n"))
        }
    }

    private fun cmdStat(args: List<String>): CmdOutcome {
        val target = args.firstOrNull() ?: return CmdOutcome(stderr = "stat: missing operand", exitCode = 1)
        val rel = resolveRelPath(target)
        val file = workspaceManager.resolveSafePath(rel)
        if (!file.exists()) return CmdOutcome(stderr = "stat: '$target': No such file or directory", exitCode = 1)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
        val type = if (file.isDirectory) "directory" else "regular file"
        return CmdOutcome(
            stdout = "  File: ${if (rel.isEmpty()) "~" else rel}\n" +
                "  Type: $type\n" +
                "  Size: ${file.length()} bytes\n" +
                "Modify: ${fmt.format(Date(file.lastModified()))}\n" +
                "  Path: ${file.canonicalPath}"
        )
    }

    private fun cmdFind(args: List<String>): CmdOutcome {
        var rootArg = "."
        var namePattern: String? = null
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "-name" -> {
                    namePattern = args.getOrNull(i + 1)
                    i += 2
                }
                else -> {
                    if (!args[i].startsWith("-")) rootArg = args[i]
                    i++
                }
            }
        }
        val rel = resolveRelPath(rootArg)
        val root = workspaceManager.resolveSafePath(rel)
        if (!root.exists()) return CmdOutcome(stderr = "find: '$rootArg': No such file or directory", exitCode = 1)
        val regex = namePattern?.let { globToRegex(it) }
        val results = mutableListOf<String>()
        val rootPrefix = workspaceManager.rootCanonicalPath
        fun walk(f: File, depth: Int) {
            if (results.size >= 200 || depth > 5) return
            val relPath = f.canonicalPath.removePrefix(rootPrefix).trimStart(File.separatorChar).ifEmpty { "." }
            if (regex == null || regex.matches(f.name)) {
                results.add(relPath)
            }
            if (f.isDirectory) {
                f.listFiles().orEmpty().sortedBy { it.name.lowercase() }.forEach { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return CmdOutcome(stdout = results.joinToString("\n"))
    }

    private fun cmdDu(args: List<String>): CmdOutcome {
        val target = args.lastOrNull { !it.startsWith("-") } ?: "."
        val rel = resolveRelPath(target)
        val root = workspaceManager.resolveSafePath(rel)
        if (!root.exists()) return CmdOutcome(stderr = "du: '$target': No such file or directory", exitCode = 1)
        fun dirSize(f: File): Long = if (f.isDirectory) f.listFiles().orEmpty().sumOf { dirSize(it) } else f.length()
        val bytes = dirSize(root)
        return CmdOutcome(stdout = "${formatBytes(bytes)}\t${if (rel.isEmpty()) "~" else rel}")
    }

    private fun cmdEcho(args: List<String>): CmdOutcome {
        var interpretEscapes = false
        var idx = 0
        while (idx < args.size && (args[idx] == "-n" || args[idx] == "-e")) {
            if (args[idx] == "-e") interpretEscapes = true
            idx++
        }
        val text = args.drop(idx).joinToString(" ")
        return CmdOutcome(stdout = if (interpretEscapes) unescapeBasic(text) else text)
    }

    private fun cmdGrep(args: List<String>, stdin: String): CmdOutcome {
        var ignoreCase = false
        var showLineNum = false
        var recursive = false
        var invert = false
        var countOnly = false
        val positional = mutableListOf<String>()
        for (a in args) {
            if (a.startsWith("-") && a.length > 1) {
                if ('i' in a) ignoreCase = true
                if ('n' in a) showLineNum = true
                if ('r' in a || 'R' in a) recursive = true
                if ('v' in a) invert = true
                if ('c' in a) countOnly = true
            } else {
                positional.add(a)
            }
        }
        if (positional.isEmpty()) return CmdOutcome(stderr = "grep: usage: grep [-inrv] <pattern> [file...]", exitCode = 2)
        val pattern = positional.first()
        val regex = runCatching {
            val opts = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
            Regex(pattern, opts)
        }.getOrElse {
            return CmdOutcome(stderr = "grep: invalid pattern '$pattern'", exitCode = 2)
        }
        val targets = positional.drop(1)
        val matches = mutableListOf<String>()

        fun scanText(label: String?, text: String) {
            var count = 0
            text.lineSequence().forEachIndexed { idx, line ->
                val hit = regex.containsMatchIn(line)
                if (hit != invert) {
                    count++
                    if (!countOnly) {
                        val prefix = buildString {
                            if (label != null) append("$label:")
                            if (showLineNum) append("${idx + 1}:")
                        }
                        matches.add("$prefix$line")
                    }
                }
            }
            if (countOnly) {
                matches.add(if (label != null) "$label:$count" else "$count")
            }
        }

        if (targets.isEmpty() && !recursive) {
            scanText(null, stdin)
        } else {
            val filesToScan = mutableListOf<Pair<String, File>>()
            val effectiveTargets = targets.ifEmpty { listOf(".") }
            val rootPrefix = workspaceManager.rootCanonicalPath
            for (t in effectiveTargets) {
                val f = workspaceManager.resolveSafePath(resolveRelPath(t))
                if (!f.exists()) return CmdOutcome(stderr = "grep: $t: No such file or directory", exitCode = 2)
                if (f.isDirectory) {
                    if (!recursive) return CmdOutcome(stderr = "grep: $t: Is a directory (use -r)", exitCode = 2)
                    f.walkTopDown().filter { it.isFile && it.length() <= 256 * 1024 }.forEach { child ->
                        filesToScan.add(child.canonicalPath.removePrefix(rootPrefix).trimStart(File.separatorChar) to child)
                    }
                } else {
                    filesToScan.add(t to f)
                }
            }
            val showLabel = filesToScan.size > 1 || recursive
            filesToScan.forEach { (label, file) ->
                val content = workspaceManager.readFile(file.canonicalPath.removePrefix(rootPrefix).trimStart(File.separatorChar))
                scanText(if (showLabel) label else null, content)
            }
        }
        val exit = if (matches.isEmpty() || (countOnly && matches.all { it.endsWith("0") })) 1 else 0
        return CmdOutcome(stdout = matches.joinToString("\n"), exitCode = exit)
    }

    private fun cmdSort(args: List<String>, stdin: String): CmdOutcome {
        var reverse = false
        var numeric = false
        var unique = false
        val files = mutableListOf<String>()
        for (a in args) {
            if (a.startsWith("-") && a.length > 1) {
                if ('r' in a) reverse = true
                if ('n' in a) numeric = true
                if ('u' in a) unique = true
            } else files.add(a)
        }
        val raw = if (files.isEmpty()) stdin else workspaceManager.readFile(resolveRelPath(files.first()))
        var lines = raw.trimEnd('\n').lines().filterNot { it.isEmpty() && raw.isEmpty() }
        lines = if (numeric) {
            lines.sortedBy { it.trim().substringBefore(' ').toDoubleOrNull() ?: Double.MAX_VALUE }
        } else {
            lines.sorted()
        }
        if (unique) lines = lines.distinct()
        if (reverse) lines = lines.reversed()
        return CmdOutcome(stdout = lines.joinToString("\n"))
    }

    private fun cmdUniq(args: List<String>, stdin: String): CmdOutcome {
        var showCount = false
        val files = mutableListOf<String>()
        for (a in args) {
            if (a == "-c") showCount = true else files.add(a)
        }
        val raw = if (files.isEmpty()) stdin else workspaceManager.readFile(resolveRelPath(files.first()))
        val lines = raw.trimEnd('\n').lines()
        if (lines.isEmpty() || (lines.size == 1 && lines[0].isEmpty())) return CmdOutcome()
        val out = mutableListOf<String>()
        var prev = lines[0]
        var count = 1
        for (i in 1 until lines.size) {
            if (lines[i] == prev) {
                count++
            } else {
                out.add(if (showCount) "${count.toString().padStart(4)} $prev" else prev)
                prev = lines[i]
                count = 1
            }
        }
        out.add(if (showCount) "${count.toString().padStart(4)} $prev" else prev)
        return CmdOutcome(stdout = out.joinToString("\n"))
    }

    private fun cmdCut(args: List<String>, stdin: String): CmdOutcome {
        var delim = "\t"
        var fieldIdx = 1
        val files = mutableListOf<String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            when {
                a.startsWith("-d") && a.length > 2 -> delim = a.substring(2)
                a == "-d" -> { delim = args.getOrNull(i + 1) ?: "\t"; i++ }
                a.startsWith("-f") && a.length > 2 -> fieldIdx = a.substring(2).toIntOrNull()?.coerceAtLeast(1) ?: 1
                a == "-f" -> { fieldIdx = args.getOrNull(i + 1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1; i++ }
                else -> files.add(a)
            }
            i++
        }
        val raw = if (files.isEmpty()) stdin else workspaceManager.readFile(resolveRelPath(files.first()))
        val out = raw.trimEnd('\n').lines().map { line ->
            val parts = line.split(delim)
            parts.getOrNull(fieldIdx - 1).orEmpty()
        }
        return CmdOutcome(stdout = out.joinToString("\n"))
    }

    private fun cmdTr(args: List<String>, stdin: String): CmdOutcome {
        if (args.size < 2) return CmdOutcome(stderr = "tr: usage: tr <from> <to>", exitCode = 1)
        val from = args[0]
        val to = args[1]
        val mapped = buildString(stdin.length) {
            for (c in stdin) {
                val idx = from.indexOf(c)
                if (idx >= 0) append(to.getOrElse(idx) { to.last() }) else append(c)
            }
        }
        return CmdOutcome(stdout = mapped)
    }

    private fun cmdRev(stdin: String, args: List<String>): CmdOutcome {
        val raw = if (args.isEmpty()) stdin else workspaceManager.readFile(resolveRelPath(args.first()))
        return CmdOutcome(stdout = raw.trimEnd('\n').lines().joinToString("\n") { it.reversed() })
    }

    private suspend fun cmdTee(args: List<String>, stdin: String): CmdOutcome {
        var append = false
        val targets = mutableListOf<String>()
        for (a in args) {
            if (a == "-a") append = true else targets.add(a)
        }
        if (targets.isNotEmpty()) {
            checkWriteAllowed("terminal_tee")?.let { return CmdOutcome(stderr = it, exitCode = 1) }
            for (t in targets) {
                val rel = resolveRelPath(t)
                workspaceManager.writeFile(rel, stdin, append = append)
                permissionManager.recordAudit("terminal_tee", PermissionScope.WORKSPACE_WRITE.key, "USER_TERMINAL", rel)
            }
            return CmdOutcome(stdout = stdin, workspaceChanged = true)
        }
        return CmdOutcome(stdout = stdin)
    }

    private fun cmdSha256(args: List<String>, stdin: String): CmdOutcome {
        val md = MessageDigest.getInstance("SHA-256")
        if (args.isEmpty()) {
            val hash = md.digest(stdin.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            return CmdOutcome(stdout = "$hash  -")
        }
        val lines = args.map { target ->
            val file = workspaceManager.resolveSafePath(resolveRelPath(target))
            if (!file.exists() || !file.isFile) throw IllegalArgumentException("'$target': No such file")
            md.reset()
            file.inputStream().use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val r = input.read(buf)
                    if (r == -1) break
                    md.update(buf, 0, r)
                }
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            "$hex  $target"
        }
        return CmdOutcome(stdout = lines.joinToString("\n"))
    }

    private fun cmdBase64(args: List<String>, stdin: String): CmdOutcome {
        val decode = "-d" in args || "--decode" in args
        val files = args.filterNot { it.startsWith("-") }
        val raw = if (files.isEmpty()) stdin else workspaceManager.readFile(resolveRelPath(files.first()))
        return if (decode) {
            val decoded = Base64.decode(raw.trim(), Base64.DEFAULT).toString(Charsets.UTF_8)
            CmdOutcome(stdout = decoded)
        } else {
            val encoded = Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            CmdOutcome(stdout = encoded)
        }
    }

    private fun cmdCalc(args: List<String>): CmdOutcome {
        val expr = args.joinToString(" ").trim()
        if (expr.isEmpty()) return CmdOutcome(stderr = "calc: usage: calc <expression>", exitCode = 1)
        val v = SafeCalculator.evaluate(expr)
        val formatted = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        return CmdOutcome(stdout = formatted)
    }

    private fun cmdSeq(args: List<String>): CmdOutcome {
        val nums = args.mapNotNull { it.toIntOrNull() }
        val (start, step, end) = when (nums.size) {
            1 -> Triple(1, 1, nums[0])
            2 -> Triple(nums[0], 1, nums[1])
            3 -> Triple(nums[0], nums[1].takeIf { it != 0 } ?: 1, nums[2])
            else -> return CmdOutcome(stderr = "seq: usage: seq [start] [step] <end>", exitCode = 1)
        }
        val out = mutableListOf<String>()
        var cur = start
        while ((step > 0 && cur <= end) || (step < 0 && cur >= end)) {
            out.add(cur.toString())
            if (out.size >= 500) break
            cur += step
        }
        return CmdOutcome(stdout = out.joinToString("\n"))
    }

    private fun cmdExport(args: List<String>): CmdOutcome {
        if (args.isEmpty()) return CmdOutcome(stdout = env.entries.joinToString("\n") { "export ${it.key}=\"${it.value}\"" })
        for (a in args) {
            val eq = a.indexOf('=')
            if (eq > 0) {
                val key = a.substring(0, eq)
                if (key == "HOME" || key == "PWD") continue
                env[key] = a.substring(eq + 1)
            }
        }
        return CmdOutcome()
    }

    private fun cmdAlias(args: List<String>): CmdOutcome {
        if (args.isEmpty()) {
            return CmdOutcome(stdout = aliases.entries.joinToString("\n") { "alias ${it.key}='${it.value}'" })
        }
        for (a in args) {
            val eq = a.indexOf('=')
            if (eq > 0) {
                aliases[a.substring(0, eq)] = a.substring(eq + 1)
            } else {
                val existing = aliases[a] ?: return CmdOutcome(stderr = "alias: $a: not found", exitCode = 1)
                return CmdOutcome(stdout = "alias $a='$existing'")
            }
        }
        return CmdOutcome()
    }

    private fun cmdWhich(args: List<String>): CmdOutcome {
        val target = args.firstOrNull() ?: return CmdOutcome(stderr = "which: missing command", exitCode = 1)
        return when {
            target in aliases -> CmdOutcome(stdout = "$target: aliased to '${aliases[target]}'")
            target in BUILT_IN_COMMANDS -> CmdOutcome(stdout = "nexus-sh builtin: $target")
            else -> CmdOutcome(stderr = "$target not found", exitCode = 1)
        }
    }

    private fun cmdHistory(args: List<String>): CmdOutcome {
        if (args.firstOrNull() == "clear") {
            historyInternal.clear()
            return CmdOutcome(stdout = "History cleared.")
        }
        return CmdOutcome(stdout = historyInternal.mapIndexed { idx, cmd -> "${(idx + 1).toString().padStart(4)}  $cmd" }.joinToString("\n"))
    }

    private fun cmdUname(args: List<String>): CmdOutcome {
        val snap = deviceAdapter.scan(settingsProvider().localLlamaUrl)
        val out = when {
            "-a" in args -> "Android ${snap.androidVersion} ${snap.deviceName} ${snap.abi} ${snap.cpuCores}c (nexus-sh sandbox)"
            "-m" in args -> snap.abi
            "-r" in args -> snap.androidVersion
            "-s" in args -> "Android"
            "-o" in args -> "Android (NEXUS Sandbox)"
            else -> "Android (nexus-sh)"
        }
        return CmdOutcome(stdout = out)
    }

    private fun cmdFree(args: List<String>): CmdOutcome {
        val snap = deviceAdapter.scan(settingsProvider().localLlamaUrl)
        val used = (snap.totalRamMb - snap.availableRamMb).coerceAtLeast(0L)
        return CmdOutcome(
            stdout = buildString {
                appendLine("              total        used   available")
                if ("-h" in args) {
                    append("Mem:       ${formatMb(snap.totalRamMb).padStart(8)}    ${formatMb(used).padStart(8)}    ${formatMb(snap.availableRamMb).padStart(8)}")
                } else {
                    append("Mem:       ${(snap.totalRamMb.toString() + "M").padStart(8)}    ${(used.toString() + "M").padStart(8)}    ${(snap.availableRamMb.toString() + "M").padStart(8)}")
                }
            }
        )
    }

    private fun cmdDf(args: List<String>): CmdOutcome {
        val snap = deviceAdapter.scan(settingsProvider().localLlamaUrl)
        val used = (snap.totalStorageMb - snap.freeStorageMb).coerceAtLeast(0L)
        val pct = if (snap.totalStorageMb > 0L) (used * 100L) / snap.totalStorageMb else 0L
        return CmdOutcome(
            stdout = buildString {
                appendLine("Filesystem          Size     Used    Avail Use% Mounted on")
                append("nexus_workspace  ${formatMb(snap.totalStorageMb).padStart(7)}  ${formatMb(used).padStart(7)}  ${formatMb(snap.freeStorageMb).padStart(7)} ${pct.toString().padStart(3)}% ~")
            }
        )
    }

    private fun cmdUptime(): CmdOutcome {
        val elapsedSec = ((System.currentTimeMillis() - sessionStartMs) / 1000L).coerceAtLeast(0L)
        val mins = elapsedSec / 60L
        val secs = elapsedSec % 60L
        val now = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        return CmdOutcome(stdout = " $now up ${mins}m ${secs}s,  1 user,  sandbox=nexus_workspace/")
    }

    private suspend fun cmdNx(args: List<String>): CmdOutcome {
        val path = args.firstOrNull() ?: return CmdOutcome(stderr = "nx: usage: nx <script.nx>", exitCode = 1)
        val rel = resolveRelPath(path)
        val out = toolRegistry.executeSandboxedScript(rel)
        return CmdOutcome(stdout = out, stdoutKind = TerminalLineKind.SUCCESS)
    }

    private suspend fun cmdNexus(args: List<String>): CmdOutcome {
        val sub = args.firstOrNull()?.lowercase() ?: "status"
        val rest = args.drop(1)
        val settings = settingsProvider()
        return when (sub) {
            "hw", "hardware" -> {
                val snap = deviceAdapter.scan(settings.localLlamaUrl)
                CmdOutcome(
                    stdout = buildString {
                        appendLine("Device:  ${snap.deviceName} [${snap.sourceTag}]")
                        appendLine("Tier:    ${snap.tierLabel}")
                        appendLine("OS:      ${snap.androidVersion} | ABI: ${snap.abi}")
                        appendLine("CPU:     ${snap.cpuCores} cores (${snap.cpuModel})")
                        appendLine("RAM:     ${snap.availableRamMb} MB free / ${snap.totalRamMb} MB total")
                        appendLine("Storage: ${snap.freeStorageMb} MB free / ${snap.totalStorageMb} MB total")
                        snap.runtimes.forEach { rt ->
                            appendLine("Runtime: ${if (rt.installed) "[OK]" else "[--]"} ${rt.name} — ${rt.detail}")
                        }
                    }.trim(),
                    stdoutKind = TerminalLineKind.INFO
                )
            }
            "models" -> {
                val snap = deviceAdapter.scan(settings.localLlamaUrl)
                val evaluated = modelManager.evaluateModels(snap)
                val out = evaluated.joinToString("\n") { m ->
                    val rec = if (m.isRecommended) " ★RECOMMENDED" else ""
                    val inst = if (m.installedFile != null) " [INSTALLED]" else ""
                    "${m.fit.label.padEnd(12)} ${m.spec.name}$rec$inst\n             ${m.spec.sizeMb} MB • ${m.fitReason}"
                }
                CmdOutcome(stdout = "Detected Tier: ${snap.tierLabel}\n$out", stdoutKind = TerminalLineKind.INFO)
            }
            "status" -> {
                val snap = deviceAdapter.scan(settings.localLlamaUrl)
                val (fileCount, totalBytes) = workspaceManager.stats()
                val health = modelManager.checkLlamaServerHealth(settings.localLlamaUrl)
                val memCount = memoryEngine.search("").size
                val rec = modelManager.evaluateModels(snap).firstOrNull { it.isRecommended }?.spec?.name ?: "none (use cloud)"
                CmdOutcome(
                    stdout = buildString {
                        appendLine("Provider:    ${settings.providerType.displayName} (${if (settings.providerType.isLocal) "OFFLINE" else "ONLINE"})")
                        appendLine("Hardware:    ${snap.deviceName} • ${snap.tierLabel} (${snap.availableRamMb}/${snap.totalRamMb} MB free)")
                        appendLine("Recommended: $rec")
                        appendLine("Workspace:   $fileCount file(s), ${formatBytes(totalBytes)}")
                        appendLine("Memory:      $memCount node(s)")
                        appendLine("Termux:      ${if (termuxInstalledProvider()) "Installed" else "Not detected"}")
                        append("llama-srv:   ${if (health.running) "LIVE" else "OFFLINE"} — ${health.message}")
                    },
                    stdoutKind = TerminalLineKind.INFO
                )
            }
            "mem", "memory" -> {
                val query = rest.joinToString(" ")
                val hits = memoryEngine.search(query)
                if (hits.isEmpty()) CmdOutcome(stdout = "(no matching memories)")
                else CmdOutcome(stdout = hits.take(10).joinToString("\n") { (m, _) -> "[${m.category}] ${m.title}: ${m.content}" })
            }
            "notes" -> {
                if (rest.firstOrNull() == "add" && rest.size > 1) {
                    val body = rest.drop(1).joinToString(" ")
                    val parts = body.split("|", limit = 2)
                    val title = parts[0].trim().ifBlank { "Terminal Note" }
                    val text = parts.getOrNull(1)?.trim()?.ifBlank { body } ?: body
                    val id = noteDao.insert(NoteEntity(title = title, body = text))
                    CmdOutcome(stdout = "Saved note #$id: $title", stdoutKind = TerminalLineKind.SUCCESS)
                } else {
                    val list = noteDao.getAllOnce()
                    if (list.isEmpty()) CmdOutcome(stdout = "(no notes)")
                    else CmdOutcome(stdout = list.joinToString("\n") { "#${it.id} ${it.title}: ${it.body}" })
                }
            }
            "reminders" -> {
                when {
                    rest.firstOrNull() == "add" && rest.size > 1 -> {
                        val title = rest.drop(1).joinToString(" ")
                        val id = reminderDao.insert(ReminderEntity(title = title, dueHint = ""))
                        CmdOutcome(stdout = "Added reminder #$id: $title", stdoutKind = TerminalLineKind.SUCCESS)
                    }
                    rest.firstOrNull() == "done" && rest.size >= 2 -> {
                        val id = rest[1].toLongOrNull() ?: return CmdOutcome(stderr = "Usage: nexus reminders done <id>", exitCode = 1)
                        val count = reminderDao.setCompleted(id, true)
                        if (count > 0) CmdOutcome(stdout = "Completed reminder #$id", stdoutKind = TerminalLineKind.SUCCESS)
                        else CmdOutcome(stderr = "Reminder #$id not found", exitCode = 1)
                    }
                    else -> {
                        val list = reminderDao.getAllOnce()
                        if (list.isEmpty()) CmdOutcome(stdout = "(no reminders)")
                        else CmdOutcome(stdout = list.joinToString("\n") { "${if (it.completed) "[x]" else "[ ]"} #${it.id} ${it.title}" })
                    }
                }
            }
            "server" -> {
                when (rest.firstOrNull()?.lowercase() ?: "status") {
                    "start" -> CmdOutcome(stdout = onServerStart(), stdoutKind = TerminalLineKind.INFO)
                    "stop" -> CmdOutcome(stdout = onServerStop(), stdoutKind = TerminalLineKind.INFO)
                    "status" -> {
                        val health = modelManager.checkLlamaServerHealth(settings.localLlamaUrl)
                        CmdOutcome(stdout = health.message, stdoutKind = if (health.running) TerminalLineKind.SUCCESS else TerminalLineKind.INFO)
                    }
                    else -> CmdOutcome(stderr = "Usage: nexus server [status|start|stop]", exitCode = 1)
                }
            }
            else -> CmdOutcome(
                stderr = "Unknown subcommand '$sub'. Available: hw, models, status, mem, notes, reminders, server",
                exitCode = 1
            )
        }
    }

    private fun cmdHelp(args: List<String>): CmdOutcome {
        val topic = args.firstOrNull()?.lowercase()
        if (topic == "nexus") {
            return CmdOutcome(
                stdout = "NEXUS CLI subcommands:\n" +
                    "  nexus hw               Auto-detect device RAM, CPU, ABI, storage & runtimes\n" +
                    "  nexus models           Rank local GGUF models for detected hardware\n" +
                    "  nexus status           Show active provider, workspace, memory & llama-server\n" +
                    "  nexus mem [query]      Search long-term memory entries\n" +
                    "  nexus notes [add \"T|B\"] List or add quick notes\n" +
                    "  nexus reminders        List, add <text>, or done <id>\n" +
                    "  nexus server <cmd>     status | start | stop (via external Termux bridge)",
                stdoutKind = TerminalLineKind.INFO
            )
        }
        return CmdOutcome(
            stdout = "Built-in commands (sandboxed to \$HOME = nexus_workspace/):\n" +
                "  Files:   ls [-la], cd, pwd, tree, mkdir, touch, cp, mv, rm [-r], cat,\n" +
                "           head [-n], tail [-n], stat, find [-name glob], du\n" +
                "  Text:    echo [-e], printf, grep [-inrv], wc [-lwc], sort [-rnu], uniq [-c],\n" +
                "           cut -d -f, tr, rev, tee [-a], sha256sum, base64 [-d], calc, seq\n" +
                "  Shell:   env, export, unset, alias, unalias, which, history [clear],\n" +
                "           clear, date, whoami, id, hostname, uname [-a], nproc, free, df, uptime\n" +
                "  NEXUS:   nexus <hw|models|status|mem|notes|reminders|server>, nx <script.nx>\n" +
                "  Syntax:  'single' \"double\" \$VAR \$?  |  >  >>  ;  &&  ||  # comment\n" +
                "  Note:    Native ELF tools (pkg/apt/git/python3/node) require external Termux.",
            stdoutKind = TerminalLineKind.INFO
        )
    }

    fun complete(input: String): List<String> {
        val lastSpace = input.lastIndexOfAny(charArrayOf(' ', '\t', '|', ';'))
        val prefix = if (lastSpace >= 0) input.substring(lastSpace + 1) else input
        val before = if (lastSpace >= 0) input.substring(0, lastSpace + 1) else ""

        // First token: complete commands + aliases
        if (before.isBlank() || before.trimEnd().endsWith("|") || before.trimEnd().endsWith(";")) {
            return (BUILT_IN_COMMANDS + aliases.keys)
                .filter { it.startsWith(prefix, ignoreCase = true) }
                .distinct()
                .sorted()
                .take(12)
        }

        // Subcommand completion for `nexus `
        val trimmedBefore = before.trim()
        if (trimmedBefore == "nexus") {
            return NEXUS_SUBCOMMANDS
                .filter { it.startsWith(prefix, ignoreCase = true) }
                .sorted()
        }

        // Path completion inside cwd
        val dirPart = if (prefix.contains('/')) prefix.substringBeforeLast('/') else ""
        val namePrefix = if (prefix.contains('/')) prefix.substringAfterLast('/') else prefix
        val searchRel = runCatching { resolveRelPath(dirPart.ifEmpty { "." }) }.getOrNull() ?: return emptyList()
        val entries = runCatching { workspaceManager.list(searchRel) }.getOrDefault(emptyList())
        return entries
            .filter { it.name.startsWith(namePrefix, ignoreCase = true) }
            .map { e ->
                val base = if (dirPart.isNotEmpty()) "$dirPart/${e.name}" else e.name
                if (e.isDirectory) "$base/" else base
            }
            .take(12)
    }

    private fun resolveRelPath(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "~") return ""
        val baseSegments = when {
            trimmed.startsWith("~/") -> emptyList()
            trimmed.startsWith("/") -> {
                if (trimmed == workspaceManager.rootCanonicalPath) return ""
                if (trimmed.startsWith(workspaceManager.rootCanonicalPath + "/")) {
                    trimmed.removePrefix(workspaceManager.rootCanonicalPath + "/").split('/')
                } else {
                    throw SecurityException("Path escapes nexus_workspace/: '$raw'")
                }
            }
            cwd.isBlank() -> emptyList()
            else -> cwd.split('/').filter { it.isNotEmpty() }
        }
        val incoming = when {
            trimmed.startsWith("~/") -> trimmed.removePrefix("~/").split('/', '\\')
            trimmed.startsWith("/") -> emptyList()
            else -> trimmed.split('/', '\\')
        }
        val stack = baseSegments.toMutableList()
        for (seg in incoming) {
            when (seg) {
                "", "." -> Unit
                ".." -> {
                    if (stack.isEmpty()) {
                        throw SecurityException("Path escapes nexus_workspace/: '$raw'")
                    }
                    stack.removeAt(stack.lastIndex)
                }
                else -> stack.add(seg)
            }
        }
        return stack.joinToString("/")
    }

    private fun currentAbsPath(): String =
        if (cwd.isBlank()) workspaceManager.rootCanonicalPath else "${workspaceManager.rootCanonicalPath}/$cwd"

    private suspend fun checkWriteAllowed(action: String): String? {
        val decision = permissionManager.evaluate(PermissionScope.WORKSPACE_WRITE, consequential = false)
        return if (decision is PermissionDecision.Denied) {
            permissionManager.recordAudit(action, PermissionScope.WORKSPACE_WRITE.key, "DENIED", decision.reason)
            "sandbox: write blocked by Security policy (${PermissionScope.WORKSPACE_WRITE.key} = DENY)"
        } else null
    }

    private suspend fun checkDeleteAllowed(action: String): String? {
        val decision = permissionManager.evaluate(PermissionScope.WORKSPACE_DELETE, consequential = false)
        return if (decision is PermissionDecision.Denied) {
            permissionManager.recordAudit(action, PermissionScope.WORKSPACE_DELETE.key, "DENIED", decision.reason)
            "sandbox: delete blocked by Security policy (${PermissionScope.WORKSPACE_DELETE.key} = DENY)"
        } else null
    }

    private fun parseCountFlag(args: List<String>, defaultCount: Int): Pair<Int, List<String>> {
        var count = defaultCount
        val files = mutableListOf<String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            when {
                a == "-n" -> { count = args.getOrNull(i + 1)?.toIntOrNull()?.coerceAtLeast(0) ?: defaultCount; i++ }
                a.startsWith("-n") && a.length > 2 -> count = a.substring(2).toIntOrNull()?.coerceAtLeast(0) ?: defaultCount
                a.startsWith("-") && a.length > 1 && a.substring(1).all { it.isDigit() } -> count = a.substring(1).toInt()
                else -> files.add(a)
            }
            i++
        }
        return count to files
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        for (c in glob) {
            when (c) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                '.', '+', '^', '$', '(', ')', '[', ']', '{', '}', '|', '\\' -> sb.append('\\').append(c)
                else -> sb.append(c)
            }
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    private fun unescapeBasic(text: String): String = text
        .replace("\\n", "\n")
        .replace("\\t", "\t")
        .replace("\\r", "\r")
        .replace("\\\\", "\\")

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "${bytes}B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1fK", bytes / 1024.0)
        else -> String.format(Locale.US, "%.1fM", bytes / (1024.0 * 1024.0))
    }

    private fun formatMb(mb: Long): String =
        if (mb >= 1024L) String.format(Locale.US, "%.1fG", mb / 1024.0) else "${mb}M"

    private fun newLine(kind: TerminalLineKind, text: String) =
        TerminalLine(id = lineIdCounter.getAndIncrement(), kind = kind, text = text)

    companion object {
        const val MAX_HISTORY = 200
        const val MAX_OUTPUT_LINES = 500

        val NEXUS_SUBCOMMANDS = listOf("hw", "models", "status", "mem", "notes", "reminders", "server")

        val NATIVE_UNAVAILABLE_CMDS = setOf(
            "pkg", "apt", "apt-get", "dpkg", "pip", "pip3", "npm", "npx",
            "node", "python", "python3", "git", "curl", "wget", "bash", "sh", "zsh", "su", "sudo"
        )

        val BUILT_IN_COMMANDS = listOf(
            "pwd", "cd", "ls", "tree", "mkdir", "touch", "cp", "mv", "rm",
            "cat", "head", "tail", "wc", "stat", "find", "du",
            "echo", "printf", "grep", "sort", "uniq", "cut", "tr", "rev", "tee",
            "sha256sum", "base64", "calc", "expr", "seq",
            "env", "export", "unset", "alias", "unalias", "which", "type",
            "true", "false", "sleep", "history", "clear",
            "whoami", "id", "hostname", "date", "uname", "nproc", "free", "df", "uptime",
            "help", "man", "nx", "nexus"
        )
    }
}
