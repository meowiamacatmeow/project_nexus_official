package com.example.nexus.ai

import android.util.Log
import com.example.nexus.data.AiProviderType
import com.example.nexus.data.NexusSettings
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.TimeUnit

private const val TAG = "NexusAiProvider"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val FALLBACK_GEMINI_MODEL = "gemini-3.5-flash-lite"

enum class NexusAiErrorType {
    MISSING_API_KEY,
    AUTH_ERROR,
    MODEL_UNAVAILABLE,
    RATE_LIMIT,
    LOCAL_SERVER_UNREACHABLE,
    NETWORK_TIMEOUT,
    APP_CHECK_ERROR,
    UNKNOWN
}

class NexusAiException(
    val errorType: NexusAiErrorType,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause)

data class ChatTurn(
    val role: String, // "user" or "assistant"
    val content: String
)

sealed interface AiStreamEvent {
    data class Reset(val reason: String, val modelName: String) : AiStreamEvent
    data class Chunk(val delta: String) : AiStreamEvent
    data class Completed(val fullText: String, val modelUsed: String) : AiStreamEvent
    data class Failed(val errorType: NexusAiErrorType, val message: String) : AiStreamEvent
}

open class AiProviderLayer {
    private val cloudHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // Dedicated longer read timeout for slow CPU-bound local llama-server on low-end ARM64 (2 GB RAM)
    private val localHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // Active OpenRouter API key loaded from Android Keystore-backed SecureKeyStore (never logged or stored in plaintext).
    @Volatile
    private var volatileOpenRouterKey: String = ""

    fun setOpenRouterApiKey(key: String) {
        volatileOpenRouterKey = key.trim()
    }

    fun hasOpenRouterApiKey(): Boolean = volatileOpenRouterKey.isNotBlank()

    fun clearOpenRouterApiKey() {
        volatileOpenRouterKey = ""
    }

    fun streamChat(
        settings: NexusSettings,
        history: List<ChatTurn>,
        userPrompt: String,
        memoryContext: String = ""
    ): Flow<AiStreamEvent> = flow {
        val fullSystemPrompt = buildString {
            append(settings.systemPrompt.trim())
            if (memoryContext.isNotBlank()) {
                append("\n\n[Relevant Long-Term Memory]\n")
                append(memoryContext.trim())
            }
        }

        when (settings.providerType) {
            AiProviderType.GEMINI_CLOUD -> {
                streamGemini(settings, fullSystemPrompt, history, userPrompt)
                    .collect { emit(it) }
            }
            AiProviderType.OPENROUTER_CLOUD -> {
                streamOpenAiCompatible(
                    endpointUrl = "https://openrouter.ai/api/v1/chat/completions",
                    apiKey = volatileOpenRouterKey,
                    requireApiKey = true,
                    model = settings.openRouterModel,
                    systemPrompt = fullSystemPrompt,
                    history = history,
                    userPrompt = userPrompt,
                    temperature = settings.temperature,
                    maxTokens = settings.maxTokens,
                    isLocalServer = false
                ).collect { emit(it) }
            }
            AiProviderType.LOCAL_LLAMA_CPP -> {
                val base = settings.localLlamaUrl.trimEnd('/')
                streamOpenAiCompatible(
                    endpointUrl = "$base/v1/chat/completions",
                    apiKey = "",
                    requireApiKey = false,
                    model = settings.localLlamaModel,
                    systemPrompt = fullSystemPrompt,
                    history = history,
                    userPrompt = userPrompt,
                    temperature = settings.temperature,
                    maxTokens = settings.maxTokens,
                    isLocalServer = true
                ).collect { emit(it) }
            }
        }
    }

