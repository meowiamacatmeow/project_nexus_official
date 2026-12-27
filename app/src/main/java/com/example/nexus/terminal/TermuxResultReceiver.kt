package com.example.nexus.terminal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

data class TermuxResultPayload(
    val requestId: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val errCode: Int,
    val errMessage: String,
    val receivedAt: Long = System.currentTimeMillis()
)

object TermuxResultBus {
    const val EXTRA_REQUEST_ID = "nexus_termux_request_id"
    const val EXTRA_RESULT_BUNDLE = "result"

    private val waiters = ConcurrentHashMap<String, CompletableDeferred<TermuxResultPayload>>()
    private val _lastResult = MutableStateFlow<TermuxResultPayload?>(null)
    val lastResult: StateFlow<TermuxResultPayload?> = _lastResult.asStateFlow()

    @Volatile
    var confirmedAllowExternalApps: Boolean = false

    fun registerRequest(requestId: String): CompletableDeferred<TermuxResultPayload> {
        val deferred = CompletableDeferred<TermuxResultPayload>()
        waiters[requestId] = deferred
        return deferred
    }

    fun cancelRequest(requestId: String) {
        waiters.remove(requestId)?.cancel()
    }

    fun publish(payload: TermuxResultPayload) {
        confirmedAllowExternalApps = true
        _lastResult.value = payload
        waiters.remove(payload.requestId)?.complete(payload)
    }

    suspend fun awaitResult(requestId: String, timeoutMs: Long = 15_000L): TermuxResultPayload? {
        val deferred = waiters[requestId] ?: return null
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            waiters.remove(requestId)
        }
    }

    fun parseResultIntent(intent: Intent): TermuxResultPayload {
        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID).orEmpty()
        val bundle = intent.getBundleExtra(EXTRA_RESULT_BUNDLE)
        val stdout = bundle?.getString("stdout").orEmpty()
        val stderr = bundle?.getString("stderr").orEmpty()
        val exitCode = bundle?.getInt("exitCode", -1) ?: -1
        val errCode = bundle?.getInt("err", 0) ?: 0
        val errMessage = bundle?.getString("errmsg").orEmpty()
        return TermuxResultPayload(
            requestId = requestId,
            exitCode = exitCode,
            stdout = stdout,
            stderr = stderr,
            errCode = errCode,
            errMessage = errMessage
        )
    }
}

/**
 * Non-exported receiver invoked exclusively via NEXUS-issued PendingIntents passed to
 * Termux's RunCommandService (`com.termux.RUN_COMMAND_PENDING_INTENT`).
 */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val payload = TermuxResultBus.parseResultIntent(intent)
        TermuxResultBus.publish(payload)
    }
}
