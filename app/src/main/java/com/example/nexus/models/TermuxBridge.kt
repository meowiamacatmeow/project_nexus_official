package com.example.nexus.models

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.nexus.terminal.TermuxResultBus
import com.example.nexus.terminal.TermuxResultReceiver
import java.util.UUID

sealed interface TermuxDispatchResult {
    data class Dispatched(val message: String, val requestId: String = "") : TermuxDispatchResult
    data object TermuxNotInstalled : TermuxDispatchResult
    data object PermissionRequired : TermuxDispatchResult
    data class AllowExternalAppsRejected(val message: String) : TermuxDispatchResult
    data class Error(val message: String) : TermuxDispatchResult
}

data class TermuxDiagnostics(
    val installed: Boolean,
    val runCommandPermissionGranted: Boolean,
    val allowExternalAppsState: AllowExternalAppsState
)

enum class AllowExternalAppsState {
    /** Android prevents reading ~/.termux/termux.properties directly until a command succeeds or is rejected. */
    UNKNOWN_VERIFY,
    CONFIRMED_ENABLED,
    REJECTED
}

/**
 * Dispatches commands to Termux's RunCommandService (`com.termux.RUN_COMMAND`).
 *
 * Requirements on the user's device:
 * 1. Termux installed (`com.termux`).
 * 2. Runtime permission `com.termux.permission.RUN_COMMAND` granted to NEXUS.
 * 3. `allow-external-apps=true` enabled in `~/.termux/termux.properties`.
 */
object TermuxBridge {
    const val TERMUX_PACKAGE = "com.termux"
    const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"

    const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
    const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"

    const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"
    const val TERMUX_HOME = "/data/data/com.termux/files/home"
    const val ENABLE_EXTERNAL_APPS_CMD =
        "mkdir -p ~/.termux && echo \"allow-external-apps=true\" >> ~/.termux/termux.properties && termux-reload-settings"

    @Volatile
    private var lastExternalAppsRejection: Boolean = false

    fun resetExternalAppsObservation() {
        lastExternalAppsRejection = false
        TermuxResultBus.confirmedAllowExternalApps = false
    }

    fun markExternalAppsRejected() {
        lastExternalAppsRejection = true
    }

    fun isTermuxInstalled(context: Context): Boolean {
        return runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    fun hasRunCommandPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, PERMISSION_RUN_COMMAND) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun inspectDiagnostics(context: Context): TermuxDiagnostics {
        val installed = isTermuxInstalled(context)
        val granted = installed && hasRunCommandPermission(context)
        val allowExternal = when {
            TermuxResultBus.confirmedAllowExternalApps -> AllowExternalAppsState.CONFIRMED_ENABLED
            lastExternalAppsRejection -> AllowExternalAppsState.REJECTED
            else -> AllowExternalAppsState.UNKNOWN_VERIFY
        }
        return TermuxDiagnostics(
            installed = installed,
            runCommandPermissionGranted = granted,
            allowExternalAppsState = allowExternal
        )
    }