    open suspend fun generateStructuredJson(
        settings: NexusSettings,
        prompt: String,
        schema: Schema? = null
    ): String {
        return when (settings.providerType) {
            AiProviderType.GEMINI_CLOUD -> {
                val primaryName = normalizeGeminiModel(settings.geminiModel)
                val primary by lazy {
                    createGeminiModel(
                        modelName = primaryName,
                        thinkingLevel = thinkingLevelFor(primaryName),
                        systemPrompt = settings.systemPrompt,
                        temperature = settings.temperature,
                        maxTokens = 4096,
                        jsonSchema = schema
                    )
                }
                val fallback by lazy {
                    createGeminiModel(
                        modelName = FALLBACK_GEMINI_MODEL,
                        thinkingLevel = ThinkingLevel.MINIMAL,
                        systemPrompt = settings.systemPrompt,
                        temperature = settings.temperature,
                        maxTokens = 4096,
                        jsonSchema = schema
                    )
                }
                if (primaryName == FALLBACK_GEMINI_MODEL) {
                    withTimeout(FALLBACK_TIMEOUT_MS) {
                        collectStreamText(primary, prompt)
                    }
                } else {
                    runGeminiWithFallback(primary, fallback) { model ->
                        collectStreamText(model, prompt)
                    }
                }
            }
            AiProviderType.OPENROUTER_CLOUD -> {
                if (volatileOpenRouterKey.isBlank()) {
                    throw NexusAiException(
                        NexusAiErrorType.MISSING_API_KEY,
                        "OpenRouter API key is not configured. Add it in Settings or switch to Local llama.cpp / Gemini."
                    )
                }
                unaryOpenAiCompatible(
                    endpointUrl = "https://openrouter.ai/api/v1/chat/completions",
                    apiKey = volatileOpenRouterKey,
                    model = settings.openRouterModel,
                    systemPrompt = settings.systemPrompt,
                    userPrompt = prompt,
                    temperature = settings.temperature,
                    maxTokens = settings.maxTokens,
                    isLocalServer = false
                )
            }
            AiProviderType.LOCAL_LLAMA_CPP -> {
                val base = settings.localLlamaUrl.trimEnd('/')
                unaryOpenAiCompatible(
                    endpointUrl = "$base/v1/chat/completions",
                    apiKey = "",
                    model = settings.localLlamaModel,
                    systemPrompt = settings.systemPrompt,
                    userPrompt = prompt,
                    temperature = settings.temperature,
                    maxTokens = settings.maxTokens,
                    isLocalServer = true
                )
            }
        }
    }

