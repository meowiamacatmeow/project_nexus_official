package com.example.nexus.terminal

enum class TerminalLineKind {
    PROMPT,
    STDOUT,
    STDERR,
    INFO,
    SUCCESS
}

data class TerminalLine(
    val id: Long,
    val kind: TerminalLineKind,
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class ShellResult(
    val lines: List<TerminalLine>,
    val exitCode: Int,
    val clearScreen: Boolean = false,
    val workspaceChanged: Boolean = false,
    val cwd: String = ""
)

enum class ChainOp {
    NONE,
    SEQ,
    AND,
    OR
}

enum class RedirectMode {
    OVERWRITE,
    APPEND
}

data class Redirection(
    val mode: RedirectMode,
    val target: String
)

data class ParsedCommand(
    val envAssignments: Map<String, String>,
    val argv: List<String>,
    val redirection: Redirection? = null
)

data class Pipeline(
    val commands: List<ParsedCommand>
)

data class ChainedPipeline(
    val opBefore: ChainOp,
    val pipeline: Pipeline
)

internal sealed interface ShellToken {
    data class Word(val text: String) : ShellToken
    data class Op(val symbol: String) : ShellToken
}

/**
 * Pure Kotlin POSIX-style tokenizer and parser for the in-app NEXUS sandboxed shell.
 * Supports single/double quotes, backslash escapes, `$VAR` / `${VAR}` / `$?` expansion,
 * `;` / `&&` / `||` chaining, `|` pipelines, `>` / `>>` redirection, and `#` comments.
 */
object NexusShellParser {

    internal fun tokenize(input: String, env: Map<String, String>, lastExitCode: Int): List<ShellToken> {
        val tokens = mutableListOf<ShellToken>()
        val buf = StringBuilder()
        var hasWord = false
        var i = 0

        fun flushWord() {
            if (hasWord) {
                tokens.add(ShellToken.Word(buf.toString()))
                buf.setLength(0)
                hasWord = false
            }
        }

        fun readVar(startIdx: Int): Pair<String, Int> {
            if (startIdx >= input.length) return "$" to startIdx
            val next = input[startIdx]
            if (next == '?') return lastExitCode.toString() to (startIdx + 1)
            if (next == '{') {
                val close = input.indexOf('}', startIdx + 1)
                if (close > startIdx + 1) {
                    val name = input.substring(startIdx + 1, close)
                    val value = if (name == "?") lastExitCode.toString() else env[name].orEmpty()
                    return value to (close + 1)
                }
                return "\${" to (startIdx + 1)
            }
            if (!next.isLetter() && next != '_') return "$" to startIdx
            var end = startIdx + 1
            while (end < input.length && (input[end].isLetterOrDigit() || input[end] == '_')) {
                end++
            }
            val name = input.substring(startIdx, end)
            return env[name].orEmpty() to end
        }

        while (i < input.length) {
            val c = input[i]
            when {
                c.isWhitespace() -> {
                    flushWord()
                    i++
                }
                c == '#' && !hasWord -> {
                    // Comment runs to end of line
                    break
                }
                c == '\'' -> {
                    hasWord = true
                    i++
                    while (i < input.length && input[i] != '\'') {
                        buf.append(input[i])
                        i++
                    }
                    if (i >= input.length) {
                        throw IllegalArgumentException("syntax error: unterminated single quote")
                    }
                    i++ // closing quote
                }
                c == '"' -> {
                    hasWord = true
                    i++
                    while (i < input.length && input[i] != '"') {
                        val dc = input[i]
                        if (dc == '\\' && i + 1 < input.length) {
                            val esc = input[i + 1]
                            when (esc) {
                                '"', '\\', '$', '`' -> buf.append(esc)
                                'n' -> buf.append('\n')
                                't' -> buf.append('\t')
                                else -> {
                                    buf.append('\\')
                                    buf.append(esc)
                                }
                            }
                            i += 2
                        } else if (dc == '$') {
                            val (valText, nextIdx) = readVar(i + 1)
                            buf.append(valText)
                            i = nextIdx
                        } else {
                            buf.append(dc)
                            i++
                        }
                    }
                    if (i >= input.length) {
                        throw IllegalArgumentException("syntax error: unterminated double quote")
                    }
                    i++ // closing quote
                }
                c == '\\' -> {
                    hasWord = true
                    if (i + 1 < input.length) {
                        val esc = input[i + 1]
                        when (esc) {
                            'n' -> buf.append('\n')
                            't' -> buf.append('\t')
                            else -> buf.append(esc)
                        }
                        i += 2
                    } else {
                        i++
                    }
                }
                c == '$' -> {
                    hasWord = true
                    val (valText, nextIdx) = readVar(i + 1)
                    buf.append(valText)
                    i = nextIdx
                }
                c == ';' -> {
                    flushWord()
                    tokens.add(ShellToken.Op(";"))
                    i++
                }
                c == '|' -> {
                    flushWord()
                    if (i + 1 < input.length && input[i + 1] == '|') {
                        tokens.add(ShellToken.Op("||"))
                        i += 2
                    } else {
                        tokens.add(ShellToken.Op("|"))
                        i++
                    }
                }
                c == '&' && i + 1 < input.length && input[i + 1] == '&' -> {
                    flushWord()
                    tokens.add(ShellToken.Op("&&"))
                    i += 2
                }
                c == '>' -> {
                    flushWord()
                    if (i + 1 < input.length && input[i + 1] == '>') {
                        tokens.add(ShellToken.Op(">>"))
                        i += 2
                    } else {
                        tokens.add(ShellToken.Op(">"))
                        i++
                    }
                }
                else -> {
                    hasWord = true
                    buf.append(c)
                    i++
                }
            }
        }
        flushWord()
        return tokens
    }

    fun parse(input: String, env: Map<String, String>, lastExitCode: Int): List<ChainedPipeline> {
        val tokens = tokenize(input, env, lastExitCode)
        if (tokens.isEmpty()) return emptyList()

        val chains = mutableListOf<ChainedPipeline>()
        var opBefore = ChainOp.NONE
        val pipelineCmds = mutableListOf<ParsedCommand>()
        val currentTokens = mutableListOf<ShellToken>()

        fun commitCommand() {
            if (currentTokens.isEmpty()) return
            val assignments = linkedMapOf<String, String>()
            val argv = mutableListOf<String>()
            var redirection: Redirection? = null
            var idx = 0
            while (idx < currentTokens.size) {
                val tok = currentTokens[idx]
                if (tok is ShellToken.Op && (tok.symbol == ">" || tok.symbol == ">>")) {
                    val targetTok = currentTokens.getOrNull(idx + 1) as? ShellToken.Word
                        ?: throw IllegalArgumentException("syntax error: missing file after '${tok.symbol}'")
                    val mode = if (tok.symbol == ">>") RedirectMode.APPEND else RedirectMode.OVERWRITE
                    redirection = Redirection(mode, targetTok.text)
                    idx += 2
                    continue
                }
                val word = (tok as ShellToken.Word).text
                if (argv.isEmpty() && isEnvAssignment(word)) {
                    val eq = word.indexOf('=')
                    assignments[word.substring(0, eq)] = word.substring(eq + 1)
                } else {
                    argv.add(word)
                }
                idx++
            }
            if (assignments.isNotEmpty() || argv.isNotEmpty() || redirection != null) {
                pipelineCmds.add(ParsedCommand(assignments, argv, redirection))
            }
            currentTokens.clear()
        }

        fun commitPipeline(nextOp: ChainOp) {
            commitCommand()
            if (pipelineCmds.isNotEmpty()) {
                chains.add(ChainedPipeline(opBefore, Pipeline(pipelineCmds.toList())))
                pipelineCmds.clear()
            }
            opBefore = nextOp
        }

        for (tok in tokens) {
            when (tok) {
                is ShellToken.Op -> when (tok.symbol) {
                    "|" -> commitCommand()
                    ";" -> commitPipeline(ChainOp.SEQ)
                    "&&" -> commitPipeline(ChainOp.AND)
                    "||" -> commitPipeline(ChainOp.OR)
                    else -> currentTokens.add(tok)
                }
                is ShellToken.Word -> currentTokens.add(tok)
            }
        }
        commitPipeline(ChainOp.NONE)
        return chains
    }

    private fun isEnvAssignment(word: String): Boolean {
        val eq = word.indexOf('=')
        if (eq <= 0) return false
        val key = word.substring(0, eq)
        return ENV_NAME_REGEX.matches(key)
    }

    private val ENV_NAME_REGEX = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")
}