    fun buildResultPendingIntent(context: Context, requestId: String): PendingIntent {
        val callbackIntent = Intent(context, TermuxResultReceiver::class.java).apply {
            action = "com.example.nexus.TERMUX_RESULT"
            putExtra(TermuxResultBus.EXTRA_REQUEST_ID, requestId)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val requestCode = requestId.hashCode() and 0x7FFFFFFF
        return PendingIntent.getBroadcast(context, requestCode, callbackIntent, flags)
    }

    fun buildCommandIntent(
        context: Context,
        command: String,
        workdir: String = TERMUX_HOME,
        requestId: String = UUID.randomUUID().toString().take(12),
        background: Boolean = true,
        attachPendingIntent: Boolean = true
    ): Intent {
        val cleanCmd = command.trim()
        require(cleanCmd.isNotEmpty() && !cleanCmd.contains('\u0000')) { "Invalid command." }
        val safeWorkdir = workdir.trim().ifBlank { TERMUX_HOME }
        return Intent(ACTION_RUN_COMMAND).apply {
            setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
            putExtra(EXTRA_COMMAND_PATH, TERMUX_BASH)
            putExtra(EXTRA_ARGUMENTS, arrayOf("-lc", cleanCmd))
            putExtra(EXTRA_WORKDIR, safeWorkdir)
            putExtra(EXTRA_BACKGROUND, background)
            putExtra(EXTRA_SESSION_ACTION, "0")
            if (attachPendingIntent) {
                putExtra(EXTRA_PENDING_INTENT, buildResultPendingIntent(context, requestId))
            }
        }
    }

    fun buildStartLlamaIntent(modelPath: String, port: Int = 8080): Intent {
        val safePath = modelPath.trim()
        require(safePath.isNotEmpty() && !safePath.contains('\u0000')) { "Invalid model path." }
        val safePort = port.coerceIn(1024, 65535)
        // Stop any previous instance, then launch llama-server in the background with safe argv expansion.
        val script = "if [ -f \"\$HOME/.nexus_llama.pid\" ]; then kill \"\$(cat \"\$HOME/.nexus_llama.pid\")\" 2>/dev/null || true; fi; " +
            "nohup llama-server -m \"\$1\" --host 127.0.0.1 --port \"\$2\" -c 2048 -t 4 >\"\$HOME/.nexus_llama.log\" 2>&1 & " +
            "echo \$! > \"\$HOME/.nexus_llama.pid\""
        return Intent(ACTION_RUN_COMMAND).apply {
            setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
            putExtra(EXTRA_COMMAND_PATH, TERMUX_BASH)
            putExtra(EXTRA_ARGUMENTS, arrayOf("-lc", script, "_", safePath, safePort.toString()))
            putExtra(EXTRA_WORKDIR, TERMUX_HOME)
            putExtra(EXTRA_BACKGROUND, true)
            putExtra(EXTRA_SESSION_ACTION, "0")
        }
    }

    fun buildStopLlamaIntent(): Intent {
        val script = "if [ -f \"\$HOME/.nexus_llama.pid\" ]; then " +
            "kill \"\$(cat \"\$HOME/.nexus_llama.pid\")\" 2>/dev/null || true; " +
            "rm -f \"\$HOME/.nexus_llama.pid\"; " +
            "fi; " +
            "pkill -f \"llama-server.*--host 127.0.0.1\" 2>/dev/null || true"
        return Intent(ACTION_RUN_COMMAND).apply {
            setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
            putExtra(EXTRA_COMMAND_PATH, TERMUX_BASH)
            putExtra(EXTRA_ARGUMENTS, arrayOf("-lc", script))
            putExtra(EXTRA_WORKDIR, TERMUX_HOME)
            putExtra(EXTRA_BACKGROUND, true)
            putExtra(EXTRA_SESSION_ACTION, "0")
        }
    }

    fun runCommand(
        context: Context,
        command: String,
        workdir: String = TERMUX_HOME,
        requestId: String = UUID.randomUUID().toString().take(12)
    ): TermuxDispatchResult {
        val intent = buildCommandIntent(
            context = context,
            command = command,
            workdir = workdir,
            requestId = requestId,
            background = true,
            attachPendingIntent = true
        )
        return dispatch(
            context = context,
            intent = intent,
            successMessage = "Dispatched command to Termux (id=$requestId). Waiting for PendingIntent result...",
            requestId = requestId
        )
    }

    fun startLlamaServer(context: Context, modelPath: String, port: Int = 8080): TermuxDispatchResult {
        return dispatch(
            context = context,
            intent = buildStartLlamaIntent(modelPath, port),
            successMessage = "Sent start request to Termux (port ${port.coerceIn(1024, 65535)}). Checking /health..."
        )
    }

    fun stopLlamaServer(context: Context): TermuxDispatchResult {
        return dispatch(
            context = context,
            intent = buildStopLlamaIntent(),
            successMessage = "Sent stop request to Termux. Checking /health..."
        )
    }

    private fun dispatch(
        context: Context,
        intent: Intent,
        successMessage: String,
        requestId: String = ""
    ): TermuxDispatchResult {
        if (!isTermuxInstalled(context)) return TermuxDispatchResult.TermuxNotInstalled
        if (!hasRunCommandPermission(context)) return TermuxDispatchResult.PermissionRequired
        return try {
            ContextCompat.startForegroundService(context.applicationContext, intent)
            TermuxDispatchResult.Dispatched(successMessage, requestId)
        } catch (e: SecurityException) {
            markExternalAppsRejected()
            TermuxDispatchResult.AllowExternalAppsRejected(
                "Termux rejected the command. Ensure 'allow-external-apps=true' is set in ~/.termux/termux.properties and restart Termux."
            )
        } catch (e: ActivityNotFoundException) {
            TermuxDispatchResult.TermuxNotInstalled
        } catch (e: Exception) {
            TermuxDispatchResult.Error("Failed to start Termux service: ${e.localizedMessage ?: e.javaClass.simpleName}")
        }
    }
}