    private suspend fun collectStreamText(model: GenerativeModel, prompt: String): String {
        val sb = StringBuilder()
        model.generateContentStream(prompt).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) sb.append(delta)
        }
        return sb.toString()
    }

    private fun createGeminiModel(
        modelName: String,
        thinkingLevel: ThinkingLevel,
        systemPrompt: String,
        temperature: Float,
        maxTokens: Int,
        jsonSchema: Schema? = null
    ): GenerativeModel {
        val sysContent: Content? = if (systemPrompt.isNotBlank()) {
            content { text(systemPrompt) }
        } else null

        return Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                this.temperature = temperature
                this.maxOutputTokens = maxTokens
                if (jsonSchema != null) {
                    responseMimeType = "application/json"
                    responseSchema = jsonSchema
                }
                thinkingConfig = thinkingConfig {
                    this.thinkingLevel = thinkingLevel
                }
            },
            systemInstruction = sysContent
        )
    }

    private fun isTransientGeminiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || Regex("\\b(?:400|401|403)\\b").containsMatchIn(msg)) {
                return false
            }
            return Regex("\\b(?:429|503|504)\\b").containsMatchIn(msg) ||
                listOf("unavailable", "overloaded", "high demand", "resource exhausted", "resource_exhausted", "quota", "rate limit", "too many requests", "deadline exceeded")
                    .any { it in msg }
        }
        return false
    }

    private suspend fun <T> runGeminiWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary Gemini model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientGeminiFailure(e)) throw e
            Log.w(TAG, "Primary Gemini model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    private fun streamGemini(
        settings: NexusSettings,
        systemPrompt: String,
        history: List<ChatTurn>,
        userPrompt: String
    ): Flow<AiStreamEvent> = flow {
        val primaryName = normalizeGeminiModel(settings.geminiModel)
        val canFailover = primaryName != FALLBACK_GEMINI_MODEL
        val primary by lazy {
            createGeminiModel(
                modelName = primaryName,
                thinkingLevel = thinkingLevelFor(primaryName),
                systemPrompt = systemPrompt,
                temperature = settings.temperature,
                maxTokens = settings.maxTokens.coerceAtLeast(1024)
            )
        }
        val fallback by lazy {
            createGeminiModel(
                modelName = FALLBACK_GEMINI_MODEL,
                thinkingLevel = ThinkingLevel.MINIMAL,
                systemPrompt = systemPrompt,
                temperature = settings.temperature,
                maxTokens = settings.maxTokens.coerceAtLeast(1024)
            )
        }

        val chatHistory = sanitizeGeminiHistory(history).map { turn ->
            content(role = if (turn.role == "user") "user" else "model") {
                text(turn.content)
            }
        }

        var usedModel = primaryName
        try {
            val fullText = try {
                val timeoutMs = if (canFailover) PRIMARY_TIMEOUT_MS else FALLBACK_TIMEOUT_MS
                withTimeout(timeoutMs) {
                    val acc = StringBuilder()
                    val chat = primary.startChat(history = chatHistory)
                    chat.sendMessageStream(userPrompt).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            acc.append(delta)
                            emit(AiStreamEvent.Chunk(delta))
                        }
                    }
                    acc.toString()
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                if (!canFailover) throw e
                usedModel = FALLBACK_GEMINI_MODEL
                emit(AiStreamEvent.Reset("Primary timed out; switching to $FALLBACK_GEMINI_MODEL", usedModel))
                withTimeout(FALLBACK_TIMEOUT_MS) {
                    val acc = StringBuilder()
                    val chat = fallback.startChat(history = chatHistory)
                    chat.sendMessageStream(userPrompt).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            acc.append(delta)
                            emit(AiStreamEvent.Chunk(delta))
                        }
                    }
                    acc.toString()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!canFailover || !isTransientGeminiFailure(e)) throw e
                usedModel = FALLBACK_GEMINI_MODEL
                emit(AiStreamEvent.Reset("Primary unavailable; switching to $FALLBACK_GEMINI_MODEL", usedModel))
                withTimeout(FALLBACK_TIMEOUT_MS) {
                    val acc = StringBuilder()
                    val chat = fallback.startChat(history = chatHistory)
                    chat.sendMessageStream(userPrompt).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            acc.append(delta)
                            emit(AiStreamEvent.Chunk(delta))
                        }
                    }
                    acc.toString()
                }
            }

            if (fullText.isBlank()) {
                emit(AiStreamEvent.Failed(NexusAiErrorType.MODEL_UNAVAILABLE, "Model returned an empty response."))
            } else {
                emit(AiStreamEvent.Completed(fullText, usedModel))
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini streaming timed out", e)
            emit(AiStreamEvent.Failed(NexusAiErrorType.NETWORK_TIMEOUT, "Gemini generation timed out. Please try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini streaming failed", e)
            val msg = e.localizedMessage ?: "Gemini generation failed."
            val type = when {
                "app check" in msg.lowercase() || "403" in msg -> NexusAiErrorType.APP_CHECK_ERROR
                e is QuotaExceededException || "429" in msg -> NexusAiErrorType.RATE_LIMIT
                else -> NexusAiErrorType.UNKNOWN
            }
            emit(AiStreamEvent.Failed(type, msg))
        }
    }

    private fun buildOpenAiPayload(
        model: String,
        systemPrompt: String,
        history: List<ChatTurn>,
        userPrompt: String,
        temperature: Float,
        maxTokens: Int,
        stream: Boolean
    ): String {
        val messages = JSONArray()
        if (systemPrompt.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        history.takeLast(16).forEach { turn ->
            messages.put(
                JSONObject()
                    .put("role", if (turn.role == "user") "user" else "assistant")
                    .put("content", turn.content)
            )
        }
        messages.put(JSONObject().put("role", "user").put("content", userPrompt))

        return JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", temperature.toDouble())
            .put("max_tokens", maxTokens)
            .put("stream", stream)
            .toString()
    }

    private fun buildOpenAiRequest(
        endpointUrl: String,
        payload: String,
        apiKey: String,
        isLocalServer: Boolean
    ): Request {
        val reqBuilder = Request.Builder()
            .url(endpointUrl)
            .post(payload.toRequestBody("application/json".toMediaType()))
            .header("Content-Type", "application/json")
        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }
        if (!isLocalServer) {
            reqBuilder.header("HTTP-Referer", "https://nexus.local")
            reqBuilder.header("X-Title", "NEXUS")
        }
        return reqBuilder.build()
    }

    private fun streamOpenAiCompatible(
        endpointUrl: String,
        apiKey: String,
        requireApiKey: Boolean,
        model: String,
        systemPrompt: String,
        history: List<ChatTurn>,
        userPrompt: String,
        temperature: Float,
        maxTokens: Int,
        isLocalServer: Boolean
    ): Flow<AiStreamEvent> = flow {
        if (requireApiKey && apiKey.isBlank()) {
            emit(
                AiStreamEvent.Failed(
                    NexusAiErrorType.MISSING_API_KEY,
                    "OpenRouter API key is missing. Add it in Settings (stored encrypted via Android Keystore) or switch to Local llama.cpp / Gemini."
                )
            )
            return@flow
        }
        if (isNonLoopbackCleartext(endpointUrl)) {
            emit(
                AiStreamEvent.Failed(
                    NexusAiErrorType.LOCAL_SERVER_UNREACHABLE,
                    "Blocked cleartext HTTP to non-loopback host. Use https:// or 127.0.0.1/localhost."
                )
            )
            return@flow
        }

        val payload = buildOpenAiPayload(model, systemPrompt, history, userPrompt, temperature, maxTokens, stream = true)
        val request = buildOpenAiRequest(endpointUrl, payload, apiKey, isLocalServer)
        val client = if (isLocalServer) localHttpClient else cloudHttpClient

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val code = response.code
                    val errBody = response.body?.string().orEmpty().take(300)
                    val errType = mapHttpError(code, isLocalServer)
                    emit(AiStreamEvent.Failed(errType, "HTTP $code: ${errBody.ifBlank { response.message }}"))
                    return@flow
                }
                val source = response.body?.source() ?: run {
                    emit(AiStreamEvent.Failed(NexusAiErrorType.UNKNOWN, "Empty response stream."))
                    return@flow
                }
                val acc = StringBuilder()
                while (!source.exhausted()) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8Line() ?: break
                    if (line.trim() == "data: [DONE]" || line.trim() == "data:[DONE]") break
                    val deltaText = parseSseDelta(line)
                    if (!deltaText.isNullOrEmpty()) {
                        acc.append(deltaText)
                        emit(AiStreamEvent.Chunk(deltaText))
                    }
                }
                val result = acc.toString()
                if (result.isBlank()) {
                    emit(AiStreamEvent.Failed(NexusAiErrorType.MODEL_UNAVAILABLE, "Stream finished with empty text."))
                } else {
                    emit(AiStreamEvent.Completed(result, model))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            emit(AiStreamEvent.Failed(NexusAiErrorType.NETWORK_TIMEOUT, "Request timed out: ${e.message}"))
        } catch (e: ConnectException) {
            emit(
                AiStreamEvent.Failed(
                    if (isLocalServer) NexusAiErrorType.LOCAL_SERVER_UNREACHABLE else NexusAiErrorType.NETWORK_TIMEOUT,
                    if (isLocalServer) "Local llama-server is unreachable at $endpointUrl." else "Connection failed: ${e.message}"
                )
            )
        } catch (e: IOException) {
            emit(
                AiStreamEvent.Failed(
                    if (isLocalServer) NexusAiErrorType.LOCAL_SERVER_UNREACHABLE else NexusAiErrorType.UNKNOWN,
                    e.localizedMessage ?: "Network I/O error."
                )
            )
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun unaryOpenAiCompatible(
        endpointUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Float,
        maxTokens: Int,
        isLocalServer: Boolean
    ): String = withContext(Dispatchers.IO) {
        if (isNonLoopbackCleartext(endpointUrl)) {
            throw NexusAiException(
                NexusAiErrorType.LOCAL_SERVER_UNREACHABLE,
                "Blocked cleartext HTTP to non-loopback host."
            )
        }
        val payload = buildOpenAiPayload(model, systemPrompt, emptyList(), userPrompt, temperature, maxTokens, stream = false)
        val request = buildOpenAiRequest(endpointUrl, payload, apiKey, isLocalServer)
        val client = if (isLocalServer) localHttpClient else cloudHttpClient
        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw NexusAiException(
                        mapHttpError(response.code, isLocalServer),
                        "HTTP ${response.code}: ${body.take(240)}"
                    )
                }
                val json = JSONObject(body)
                val choices = json.optJSONArray("choices")
                val text = choices?.optJSONObject(0)?.optJSONObject("message")?.optString("content", "").orEmpty()
                if (text.isBlank()) {
                    throw NexusAiException(NexusAiErrorType.MODEL_UNAVAILABLE, "Empty completion content.")
                }
                text
            }
        } catch (e: ConnectException) {
            throw NexusAiException(
                if (isLocalServer) NexusAiErrorType.LOCAL_SERVER_UNREACHABLE else NexusAiErrorType.NETWORK_TIMEOUT,
                if (isLocalServer) "Local llama-server unreachable at $endpointUrl" else "Connection refused",
                e
            )
        } catch (e: SocketTimeoutException) {
            throw NexusAiException(NexusAiErrorType.NETWORK_TIMEOUT, "Network timeout", e)
        }
    }

    private fun mapHttpError(code: Int, isLocalServer: Boolean): NexusAiErrorType {
        return when (code) {
            401, 403 -> NexusAiErrorType.AUTH_ERROR
            404 -> NexusAiErrorType.MODEL_UNAVAILABLE
            429 -> NexusAiErrorType.RATE_LIMIT
            503, 504 -> if (isLocalServer) NexusAiErrorType.LOCAL_SERVER_UNREACHABLE else NexusAiErrorType.MODEL_UNAVAILABLE
            else -> NexusAiErrorType.UNKNOWN
        }
    }

    companion object {
        val SUPPORTED_GEMINI_MODELS = listOf(
            "gemini-4-hydrogen",
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite"
        )

        fun normalizeGeminiModel(requested: String): String {
            val trimmed = requested.trim()
            return if (trimmed in SUPPORTED_GEMINI_MODELS) trimmed else "gemini-4-hydrogen"
        }

        fun thinkingLevelFor(modelName: String): ThinkingLevel {
            return when (modelName) {
                "gemini-3.5-flash-lite" -> ThinkingLevel.MINIMAL
                else -> ThinkingLevel.LOW // gemini-4-hydrogen & gemini-3.8-flash reject MINIMAL
            }
        }

        /**
         * Ensures Gemini chat history alternates user/model, starts with user, and does not end with
         * an unanswered user turn (since sendMessageStream appends the new user turn).
         */
        fun sanitizeGeminiHistory(history: List<ChatTurn>): List<ChatTurn> {
            val recent = history.takeLast(16).filter { it.content.isNotBlank() }
            val result = mutableListOf<ChatTurn>()
            for (turn in recent) {
                val normRole = if (turn.role == "user") "user" else "assistant"
                if (result.isEmpty()) {
                    if (normRole == "user") result.add(ChatTurn(normRole, turn.content))
                } else if (result.last().role == normRole) {
                    val prev = result.removeAt(result.lastIndex)
                    result.add(ChatTurn(normRole, "${prev.content}\n\n${turn.content}"))
                } else {
                    result.add(ChatTurn(normRole, turn.content))
                }
            }
            if (result.isNotEmpty() && result.last().role == "user") {
                result.removeAt(result.lastIndex)
            }
            return result
        }

        fun parseSseDelta(line: String): String? {
            if (!line.startsWith("data:")) return null
            val data = line.removePrefix("data:").trim()
            if (data.isBlank() || data == "[DONE]") return null
            return runCatching {
                val json = JSONObject(data)
                val choices = json.optJSONArray("choices") ?: return null
                if (choices.length() == 0) return null
                choices.getJSONObject(0).optJSONObject("delta")?.optString("content", "")
                    ?.takeIf { it.isNotEmpty() }
            }.getOrNull()
        }

        fun isNonLoopbackCleartext(url: String): Boolean {
            return runCatching {
                val uri = URI(url.trim())
                if (!uri.scheme.equals("http", ignoreCase = true)) return false
                val host = uri.host?.lowercase().orEmpty()
                host != "127.0.0.1" && host != "localhost"
            }.getOrDefault(false)
        }
    }
}
